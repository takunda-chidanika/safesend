package com.safesend.wallet;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One wallet with real PostgreSQL and Kafka, shared by every test class. Each test opens its own accounts, so
 * nothing is cleaned up. The timers are set to a day, so a test decides when events are sent.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "wallet.relay.delay=1d",
        "wallet.resend.delay=1d",
        "spring.kafka.producer.properties[max.block.ms]=3000",
        "spring.kafka.producer.properties[request.timeout.ms]=2000",
        "spring.kafka.producer.properties[delivery.timeout.ms]=3000"})
public abstract class WalletTest {

    protected static final String TOPIC = "transfer.requested";
    protected static final String SCORED = "transfer.scored";
    protected static final String RESOLVED = "case.resolved";
    protected static final String DEAD_LETTERS = "wallet.dead-letter";
    protected static final int PARTITIONS = 6;
    protected static final String ISSUER_PROPERTY = "spring.security.oauth2.resourceserver.jwt.issuer-uri";
    protected static final String KEYS_PROPERTY = "spring.security.oauth2.resourceserver.jwt.jwk-set-uri";

    @ServiceConnection
    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7-alpine3.25");

    @ServiceConnection
    protected static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

    protected static final TestKeycloak KEYCLOAK = new TestKeycloak();

    @DynamicPropertySource
    static void login(DynamicPropertyRegistry properties) {
        properties.add(ISSUER_PROPERTY, () -> TestKeycloak.ISSUER);
        properties.add(KEYS_PROPERTY, KEYCLOAK::keysUrl);
    }

