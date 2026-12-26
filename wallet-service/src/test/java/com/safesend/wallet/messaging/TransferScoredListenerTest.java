package com.safesend.wallet.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.safesend.wallet.WalletApplication;
import com.safesend.wallet.WalletTest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.RecordsToDelete;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.kafka.core.KafkaTemplate;

@ExtendWith(OutputCaptureExtension.class)
class TransferScoredListenerTest extends WalletTest {

    private static final Path CONTRACTS = Path.of("../contracts");
    /** Occur nowhere else, so that a leak into the log can be seen. One word, because Jackson's errors repeat words. */
    private static final String AMOUNT = "77.77";
    private static final String SECRET = "contentOfTheEvent";
    private static final AtomicInteger NEXT_PARTITION = new AtomicInteger();

    @Autowired
    private KafkaTemplate<String, String> kafka;

    private TestAccount sender;
    private TestAccount recipient;

    @BeforeEach
    void openTwoAccounts() {
        sender = openAccount("1000.00");
        recipient = openAccount("0.00");
    }

    @Test
    void acceptsTheContractsExampleWithFieldsAndReasonsItDoesNotKnow() throws IOException {
        UUID transfer = pending(sender, recipient, "300.00");
        String event = Files.readString(CONTRACTS.resolve("examples/transfer.scored.v1.json"))
                .replace("9e7d5b3a-1c2f-4e6d-a8b9-0f1e2d3c4b5a", UUID.randomUUID().toString())
                .replace("c3a1f0d2-6e4b-4b7a-8f95-2d1c0b9a8e7f", transfer.toString())
                .replace("11111111-1111-4111-8111-111111111111", sender.id().toString())
                .replace("22222222-2222-4222-8222-222222222222", recipient.id().toString())
                .replace("3000.00", "300.00")
                .replace("NEW_RECIPIENT", "A_RULE_FROM_NEXT_YEAR")
                .replaceFirst("\\{", "{\"addedLater\": {\"a\": 1},")
                .replace("\"data\": {", "\"data\": {\"alsoAddedLater\": true,");
        assertMatchesTheContract(event);

        publish(event, 0);

        waiting().untilAsserted(() -> assertThat(status(transfer)).isEqualTo("IN_REVIEW"));
        assertThat(settlements(transfer)).containsExactly("IN_REVIEW");
    }

    @ParameterizedTest
    @CsvSource({"APPROVE, COMPLETED", "BLOCK, REJECTED"})
    void appliesAnEventOnceEvenIfItRepeats(String decision, String status) throws IOException {
        UUID transfer = pending(sender, recipient, AMOUNT);
        String event = event(transfer, decision);
        assertMatchesTheContract(event);

        publish(event, 1);
        publish(event, 1);
        publish(event, 2);

        waiting().untilAsserted(() -> assertThat(settlements(transfer)).containsExactly(status, "REPLAYED", "REPLAYED"));
        assertThat(status(transfer)).isEqualTo(status);
        assertThat(balance(recipient)).isEqualTo(decision.equals("APPROVE") ? AMOUNT : "0.00");
        assertThat(reserved(sender)).isEqualTo("0.00");
    }

    @Test
    void triesAgainAfterAFailureAndThenPaysOnce(CapturedOutput output) {
        UUID transfer = pending(sender, recipient, AMOUNT);
        int partition = 3;
        long offset;

        db.sql("ALTER TABLE audit_log ADD CONSTRAINT broken CHECK (entity_id <> '" + transfer + "') NOT VALID").update();
        try {
            offset = publish(event(transfer, "APPROVE"), partition);
            waitForTwoAttempts(output, partition, offset);
            assertThat(balance(recipient)).isEqualTo("0.00");
        } finally {
            db.sql("ALTER TABLE audit_log DROP CONSTRAINT broken").update();
        }

        waiting().untilAsserted(() -> assertThat(status(transfer)).isEqualTo("COMPLETED"));
        assertThat(settlements(transfer)).containsExactly("COMPLETED");
        assertThat(balance(recipient)).isEqualTo(AMOUNT);
        assertThat(output.getAll()).doesNotContain(AMOUNT, sender.id().toString(), recipient.id().toString());
    }

