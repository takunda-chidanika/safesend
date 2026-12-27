package com.safesend.cases.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.cases.TestKeycloak;
import com.safesend.cases.domain.EventPosition;
import com.safesend.cases.domain.WrongEvent;
import com.safesend.cases.enums.WrongEventReason;
import com.safesend.cases.service.RefusedEventService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.config.ConfigResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ListenerExecutionFailedException;

/** What is set aside, what never is, and what happens when setting aside fails. */
class DeadLettersTest extends EventTest {

    @Autowired
    private DeadLetters deadLetters;

    @Autowired
    private RefusedEventService refusedEvents;

    @Autowired
    private KafkaListenerEndpointRegistry listeners;

    /** Waits until every partition is read. Otherwise the first test could wait for Kafka and not for the service. */
    @BeforeEach
    void waitUntilTheServiceReads() {
        var first = new ArrayList<UUID>();
        for (int partition = 0; partition < PARTITIONS; partition++) {
            first.add(publishGood(partition));
        }
        waiting().untilAsserted(() -> assertThat(first).extracting(this::casesFor).containsOnly(1));
    }

    /** A wrong event and a good one behind it. */
    private record Held(EventPosition wrong, UUID behind) { }

    private Held hold(int partition) {
        return new Held(publishWrong(partition, SECRET), publishGood(partition));
    }

    private UUID publishGood(int partition) {
        UUID transfer = UUID.randomUUID();
        publish(partition, scored(transfer, "REVIEW"));
        return transfer;
    }

    /** As text, bytes that are not UTF-8 would be replaced on the way, and an absent key could become an empty one. */
    @Test
    void copiesKeyAndValueByteForByte(CapturedOutput output) {
        byte[] notUtf8 = {'{', (byte) 0xC3, 0x28, (byte) 0xFF, 0, '}'};
        // Only the letter inside an unknown field is damaged. The event would be readable if it were replaced.
        byte[] damaged = bytes("{\"note\":\"?\"," + scored(UUID.randomUUID(), "REVIEW").substring(1));
        damaged[9] = (byte) 0xE9;
        List<byte[]> keys = new ArrayList<>(List.of(notUtf8, new byte[0], bytes("a key")));
        keys.add(null);
        List<byte[]> values = new ArrayList<>(List.of(notUtf8, damaged, new byte[0]));
        values.add(null);
        var sent = new ArrayList<EventPosition>();
        for (int i = 0; i < keys.size(); i++) {
            sent.add(publishWrong(i, keys.get(i), values.get(i)));
        }

        waiting().untilAsserted(() -> assertThat(sent).allSatisfy(event -> assertThat(copiesOf(event)).hasSize(1)));

        for (int i = 0; i < sent.size(); i++) {
            assertSetAsideOnce(sent.get(i), keys.get(i), values.get(i), "UNREADABLE_EVENT");
        }
        assertNothingLeaked(output);
    }

    /** The first copy still fits into the usual 1 MB. The headers push the second one over it. */
    @Test
    void setsAnEventAsideThatIsAlmostAsLargeAsKafkaAllows() {
        byte[] key = bytes(sender.toString());
        Map<EventPosition, byte[]> sent = new LinkedHashMap<>();
        for (int size : new int[] {1_048_000, 1_048_400}) {
            byte[] large = new byte[size];
            ThreadLocalRandom.current().nextBytes(large);
            sent.put(publishWrong(sent.size(), key, large), large);
        }

        waiting().untilAsserted(() ->
                assertThat(sent.keySet()).allSatisfy(event -> assertThat(copiesOf(event)).hasSize(1)));

        sent.forEach((event, large) -> assertSetAsideOnce(event, key, large, "UNREADABLE_EVENT"));
    }

    @Test
    void recordsWhoRefusedWhichEventAndWhy() {
        UUID known = UUID.randomUUID();
        String readable = scored(known, "REVIEW");
        publish(5, readable);
        waitForACase(known);
        var correlation = UUID.fromString(JSON.readTree(readable).get("correlationId").asString());
        String id = correlation.toString();

        EventPosition otherAmount = publishWrong(0, readable.replace(AMOUNT, "7777.78"));
        EventPosition reused = publishWrong(1, readable.replace(known.toString(), UUID.randomUUID().toString()));
        EventPosition newVersion = publishWrong(2, readable.replace("\"version\":1", "\"version\":2"));
        EventPosition oddId = publishWrong(3, readable.replace(id, id.toUpperCase() + "0"));
        EventPosition notJson = publishWrong(4, SECRET);

        waiting().untilAsserted(() -> assertThat(List.of(otherAmount, reused, newVersion, oddId, notJson))
                .allSatisfy(event -> assertThat(refusalsOf(event)).hasSize(1)));
        assertThat(refusalsOf(otherAmount)).containsExactly(refusal(otherAmount, "DETAILS_DO_NOT_MATCH", correlation));
        assertThat(refusalsOf(reused)).containsExactly(refusal(reused, "EVENT_ID_REUSED", correlation));
        assertThat(refusalsOf(newVersion)).containsExactly(refusal(newVersion, "UNREADABLE_EVENT", correlation));
        assertThat(refusalsOf(oddId)).containsExactly(refusal(oddId, "UNREADABLE_EVENT", oddId.id()));
        assertThat(refusalsOf(notJson)).containsExactly(refusal(notJson, "UNREADABLE_EVENT", notJson.id()));
    }

