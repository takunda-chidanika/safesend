package com.safesend.wallet.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.safesend.wallet.WalletTest;
import com.safesend.wallet.domain.EventPosition;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.RecordsToDelete;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Sends decisions to the wallet through Kafka, and looks at what became of the wrong ones. */
@ExtendWith(OutputCaptureExtension.class)
abstract class EventTest extends WalletTest {

    /** Occur nowhere else, so that a leak into the log can be seen. One word, because Jackson's errors repeat words. */
    protected static final String AMOUNT = "77.77";
    protected static final String SECRET = "contentOfTheEvent";
    private static final String GROUP = "wallet-service";

    /** Shared like the containers, because opening new ones for each question would take minutes in total. */
    private static final Map<String, Object> KAFKA_ADDRESS = Map.of("bootstrap.servers", KAFKA.getBootstrapServers());
    protected static final Admin ADMIN = Admin.create(KAFKA_ADDRESS);
    private static final KafkaProducer<byte[], byte[]> PRODUCER =
            new KafkaProducer<>(KAFKA_ADDRESS, new ByteArraySerializer(), new ByteArraySerializer());
    private static final KafkaConsumer<byte[], byte[]> DEAD_LETTER_READER =
            new KafkaConsumer<>(KAFKA_ADDRESS, new ByteArrayDeserializer(), new ByteArrayDeserializer());
    private static final List<ConsumerRecord<byte[], byte[]>> COPIES = new ArrayList<>();

    protected record Refusal(String actor, String action, String entityType, UUID entityId, String outcome,
            String reasonCode, UUID correlationId) { }

    private final List<EventPosition> wrongEvents = new ArrayList<>();
    protected final UUID analyst = UUID.randomUUID();
    protected TestAccount sender;
    protected TestAccount recipient;

    /** Otherwise a new consumer group in another test would try them all again. */
    @AfterEach
    void deleteTheWrongEvents() {
        var upTo = new HashMap<TopicPartition, RecordsToDelete>();
        wrongEvents.forEach(event -> upTo.merge(partitionOf(event), RecordsToDelete.beforeOffset(event.offset() + 1),
                (one, other) -> one.beforeOffset() > other.beforeOffset() ? one : other));
        ADMIN.deleteRecords(upTo).all().toCompletionStage().toCompletableFuture().join();
    }

    protected EventPosition publishWrong(String topic, int partition, String value) {
        return publishWrong(topic, partition, bytes(sender.id().toString()), bytes(value));
    }

    protected EventPosition publishWrong(String topic, int partition, byte[] key, byte[] value) {
        EventPosition event = publish(topic, partition, key, value);
        wrongEvents.add(event);
        return event;
    }

    protected EventPosition publish(String topic, int partition, String value) {
        return publish(topic, partition, bytes(sender.id().toString()), bytes(value));
    }