    /** Each row replaces one part of a valid event. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "\"version\":1               | \"version\":2",
            "\"version\":1               | \"version\":\"1\"",
            "\"version\":1               | \"other\":1",
            "\"type\":\"transfer.scored\"| \"type\":\"transfer.requested\"",
            "\"decision\":\"APPROVE\"    | \"decision\":\"contentOfTheEvent\"",
            "\"decision\":\"APPROVE\"    | \"decision\":0",
            "\"decision\":\"APPROVE\"    | \"decision\":null",
            "\"amount\":\"77.77\"        | \"amount\":77.77",
            "\"amount\":\"77.77\"        | \"amount\":\"077.77\"",
            "\"amount\":\"77.77\"        | \"amount\":\"77.78\"",
            "\"currency\":\"ZAR\"        | \"currency\":\"USD\"",
            "\"eventId\":\"              | \"eventId\":\"contentOfTheEvent",
            "\"transferId\":\"           | \"transferId\":\"contentOfTheEvent",
            "\"correlationId\":          | \"other\":",
            "\"data\":{                  | \"other\":{",
            "\"data\":{                  | \"data\":{contentOfTheEvent"})
    void holdsBackABadEventAndNeverSkipsIt(String part, String replacement, CapturedOutput output) {
        UUID transfer = pending(sender, recipient, AMOUNT);
        String valid = event(transfer, "APPROVE");
        assertThat(valid).contains(part);

        assertHeldBack(valid.replace(part, replacement), transfer, output);
    }

    @Test
    void holdsBackADecisionForAnUnknownPayment(CapturedOutput output) {
        assertHeldBack(event(UUID.randomUUID(), "APPROVE"), pending(sender, recipient, AMOUNT), output);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "null", "[]", "contentOfTheEvent", "{\"eventId\": \"contentOfTheEvent\"",
            "{} contentOfTheEvent"})
    void holdsBackWhatIsNotAnEvent(String value, CapturedOutput output) {
        assertHeldBack(value, pending(sender, recipient, AMOUNT), output);
    }

    @Test
    void holdsBackAnEventWithoutAValue(CapturedOutput output) {
        assertHeldBack(null, pending(sender, recipient, AMOUNT), output);
    }

    @Test
    void aNewConsumerGroupStartsAtTheOldestEvent() {
        UUID transfer = pending(sender, recipient, AMOUNT);
        publish(event(transfer, "APPROVE"), 4);
        waiting().untilAsserted(() -> assertThat(settlements(transfer)).containsExactly("COMPLETED"));

        try (var other = startWallet(KAFKA.getBootstrapServers(), "a-new-group-" + UUID.randomUUID())) {
            waiting().untilAsserted(() -> assertThat(settlements(transfer)).containsExactly("COMPLETED", "REPLAYED"));
        }
    }

    /** In Compose the name "kafka" does not even resolve while Kafka is stopped. */
    @ParameterizedTest
    @ValueSource(strings = {"kafka.invalid:9092", "127.0.0.1:1"})
    void theWalletStartsAndAcceptsPaymentsWhileKafkaIsDown(String address) {
        try (var other = startWallet(address, "wallet-service")) {
            int port = ((ServletWebServerApplicationContext) other).getWebServer().getPort();
            var response = send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/transfers"))
                    .header("Content-Type", "application/json").header("Idempotency-Key", newKey())
                    .POST(HttpRequest.BodyPublishers.ofString(body(sender.id(), recipient.number(), "1.00"))).build());

            assertThat(response.statusCode()).isEqualTo(202);
        }
    }

    private static ConfigurableApplicationContext startWallet(String kafka, String group) {
        return new SpringApplicationBuilder(WalletApplication.class).run(
                "--server.port=0", "--wallet.relay.delay=1d", "--spring.kafka.bootstrap-servers=" + kafka,
                "--spring.kafka.consumer.group-id=" + group, "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword());
    }

    /**
     * The payment behind the bad event waits, one in another partition does not. At the end the bad event is deleted
     * from Kafka, so that it cannot block other tests, and only then the waiting payment settles.
     */
    private void assertHeldBack(String badEvent, UUID untouched, CapturedOutput output) {
        int partition = NEXT_PARTITION.getAndIncrement() % PARTITIONS;
        UUID behind = pending(sender, recipient, "1.00");
        UUID elsewhere = pending(sender, recipient, "2.00");
        long offset = publish(badEvent, partition);
        try {
            publish(event(behind, "APPROVE", "1.00"), partition);
            publish(event(elsewhere, "APPROVE", "2.00"), (partition + 1) % PARTITIONS);

            waiting().untilAsserted(() -> assertThat(status(elsewhere)).isEqualTo("COMPLETED"));
            waitForTwoAttempts(output, partition, offset);
            assertThat(status(untouched)).isEqualTo("PENDING");
            assertThat(status(behind)).isEqualTo("PENDING");
        } finally {
            deleteUpTo(partition, offset);
        }

        waiting().untilAsserted(() -> assertThat(status(behind)).isEqualTo("COMPLETED"));
        assertThat(status(untouched)).isEqualTo("PENDING");
        assertThat(balance(recipient)).isEqualTo("3.00");
        assertThat(output.getAll()).doesNotContain(SECRET, AMOUNT, sender.id().toString(), recipient.id().toString());
    }

    private static void waitForTwoAttempts(CapturedOutput output, int partition, long offset) {
        String place = "transfer.scored-" + partition + "@" + offset + " ";
        waiting().untilAsserted(() -> assertThat(output.getAll().lines()
                .filter(line -> line.contains("ERROR") && line.contains(place))).hasSizeGreaterThanOrEqualTo(2));
    }

    private static void deleteUpTo(int partition, long offset) {
        try (var admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.deleteRecords(Map.of(new TopicPartition(SCORED, partition), RecordsToDelete.beforeOffset(offset + 1)))
                    .all().toCompletionStage().toCompletableFuture().join();
        }
    }

    private static ConditionFactory waiting() {
        return await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofMillis(100));
    }

    private long publish(String event, int partition) {
        return kafka.send(new ProducerRecord<>(SCORED, partition, sender.id().toString(), event)).join()
                .getRecordMetadata().offset();
    }

    private String event(UUID transfer, String decision) {
        return event(transfer, decision, AMOUNT);
    }

    private String event(UUID transfer, String decision, String amount) {
        return """
                {"eventId":"%s","type":"transfer.scored","version":1,"occurredAt":"2026-12-27T08:00:01Z",\
                "correlationId":"%s","data":{"transferId":"%s","senderAccountId":"%s","recipientAccountId":"%s",\
                "amount":"%s","currency":"ZAR","score":10,"decision":"%s","decidedBy":"NEW","reasons":["A_RULE"]}}"""
                .formatted(UUID.randomUUID(), UUID.randomUUID(), transfer, sender.id(), recipient.id(), amount, decision);
    }

    private static void assertMatchesTheContract(String event) throws IOException {
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(Files.readString(CONTRACTS.resolve("transfer.scored.v1.schema.json")));
        assertThat(schema.validate(event, InputFormat.JSON)).isEmpty();
    }
}