    private static Refusal refusal(EventPosition event, String reason, UUID correlation) {
        return new Refusal("case-service", "READ_EVENT", "EVENT", event.id(), "REFUSED", reason, correlation);
    }

    /**
     * Each event is right, but something else fails: a time limit, a lost connection, a broken rule, an unknown error,
     * the commit, or a stored case that this service cannot read.
     */
    @Test
    void aFailureThatIsNotTheEventsFaultNeverSetsItAside(CapturedOutput output) {
        List<String> errors = List.of("57014", "lost connection", "23514", "XX000");
        Map<UUID, EventPosition> sent = new LinkedHashMap<>();
        UUID damaged = UUID.randomUUID();
        db.sql("""
                CREATE FUNCTION fail_with() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF TG_ARGV[0] = 'lost connection' THEN
                        PERFORM pg_terminate_backend(pg_backend_pid());
                    END IF;
                    RAISE EXCEPTION 'broken' USING ERRCODE = TG_ARGV[0];
                END $$""").update();
        try {
            for (int partition = 0; partition < 5; partition++) {
                UUID transfer = UUID.randomUUID();
                if (partition < 4) {
                    db.sql("""
                            CREATE TRIGGER "broken-%s" BEFORE INSERT ON cases FOR EACH ROW
                            WHEN (NEW.transfer_id = '%s') EXECUTE FUNCTION fail_with('%s')"""
                            .formatted(transfer, transfer, errors.get(partition))).update();
                } else {
                    // Every statement succeeds, and the commit fails.
                    db.sql("""
                            CREATE CONSTRAINT TRIGGER "broken-%s" AFTER INSERT ON cases DEFERRABLE
                            INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.transfer_id = '%s')
                            EXECUTE FUNCTION fail_with('40001')""".formatted(transfer, transfer)).update();
                }
                sent.put(transfer, publish(partition, scored(transfer, "REVIEW")));
            }
            String event = scored(damaged, "REVIEW");
            publish(5, event);
            waitForACase(damaged);
            setReason(damaged, "not a code");
            sent.put(damaged, publish(5, event));

            waiting().untilAsserted(() -> assertThat(sent.values()).allSatisfy(each ->
                    assertThat(linesWith(output, failedTry(each, 4))).isEqualTo(1)));

            sleep(Duration.ofSeconds(2));
            assertThat(sent.values()).allSatisfy(each -> {
                assertNotPassedOver(each);
                assertThat(refusalsOf(each)).isEmpty();
            });
            assertThat(sent.keySet()).filteredOn(transfer -> !transfer.equals(damaged)).hasSize(5)
                    .extracting(this::casesFor).containsOnly(0);
        } finally {
            db.sql("DROP FUNCTION fail_with() CASCADE").update();
            setReason(damaged, "A_RULE");
        }

        waiting().untilAsserted(() -> assertThat(sent.keySet()).allSatisfy(transfer ->
                assertThat(openings(transfer)).containsExactlyElementsOf(
                        transfer.equals(damaged) ? List.of("OPENED", "REPLAYED") : List.of("OPENED"))));
        assertThat(sent.values()).allSatisfy(event -> assertThat(copiesOf(event)).isEmpty());
        assertNothingLeaked(output);
    }

    private void setReason(UUID transfer, String reason) {
        db.sql("UPDATE cases SET reasons = ARRAY[?] WHERE transfer_id = ?").params(reason, transfer).update();
    }

