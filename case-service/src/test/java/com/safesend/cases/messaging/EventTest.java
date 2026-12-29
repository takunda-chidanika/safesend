package com.safesend.cases.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.safesend.cases.CaseTest;
import com.safesend.cases.domain.EventPosition;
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
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;

/** Sends fraud's decisions to this service through Kafka, and looks at what became of the wrong ones. */
@ExtendWith(OutputCaptureExtension.class)
abstract class EventTest extends CaseTest {

    /** Occur nowhere else, so that a leak into the log can be seen. One word, because Jackson's errors repeat words. */
    protected static final String AMOUNT = "7777.77";
    protected static final String SECRET = "contentOfTheEvent";
    private static final String GROUP = "case-service";

    /** Shared like the containers, because opening new ones for each question would take minutes in total. */
    private static final Map<String, Object> KAFKA_ADDRESS = Map.of("bootstrap.servers", KAFKA.getBootstrapServers());
    protected static final Admin ADMIN = Admin.create(KAFKA_ADDRESS);
    /** Allows 2 MB, like the producers of the copies. */
    private static final KafkaProducer<byte[], byte[]> PRODUCER = new KafkaProducer<>(
            Map.of("bootstrap.servers", KAFKA.getBootstrapServers(), "max.request.size", 2_097_152),
            new ByteArraySerializer(), new ByteArraySerializer());
    private static final KafkaConsumer<byte[], byte[]> DEAD_LETTER_READER =
            new KafkaConsumer<>(KAFKA_ADDRESS, new ByteArrayDeserializer(), new ByteArrayDeserializer());
    private static final List<ConsumerRecord<byte[], byte[]>> COPIES = new ArrayList<>();

    protected record Refusal(String actor, String action, String entityType, UUID entityId, String outcome,
            String reasonCode, UUID correlationId) { }

    private final List<EventPosition> wrongEvents = new ArrayList<>();
    protected final UUID sender = UUID.randomUUID();
    protected final UUID recipient = UUID.randomUUID();

    /** Otherwise a new consumer group in another test would try them all again. */
    @AfterEach
    void deleteTheWrongEvents() {
        var upTo = new HashMap<TopicPartition, RecordsToDelete>();
        wrongEvents.forEach(event -> upTo.merge(partitionOf(event), RecordsToDelete.beforeOffset(event.offset() + 1),
                (one, other) -> one.beforeOffset() > other.beforeOffset() ? one : other));
        ADMIN.deleteRecords(upTo).all().toCompletionStage().toCompletableFuture().join();
    }

    protected EventPosition publishWrong(int partition, String value) {
        return publishWrong(partition, bytes(sender.toString()), bytes(value));
    }

    protected EventPosition publishWrong(int partition, byte[] key, byte[] value) {
        EventPosition event = publish(partition, key, value);
        wrongEvents.add(event);
        return event;
    }

    protected EventPosition publish(int partition, String value) {
        return publish(partition, bytes(sender.toString()), bytes(value));
    }

    protected static EventPosition publish(int partition, byte[] key, byte[] value) {
        return publish(new ProducerRecord<>(SCORED, partition, key, value));
    }

    protected static EventPosition publish(ProducerRecord<byte[], byte[]> event) {
        try {
            return new EventPosition(event.topic(), event.partition(), PRODUCER.send(event).get().offset());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    protected static byte[] bytes(String text) {
        return text == null ? null : text.getBytes(StandardCharsets.UTF_8);
    }

    /** Everything in cases.dead-letter that came from this position. Reads only what is new since the last call. */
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

    /** The one that opens cases. */
    protected static ConcurrentMessageListenerContainer<?, ?> scoredListener(KafkaListenerEndpointRegistry listeners) {
        return (ConcurrentMessageListenerContainer<?, ?>) listeners.getListenerContainers().stream()
                .filter(each -> List.of(each.getContainerProperties().getTopics()).contains(SCORED)).findFirst()
                .orElseThrow();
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

    /** Where the service would continue after a restart. */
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
        assertThat(output.getAll()).doesNotContain(SECRET, asNumbers, AMOUNT, sender.toString(),
                recipient.toString());
    }

    protected static ConditionFactory waiting() {
        return await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofMillis(100));
    }

    protected static void sleep(Duration time) {
        try {
            Thread.sleep(time.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Fraud's decision about a payment of this test's sender. */
    protected String scored(UUID transferId, String decision) {
        return """
                {"eventId":"%s","type":"transfer.scored","version":1,"occurredAt":"2026-12-27T08:00:01Z",\
                "correlationId":"%s","data":{"transferId":"%s","senderAccountId":"%s","recipientAccountId":"%s",\
                "amount":"%s","currency":"USD","score":50,"decision":"%s","decidedBy":"NEW","reasons":["A_RULE"]}}"""
                .formatted(UUID.randomUUID(), UUID.randomUUID(), transferId, sender, recipient, AMOUNT, decision);
    }

    protected void waitForACase(UUID transferId) {
        waiting().untilAsserted(() -> assertThat(casesFor(transferId)).isEqualTo(1));
    }

    protected record Wrong(String reason, String value) { }

    /**
     * Sends all of them, spread over the partitions, and one good event behind them in each partition. Each wrong one
     * holds its partition for seven seconds, so one at a time would take minutes.
     */
    protected void assertAllSetAsideAndTheOthersContinue(List<Wrong> wrong, CapturedOutput output) {
        var positions = new ArrayList<EventPosition>();
        for (int i = 0; i < wrong.size(); i++) {
            positions.add(publishWrong(i % PARTITIONS, wrong.get(i).value()));
        }
        var behind = new ArrayList<UUID>();
        for (int partition = 0; partition < PARTITIONS; partition++) {
            behind.add(UUID.randomUUID());
            publish(partition, scored(behind.get(partition), "REVIEW"));
        }

        await().atMost(Duration.ofSeconds(120)).untilAsserted(() ->
                assertThat(behind).extracting(this::casesFor).containsOnly(1));

        for (int i = 0; i < wrong.size(); i++) {
            Wrong event = wrong.get(i);
            assertSetAsideOnce(positions.get(i), bytes(sender.toString()), bytes(event.value()), event.reason());
            assertThat(triesOfWrong(positions.get(i), output)).as(positions.get(i).toString()).isEqualTo(4);
            assertThat(linesWith(output, "Event " + positions.get(i) + " was set aside, " + event.reason())).isEqualTo(1);
        }
        assertNothingLeaked(output);
    }
}
