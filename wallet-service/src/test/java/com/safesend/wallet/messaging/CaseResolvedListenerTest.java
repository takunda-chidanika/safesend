package com.safesend.wallet.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.safesend.wallet.WalletTest;
import java.io.IOException;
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
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.core.KafkaTemplate;

@ExtendWith(OutputCaptureExtension.class)
class CaseResolvedListenerTest extends WalletTest {

    private static final Path CONTRACTS = Path.of("../contracts");
    /** Occur nowhere else, so that a leak into the log can be seen. One word, because Jackson's errors repeat words. */
    private static final String AMOUNT = "77.77";
    private static final String SECRET = "contentOfTheEvent";
    private static final AtomicInteger NEXT_PARTITION = new AtomicInteger();

    @Autowired
    private KafkaTemplate<String, String> kafka;

    private final UUID analyst = UUID.randomUUID();
    private TestAccount sender;
    private TestAccount recipient;

    @BeforeEach
    void openTwoAccounts() {
        sender = openAccount("1000.00");
        recipient = openAccount("0.00");
    }

    @Test
    void acceptsTheContractsExampleWithFieldsItDoesNotKnow() throws IOException {
        UUID transfer = pending(sender, recipient, "300.00");
        String event = Files.readString(CONTRACTS.resolve("examples/case.resolved.v1.json"))
                .replace("4b8e2f6c-7d19-4a35-9c0e-6f5a1b2d3e47", UUID.randomUUID().toString())
                .replace("c3a1f0d2-6e4b-4b7a-8f95-2d1c0b9a8e7f", transfer.toString())
                .replace("11111111-1111-4111-8111-111111111111", sender.id().toString())
                .replace("22222222-2222-4222-8222-222222222222", recipient.id().toString())
                .replace("3000.00", "300.00")
                .replaceFirst("\\{", "{\"addedLater\": {\"a\": 1},")
                .replace("\"data\": {", "\"data\": {\"alsoAddedLater\": true,");
        assertMatchesTheContract(event);

        publish(RESOLVED, event, 0);

        waiting().untilAsserted(() -> assertThat(status(transfer)).isEqualTo("COMPLETED"));
        assertThat(db.sql("""
                SELECT actor || ' ' || correlation_id FROM audit_log
                WHERE entity_id = ? AND action = 'APPLY_ANALYST_DECISION'""").param(transfer).query(String.class).list())
                .containsExactly("a7d4c2e8-5f31-4b96-8a0d-3c6e9f1b7d52 5d2c9e74-8b1f-4a63-b0d5-7e4f3a2b1c0d");
    }

    @ParameterizedTest
    @CsvSource({"APPROVE, COMPLETED", "REJECT, REJECTED"})
    void appliesADecisionAboutAHeldPaymentOnceEvenIfItRepeats(String decision, String status) throws IOException {
        UUID transfer = pending(sender, recipient, AMOUNT);
        publish(SCORED, scored(transfer, "REVIEW", AMOUNT), 1);
        waiting().untilAsserted(() -> assertThat(status(transfer)).isEqualTo("IN_REVIEW"));
        String event = resolved(transfer, decision, AMOUNT);
        assertMatchesTheContract(event);

        publish(RESOLVED, event, 1);
        publish(RESOLVED, event, 1);
        publish(RESOLVED, event, 2);

        waiting().untilAsserted(() -> assertThat(analystDecisions(transfer))
                .containsExactly(status, "REPLAYED", "REPLAYED"));
        assertSettled(transfer, status);
        assertThat(settlements(transfer)).containsExactly("IN_REVIEW");
    }

