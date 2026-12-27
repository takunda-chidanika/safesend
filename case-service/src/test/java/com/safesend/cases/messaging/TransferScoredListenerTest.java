package com.safesend.cases.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.safesend.cases.CaseTest;
import com.safesend.cases.TestKeycloak;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.JsonNode;

@ExtendWith(OutputCaptureExtension.class)
class TransferScoredListenerTest extends CaseTest {

    private static final Path CONTRACTS = Path.of("../contracts");
    /** Occur nowhere else, so that a leak into the log can be seen. One word, because Jackson's errors repeat words. */
    private static final String AMOUNT = "7777.77";
    private static final String OCCURRED_AT = "2026-12-27T08:00:01Z";
    private static final String SECRET = "contentOfTheEvent";
    private static final AtomicInteger NEXT_PARTITION = new AtomicInteger();

    @Autowired
    private KafkaTemplate<String, String> kafka;

    private final UUID transfer = UUID.randomUUID();
    private final UUID sender = UUID.randomUUID();
    private final UUID recipient = UUID.randomUUID();

    @Test
    void acceptsTheContractsExampleWithFieldsAndReasonsItDoesNotKnow() throws IOException {
        String event = Files.readString(CONTRACTS.resolve("examples/transfer.scored.v1.json"))
                .replace("9e7d5b3a-1c2f-4e6d-a8b9-0f1e2d3c4b5a", UUID.randomUUID().toString())
                .replace("c3a1f0d2-6e4b-4b7a-8f95-2d1c0b9a8e7f", transfer.toString())
                .replace("NEW_RECIPIENT", "A_RULE_FROM_NEXT_YEAR")
                .replaceFirst("\\{", "{\"addedLater\": {\"a\": 1},")
                .replace("\"data\": {", "\"data\": {\"alsoAddedLater\": true,");
        assertMatchesTheContract(event);

        publish(event, 0);

        waitForACase(transfer);
        JsonNode shown = read(transfer);
        assertThat(shown.get("amount").asString()).isEqualTo("3000.00");
        assertThat(shown.get("score").asInt()).isEqualTo(50);
        assertThat(shown.get("reasons").valueStream().map(JsonNode::asString))
                .containsExactly("AMOUNT_UNUSUAL", "A_RULE_FROM_NEXT_YEAR");
        assertThat(shown.get("senderAccountId").asString()).isEqualTo("11111111-1111-4111-8111-111111111111");
        assertThat(shown.get("recipientAccountId").asString()).isEqualTo("22222222-2222-4222-8222-222222222222");
    }

    @Test
    void theOldRuleHasNoScore() throws IOException {
        String event = event(transfer, "REVIEW").replace("\"score\":50", "\"score\":null")
                .replace("NEW", "OLD").replace("A_RULE", "AMOUNT_AT_OR_OVER_LIMIT");
        assertMatchesTheContract(event);

        publish(event, 1);

        waitForACase(transfer);
        assertThat(read(transfer).get("score").isNull()).isTrue();
        assertThat(read(transfer).get("decidedBy").asString()).isEqualTo("OLD");
    }