    /**
     * Longer than four tries take. Afterwards the good event gets its case, and the wrong one is set aside once. Another
     * copy of the service takes over for this test, because one that waits 30 seconds for each connection would need
     * minutes.
     */
    @Test
    void whileTheDatabaseIsDownNothingIsSetAside(CapturedOutput output) {
        UUID transfer = UUID.randomUUID();
        listeners.stop();
        try (var impatient = startService("--spring.kafka.bootstrap-servers=" + KAFKA.getBootstrapServers(),
                "--spring.datasource.hikari.connection-timeout=1000", "--spring.datasource.hikari.validation-timeout=500",
                "--" + ISSUER_PROPERTY + "=" + TestKeycloak.ISSUER, "--" + KEYS_PROPERTY + "=" + KEYCLOAK.keysUrl())) {
            EventPosition good;
            EventPosition wrong;
            POSTGRES.getDockerClient().pauseContainerCmd(POSTGRES.getContainerId()).exec();
            try {
                good = publish(0, scored(transfer, "REVIEW"));
                wrong = publishWrong(1, SECRET);

                waiting().untilAsserted(() -> {
                    assertThat(linesWith(output, failedTry(good, 5))).isEqualTo(1);
                    assertThat(linesWith(output, "Event " + wrong + " could not be set aside")).isPositive();
                });
                assertNotPassedOver(good);
                assertNotPassedOver(wrong);
            } finally {
                POSTGRES.getDockerClient().unpauseContainerCmd(POSTGRES.getContainerId()).exec();
            }

            waitForACase(transfer);
            waiting().untilAsserted(() -> assertThat(copiesOf(wrong)).hasSize(1));
            assertThat(openings(transfer)).containsExactly("OPENED");
            assertThat(copiesOf(good)).isEmpty();
            assertThat(refusalsOf(good)).isEmpty();
            assertSetAsideOnce(wrong, bytes(sender.toString()), bytes(SECRET), "UNREADABLE_EVENT");
        } finally {
            listeners.start();
        }
    }

    @Test
    void whileKafkaIsDownNothingIsSetAside(CapturedOutput output) {
        Held held = hold(2);
        waiting().untilAsserted(() -> assertThat(triesOfWrong(held.wrong(), output)).isPositive());

        KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            long start = System.nanoTime();
            assertThatThrownBy(() -> deadLetters.accept(record(held.wrong()), wrongEvent()))
                    .as("Kafka confirmed nothing").isInstanceOf(RuntimeException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(15));
            sleep(Duration.ofSeconds(8));
            assertThat(linesWith(output, "Event " + held.wrong() + " was set aside")).isZero();
            assertThat(casesFor(held.behind())).isZero();
        } finally {
            KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }

