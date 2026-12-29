package com.safesend.cases;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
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
 * One service with real PostgreSQL and Kafka, shared by every test class. Each test uses its own payments. The timers
 * are set to a day, so a test decides when events are sent and when summaries are fetched.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "cases.relay.delay=1d",
        "cases.summaries.delay=1d",
        "cases.replays.delay=1d",
        "cases.summaries.time-limit=3s",
        "spring.kafka.producer.properties[max.block.ms]=3000",
        "spring.kafka.producer.properties[request.timeout.ms]=2000",
        "spring.kafka.producer.properties[delivery.timeout.ms]=3000"})
public abstract class CaseTest {

    protected static final String SCORED = "transfer.scored";
    protected static final String RESOLVED = "case.resolved";
    protected static final String DEAD_LETTERS = "cases.dead-letter";
    protected static final int PARTITIONS = 6;
    protected static final String ISSUER_PROPERTY = "spring.security.oauth2.resourceserver.jwt.issuer-uri";
    protected static final String KEYS_PROPERTY = "spring.security.oauth2.resourceserver.jwt.jwk-set-uri";

    @ServiceConnection
    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7-alpine3.25");

    @ServiceConnection
    protected static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

    protected static final TestKeycloak KEYCLOAK = new TestKeycloak();

    protected static final TestFraud FRAUD = new TestFraud();

    @DynamicPropertySource
    static void login(DynamicPropertyRegistry properties) {
        properties.add(ISSUER_PROPERTY, () -> TestKeycloak.ISSUER);
        properties.add(KEYS_PROPERTY, KEYCLOAK::keysUrl);
        FRAUD.settings().forEach((name, value) -> properties.add(name, () -> value));
    }