    @ParameterizedTest
    @CsvSource({"APPROVE, COMPLETED, BLOCK", "APPROVE, COMPLETED, REVIEW", "REJECT, REJECTED, APPROVE",
            "REJECT, REJECTED, REVIEW"})
    void anAnalystsDecisionThatOvertakesFraudsIsFinal(String decision, String status, String fraud) {
        UUID transfer = pending(sender, recipient, AMOUNT);

        publish(RESOLVED, resolved(transfer, decision, AMOUNT), 1);
        waiting().untilAsserted(() -> assertThat(analystDecisions(transfer)).containsExactly(status));
        publish(SCORED, scored(transfer, fraud, AMOUNT), 1);
        waiting().untilAsserted(() -> assertThat(settlements(transfer)).containsExactly("IGNORED"));

        assertSettled(transfer, status);
    }

    @Test
    void triesAgainAfterAFailureAndThenPaysOnce(CapturedOutput output) {
        UUID transfer = pending(sender, recipient, AMOUNT);
        int partition = 3;

        db.sql("ALTER TABLE audit_log ADD CONSTRAINT broken CHECK (entity_id <> '" + transfer + "') NOT VALID").update();
        try {
            long offset = publish(RESOLVED, resolved(transfer, "APPROVE", AMOUNT), partition);
            waitForTwoAttempts(output, partition, offset);
            assertThat(balance(recipient)).isEqualTo("0.00");
        } finally {
            db.sql("ALTER TABLE audit_log DROP CONSTRAINT broken").update();
        }

        waiting().untilAsserted(() -> assertThat(status(transfer)).isEqualTo("COMPLETED"));
        assertThat(analystDecisions(transfer)).containsExactly("COMPLETED");
        assertSettled(transfer, "COMPLETED");
        assertNothingLeaked(output);
    }

    /** Each row replaces one part of a valid event. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "\"version\":1               | \"version\":2",
            "\"type\":\"case.resolved\"  | \"type\":\"transfer.scored\"",
            "\"decision\":\"APPROVE\"    | \"decision\":\"BLOCK\"",
            "\"decision\":\"APPROVE\"    | \"decision\":\"REVIEW\"",
            "\"decision\":\"APPROVE\"    | \"decision\":\"contentOfTheEvent\"",
            "\"decision\":\"APPROVE\"    | \"other\":1",
            "\"amount\":\"77.77\"        | \"amount\":77.77",
            "\"amount\":\"77.77\"        | \"amount\":\"77.78\"",
            "\"currency\":\"ZAR\"        | \"currency\":\"USD\"",
            "\"resolvedBy\":\"           | \"resolvedBy\":\"contentOfTheEvent",
            "\"resolvedBy\":             | \"other\":",
            "\"transferId\":\"           | \"transferId\":\"contentOfTheEvent",
            "\"data\":{                  | \"data\":{contentOfTheEvent"})
    void holdsBackABadEventAndNeverSkipsIt(String part, String replacement, CapturedOutput output) {
        UUID transfer = pending(sender, recipient, AMOUNT);
        String valid = resolved(transfer, "APPROVE", AMOUNT);
        assertThat(valid).contains(part);

        assertHeldBack(valid.replace(part, replacement), transfer, output);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "contentOfTheEvent"})
    void holdsBackWhatIsNotAnEvent(String value, CapturedOutput output) {
        assertHeldBack(value, pending(sender, recipient, AMOUNT), output);
    }

    @Test
    void holdsBackAnEventWithoutAValue(CapturedOutput output) {
        assertHeldBack(null, pending(sender, recipient, AMOUNT), output);
    }

    /**
     * The decision behind the bad event waits. One in another partition does not, and neither does fraud's decision in
     * the partition with the same number. At the end the bad event is deleted from Kafka, so that it cannot block other
     * tests, and only then the waiting payment settles.
     */
    private void assertHeldBack(String badEvent, UUID untouched, CapturedOutput output) {
        int partition = NEXT_PARTITION.getAndIncrement() % PARTITIONS;
        UUID behind = pending(sender, recipient, "1.00");
        UUID elsewhere = pending(sender, recipient, "2.00");
        UUID byFraud = pending(sender, recipient, "4.00");
        long offset = publish(RESOLVED, badEvent, partition);
        try {
            publish(RESOLVED, resolved(behind, "APPROVE", "1.00"), partition);
            publish(RESOLVED, resolved(elsewhere, "APPROVE", "2.00"), (partition + 1) % PARTITIONS);
            waitForTwoAttempts(output, partition, offset);
            publish(SCORED, scored(byFraud, "APPROVE", "4.00"), partition);

            waiting().untilAsserted(() -> assertThat(status(elsewhere)).isEqualTo("COMPLETED"));
            waiting().untilAsserted(() -> assertThat(status(byFraud)).isEqualTo("COMPLETED"));
            assertThat(status(untouched)).isEqualTo("PENDING");
            assertThat(status(behind)).isEqualTo("PENDING");
        } finally {
            deleteUpTo(partition, offset);
        }

        waiting().untilAsserted(() -> assertThat(status(behind)).isEqualTo("COMPLETED"));
        assertThat(status(untouched)).isEqualTo("PENDING");
        assertThat(balance(recipient)).isEqualTo("7.00");
        assertNothingLeaked(output);
    }