        waitForACase(held.behind());
        assertThat(refusalsOf(held.wrong())).hasSize(1);
        // An attempt that timed out may still arrive, so a repeat is allowed.
        assertThat(copiesOf(held.wrong())).isNotEmpty();
    }

    @Test
    void withoutItsAuditEntryAnEventIsNeitherCopiedNorPassedOver(CapturedOutput output) {
        var held = new ArrayList<Held>();
        whileTheAuditLogAcceptsOnly("action <> 'READ_EVENT'", () -> {
            held.add(hold(3));
            assertHeldBackWhileSettingAsideFails(held.get(0), output);
        });

        assertSetAsideAfterwards(held.get(0), output);
    }

    /** The topic allows only tiny events. So Kafka works, but refuses every copy. */
    @Test
    void withoutKafkasConfirmationAnEventIsNotPassedOver(CapturedOutput output) {
        Held held;
        setLargestCopy(1);
        try {
            held = hold(4);
            assertHeldBackWhileSettingAsideFails(held, output);
            assertThat(refusalsOf(held.wrong())).hasSize(1);
        } finally {
            setLargestCopy(2_097_152);
        }

        assertSetAsideAfterwards(held, output);
    }

    private void assertHeldBackWhileSettingAsideFails(Held held, CapturedOutput output) {
        assertAnotherPartitionContinues(held);
        waiting().untilAsserted(() -> assertThat(linesWith(output, "Event " + held.wrong() + " could not be set aside"))
                .isGreaterThanOrEqualTo(2));
        assertNotPassedOver(held.wrong());
        assertThat(casesFor(held.behind())).isZero();
    }

    /**
     * A shared thread would also get to the other payment, but only between the waits for the wrong event. So this looks
     * at the threads too, and not at the time, which depends on how busy the computer is.
     */
    private void assertAnotherPartitionContinues(Held held) {
        waitForACase(publishGood((held.wrong().partition() + 1) % PARTITIONS));
        assertThat(casesFor(held.behind())).isZero();
        var listener = (ConcurrentMessageListenerContainer<?, ?>) listeners.getListenerContainers().iterator().next();
        waiting().untilAsserted(() -> assertThat(listener.getContainers()).as("one thread for each partition")
                .hasSize(PARTITIONS).allSatisfy(thread -> assertThat(thread.getAssignedPartitions()).hasSize(1)));
    }

    private void assertSetAsideAfterwards(Held held, CapturedOutput output) {
        waitForACase(held.behind());
        assertSetAsideOnce(held.wrong(), bytes(sender.toString()), bytes(SECRET), "UNREADABLE_EVENT");
        assertNothingLeaked(output);
    }

    private static void setLargestCopy(int bytes) {
        var topic = new ConfigResource(ConfigResource.Type.TOPIC, DEAD_LETTERS);
        Collection<AlterConfigOp> change = List.of(new AlterConfigOp(
                new ConfigEntry("max.message.bytes", String.valueOf(bytes)), AlterConfigOp.OpType.SET));
        ADMIN.incrementalAlterConfigs(Map.of(topic, change)).all().toCompletionStage().toCompletableFuture().join();
    }

    /** The service stops after two tries, after the entry, or after the copy. Or two of them do it at once. */
    @Test
    void afterAStopAtAnyStepThereIsStillOneAuditEntry(CapturedOutput output) throws Exception {
        Held afterTwoTries = hold(0);
        waiting().untilAsserted(() ->
                assertThat(triesOfWrong(afterTwoTries.wrong(), output)).isGreaterThanOrEqualTo(2));
        listeners.stop();
        long triesBefore = triesOfWrong(afterTwoTries.wrong(), output);
        Held afterTheEntry;
        Held afterTheCopy;
        Held twoServices;
        try {
            assertNotPassedOver(afterTwoTries.wrong());
            assertThat(refusalsOf(afterTwoTries.wrong())).isEmpty();
            afterTheEntry = hold(1);
            refusedEvents.record(afterTheEntry.wrong(), WrongEventReason.UNREADABLE_EVENT, UUID.randomUUID());
            afterTheCopy = hold(2);
            deadLetters.accept(record(afterTheCopy.wrong()), wrongEvent());
            twoServices = hold(3);
            var sameEvent = record(twoServices.wrong());
            Callable<Boolean> setAside = () -> {
                deadLetters.accept(sameEvent, wrongEvent());
                return true;
            };
            together(List.of(setAside, setAside));
        } finally {
            listeners.start();
        }

        assertAfterwards(afterTwoTries, 1);
        assertAfterwards(afterTheEntry, 1);
        assertAfterwards(afterTheCopy, 2);
        assertAfterwards(twoServices, 3);
        assertThat(triesOfWrong(afterTwoTries.wrong(), output)).as("counts from one again").isEqualTo(triesBefore + 4);
    }

    private void assertAfterwards(Held held, int copies) {
        waitForACase(held.behind());
        assertThat(refusalsOf(held.wrong())).hasSize(1);
        assertThat(copiesOf(held.wrong())).hasSize(copies);
    }

    /** The event ID was remembered for another payment by mistake. This one has no case until that is repaired. */
    @Test
    void anEventThatIsRunAgainAfterTheRepairOpensOneCase() {
        UUID transfer = UUID.randomUUID();
        String value = scored(transfer, "REVIEW");
        var eventId = UUID.fromString(JSON.readTree(value).get("eventId").asString());
        db.sql("INSERT INTO processed_events (event_id, transfer_id, processed_at) VALUES (?, ?, now())")
                .params(eventId, UUID.randomUUID()).update();
        EventPosition event = publishWrong(5, value);
        waiting().untilAsserted(() -> assertThat(copiesOf(event)).hasSize(1));
        assertThat(refusalsOf(event)).extracting(Refusal::reasonCode).containsExactly("EVENT_ID_REUSED");
        assertThat(casesFor(transfer)).isZero();

        db.sql("DELETE FROM processed_events WHERE event_id = ?").param(eventId).update();
        var copy = copiesOf(event).get(0);
        publish(5, copy.key(), copy.value());
        publish(5, copy.key(), copy.value());

        waiting().untilAsserted(() -> assertThat(openings(transfer)).containsExactly("OPENED", "REPLAYED"));
        assertThat(casesFor(transfer)).isEqualTo(1);
        assertThat(refusalsOf(event)).hasSize(1);
    }

    private static String failedTry(EventPosition event, int attempt) {
        return "Event %s-%d@%d failed on attempt %d "
                .formatted(event.topic(), event.partition(), event.offset(), attempt);
    }

    private ConsumerRecord<byte[], byte[]> record(EventPosition event) {
        return new ConsumerRecord<>(event.topic(), event.partition(), event.offset(), bytes(sender.toString()),
                bytes(SECRET));
    }

    private static Exception wrongEvent() {
        return new ListenerExecutionFailedException("failed",
                new WrongEvent(WrongEventReason.UNREADABLE_EVENT, "The event is not valid JSON"));
    }

    private static void sleep(Duration time) {
        try {
            Thread.sleep(time.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
