package com.safesend.cases.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.cases.domain.EventPosition;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;

/** What becomes of the events in the three dead-letter topics. */
class SetAsideListenerTest extends EventTest {

    private static final String REASON = "UNREADABLE_EVENT";
    private static final byte[] NOT_UTF8 = {'{', (byte) 0xC3, 0x28, (byte) 0xFF, 0, '}'};

    private record Saved(String service, String reason, Instant setAsideAt, UUID correlationId, byte[] messageKey,
            byte[] value, boolean open) { }

    /** A place that no other test uses, because the topics are shared. */
    private final EventPosition place = new EventPosition(SCORED, 3, ThreadLocalRandom.current().nextLong(1L << 60));

    @ParameterizedTest
    @CsvSource({"wallet, transfer.scored, UNKNOWN_TRANSFER", "wallet, case.resolved, DETAILS_DO_NOT_MATCH",
            "cases, transfer.scored, EVENT_ID_REUSED", "fraud, transfer.requested, UNREADABLE_EVENT"})
    void savesWhatEachServiceSetAside(String service, String topic, String reason) {
        var from = new EventPosition(topic, 3, place.offset());
        String event = scored(UUID.randomUUID(), "REVIEW");

        setAside(service, from, reason, bytes("a key"), bytes(event));

        waiting().untilAsserted(() -> assertThat(saved(from)).singleElement().satisfies(saved -> {
            assertThat(saved.service()).isEqualTo(service.toUpperCase());
            assertThat(saved.reason()).isEqualTo(reason);
            assertThat(saved.setAsideAt()).isEqualTo("2026-12-27T08:00:00.123Z");
            assertThat(saved.correlationId()).hasToString(JSON.readTree(event).get("correlationId").asString());
            assertThat(saved.messageKey()).isEqualTo(bytes("a key"));
            assertThat(saved.value()).isEqualTo(bytes(event));
            assertThat(saved.open()).isTrue();
        }));
    }

    @Test
    void keepsKeyAndValueByteForByteAlsoIfOneIsMissing() {
        List<byte[]> contents = new ArrayList<>(List.of(NOT_UTF8, new byte[0]));
        contents.add(null);
        contents.forEach(key -> contents.forEach(value -> setAside("cases", place, REASON, key, value)));

        waiting().untilAsserted(() -> assertThat(saved(place)).hasSize(9));
        contents.forEach(key -> contents.forEach(value -> assertThat(saved(place)).anySatisfy(saved -> {
            assertThat(saved.messageKey()).isEqualTo(key);
            assertThat(saved.value()).isEqualTo(value);
            assertThat(saved.correlationId()).isEqualTo(place.id());
        })));
    }

    /** The second one is exactly what is left after a stop at the wrong moment, only with a later time. */
    @Test
    void aSecondCopyIsSavedOnceButOtherContentOrAnotherServiceIsAnotherEvent() {
        setAside("cases", place, REASON, null, NOT_UTF8);
        setAside("cases", place, REASON, "2026-12-27T08:00:09Z", null, NOT_UTF8);
        setAside("cases", place, REASON, null, bytes("other"));
        setAside("cases", place, REASON, new byte[0], NOT_UTF8);
        setAside("wallet", place, REASON, null, NOT_UTF8);
        waitForTheEndOf("cases", "wallet");

        assertThat(saved(place)).extracting(Saved::service)
                .containsExactlyInAnyOrder("CASES", "CASES", "CASES", "WALLET");
    }

    @Test
    void savesAnEventThatIsAlmostAsLargeAsKafkaAllows() {
        byte[] large = new byte[1_048_400];
        ThreadLocalRandom.current().nextBytes(large);

        setAside("fraud", new EventPosition("transfer.requested", 0, place.offset()), REASON, bytes("a key"), large);

        waiting().untilAsserted(() -> assertThat(saved(new EventPosition("transfer.requested", 0, place.offset())))
                .singleElement().satisfies(saved -> assertThat(saved.value()).isEqualTo(large)));
    }

