package com.safesend.cases.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.safesend.cases.CaseTest;
import com.safesend.cases.domain.HeldPayment;
import com.safesend.cases.domain.Money;
import com.safesend.cases.domain.OutboxEvent;
import com.safesend.cases.domain.ReviewRequest;
import com.safesend.cases.enums.DecidedBy;
import com.safesend.cases.repository.OutboxQueue;
import com.safesend.cases.service.CaseOpeningService;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@ExtendWith(OutputCaptureExtension.class)
class OutboxRelayTest extends CaseTest {

    private static final Path CONTRACTS = Path.of("../contracts");

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private CaseOpeningService openings;

    @Autowired
    private OutboxQueue queue;

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private JdbcConnectionDetails database;

    @Autowired
    private ScheduledTaskHolder schedule;

    private OutboxQueue otherQueue;
    private OutboxRelay otherRelay;

    @BeforeEach
    void startASecondRelay() {
        relay.publishPending();
        otherQueue = new OutboxQueue(database);
        otherRelay = new OutboxRelay(otherQueue, kafka);
    }

    @AfterEach
    void stopTheSecondRelay() {
        otherQueue.close();
    }

    @Test
    void sendsOneEventForEachDecisionInOrderAndOnlyOnce() {
        UUID first = decided();
        UUID second = decided();

        relay.publishPending();
        relay.publishPending();

        assertThat(published(first, second)).containsExactlyInAnyOrder(events(first).get(0), events(second).get(0));
        assertThat(sentBefore(first, second)).isTrue();
    }

    @Test
    void matchesTheContractWithNoExtraFields() throws IOException {
        Schema strict = strictSchema();
        UUID approved = decided();
        UUID rejected = insertCase("0.01", 1);
        resolve(rejected, "REJECT", "Not the customer");
        relay.publishPending();

        assertThat(strict.validate(Files.readString(CONTRACTS.resolve("examples/case.resolved.v1.json")),
                InputFormat.JSON)).isEmpty();
        for (UUID id : List.of(approved, rejected)) {
            assertThat(strict.validate(published(id).get(0), InputFormat.JSON)).isEmpty();
        }
        String withNote = published(approved).get(0).replace("\"data\":{", "\"data\":{\"note\":\"x\",");
        assertThat(strict.validate(withNote, InputFormat.JSON)).isNotEmpty();
    }

    @Test
    void decidesWhileKafkaIsDownAndSendsAfterwards(CapturedOutput output) {
        UUID first = insertCase("7777.77", 1);
        UUID second = insertCase("7777.77", 1);
        KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            assertThat(resolve(first, "APPROVE", "Checked").statusCode()).isEqualTo(200);
            assertThat(resolve(second, "REJECT", "Checked").statusCode()).isEqualTo(200);
            relay.publishPending();
            assertThat(unsent(first, second)).isEqualTo(2);
        } finally {
            KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }
        assertThat(output.getAll()).contains("try the same event again").doesNotContain("7777.77", senderOf(first));

        relay.publishPending();