    static {
        POSTGRES.start();
        KAFKA.start();
        // As in infra/kafka/create-topics.sh. Left to the broker, a topic would get a single partition.
        try (var admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(SCORED, PARTITIONS, (short) 1),
                    new NewTopic(RESOLVED, PARTITIONS, (short) 1), deadLetters("wallet"), deadLetters("cases"),
                    deadLetters("fraud")))
                    .all().toCompletionStage().toCompletableFuture().join();
        }
    }

    private static NewTopic deadLetters(String service) {
        return new NewTopic(service + ".dead-letter", 1, (short) 1).configs(Map.of("max.message.bytes", "2097152"));
    }

    protected static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    protected JdbcClient db;

    /** The analyst who is logged in, a new one for each test. */
    protected final UUID analyst = UUID.randomUUID();

    public record Audit(String actor, String action, String entityType, UUID entityId, String outcome,
            String reasonCode) { }

    /** Puts a case straight into the database, held for this many days and opened now. */
    protected UUID insertCase(String amount, int daysAgo) {
        UUID id = UUID.randomUUID();
        db.sql("""
                INSERT INTO cases (id, transfer_id, sender_account_id, recipient_account_id, amount, currency, score,
                    reasons, decided_by, correlation_id, status, held_since, opened_at)
                VALUES (?, ?, ?, ?, ?::numeric, 'USD', 50, '{AMOUNT_UNUSUAL,NEW_RECIPIENT}', 'NEW', ?, 'OPEN',
                    now() - ? * interval '1 day', now())""")
                .params(id, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), amount, UUID.randomUUID(), daysAgo)
                .update();
        return id;
    }

    /** Puts an event that the wallet set aside this long ago straight into the database. */
    protected UUID insertEvent(String topic, byte[] key, byte[] value, String ago) {
        UUID id = UUID.randomUUID();
        db.sql("""
                INSERT INTO set_aside_events (id, service, original_topic, original_partition, original_offset, reason,
                    set_aside_at, correlation_id, message_key, value)
                VALUES (?, 'WALLET', ?, 3, ?, 'UNKNOWN_TRANSFER', now() - ?::interval, ?, ?::bytea, ?::bytea)""")
                .params(id, topic, ThreadLocalRandom.current().nextLong(1L << 60), ago, UUID.randomUUID(), key, value)
                .update();
        return id;
    }

    protected int casesFor(UUID transferId) {
        return db.sql("SELECT count(*) FROM cases WHERE transfer_id = ?").param(transferId).query(Integer.class).single();
    }

    /** What the audit log says about opening the case of this transfer, oldest first. */
    protected List<String> openings(UUID transferId) {
        return db.sql("""
                SELECT outcome FROM audit_log JOIN cases ON cases.id = entity_id
                WHERE transfer_id = ? AND action = 'OPEN_CASE' ORDER BY audit_log.id""")
                .param(transferId).query(String.class).list();
    }

    protected List<Audit> auditedBy(UUID actor) {
        return db.sql("""
                SELECT actor, action, entity_type, entity_id, outcome, reason_code
                FROM audit_log WHERE actor = ? ORDER BY id""").param(actor.toString()).query(Audit.class).list();
    }

    /** Runs the work while the audit log refuses every entry that breaks the condition. */
    protected void whileTheAuditLogAcceptsOnly(String condition, Runnable work) {
        db.sql("ALTER TABLE audit_log ADD CONSTRAINT broken CHECK (" + condition + ") NOT VALID").update();
        try {
            work.run();
        } finally {
            db.sql("ALTER TABLE audit_log DROP CONSTRAINT broken").update();
        }
    }

    /** Decides as the analyst who is logged in. */
    protected HttpResponse<String> resolve(UUID caseId, String decision, String note) {
        return resolve(caseId, decision, note, analystToken());
    }

    protected HttpResponse<String> resolve(UUID caseId, String decision, String note, String token) {
        return post(caseId, JSON.writeValueAsString(Map.of("decision", decision, "note", note)), token);
    }

    protected HttpResponse<String> post(UUID caseId, String body, String token) {
        return send(as(token, uri("/api/cases/" + caseId + "/resolve")).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build());
    }

    protected String status(UUID caseId) {
        return db.sql("SELECT status FROM cases WHERE id = ?").param(caseId).query(String.class).single();
    }

    protected String senderOf(UUID caseId) {
        return db.sql("SELECT sender_account_id::text FROM cases WHERE id = ?").param(caseId).query(String.class).single();
    }

    protected int notesOf(UUID caseId) {
        return db.sql("SELECT count(*) FROM case_notes WHERE case_id = ?").param(caseId).query(Integer.class).single();
    }

    /** The events about this case that were saved, oldest first. Each test case has its own sender. */
    protected List<String> events(UUID caseId) {
        return db.sql("SELECT payload FROM outbox WHERE message_key = ? ORDER BY id").param(senderOf(caseId))
                .query(String.class).list();
    }

    protected HttpResponse<String> get(String path) {
        return get(path, analystToken());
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

    protected String analystToken() {
        return KEYCLOAK.token(analyst, "analyst");
    }

    /** Another case service on the same database. Nobody answers it about summaries. A later setting wins. */
    protected static ConfigurableApplicationContext startService(String... properties) {
        return startService(List.of(), properties);
    }

    /** The same with more beans, for a part that has to fail. */
    protected static ConfigurableApplicationContext startService(List<Class<?>> more, String... properties) {
        var settings = new LinkedHashMap<String, String>();
        Stream.concat(Stream.of("--server.port=0", "--cases.relay.delay=1d", "--cases.summaries.delay=1d",
                "--cases.replays.delay=1d",
                "--" + TestFraud.URL_PROPERTY + "=http://127.0.0.1:1",
                "--" + TestFraud.TOKEN_PROPERTY + "=http://127.0.0.1:1/token",
                "--" + TestFraud.SECRET_PROPERTY + "=" + TestFraud.SECRET,
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword()), Stream.of(properties))
                .forEach(setting -> settings.put(setting.split("=", 2)[0], setting));
        return new SpringApplicationBuilder(CaseApplication.class).sources(more.toArray(Class<?>[]::new))
                .run(settings.values().toArray(String[]::new));
    }

    protected static int health(ConfigurableApplicationContext service) {
        return send(HttpRequest.newBuilder(uri(service, "/actuator/health")).build()).statusCode();
    }

    protected static URI uri(ConfigurableApplicationContext service, String path) {
        return URI.create("http://localhost:"
                + ((ServletWebServerApplicationContext) service).getWebServer().getPort() + path);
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

    /** Starts all calls at the same moment and returns their results. */
    protected static <T> List<T> together(List<Callable<T>> calls) throws Exception {
        var start = new CyclicBarrier(calls.size());
        ExecutorService threads = Executors.newFixedThreadPool(calls.size());
        try {
            List<Future<T>> results = calls.stream().map(call -> threads.submit(() -> {
                start.await();
                return call.call();
            })).toList();
            var values = new ArrayList<T>();
            for (Future<T> result : results) {
                values.add(result.get());
            }
            return values;
        } finally {
            threads.shutdownNow();
        }
    }
}