    /** Compressed, it fits into the topic. Unpacked and parsed, it could use up the memory after each restart again. */
    @Test
    void doesNotSaveWhatIsLargerThanTwoMegabytesAfterUnpacking(CapturedOutput output) throws Exception {
        byte[] largest = new byte[2_097_152];
        byte[] tooLarge = new byte[2_097_153];
        Map<String, Object> settings = Map.of("bootstrap.servers", KAFKA.getBootstrapServers(),
                "compression.type", "gzip", "max.request.size", 10_000_000);
        var refused = new ArrayList<EventPosition>();
        try (var producer = new KafkaProducer<>(settings, new ByteArraySerializer(), new ByteArraySerializer())) {
            for (var letter : List.of(record("wallet", null, tooLarge, headers(place, REASON)),
                    record("wallet", tooLarge, null, headers(place, REASON)))) {
                refused.add(new EventPosition(letter.topic(), 0, producer.send(letter).get().offset()));
            }
            producer.send(record("wallet", null, largest, headers(place, REASON))).get();
        }
        waitForTheEndOf("wallet");

        assertThat(saved(place)).singleElement().satisfies(saved -> assertThat(saved.value()).isEqualTo(largest));
        assertThat(refused).allSatisfy(event ->
                assertThat(linesWith(output, "Dead letter " + event + " was not saved")).isEqualTo(1));
    }

    /** One wrong part each. The producer is any container on the network, so nothing in a header is trusted. */
    private Stream<Map<String, String>> wrongHeaders() {
        return Stream.of(with("original-topic", "transfer.requested"), with("original-topic", SECRET),
                with("original-topic", "transfer.scored\n"), with("original-partition", "-1"),
                with("original-partition", "03"), with("original-partition", "9999999999"),
                with("original-offset", "+1"), with("original-offset", "9999999999999999999"),
                with("original-offset", null), with("reason", SECRET), with("reason", "unreadable_event"),
                with("set-aside-at", "2026-02-30T08:00:00Z"), with("set-aside-at", "2026-12-27T08:00:00+00:00"),
                with("set-aside-at", "2026-12-27"), with("one-more", SECRET), without("reason"), Map.of());
    }

    @Test
    void doesNotSaveAnythingWithoutExactlyTheAgreedHeaders(CapturedOutput output) {
        var wrong = new ArrayList<EventPosition>();
        wrongHeaders().forEach(headers -> wrong.add(publishTo("wallet", bytes(SECRET), bytes(SECRET), headers)));
        ProducerRecord<byte[], byte[]> twice = record("wallet", bytes(SECRET), bytes(SECRET), headers(place, REASON));
        twice.headers().add("safesend-reason", bytes(REASON));
        wrong.add(publish(twice));
        waitForTheEndOf("wallet");

        assertThat(saved(place)).isEmpty();
        assertThat(wrong).hasSize(18).allSatisfy(event ->
                assertThat(output.getAll().lines().filter(line -> line.contains(" " + event + " "))).hasSize(1));
        assertNothingLeaked(output);
    }

    /** Otherwise a wrong clock could keep an event for longer than it may be kept. */
    @Test
    void aTimeInTheFutureCountsAsNow() {
        setAside("cases", place, REASON, "2999-01-01T00:00:00Z", null, NOT_UTF8);

        waiting().untilAsserted(() -> assertThat(saved(place)).singleElement().satisfies(saved ->
                assertThat(saved.setAsideAt()).isBetween(Instant.now().minusSeconds(60), Instant.now())));
    }

    /** The year 0 is a valid date in Java. If the database refused it, everything behind it would wait for ever. */
    @Test
    void aVeryOldTimeHoldsNothingUp() {
        setAside("cases", place, REASON, "0000-01-01T00:00:00Z", null, NOT_UTF8);

        waiting().untilAsserted(() -> assertThat(saved(place)).hasSize(1));
    }

