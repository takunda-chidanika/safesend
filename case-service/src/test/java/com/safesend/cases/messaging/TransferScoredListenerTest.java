package com.safesend.cases.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.safesend.cases.TestKeycloak;
import com.safesend.cases.domain.WrongEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.JsonNode;

class TransferScoredListenerTest extends EventTest {

    private static final Path CONTRACTS = Path.of("../contracts");
    private static final String OCCURRED_AT = "2026-12-27T08:00:01Z";

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private TransferScoredListener listener;

    private final UUID transfer = UUID.randomUUID();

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
        String event = scored(transfer, "REVIEW").replace("\"score\":50", "\"score\":null")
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
        String event = scored(transfer, "REVIEW").replace("\"score\":50", "\"score\":" + score);
        assertMatchesTheContract(event);

        publish(event, 1);

        waitForACase(transfer);
        assertThat(read(transfer).get("score").asInt()).isEqualTo(score);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.01", "9999999999999.99"})
    void keepsMoneyExactly(String amount) {
        publish(scored(transfer, "REVIEW").replace(AMOUNT, amount), 2);

        waitForACase(transfer);
        assertThat(read(transfer).get("amount").asString()).isEqualTo(amount);
    }

    @Test
    void opensOneCaseEvenIfTheEventRepeats() {
        String event = scored(transfer, "REVIEW");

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
        publish(scored(heldLater, "REVIEW").replace(OCCURRED_AT, "2002-01-01T00:00:00Z"), 0);
        waitForACase(heldLater);
        publish(scored(transfer, "REVIEW").replace(OCCURRED_AT, "2001-01-01T00:00:00.123456Z"), 1);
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
        String event = scored(transfer, "REVIEW");

        publish(event, 2);
        publish(event.replace(OCCURRED_AT, "2026-12-27T09:09:09Z"), 2);

        waiting().untilAsserted(() -> assertThat(openings(transfer)).containsExactly("OPENED", "REPLAYED"));
        assertThat(read(transfer).path("heldSince").asString()).isEqualTo(OCCURRED_AT);
    }

