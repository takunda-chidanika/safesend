package com.safesend.wallet.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.safesend.wallet.domain.EventPosition;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.kafka.core.KafkaTemplate;

class CaseResolvedListenerTest extends EventTest {

    private static final Path CONTRACTS = Path.of("../contracts");

    @Autowired
    private KafkaTemplate<String, String> kafka;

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
    private static final String WRONG_PARTS = """
            UNREADABLE_EVENT     | "version":1                | "version":2
            UNREADABLE_EVENT     | "type":"case.resolved"     | "type":"transfer.scored"
            UNREADABLE_EVENT     | "decision":"APPROVE"       | "decision":"BLOCK"
            UNREADABLE_EVENT     | "decision":"APPROVE"       | "decision":"REVIEW"
            UNREADABLE_EVENT     | "decision":"APPROVE"       | "decision":"contentOfTheEvent"
            UNREADABLE_EVENT     | "decision":"APPROVE"       | "other":1
            UNREADABLE_EVENT     | "amount":"77.77"           | "amount":77.77
            DETAILS_DO_NOT_MATCH | "amount":"77.77"           | "amount":"77.78"
            UNREADABLE_EVENT     | "currency":"ZAR"           | "currency":"USD"
            UNREADABLE_EVENT     | "resolvedBy":"             | "resolvedBy":"contentOfTheEvent
            UNREADABLE_EVENT     | "resolvedBy":              | "other":
            UNREADABLE_EVENT     | "transferId":"             | "transferId":"contentOfTheEvent
            UNREADABLE_EVENT     | "data":{                   | "data":{contentOfTheEvent""";

    /** At the same time fraud's decisions in the partitions with the same numbers go on. */
    @Test
    void setsEveryWrongEventAsideAndGoesOn(CapturedOutput output) {
        UUID transfer = pending(sender, recipient, AMOUNT);
        String key = sender.id().toString();
        List<Wrong> wrong = new ArrayList<>(WRONG_PARTS.lines().map(row -> row.split("[|]")).map(row -> {
            String valid = resolved(transfer, "APPROVE", AMOUNT);
            assertThat(valid).contains(row[1].strip());
            return new Wrong(row[0].strip(), key, valid.replace(row[1].strip(), row[2].strip()));
        }).toList());
        Stream.of("", "null", SECRET, null).forEach(value -> wrong.add(new Wrong("UNREADABLE_EVENT", key, value)));
        String valid = resolved(transfer, "APPROVE", AMOUNT);
        wrong.add(new Wrong("UNREADABLE_EVENT", key, valid.replace(recipient.id().toString(), key)));
        wrong.add(new Wrong("UNKNOWN_TRANSFER", key, resolved(UUID.randomUUID(), "APPROVE", AMOUNT)));
        wrong.add(new Wrong("EVENT_ID_REUSED", key, valid.replaceFirst("[0-9a-f-]{36}", usedEventId())));

        assertAllSetAsideAndTheOthersContinue(RESOLVED, wrong, output);

        assertThat(status(transfer)).isEqualTo("PENDING");
        assertThat(reserved(sender)).isEqualTo(AMOUNT);
    }

    @Test
    void aWrongEventDoesNotHoldBackFraudsDecisions(CapturedOutput output) {
        UUID byFraud = pending(sender, recipient, "4.00");

        EventPosition wrong = publishWrong(RESOLVED, 0, SECRET);
        waiting().untilAsserted(() -> assertThat(triesOfWrong(wrong, output)).isPositive());
        publish(SCORED, 0, scored(byFraud, "APPROVE", "4.00"));
        waiting().untilAsserted(() -> assertThat(status(byFraud)).isEqualTo("COMPLETED"));

        assertThat(copiesOf(wrong)).isEmpty();
        waiting().untilAsserted(() -> assertThat(copiesOf(wrong)).hasSize(1));
    }

    /** The ID of a decision that was applied to another payment. */
    private String usedEventId() {
        TestAccount other = openAccount("0.00");
        UUID transfer = pending(sender, other, "5.00");
        String event = resolved(transfer, "APPROVE", "5.00").replace(recipient.id().toString(), other.id().toString());
        publish(RESOLVED, 0, event);
        waiting().untilAsserted(() -> assertThat(status(transfer)).isEqualTo("COMPLETED"));
        return JSON.readTree(event).get("eventId").asString();
    }

    private void assertSettled(UUID transfer, String status) {
        assertThat(status(transfer)).isEqualTo(status);
        assertThat(reserved(sender)).isEqualTo("0.00");
        assertThat(balance(recipient)).isEqualTo(status.equals("COMPLETED") ? AMOUNT : "0.00");
        assertThat(ledger(transfer)).hasSize(status.equals("COMPLETED") ? 2 : 0);
    }

    private static void waitForTwoAttempts(CapturedOutput output, int partition, long offset) {
        String place = "case.resolved-" + partition + "@" + offset + " ";
        waiting().untilAsserted(() -> assertThat(output.getAll().lines()
                .filter(line -> line.contains("ERROR") && line.contains(place))).hasSizeGreaterThanOrEqualTo(2));
    }

    private long publish(String topic, String event, int partition) {
        return kafka.send(new ProducerRecord<>(topic, partition, sender.id().toString(), event)).join()
                .getRecordMetadata().offset();
    }

    private static void assertMatchesTheContract(String event) throws IOException {
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(Files.readString(CONTRACTS.resolve("case.resolved.v1.schema.json")));
        assertThat(schema.validate(event, InputFormat.JSON)).isEmpty();
    }
}
