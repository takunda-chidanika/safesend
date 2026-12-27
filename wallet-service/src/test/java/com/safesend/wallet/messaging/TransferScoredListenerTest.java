package com.safesend.wallet.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.safesend.wallet.TestKeycloak;
import java.io.IOException;
import java.net.http.HttpRequest;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.kafka.core.KafkaTemplate;

class TransferScoredListenerTest extends EventTest {

    private static final Path CONTRACTS = Path.of("../contracts");

    @Autowired
    private KafkaTemplate<String, String> kafka;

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
    private static final String WRONG_PARTS = """
            UNREADABLE_EVENT     | "version":1                | "version":2
            UNREADABLE_EVENT     | "version":1                | "version":"1"
            UNREADABLE_EVENT     | "version":1                | "other":1
            UNREADABLE_EVENT     | "type":"transfer.scored"   | "type":"transfer.requested"
            UNREADABLE_EVENT     | "decision":"APPROVE"       | "decision":"contentOfTheEvent"
            UNREADABLE_EVENT     | "decision":"APPROVE"       | "decision":0
            UNREADABLE_EVENT     | "decision":"APPROVE"       | "decision":null
            UNREADABLE_EVENT     | "amount":"77.77"           | "amount":77.77
            UNREADABLE_EVENT     | "amount":"77.77"           | "amount":"077.77"
            UNREADABLE_EVENT     | "amount":"77.77"           | "amount":"0.00"
            DETAILS_DO_NOT_MATCH | "amount":"77.77"           | "amount":"77.78"
            UNREADABLE_EVENT     | "currency":"ZAR"           | "currency":"USD"
            UNREADABLE_EVENT     | "eventId":"                | "eventId":"contentOfTheEvent
            UNREADABLE_EVENT     | "transferId":"             | "transferId":"contentOfTheEvent
            UNREADABLE_EVENT     | "correlationId":           | "other":
            UNREADABLE_EVENT     | "data":{                   | "other":{
            UNREADABLE_EVENT     | "data":{                   | "data":{contentOfTheEvent""";

    @Test
    void setsEveryWrongEventAsideAndGoesOn(CapturedOutput output) {
        sender = openAccount("10000.00");
        UUID transfer = pending(sender, recipient, AMOUNT);
        String key = sender.id().toString();
        List<Wrong> wrong = new ArrayList<>(WRONG_PARTS.lines().map(row -> row.split("[|]")).map(row -> {
            String valid = scored(transfer, "APPROVE", AMOUNT);
            assertThat(valid).contains(row[1].strip());
            return new Wrong(row[0].strip(), key, valid.replace(row[1].strip(), row[2].strip()));
        }).toList());
        Stream.of("", " ", "null", "[]", SECRET, "{\"eventId\": \"" + SECRET + "\"", "{} " + SECRET,
                "[".repeat(5_000) + SECRET, "{\"" + SECRET + "\":" + "7".repeat(5_000) + "}", null)
                .forEach(value -> wrong.add(new Wrong("UNREADABLE_EVENT", key, value)));
        String valid = scored(transfer, "APPROVE", AMOUNT);
        wrong.add(new Wrong("UNREADABLE_EVENT", key, valid.replace(recipient.id().toString(), key)));
        wrong.add(new Wrong("UNKNOWN_TRANSFER", key, scored(UUID.randomUUID(), "APPROVE", AMOUNT)));
        wrong.add(new Wrong("UNKNOWN_TRANSFER", key, valid.replace(recipient.id().toString(), newKey())));
        wrong.add(new Wrong("EVENT_ID_REUSED", key, valid.replaceFirst("[0-9a-f-]{36}", usedEventId())));

        assertAllSetAsideAndTheOthersContinue(SCORED, wrong, output);

        assertThat(status(transfer)).isEqualTo("PENDING");
        assertThat(reserved(sender)).isEqualTo(AMOUNT);
    }

    /** The ID of a decision that was applied to another payment. */
    private String usedEventId() {
        TestAccount other = openAccount("0.00");
        UUID transfer = pending(sender, other, "5.00");
        String event = scored(transfer, "APPROVE", "5.00").replace(recipient.id().toString(), other.id().toString());
        publish(SCORED, 0, event);
        waiting().untilAsserted(() -> assertThat(status(transfer)).isEqualTo("COMPLETED"));
        return JSON.readTree(event).get("eventId").asString();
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
            var response = send(as(customerToken(customer), uri(other, "/api/transfers"))
                    .header("Content-Type", "application/json").header("Idempotency-Key", newKey())
                    .POST(HttpRequest.BodyPublishers.ofString(body(sender.id(), recipient.number(), "1.00"))).build());

            assertThat(response.statusCode()).isEqualTo(202);
        }
    }

    private static ConfigurableApplicationContext startWallet(String kafka, String group) {
        return startWallet("--spring.kafka.bootstrap-servers=" + kafka, "--spring.kafka.consumer.group-id=" + group,
                "--" + ISSUER_PROPERTY + "=" + TestKeycloak.ISSUER, "--" + KEYS_PROPERTY + "=" + KEYCLOAK.keysUrl());
    }

    private static void waitForTwoAttempts(CapturedOutput output, int partition, long offset) {
        String place = "transfer.scored-" + partition + "@" + offset + " ";
        waiting().untilAsserted(() -> assertThat(output.getAll().lines()
                .filter(line -> line.contains("ERROR") && line.contains(place))).hasSizeGreaterThanOrEqualTo(2));
    }

    private long publish(String event, int partition) {
        return kafka.send(new ProducerRecord<>(SCORED, partition, sender.id().toString(), event)).join()
                .getRecordMetadata().offset();
    }

    private String event(UUID transfer, String decision) {
        return scored(transfer, decision, AMOUNT);
    }

    private static void assertMatchesTheContract(String event) throws IOException {
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(Files.readString(CONTRACTS.resolve("transfer.scored.v1.schema.json")));
        assertThat(schema.validate(event, InputFormat.JSON)).isEmpty();
    }
}