    protected static EventPosition publish(String topic, int partition, byte[] key, byte[] value) {
        var saved = PRODUCER.send(new ProducerRecord<>(topic, partition, key, value));
        try {
            return new EventPosition(topic, partition, saved.get().offset());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    protected static byte[] bytes(String text) {
        return text == null ? null : text.getBytes(StandardCharsets.UTF_8);
    }

    /** Everything in wallet.dead-letter that came from this position. Reads only what is new since the last call. */
    protected static List<ConsumerRecord<byte[], byte[]>> copiesOf(EventPosition event) {
        var partition = new TopicPartition(DEAD_LETTERS, 0);
        if (DEAD_LETTER_READER.assignment().isEmpty()) {
            DEAD_LETTER_READER.assign(List.of(partition));
            DEAD_LETTER_READER.seekToBeginning(List.of(partition));
        }
        long end = DEAD_LETTER_READER.endOffsets(List.of(partition)).get(partition);
        while (DEAD_LETTER_READER.position(partition) < end) {
            DEAD_LETTER_READER.poll(Duration.ofSeconds(1)).forEach(COPIES::add);
        }
        return COPIES.stream().filter(copy -> event.toString().equals(header(copy, "safesend-original-topic") + "/"
                + header(copy, "safesend-original-partition") + "/" + header(copy, "safesend-original-offset"))).toList();
    }

    protected static String header(ConsumerRecord<?, ?> event, String name) {
        return new String(event.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }

    protected List<Refusal> refusalsOf(EventPosition event) {
        return db.sql("""
                SELECT actor, action, entity_type, entity_id, outcome, reason_code, correlation_id
                FROM audit_log WHERE event_position = ?""").param(event.toString()).query(Refusal.class).list();
    }

    /** Exactly one entry in the audit log and one identical copy. */
    protected void assertSetAsideOnce(EventPosition event, byte[] key, byte[] value, String reason) {
        assertThat(refusalsOf(event)).as(event.toString()).extracting(Refusal::reasonCode).containsExactly(reason);
        assertThat(copiesOf(event)).as(event.toString()).hasSize(1).allSatisfy(copy -> {
            assertThat(copy.key()).isEqualTo(key);
            assertThat(copy.value()).isEqualTo(value);
            assertThat(copy.headers()).extracting(header -> header.key()).containsExactlyInAnyOrder(
                    "safesend-original-topic", "safesend-original-partition", "safesend-original-offset",
                    "safesend-reason", "safesend-set-aside-at");
            assertThat(header(copy, "safesend-reason")).isEqualTo(reason);
            assertThat(Instant.parse(header(copy, "safesend-set-aside-at")))
                    .isBetween(Instant.now().minusSeconds(300), Instant.now());
        });
    }

    protected static void assertNotPassedOver(EventPosition event) {
        assertThat(copiesOf(event)).as(event.toString()).isEmpty();
        assertThat(nextOffset(event)).as(event.toString()).isLessThanOrEqualTo(event.offset());
    }

    /** Where the wallet would continue after a restart. */
    private static long nextOffset(EventPosition event) {
        var committed = ADMIN.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata().toCompletionStage()
                .toCompletableFuture().join().get(partitionOf(event));
        return committed == null ? 0 : committed.offset();
    }

    private static TopicPartition partitionOf(EventPosition event) {
        return new TopicPartition(event.topic(), event.partition());
    }

    protected static long triesOfWrong(EventPosition event, CapturedOutput output) {
        return linesWith(output, "Event " + event + " is wrong, try ");
    }

    protected static long linesWith(CapturedOutput output, String text) {
        return output.getAll().lines().filter(line -> line.contains(text)).count();
    }

    protected void assertNothingLeaked(CapturedOutput output) {
        String asNumbers = Arrays.toString(bytes(SECRET)).replaceAll("[\\[\\]]", "");
        assertThat(output.getAll()).doesNotContain(SECRET, asNumbers, AMOUNT, sender.id().toString(),
                recipient.id().toString(), analyst.toString());
    }

    protected static ConditionFactory waiting() {
        return await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofMillis(100));
    }

    protected String approval(String topic, UUID transfer, String amount) {
        return topic.equals(SCORED) ? scored(transfer, "APPROVE", amount) : resolved(transfer, "APPROVE", amount);
    }

    protected String resolved(UUID transfer, String decision, String amount) {
        return """
                {"eventId":"%s","type":"case.resolved","version":1,"occurredAt":"2026-12-27T08:15:00Z",\
                "correlationId":"%s","data":{"caseId":"%s","transferId":"%s","senderAccountId":"%s",\
                "recipientAccountId":"%s","amount":"%s","currency":"ZAR","decision":"%s","resolvedBy":"%s"}}"""
                .formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), transfer, sender.id(),
                        recipient.id(), amount, decision, analyst);
    }

    protected String scored(UUID transfer, String decision, String amount) {
        return """
                {"eventId":"%s","type":"transfer.scored","version":1,"occurredAt":"2026-12-27T08:00:01Z",\
                "correlationId":"%s","data":{"transferId":"%s","senderAccountId":"%s","recipientAccountId":"%s",\
                "amount":"%s","currency":"ZAR","score":10,"decision":"%s","decidedBy":"NEW","reasons":["A_RULE"]}}"""
                .formatted(UUID.randomUUID(), UUID.randomUUID(), transfer, sender.id(), recipient.id(), amount, decision);
    }

    protected record Wrong(String reason, String key, String value) { }

    /**
     * Sends all of them, spread over the partitions, and one good decision behind them in each partition. Each wrong
     * one holds its partition for seven seconds, so one at a time would take minutes.
     */
    protected void assertAllSetAsideAndTheOthersContinue(String topic, List<Wrong> wrong, CapturedOutput output) {
        var positions = new ArrayList<EventPosition>();
        for (int i = 0; i < wrong.size(); i++) {
            positions.add(publishWrong(topic, i % PARTITIONS, bytes(wrong.get(i).key()), bytes(wrong.get(i).value())));
        }
        var behind = new ArrayList<UUID>();
        for (int partition = 0; partition < PARTITIONS; partition++) {
            behind.add(pending(sender, recipient, "1.00"));
            publish(topic, partition, approval(topic, behind.get(partition), "1.00"));
        }

        await().atMost(Duration.ofSeconds(90)).untilAsserted(() ->
                assertThat(behind).extracting(this::status).containsOnly("COMPLETED"));

        for (int i = 0; i < wrong.size(); i++) {
            Wrong event = wrong.get(i);
            assertSetAsideOnce(positions.get(i), bytes(event.key()), bytes(event.value()), event.reason());
            assertThat(triesOfWrong(positions.get(i), output)).as(positions.get(i).toString()).isEqualTo(4);
            assertThat(linesWith(output, "Event " + positions.get(i) + " was set aside, " + event.reason())).isEqualTo(1);
        }
        assertThat(balance(recipient)).isEqualTo("6.00");
        assertNothingLeaked(output);
    }
}