    /** Fraud can send a payment to a person for another reason than its score. */
    @ParameterizedTest
    @ValueSource(ints = {0, 15, 90})
    void theScoreDoesNotHaveToFitTheDecision(int score) throws IOException {
        String event = event(transfer, "REVIEW").replace("\"score\":50", "\"score\":" + score);
        assertMatchesTheContract(event);

        publish(event, 1);

        waitForACase(transfer);
        assertThat(read(transfer).get("score").asInt()).isEqualTo(score);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.01", "9999999999999.99"})
    void keepsMoneyExactly(String amount) {
        publish(event(transfer, "REVIEW").replace(AMOUNT, amount), 2);

        waitForACase(transfer);
        assertThat(read(transfer).get("amount").asString()).isEqualTo(amount);
    }

    @Test
    void opensOneCaseEvenIfTheEventRepeats() {
        String event = event(transfer, "REVIEW");

        publish(event, 1);
        publish(event, 1);
        publish(event, 2);

        waiting().untilAsserted(() ->
                assertThat(openings(transfer)).containsExactly("OPENED", "REPLAYED", "REPLAYED"));
        assertThat(casesFor(transfer)).isEqualTo(1);
    }

    /** After a long stop the partitions are read side by side, so the order of arrival says nothing. */
    @Test
    void whoeverWaitsLongestComesFirstWhateverTheOrderOfArrival() {
        UUID heldLater = UUID.randomUUID();
        publish(event(heldLater, "REVIEW").replace(OCCURRED_AT, "2002-01-01T00:00:00Z"), 0);
        waitForACase(heldLater);
        publish(event(transfer, "REVIEW").replace(OCCURRED_AT, "2001-01-01T00:00:00.123456Z"), 1);
        waitForACase(transfer);

        String first = read(transfer).get("id").asString();
        String second = read(heldLater).get("id").asString();
        assertThat(json(get("/api/cases?status=OPEN")).get("cases").findValuesAsString("id"))
                .containsSubsequence(first, second);
        assertThat(read(transfer).path("heldSince").asString()).isEqualTo("2001-01-01T00:00:00.123456Z");
    }

    /** The time belongs to the event and not to the payment. Nobody gains if this holds back a partition. */
    @Test
    void aRepeatThatDiffersOnlyInItsTimeKeepsTheFirstTime() {
        String event = event(transfer, "REVIEW");

        publish(event, 2);
        publish(event.replace(OCCURRED_AT, "2026-12-27T09:09:09Z"), 2);

        waiting().untilAsserted(() -> assertThat(openings(transfer)).containsExactly("OPENED", "REPLAYED"));
        assertThat(read(transfer).path("heldSince").asString()).isEqualTo(OCCURRED_AT);
    }

    @Test
    void aLateRepeatDoesNotOpenADecidedCaseAgain() {
        String event = event(transfer, "REVIEW");
        publish(event, 5);
        waitForACase(transfer);
        UUID id = UUID.fromString(read(transfer).get("id").asString());
        assertThat(resolve(id, "REJECT", "Not the customer").statusCode()).isEqualTo(200);

        publish(event, 5);

        waiting().untilAsserted(() -> assertThat(openings(transfer)).containsExactly("OPENED", "REPLAYED"));
        assertThat(status(id)).isEqualTo("REJECTED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"APPROVE", "BLOCK"})
    void leavesNoTraceOfAPaymentThatNobodyHasToReview(String decision) throws IOException {
        UUID next = UUID.randomUUID();
        String event = event(transfer, decision);
        assertMatchesTheContract(event);

        publish(event, 3);
        publish(event(next, "REVIEW"), 3);

        // The same partition, so the first event was handled before this one.
        waitForACase(next);
        assertThat(casesFor(transfer)).isZero();
        assertThat(db.sql("SELECT count(*) FROM processed_events WHERE transfer_id = ?").param(transfer)
                .query(Integer.class).single()).isZero();
        assertThat(db.sql("SELECT count(*) FROM audit_log WHERE correlation_id = ?::uuid")
                .param(JSON.readTree(event).get("correlationId").asString()).query(Integer.class).single()).isZero();
    }

    @Test
    void triesAgainAfterAFailureAndThenOpensOneCase(CapturedOutput output) {
        int partition = 3;
        String event = event(transfer, "REVIEW");
        String correlation = JSON.readTree(event).get("correlationId").asString();

        whileTheAuditLogAcceptsOnly("correlation_id <> '" + correlation + "'", () -> {
            waitForTwoAttempts(output, partition, publish(event, partition));
            assertThat(casesFor(transfer)).isZero();
        });

        waitForACase(transfer);
        assertThat(openings(transfer)).containsExactly("OPENED");
        assertThat(output.getAll()).doesNotContain(AMOUNT, sender.toString(), recipient.toString());
    }

    /** Each row replaces one part of a valid event. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "\"version\":1               | \"version\":2",
            "\"version\":1               | \"version\":\"1\"",
            "\"type\":\"transfer.scored\"| \"type\":\"transfer.requested\"",
            "\"decision\":\"REVIEW\"     | \"decision\":\"contentOfTheEvent\"",
            "\"decision\":\"REVIEW\"     | \"decision\":null",
            "\"amount\":\"7777.77\"      | \"amount\":7777.77",
            "\"amount\":\"7777.77\"      | \"amount\":\"07777.77\"",
            "\"amount\":\"7777.77\"      | \"amount\":\"0.00\"",
            "\"currency\":\"ZAR\"        | \"currency\":\"USD\"",
            "\"eventId\":\"              | \"eventId\":\"contentOfTheEvent",
            "\"transferId\":\"           | \"transferId\":\"contentOfTheEvent",
            "\"correlationId\":          | \"other\":",
            "\"occurredAt\":             | \"other\":",
            "T08:00:01Z                  | T08:00:01",
            "T08:00:01Z                  | T08:00:01+00:00",
            "T08:00:01Z                  | T08:00Z",
            "T08:00:01Z                  | T08:00:01.Z",
            "T08:00:01Z                  | T24:00:00Z",
            "2026-12-27T                 | 2026-02-30T",
            "2026-12-27T                 | +2026-12-27T",
            "\"2026-12-27T08:00:01Z\"     | 1798358401",
            "\"2026-12-27T08:00:01Z\"     | \"contentOfTheEvent\"",
            "\"score\":50                | \"other\":50",
            "\"score\":50                | \"score\":-1",
            "\"score\":50                | \"score\":50.5",
            "\"score\":50                | \"score\":\"contentOfTheEvent\"",
            "\"decidedBy\":\"NEW\"       | \"decidedBy\":\"contentOfTheEvent\"",
            "\"reasons\":[\"A_RULE\"]    | \"reasons\":[]",
            "\"reasons\":[\"A_RULE\"]    | \"reasons\":\"A_RULE\"",
            "\"reasons\":[\"A_RULE\"]    | \"reasons\":[\"contentOfTheEvent\"]",
            "\"reasons\":[\"A_RULE\"]    | \"reasons\":[1]",
            "\"data\":{                  | \"other\":{",
            "\"data\":{                  | \"data\":{contentOfTheEvent"})
    void holdsBackABadEventAndNeverSkipsIt(String part, String replacement, CapturedOutput output) {
        String valid = event(transfer, "REVIEW");
        assertThat(valid).contains(part);

        assertHeldBack(valid.replace(part, replacement), output);
        assertThat(casesFor(transfer)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "contentOfTheEvent", "{} contentOfTheEvent"})
    void holdsBackWhatIsNotAnEvent(String value, CapturedOutput output) {
        assertHeldBack(value, output);
    }

    @Test
    void holdsBackAnEventWithoutAValue(CapturedOutput output) {
        assertHeldBack(null, output);
    }

    @Test
    void holdsBackAnEventThatContradictsAnEarlierOne(CapturedOutput output) {
        String first = event(transfer, "REVIEW");
        publish(first, 4);
        waitForACase(transfer);

        assertHeldBack(first.replace(AMOUNT, "7777.78"), output);
        assertHeldBack(first.replace(transfer.toString(), UUID.randomUUID().toString()), output);

        assertThat(read(transfer).get("amount").asString()).isEqualTo(AMOUNT);
        assertThat(openings(transfer)).containsExactly("OPENED");
    }

    /** So payments that were held before this service first ran also get a case. */
    @Test
    void aNewConsumerGroupStartsAtTheOldestEvent() {
        publish(event(transfer, "REVIEW"), 4);
        waitForACase(transfer);

        try (var other = startService(KAFKA.getBootstrapServers(), "a-new-group-" + UUID.randomUUID())) {
            waiting().untilAsserted(() -> assertThat(openings(transfer)).containsExactly("OPENED", "REPLAYED"));
        }
    }

    /** In Compose the name "kafka" does not even resolve while Kafka is stopped. */
    @ParameterizedTest
    @ValueSource(strings = {"kafka.invalid:9092", "127.0.0.1:1"})
    void theServiceStartsAndShowsCasesWhileKafkaIsDown(String address) {
        UUID opened = insertCase("5000.00", 0);

        try (var other = startService(address, "case-service")) {
            assertThat(send(as(analystToken(), uri(other, "/api/cases/" + opened)).build()).statusCode()).isEqualTo(200);
        }
    }

    private static ConfigurableApplicationContext startService(String kafka, String group) {
        return startService("--spring.kafka.bootstrap-servers=" + kafka, "--spring.kafka.consumer.group-id=" + group,
                "--" + ISSUER_PROPERTY + "=" + TestKeycloak.ISSUER, "--" + KEYS_PROPERTY + "=" + KEYCLOAK.keysUrl());
    }

    /**
     * The payment behind the bad event waits, one in another partition does not. At the end the bad event is deleted
     * from Kafka, so that it cannot block other tests, and only then the waiting payment gets its case.
     */
    private void assertHeldBack(String badEvent, CapturedOutput output) {
        int partition = NEXT_PARTITION.getAndIncrement() % PARTITIONS;
        UUID behind = UUID.randomUUID();
        UUID elsewhere = UUID.randomUUID();
        long offset = publish(badEvent, partition);
        try {
            publish(event(behind, "REVIEW"), partition);
            publish(event(elsewhere, "REVIEW"), (partition + 1) % PARTITIONS);

            waitForACase(elsewhere);
            waitForTwoAttempts(output, partition, offset);
            assertThat(casesFor(behind)).isZero();
        } finally {
            deleteUpTo(partition, offset);
        }

        waitForACase(behind);
        assertThat(output.getAll()).doesNotContain(SECRET, AMOUNT, sender.toString(), recipient.toString());
    }

    private void waitForACase(UUID transferId) {
        waiting().untilAsserted(() -> assertThat(casesFor(transferId)).isEqualTo(1));
    }

    private JsonNode read(UUID transferId) {
        UUID id = db.sql("SELECT id FROM cases WHERE transfer_id = ?").param(transferId).query(UUID.class).single();
        return json(get("/api/cases/" + id));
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
        return kafka.send(new ProducerRecord<>(SCORED, partition, sender.toString(), event)).join()
                .getRecordMetadata().offset();
    }

    private String event(UUID transferId, String decision) {
        return """
                {"eventId":"%s","type":"transfer.scored","version":1,"occurredAt":"2026-12-27T08:00:01Z",\
                "correlationId":"%s","data":{"transferId":"%s","senderAccountId":"%s","recipientAccountId":"%s",\
                "amount":"%s","currency":"ZAR","score":50,"decision":"%s","decidedBy":"NEW","reasons":["A_RULE"]}}"""
                .formatted(UUID.randomUUID(), UUID.randomUUID(), transferId, sender, recipient, AMOUNT, decision);
    }

    private static void assertMatchesTheContract(String event) throws IOException {
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(Files.readString(CONTRACTS.resolve("transfer.scored.v1.schema.json")));
        assertThat(schema.validate(event, InputFormat.JSON)).isEmpty();
    }
}