    @Test
    void aLateRepeatDoesNotOpenADecidedCaseAgain() {
        String event = scored(transfer, "REVIEW");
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
        String event = scored(transfer, decision);
        assertMatchesTheContract(event);

        publish(event, 3);
        publish(scored(next, "REVIEW"), 3);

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
        String event = scored(transfer, "REVIEW");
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
    private static final String WRONG_PARTS = """
            "version":1                  | "version":2
            "version":1                  | "version":"1"
            "type":"transfer.scored"     | "type":"transfer.requested"
            "decision":"REVIEW"          | "decision":"contentOfTheEvent"
            "decision":"REVIEW"          | "decision":null
            "amount":"7777.77"           | "amount":7777.77
            "amount":"7777.77"           | "amount":"07777.77"
            "amount":"7777.77"           | "amount":"0.00"
            "currency":"ZAR"             | "currency":"USD"
            "eventId":"                  | "eventId":"contentOfTheEvent
            "transferId":"               | "transferId":"contentOfTheEvent
            "correlationId":             | "other":
            "occurredAt":                | "other":
            T08:00:01Z                   | T08:00:01
            T08:00:01Z                   | T08:00:01+00:00
            T08:00:01Z                   | T08:00Z
            T08:00:01Z                   | T08:00:01.Z
            T08:00:01Z                   | T24:00:00Z
            2026-12-27T                  | 2026-02-30T
            2026-12-27T                  | +2026-12-27T
            "2026-12-27T08:00:01Z"       | 1798358401
            "2026-12-27T08:00:01Z"       | "contentOfTheEvent"
            "score":50                   | "other":50
            "score":50                   | "score":-1
            "score":50                   | "score":50.5
            "score":50                   | "score":"contentOfTheEvent"
            "decidedBy":"NEW"            | "decidedBy":"contentOfTheEvent"
            "reasons":["A_RULE"]         | "reasons":[]
            "reasons":["A_RULE"]         | "reasons":"A_RULE"
            "reasons":["A_RULE"]         | "reasons":["contentOfTheEvent"]
            "reasons":["A_RULE"]         | "reasons":[1]
            "data":{                     | "other":{
            "data":{                     | "data":{contentOfTheEvent""";

    @Test
    void setsEveryWrongEventAsideAndGoesOn(CapturedOutput output) {
        String valid = scored(transfer, "REVIEW");
        List<Wrong> wrong = new ArrayList<>(WRONG_PARTS.lines().map(row -> row.split("[|]")).map(row -> {
            assertThat(valid).contains(row[0].strip());
            return new Wrong("UNREADABLE_EVENT", valid.replace(row[0].strip(), row[1].strip()));
        }).toList());
        Stream.of("", "null", "[]", SECRET, "{} " + SECRET, "[".repeat(5_000) + SECRET,
                "{\"" + SECRET + "\":" + "7".repeat(5_000) + "}", null)
                .forEach(value -> wrong.add(new Wrong("UNREADABLE_EVENT", value)));
        wrong.add(new Wrong("UNREADABLE_EVENT", valid.replace(recipient.toString(), sender.toString())));
        wrong.add(new Wrong("UNREADABLE_EVENT", valid.replace("A_RULE", "A".repeat(51))));
        // It might have been an APPROVE, which needs no case. Nobody can know.
        wrong.add(new Wrong("UNREADABLE_EVENT", scored(transfer, "APPROVE").replace("\"version\":1", "\"version\":2")));
        // These two contradict an earlier event.
        UUID known = UUID.randomUUID();
        String first = scored(known, "REVIEW");
        publish(first, 4);
        waitForACase(known);
        wrong.add(new Wrong("DETAILS_DO_NOT_MATCH", first.replace(AMOUNT, "7777.78")));
        wrong.add(new Wrong("EVENT_ID_REUSED", first.replace(known.toString(), transfer.toString())));

        assertAllSetAsideAndTheOthersContinue(wrong, output);

        assertThat(casesFor(transfer)).isZero();
        assertThat(read(known).get("amount").asString()).isEqualTo(AMOUNT);
        assertThat(openings(known)).containsExactly("OPENED");
    }

    /** The column "repeated" fills the event up to about the 1 MB that Kafka allows. A slow refusal holds up others. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "\"amount\":\"7777.77\"         | \"amount\":\"  | 9       | .99\"",
            "\"amount\":\"7777.77\"         | \"amount\":\"7. | 9       | \"",
            "\"score\":50                 | \"score\":    | 9       | ``",
            "\"eventId\":\"               | \"eventId\":\" | 0       | ``",
            "\"transferId\":\"            | \"transferId\":\" | a-     | ``",
            "T08:00:01Z                   | T08:00:01.    | 1       | Z",
            "\"decision\":\"REVIEW\"       | \"decision\":\" | A      | \"",
            "\"decidedBy\":\"NEW\"         | \"decidedBy\":\" | A     | \"",
            "\"reasons\":[\"A_RULE\"]      | \"reasons\":[\" | A_     | \"]",
            "\"reasons\":[\"A_RULE\"]      | \"reasons\":[  | \"A\",  | \"not a code\"]"})
    void refusesAHugeFieldQuickly(String part, String before, String repeated, String after) {
        String valid = scored(transfer, "REVIEW");
        assertThat(valid).contains(part);
        String huge = before + repeated.repeat(1_000_000 / repeated.length()) + after;
        var event = new ConsumerRecord<>(SCORED, 0, 0L, bytes("key"), bytes(valid.replace(part, huge)));

        assertTimeout(Duration.ofSeconds(2), () ->
                assertThatThrownBy(() -> listener.on(event)).isInstanceOf(WrongEvent.class));
    }

    /** So payments that were held before this service first ran also get a case. */
    @Test
    void aNewConsumerGroupStartsAtTheOldestEvent() {
        publish(scored(transfer, "REVIEW"), 4);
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

    private JsonNode read(UUID transferId) {
        UUID id = db.sql("SELECT id FROM cases WHERE transfer_id = ?").param(transferId).query(UUID.class).single();
        return json(get("/api/cases/" + id));
    }

    private static void waitForTwoAttempts(CapturedOutput output, int partition, long offset) {
        String place = "transfer.scored-" + partition + "@" + offset + " ";
        waiting().untilAsserted(() -> assertThat(output.getAll().lines()
                .filter(line -> line.contains("ERROR") && line.contains(place))).hasSizeGreaterThanOrEqualTo(2));
    }

    private long publish(String event, int partition) {
        return kafka.send(new ProducerRecord<>(SCORED, partition, sender.toString(), event)).join()
                .getRecordMetadata().offset();
    }

    private static void assertMatchesTheContract(String event) throws IOException {
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(Files.readString(CONTRACTS.resolve("transfer.scored.v1.schema.json")));
        assertThat(schema.validate(event, InputFormat.JSON)).isEmpty();
    }
}