    private void assertSettled(UUID transfer, String status) {
        assertThat(status(transfer)).isEqualTo(status);
        assertThat(reserved(sender)).isEqualTo("0.00");
        assertThat(balance(recipient)).isEqualTo(status.equals("COMPLETED") ? AMOUNT : "0.00");
        assertThat(ledger(transfer)).hasSize(status.equals("COMPLETED") ? 2 : 0);
    }

    private void assertNothingLeaked(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(SECRET, AMOUNT, sender.id().toString(), recipient.id().toString(),
                analyst.toString());
    }

    private static void waitForTwoAttempts(CapturedOutput output, int partition, long offset) {
        String place = "case.resolved-" + partition + "@" + offset + " ";
        waiting().untilAsserted(() -> assertThat(output.getAll().lines()
                .filter(line -> line.contains("ERROR") && line.contains(place))).hasSizeGreaterThanOrEqualTo(2));
    }

    private static void deleteUpTo(int partition, long offset) {
        try (var admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.deleteRecords(Map.of(new TopicPartition(RESOLVED, partition), RecordsToDelete.beforeOffset(offset + 1)))
                    .all().toCompletionStage().toCompletableFuture().join();
        }
    }

    private static ConditionFactory waiting() {
        return await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofMillis(100));
    }

    private long publish(String topic, String event, int partition) {
        return kafka.send(new ProducerRecord<>(topic, partition, sender.id().toString(), event)).join()
                .getRecordMetadata().offset();
    }

    private String resolved(UUID transfer, String decision, String amount) {
        return """
                {"eventId":"%s","type":"case.resolved","version":1,"occurredAt":"2026-12-27T08:15:00Z",\
                "correlationId":"%s","data":{"caseId":"%s","transferId":"%s","senderAccountId":"%s",\
                "recipientAccountId":"%s","amount":"%s","currency":"ZAR","decision":"%s","resolvedBy":"%s"}}"""
                .formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), transfer, sender.id(),
                        recipient.id(), amount, decision, analyst);
    }

    private String scored(UUID transfer, String decision, String amount) {
        return """
                {"eventId":"%s","type":"transfer.scored","version":1,"occurredAt":"2026-12-27T08:00:01Z",\
                "correlationId":"%s","data":{"transferId":"%s","senderAccountId":"%s","recipientAccountId":"%s",\
                "amount":"%s","currency":"ZAR","score":10,"decision":"%s","decidedBy":"NEW","reasons":["A_RULE"]}}"""
                .formatted(UUID.randomUUID(), UUID.randomUUID(), transfer, sender.id(), recipient.id(), amount, decision);
    }

    private static void assertMatchesTheContract(String event) throws IOException {
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(Files.readString(CONTRACTS.resolve("case.resolved.v1.schema.json")));
        assertThat(schema.validate(event, InputFormat.JSON)).isEmpty();
    }
}