        assertThat(unsent(first, second)).isZero();
        // The attempt that timed out may still arrive, so a repeat is allowed. A gap is not.
        assertThat(published(first).stream().distinct()).isEqualTo(events(first));
        assertThat(published(second)).isEqualTo(events(second));
    }

    @Test
    void onlyOneRelaySendsAndTheOtherTakesOverWhenItDies() {
        UUID first = decided();
        otherRelay.publishPending();
        assertThat(published(first)).isEmpty();

        killTheLockConnection();
        otherRelay.publishPending();
        assertThat(published(first)).hasSize(1);

        UUID second = decided();
        relay.publishPending();
        relay.publishPending();
        assertThat(published(second)).isEmpty();
        otherRelay.publishPending();
        assertThat(published(second)).isEqualTo(events(second));
    }

    @Test
    void aTakeoverBetweenSendingAndMarkingRepeatsTheSameEvent() {
        UUID first = decided();
        UUID second = decided();
        relayThatDiesAfterSending().publishPending();
        assertThat(unsent(first, second)).isEqualTo(2);

        otherRelay.publishPending();

        String event = events(first).get(0);
        assertThat(published(first)).containsExactly(event, event);
        assertThat(published(second)).isEqualTo(events(second));
    }

    /** Fraud repeats its event more than an hour after the decision left. The wallet ignores it if it knows the ID. */
    @Test
    void aDecisionThatWasLostIsSentAgainByteForByte() {
        UUID id = decided();
        relay.publishPending();
        db.sql("UPDATE outbox SET sent_at = now() - interval '2 hours' WHERE message_key = ?").param(senderOf(id)).update();

        openings.open(new ReviewRequest(UUID.randomUUID(), UUID.randomUUID(), Instant.now(), paymentOf(id)));
        relay.publishPending();
        relay.publishPending();

        String event = events(id).get(0);
        assertThat(published(id)).containsExactly(event, event);
        assertThat(unsent(id)).isZero();
    }

    private HeldPayment paymentOf(UUID id) {
        JsonNode shown = json(get("/api/cases/" + id));
        return new HeldPayment(UUID.fromString(shown.get("transferId").asString()),
                UUID.fromString(shown.get("senderAccountId").asString()),
                UUID.fromString(shown.get("recipientAccountId").asString()),
                new Money(new BigDecimal(shown.get("amount").asString())), Optional.of(50),
                List.of("AMOUNT_UNUSUAL", "NEW_RECIPIENT"), DecidedBy.NEW);
    }

    @Test
    void isSwitchedOn() {
        assertThat(schedule.getScheduledTasks()).anyMatch(task -> task.toString().contains("OutboxRelay.publishPending"));
    }

    private UUID decided() {
        UUID id = insertCase("5000.00", 1);
        assertThat(resolve(id, "APPROVE", "Checked").statusCode()).isEqualTo(200);
        return id;
    }

    /** The active relay, losing its database connection after Kafka confirmed the event. */
    private OutboxRelay relayThatDiesAfterSending() {
        return new OutboxRelay(new OutboxQueue(database) {
            @Override
            public Optional<OutboxEvent> nextUnsent() {
                return queue.nextUnsent();
            }

            @Override
            public void markSent(long id) {
                killTheLockConnection();
                queue.markSent(id);
            }
        }, kafka);
    }

    private void killTheLockConnection() {
        assertThat(db.sql("SELECT pg_terminate_backend(pid, 5000) FROM pg_locks WHERE locktype = 'advisory' AND granted")
                .query(Boolean.class).list()).containsExactly(true);
    }

    private int unsent(UUID... ids) {
        return List.of(ids).stream().mapToInt(id -> db.sql(
                "SELECT count(*) FROM outbox WHERE message_key = ? AND sent_at IS NULL")
                .param(senderOf(id)).query(Integer.class).single()).sum();
    }

    private boolean sentBefore(UUID first, UUID second) {
        return db.sql("""
                SELECT (SELECT sent_at FROM outbox WHERE message_key = ?) < (SELECT sent_at FROM outbox WHERE message_key = ?)
                """).params(senderOf(first), senderOf(second)).query(Boolean.class).single();
    }

    /** Everything about these cases that is in Kafka under the key of their senders, read up to the current end. */
    private List<String> published(UUID... ids) {
        List<String> senders = List.of(ids).stream().map(this::senderOf).toList();
        Map<String, Object> config = Map.of("bootstrap.servers", KAFKA.getBootstrapServers());
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            List<TopicPartition> partitions = consumer.partitionsFor(RESOLVED).stream()
                    .map(partition -> new TopicPartition(RESOLVED, partition.partition())).toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            var ends = consumer.endOffsets(partitions);
            var values = new ArrayList<String>();
            while (partitions.stream().anyMatch(partition -> consumer.position(partition) < ends.get(partition))) {
                for (ConsumerRecord<String, String> event : consumer.poll(Duration.ofSeconds(1))) {
                    if (senders.contains(event.key())) {
                        values.add(event.value());
                    }
                }
            }
            return values;
        }
    }

    /** Contracts are open for consumers. A producer must not send a field that they do not name. */
    private static Schema strictSchema() throws IOException {
        var schema = (ObjectNode) JSON.readTree(Files.readString(CONTRACTS.resolve("case.resolved.v1.schema.json")));
        schema.put("additionalProperties", false);
        ((ObjectNode) schema.at("/properties/data")).put("additionalProperties", false);
        return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schema);
    }
}