    /** Setting it aside would put it at the end of the topic that is being read, again and again. */
    @Test
    void aFailureIsTriedAgainSetsNothingAsideAndHoldsUpNoCase(CapturedOutput output) {
        EventPosition letter;
        UUID held = UUID.randomUUID();
        db.sql("ALTER TABLE set_aside_events ADD CONSTRAINT broken CHECK (false) NOT VALID").update();
        try {
            letter = setAside("cases", place, REASON, bytes(SECRET), bytes(SECRET));
            waiting().until(() -> linesWith(output, "Event cases.dead-letter-0@" + letter.offset() + " failed on") >= 4);

            publish(0, scored(held, "REVIEW"));
            waitForACase(held);
            assertThat(saved(place)).isEmpty();
        } finally {
            db.sql("ALTER TABLE set_aside_events DROP CONSTRAINT broken").update();
        }

        waiting().untilAsserted(() -> assertThat(saved(place)).hasSize(1));
        assertThat(copiesOf(letter)).isEmpty();
        assertNothingLeaked(output);
    }

    @Test
    void findsWhatThisServiceItselfSetAside() {
        EventPosition wrong = publishWrong(2, NOT_UTF8, null);

        waiting().untilAsserted(() -> assertThat(saved(wrong)).singleElement().satisfies(saved -> {
            assertThat(saved.service()).isEqualTo("CASES");
            assertThat(saved.messageKey()).isEqualTo(NOT_UTF8);
            assertThat(saved.value()).isNull();
            assertThat(saved.correlationId()).isEqualTo(refusalsOf(wrong).get(0).correlationId());
        }));
    }

    private static EventPosition setAside(String service, EventPosition from, String reason, byte[] key, byte[] value) {
        return setAside(service, from, reason, "2026-12-27T08:00:00.123Z", key, value);
    }

    private static EventPosition setAside(String service, EventPosition from, String reason, String time, byte[] key,
            byte[] value) {
        Map<String, String> headers = headers(from, reason);
        headers.put("set-aside-at", time);
        return publishTo(service, key, value, headers);
    }

    private static EventPosition publishTo(String service, byte[] key, byte[] value, Map<String, String> headers) {
        return publish(record(service, key, value, headers));
    }

    private static ProducerRecord<byte[], byte[]> record(String service, byte[] key, byte[] value,
            Map<String, String> headers) {
        var copy = new ProducerRecord<>(service + ".dead-letter", 0, key, value);
        headers.forEach((name, text) -> copy.headers().add("safesend-" + name, bytes(text)));
        return copy;
    }

    private static Map<String, String> headers(EventPosition from, String reason) {
        return new LinkedHashMap<>(Map.of("original-topic", from.topic(),
                "original-partition", String.valueOf(from.partition()), "original-offset", String.valueOf(from.offset()),
                "reason", reason, "set-aside-at", "2026-12-27T08:00:00.123Z"));
    }

    private Map<String, String> with(String name, String value) {
        Map<String, String> headers = headers(place, REASON);
        headers.put(name, value);
        return headers;
    }

    private Map<String, String> without(String name) {
        Map<String, String> headers = headers(place, REASON);
        headers.remove(name);
        return headers;
    }

    /** Sends one more to each topic and waits for it. Everything before it was handled then. */
    private void waitForTheEndOf(String... services) {
        for (String service : services) {
            var last = new EventPosition(SCORED, 4, ThreadLocalRandom.current().nextLong(1L << 60));
            setAside(service, last, REASON, null, NOT_UTF8);
            waiting().untilAsserted(() -> assertThat(saved(last)).hasSize(1));
        }
    }

    private List<Saved> saved(EventPosition from) {
        return db.sql("""
                SELECT service, reason, set_aside_at, correlation_id, message_key, value, requested_at IS NULL AS open
                FROM set_aside_events WHERE original_topic = ? AND original_partition = ? AND original_offset = ?""")
                .params(from.topic(), from.partition(), from.offset()).query((row, number) -> new Saved(
                        row.getString(1), row.getString(2), row.getTimestamp(3).toInstant(), row.getObject(4, UUID.class),
                        row.getBytes(5), row.getBytes(6), row.getBoolean(7))).list();
    }
}