    static {
        POSTGRES.start();
        KAFKA.start();
        // As in infra/kafka/create-topics.sh. Left to the broker, a topic would get a single partition.
        try (var admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(SCORED, PARTITIONS, (short) 1),
                    new NewTopic(RESOLVED, PARTITIONS, (short) 1), new NewTopic(DEAD_LETTERS, 1, (short) 1)
                            .configs(Map.of("max.message.bytes", "2097152"))))
                    .all().toCompletionStage().toCompletableFuture().join();
        }
    }

    protected static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    protected JdbcClient db;

    /** The customer who is logged in, a new one for each test. */
    protected final UUID customer = UUID.randomUUID();

    protected record TestAccount(UUID id, UUID owner, String number) { }

    /** Opens an account for the customer who is logged in. */
    protected TestAccount openAccount(String balance) {
        return openAccount(customer, balance);
    }

    protected TestAccount openAccount(UUID owner, String balance) {
        var account = new TestAccount(UUID.randomUUID(), owner,
                String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L)));
        db.sql("""
                INSERT INTO accounts (id, owner_id, account_number, opening_balance, balance)
                VALUES (?, ?, ?, ?::numeric, ?::numeric)""")
                .params(account.id(), account.owner(), account.number(), balance, balance).update();
        return account;
    }

    protected static String body(UUID sender, String recipientNumber, String amount) {
        return """
                {"senderAccountId": "%s", "recipientAccountNumber": "%s", "amount": "%s", "currency": "USD"}"""
                .formatted(sender, recipientNumber, amount);
    }

    /** Paid by the owner of the sending account. */
    protected HttpResponse<String> pay(TestAccount sender, TestAccount recipient, String amount, String key) {
        return post(body(sender.id(), recipient.number(), amount), key, customerToken(sender.owner()));
    }

    protected HttpResponse<String> post(String body, String key) {
        return post(body, key, customerToken(customer));
    }

    protected HttpResponse<String> post(String body, String key, String token) {
        return send(as(token, uri("/api/transfers")).header("Content-Type", "application/json")
                .header("Idempotency-Key", key).POST(HttpRequest.BodyPublishers.ofString(body)).build());
    }

    protected HttpResponse<String> get(String path) {
        return get(path, customerToken(customer));
    }

    protected HttpResponse<String> get(String path, String token) {
        return send(as(token, uri(path)).build());
    }

    protected HttpResponse<String> getWithoutToken(String path) {
        return send(HttpRequest.newBuilder(uri(path)).build());
    }

    protected static HttpRequest.Builder as(String token, URI uri) {
        return HttpRequest.newBuilder(uri).header("Authorization", "Bearer " + token);
    }

    protected static String customerToken(UUID customer) {
        return KEYCLOAK.token(customer, "customer");
    }

    /** Another wallet on the same database. The given properties replace the usual ones. */
    protected static ConfigurableApplicationContext startWallet(String... properties) {
        // By name, because Spring would join a property that is given twice into one value.
        var arguments = new LinkedHashMap<String, String>();
        Stream.concat(Stream.of("--server.port=0", "--wallet.relay.delay=1d", "--wallet.resend.delay=1d",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword()), Stream.of(properties))
                .forEach(property -> arguments.put(property.substring(0, property.indexOf('=')), property));
        return new SpringApplicationBuilder(WalletApplication.class).run(arguments.values().toArray(String[]::new));
    }

    protected static URI uri(ConfigurableApplicationContext wallet, String path) {
        return URI.create("http://localhost:"
                + ((ServletWebServerApplicationContext) wallet).getWebServer().getPort() + path);
    }

    protected URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    protected static HttpResponse<String> send(HttpRequest request) {
        try {
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    protected static JsonNode json(HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }

    protected static String newKey() {
        return UUID.randomUUID().toString();
    }

    /** Starts all calls at the same moment and returns their results. */
    protected static <T> List<T> together(List<Callable<T>> calls) throws Exception {
        var start = new CyclicBarrier(calls.size());
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> results = calls.stream().map(call -> threads.submit(() -> {
                start.await();
                return call.call();
            })).toList();
            var values = new ArrayList<T>();
            for (Future<T> result : results) {
                values.add(result.get());
            }
            return values;
        }
    }

    protected String reserved(TestAccount account) {
        return db.sql("SELECT reserved::text FROM accounts WHERE id = ?").param(account.id()).query(String.class).single();
    }

    protected String balance(TestAccount account) {
        return db.sql("SELECT balance::text FROM accounts WHERE id = ?").param(account.id()).query(String.class).single();
    }

    /** Pays through the API and returns the ID of the accepted transfer. */
    protected UUID pending(TestAccount sender, TestAccount recipient, String amount) {
        HttpResponse<String> response = pay(sender, recipient, amount, newKey());
        if (response.statusCode() != 202) {
            throw new IllegalStateException("The payment was not accepted: " + response.body());
        }
        return UUID.fromString(json(response).get("id").asString());
    }

    protected String status(UUID transferId) {
        return db.sql("SELECT status FROM transfers WHERE id = ?").param(transferId).query(String.class).single();
    }

    /** What the audit log says about the fraud decisions for this transfer, oldest first. */
    protected List<String> settlements(UUID transferId) {
        return db.sql("""
                SELECT outcome FROM audit_log WHERE entity_id = ? AND action = 'APPLY_FRAUD_DECISION' ORDER BY id""")
                .param(transferId).query(String.class).list();
    }

    /** What the audit log says about the analysts' decisions for this transfer, oldest first. */
    protected List<String> analystDecisions(UUID transferId) {
        return db.sql("""
                SELECT outcome FROM audit_log WHERE entity_id = ? AND action = 'APPLY_ANALYST_DECISION' ORDER BY id""")
                .param(transferId).query(String.class).list();
    }

    protected List<String> ledger(UUID transferId) {
        return db.sql("""
                SELECT direction || ' ' || account_id || ' ' || amount FROM ledger_entries
                WHERE transfer_id = ? ORDER BY id""").param(transferId).query(String.class).list();
    }

    protected int transfersOf(TestAccount sender) {
        return db.sql("SELECT count(*) FROM transfers WHERE sender_account_id = ?").param(sender.id())
                .query(Integer.class).single();
    }

    protected List<String> outboxPayloads(TestAccount sender) {
        return db.sql("SELECT payload FROM outbox WHERE message_key = ? ORDER BY id").param(sender.id().toString())
                .query(String.class).list();
    }

    /** Everything this sender has in Kafka, read from the start up to the current end. */
    protected static List<String> published(TestAccount sender) {
        Map<String, Object> config = Map.of("bootstrap.servers", KAFKA.getBootstrapServers());
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            List<TopicPartition> partitions = consumer.partitionsFor(TOPIC).stream()
                    .map(partition -> new TopicPartition(TOPIC, partition.partition())).toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            var ends = consumer.endOffsets(partitions);
            var values = new ArrayList<String>();
            while (partitions.stream().anyMatch(partition -> consumer.position(partition) < ends.get(partition))) {
                for (ConsumerRecord<String, String> event : consumer.poll(Duration.ofSeconds(1))) {
                    if (sender.id().toString().equals(event.key())) {
                        values.add(event.value());
                    }
                }
            }
            return values;
        }
    }
}
