package com.safesend.wallet.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.wallet.TestKeycloak;
import com.safesend.wallet.domain.EventPosition;
import com.safesend.wallet.domain.WrongEvent;
import com.safesend.wallet.enums.WrongEventReason;
import com.safesend.wallet.service.RefusedEventService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.config.ConfigResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.ListenerExecutionFailedException;

/** What is set aside, what never is, and what happens when setting aside fails. Each test covers both topics. */
class DeadLettersTest extends EventTest {

    private static final List<String> TOPICS = List.of(SCORED, RESOLVED);

    @Autowired
    private DeadLetters deadLetters;

    @Autowired
    private RefusedEventService refusedEvents;

    @Autowired
    private KafkaListenerEndpointRegistry listeners;

    /** Waits until every partition is read. Otherwise one topic could be seconds behind the other. */
    @BeforeEach
    void openTwoAccountsOnceTheWalletReads() {
        openTwoAccounts();
        var first = new ArrayList<UUID>();
        for (String topic : TOPICS) {
            for (int partition = 0; partition < PARTITIONS; partition++) {
                first.add(pending(sender, recipient, "1.00"));
                publish(topic, partition, approval(topic, first.getLast(), "1.00"));
            }
        }
        waiting().untilAsserted(() -> assertThat(first).extracting(this::status).containsOnly("COMPLETED"));
        openTwoAccounts();
    }

    private void openTwoAccounts() {
        sender = openAccount("10000.00");
        recipient = openAccount("0.00");
    }

    /** A wrong event and a good decision behind it. */
    private record Held(EventPosition wrong, UUID behind) { }

    private Held hold(String topic, int partition) {
        EventPosition wrong = publishWrong(topic, partition, SECRET);
        UUID behind = pending(sender, recipient, "1.00");
        publish(topic, partition, approval(topic, behind, "1.00"));
        return new Held(wrong, behind);
    }

    /** As text, bytes that are not UTF-8 would be replaced on the way, and an absent key could become an empty one. */
    @Test
    void copiesKeyAndValueByteForByte(CapturedOutput output) {
        byte[] notUtf8 = {'{', (byte) 0xC3, 0x28, (byte) 0xFF, 0, '}'};
        // Only the letters inside an unknown field are damaged. It would be readable if they were replaced.
        byte[] damaged = bytes("{\"note\":\"?\"," + scored(UUID.randomUUID(), "APPROVE", AMOUNT).substring(1));
        damaged[9] = (byte) 0xE9;
        List<byte[]> keys = new ArrayList<>(List.of(notUtf8, new byte[0], bytes("a key")));
        keys.add(null);
        List<byte[]> values = new ArrayList<>(List.of(notUtf8, damaged, new byte[0]));
        values.add(null);
        var sent = new ArrayList<EventPosition>();
        for (String topic : TOPICS) {
            for (int i = 0; i < keys.size(); i++) {
                sent.add(publishWrong(topic, i, keys.get(i), values.get(i)));
            }
        }

        waiting().untilAsserted(() -> assertThat(sent).allSatisfy(event -> assertThat(copiesOf(event)).hasSize(1)));

        for (int i = 0; i < sent.size(); i++) {
            assertSetAsideOnce(sent.get(i), keys.get(i % 4), values.get(i % 4), "UNREADABLE_EVENT");
        }
        assertNothingLeaked(output);
    }

    /** The first copy still fits into the usual 1 MB. The headers push the second one over it. */
    @ParameterizedTest
    @ValueSource(ints = {1_048_000, 1_048_400})
    void setsAnEventAsideThatIsAlmostAsLargeAsKafkaAllows(int size) {
        byte[] large = new byte[size];
        ThreadLocalRandom.current().nextBytes(large);
        byte[] key = bytes(sender.id().toString());
        List<EventPosition> sent = TOPICS.stream().map(topic -> publishWrong(topic, 5, key, large)).toList();

        waiting().untilAsserted(() -> assertThat(sent).allSatisfy(event -> assertThat(copiesOf(event)).hasSize(1)));

        assertThat(sent).allSatisfy(event -> assertSetAsideOnce(event, key, large, "UNREADABLE_EVENT"));
    }

    @Test
    void recordsWhoRefusedWhichEventAndWhy() {
        String readable = scored(UUID.randomUUID(), "APPROVE", AMOUNT);
        var correlation = UUID.fromString(JSON.readTree(readable).get("correlationId").asString());
        String id = correlation.toString();

        EventPosition unknown = publishWrong(SCORED, 0, readable);
        EventPosition newVersion = publishWrong(SCORED, 1, readable.replace("\"version\":1", "\"version\":2"));
        EventPosition oddId = publishWrong(SCORED, 2, readable.replace(id, id.toUpperCase() + "0"));
        EventPosition notJson = publishWrong(SCORED, 3, SECRET);

        waiting().untilAsserted(() -> assertThat(List.of(unknown, newVersion, oddId, notJson))
                .allSatisfy(event -> assertThat(refusalsOf(event)).hasSize(1)));
        assertThat(refusalsOf(unknown)).containsExactly(refusal(unknown, "UNKNOWN_TRANSFER", correlation));
        assertThat(refusalsOf(newVersion)).containsExactly(refusal(newVersion, "UNREADABLE_EVENT", correlation));
        assertThat(refusalsOf(oddId)).containsExactly(refusal(oddId, "UNREADABLE_EVENT", oddId.id()));
        assertThat(refusalsOf(notJson)).containsExactly(refusal(notJson, "UNREADABLE_EVENT", notJson.id()));
    }

    private static Refusal refusal(EventPosition event, String reason, UUID correlation) {
        return new Refusal("wallet-service", "READ_EVENT", "EVENT", event.id(), "REFUSED", reason, correlation);
    }

    /** Each decision is right, but something else fails: a time limit, a lost lock, a broken rule, an unknown error. */
    @Test
    void aFailureThatIsNotTheEventsFaultNeverSetsItAside(CapturedOutput output) {
        List<String> errors = List.of("57014", "40P01", "23514", "XX000");
        Map<UUID, EventPosition> sent = new LinkedHashMap<>();
        TestAccount full = openAccount("9999999999999.99");
        db.sql("""
                CREATE FUNCTION fail_with() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'broken' USING ERRCODE = TG_ARGV[0]; END $$""").update();
        try {
            for (String topic : TOPICS) {
                for (int partition = 0; partition < PARTITIONS; partition++) {
                    UUID transfer = partition == 5 ? pending(sender, full, "1.00") : pending(sender, recipient, "1.00");
                    String event = approval(topic, transfer, "1.00");
                    if (partition < 4) {
                        db.sql("""
                                CREATE TRIGGER "broken-%s" BEFORE INSERT ON audit_log FOR EACH ROW
                                WHEN (NEW.entity_id = '%s') EXECUTE FUNCTION fail_with('%s')"""
                                .formatted(transfer, transfer, errors.get(partition))).update();
                    } else if (partition == 4) {
                        // Every statement succeeds, and the commit fails.
                        db.sql("""
                                CREATE CONSTRAINT TRIGGER "broken-%s" AFTER INSERT ON audit_log DEFERRABLE
                                INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.entity_id = '%s')
                                EXECUTE FUNCTION fail_with('40001')""".formatted(transfer, transfer)).update();
                    } else {
                        event = event.replace(recipient.id().toString(), full.id().toString());
                    }
                    sent.put(transfer, publish(topic, partition, event));
                }
            }

            waiting().untilAsserted(() -> assertThat(sent.values()).allSatisfy(event ->
                    assertThat(linesWith(output, failedTry(event, 4))).isEqualTo(1)));

            sleep(Duration.ofSeconds(2));
            assertThat(sent.values()).allSatisfy(event -> {
                assertNotPassedOver(event);
                assertThat(refusalsOf(event)).isEmpty();
            });
            assertThat(sent.keySet()).extracting(this::status).containsOnly("PENDING");
        } finally {
            db.sql("DROP FUNCTION fail_with() CASCADE").update();
            db.sql("UPDATE accounts SET balance = 0 WHERE id = ?").param(full.id()).update();
        }

        waiting().untilAsserted(() -> assertThat(sent.keySet()).extracting(this::status).containsOnly("COMPLETED"));
        assertThat(sent.values()).allSatisfy(event -> assertThat(copiesOf(event)).isEmpty());
        assertThat(balance(recipient)).isEqualTo("10.00");
        assertThat(balance(full)).isEqualTo("2.00");
    }

    /**
     * Longer than four tries take. Afterwards the good decisions count, and the wrong events are set aside once. Another
     * wallet takes over for this test, because one that waits 30 seconds for each connection would need minutes.
     */
    @Test
    void whileTheDatabaseIsDownNothingIsSetAside(CapturedOutput output) {
        List<UUID> transfers = TOPICS.stream().map(topic -> pending(sender, recipient, "1.00")).toList();
        listeners.stop();
        try (var impatient = startWallet("--spring.kafka.bootstrap-servers=" + KAFKA.getBootstrapServers(),
                "--spring.datasource.hikari.connection-timeout=1000", "--spring.datasource.hikari.validation-timeout=500",
                "--" + ISSUER_PROPERTY + "=" + TestKeycloak.ISSUER, "--" + KEYS_PROPERTY + "=" + KEYCLOAK.keysUrl())) {
            List<EventPosition> good;
            List<EventPosition> wrong;
            POSTGRES.getDockerClient().pauseContainerCmd(POSTGRES.getContainerId()).exec();
            try {
                good = IntStream.range(0, 2).mapToObj(i ->
                        publish(TOPICS.get(i), 0, approval(TOPICS.get(i), transfers.get(i), "1.00"))).toList();
                wrong = TOPICS.stream().map(topic -> publishWrong(topic, 1, SECRET)).toList();

                waiting().untilAsserted(() -> {
                    assertThat(good).allSatisfy(event ->
                            assertThat(linesWith(output, failedTry(event, 5))).isEqualTo(1));
                    assertThat(wrong).allSatisfy(event ->
                            assertThat(linesWith(output, "Event " + event + " could not be set aside")).isPositive());
                });
                assertThat(good).allSatisfy(event -> assertNotPassedOver(event));
                assertThat(wrong).allSatisfy(event -> assertNotPassedOver(event));
            } finally {
                POSTGRES.getDockerClient().unpauseContainerCmd(POSTGRES.getContainerId()).exec();
            }

            waiting().untilAsserted(() -> assertThat(transfers).extracting(this::status).containsOnly("COMPLETED"));
            waiting().untilAsserted(() -> assertThat(wrong).allSatisfy(event -> assertThat(copiesOf(event)).hasSize(1)));
            assertThat(good).allSatisfy(event -> {
                assertThat(copiesOf(event)).isEmpty();
                assertThat(refusalsOf(event)).isEmpty();
            });
            assertThat(wrong).allSatisfy(event -> assertSetAsideOnce(event, bytes(sender.id().toString()),
                    bytes(SECRET), "UNREADABLE_EVENT"));
            assertThat(balance(recipient)).isEqualTo("2.00");
        } finally {
            listeners.start();
        }
    }

    @Test
    void whileKafkaIsDownNothingIsSetAside(CapturedOutput output) {
        List<Held> held = TOPICS.stream().map(topic -> hold(topic, 2)).toList();
        waiting().untilAsserted(() -> assertThat(held).allSatisfy(event ->
                assertThat(triesOfWrong(event.wrong(), output)).isPositive()));

        KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            long start = System.nanoTime();
            assertThatThrownBy(() -> deadLetters.accept(record(held.getFirst().wrong()), wrongEvent()))
                    .as("Kafka confirmed nothing").isInstanceOf(RuntimeException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(15));
            sleep(Duration.ofSeconds(8));
            assertThat(held).allSatisfy(event -> {
                assertThat(linesWith(output, "Event " + event.wrong() + " was set aside")).isZero();
                assertThat(status(event.behind())).isEqualTo("PENDING");
            });
        } finally {
            KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }

        waiting().untilAsserted(() -> assertThat(held).allSatisfy(event ->
                assertThat(status(event.behind())).isEqualTo("COMPLETED")));
        assertThat(held).allSatisfy(event -> {
            assertThat(refusalsOf(event.wrong())).hasSize(1);
            // An attempt that timed out may still arrive, so a repeat is allowed.
            assertThat(copiesOf(event.wrong())).isNotEmpty();
        });
    }

    @Test
    void withoutItsAuditEntryAnEventIsNeitherCopiedNorPassedOver(CapturedOutput output) {
        List<Held> held;
        db.sql("ALTER TABLE audit_log ADD CONSTRAINT broken CHECK (action <> 'READ_EVENT') NOT VALID").update();
        try {
            held = TOPICS.stream().map(topic -> hold(topic, 3)).toList();
            assertHeldBackWhileSettingAsideFails(held, output);
        } finally {
            db.sql("ALTER TABLE audit_log DROP CONSTRAINT broken").update();
        }

        assertSetAsideAfterwards(held, output);
    }

    /** The topic allows only tiny events. So Kafka works, but refuses every copy. */
    @Test
    void withoutKafkasConfirmationAnEventIsNotPassedOver(CapturedOutput output) {
        List<Held> held;
        setLargestCopy(1);
        try {
            held = TOPICS.stream().map(topic -> hold(topic, 4)).toList();
            assertHeldBackWhileSettingAsideFails(held, output);
            assertThat(held).allSatisfy(event -> assertThat(refusalsOf(event.wrong())).hasSize(1));
        } finally {
            setLargestCopy(2_097_152);
        }

        assertSetAsideAfterwards(held, output);
    }

    private void assertHeldBackWhileSettingAsideFails(List<Held> held, CapturedOutput output) {
        waiting().untilAsserted(() -> assertThat(held).allSatisfy(event ->
                assertThat(linesWith(output, "Event " + event.wrong() + " could not be set aside")).isGreaterThanOrEqualTo(2)));
        assertThat(held).allSatisfy(event -> {
            assertNotPassedOver(event.wrong());
            assertThat(status(event.behind())).isEqualTo("PENDING");
        });
    }

    private void assertSetAsideAfterwards(List<Held> held, CapturedOutput output) {
        waiting().untilAsserted(() -> assertThat(held).allSatisfy(event ->
                assertThat(status(event.behind())).isEqualTo("COMPLETED")));
        assertThat(held).allSatisfy(event -> assertSetAsideOnce(event.wrong(), bytes(sender.id().toString()),
                bytes(SECRET), "UNREADABLE_EVENT"));
        assertNothingLeaked(output);
    }

    private static void setLargestCopy(int bytes) {
        var topic = new ConfigResource(ConfigResource.Type.TOPIC, DEAD_LETTERS);
        Collection<AlterConfigOp> change = List.of(new AlterConfigOp(
                new ConfigEntry("max.message.bytes", String.valueOf(bytes)), AlterConfigOp.OpType.SET));
        ADMIN.incrementalAlterConfigs(Map.of(topic, change)).all().toCompletionStage().toCompletableFuture().join();
    }

    /** The wallet stops after two tries, after the audit entry, or after the copy. Or two wallets do it at once. */
    @Test
    void afterAStopAtAnyStepThereIsStillOneAuditEntry(CapturedOutput output) throws Exception {
        List<Held> afterTwoTries = TOPICS.stream().map(topic -> hold(topic, 0)).toList();
        waiting().untilAsserted(() -> assertThat(afterTwoTries).allSatisfy(event ->
                assertThat(triesOfWrong(event.wrong(), output)).isGreaterThanOrEqualTo(2)));
        listeners.stop();
        List<Long> triesBefore = afterTwoTries.stream().map(event -> triesOfWrong(event.wrong(), output)).toList();
        var afterTheEntry = new ArrayList<Held>();
        var afterTheCopy = new ArrayList<Held>();
        var twoWallets = new ArrayList<Held>();
        try {
            assertThat(afterTwoTries).allSatisfy(event -> {
                assertNotPassedOver(event.wrong());
                assertThat(refusalsOf(event.wrong())).isEmpty();
            });
            for (String topic : TOPICS) {
                afterTheEntry.add(hold(topic, 1));
                refusedEvents.record(afterTheEntry.getLast().wrong(), WrongEventReason.UNREADABLE_EVENT,
                        UUID.randomUUID());
                afterTheCopy.add(hold(topic, 2));
                deadLetters.accept(record(afterTheCopy.getLast().wrong()), wrongEvent());
                twoWallets.add(hold(topic, 3));
                var sameEvent = record(twoWallets.getLast().wrong());
                Callable<Boolean> setAside = () -> {
                    deadLetters.accept(sameEvent, wrongEvent());
                    return true;
                };
                together(List.of(setAside, setAside));
            }
        } finally {
            listeners.start();
        }

        assertAfterwards(afterTwoTries, 1);
        assertAfterwards(afterTheEntry, 1);
        assertAfterwards(afterTheCopy, 2);
        assertAfterwards(twoWallets, 3);
        assertThat(afterTwoTries).extracting(event -> triesOfWrong(event.wrong(), output)).as("counts from one again")
                .containsExactlyElementsOf(triesBefore.stream().map(tries -> tries + 4).toList());
    }

    private void assertAfterwards(List<Held> held, int copies) {
        waiting().untilAsserted(() -> assertThat(held).allSatisfy(event ->
                assertThat(status(event.behind())).isEqualTo("COMPLETED")));
        assertThat(held).allSatisfy(event -> {
            assertThat(refusalsOf(event.wrong())).hasSize(1);
            assertThat(copiesOf(event.wrong())).hasSize(copies);
        });
    }

    /** The payment was damaged in the database. Its money stays reserved until the cause is repaired. */
    @Test
    void anEventThatIsRunAgainAfterTheRepairSettlesThePaymentOnce() {
        List<UUID> transfers = TOPICS.stream().map(topic -> pending(sender, recipient, AMOUNT)).toList();
        transfers.forEach(transfer -> setAmount(transfer, "1.00"));
        List<EventPosition> events = IntStream.range(0, 2).mapToObj(i ->
                publishWrong(TOPICS.get(i), 5, approval(TOPICS.get(i), transfers.get(i), AMOUNT))).toList();
        waiting().untilAsserted(() -> assertThat(events).allSatisfy(event -> assertThat(copiesOf(event)).hasSize(1)));
        assertThat(events).allSatisfy(event -> assertThat(refusalsOf(event)).extracting(Refusal::reasonCode)
                .containsExactly("DETAILS_DO_NOT_MATCH"));
        assertThat(transfers).extracting(this::status).containsOnly("PENDING");
        assertThat(reserved(sender)).isEqualTo("155.54");

        transfers.forEach(transfer -> setAmount(transfer, AMOUNT));
        for (EventPosition event : events) {
            var copy = copiesOf(event).getFirst();
            publish(event.topic(), 5, copy.key(), copy.value());
            publish(event.topic(), 5, copy.key(), copy.value());
        }

        waiting().untilAsserted(() -> {
            assertThat(settlements(transfers.getFirst())).containsExactly("COMPLETED", "REPLAYED");
            assertThat(analystDecisions(transfers.getLast())).containsExactly("COMPLETED", "REPLAYED");
        });
        assertThat(transfers).extracting(this::status).containsOnly("COMPLETED");
        assertThat(transfers).allSatisfy(transfer -> assertThat(ledger(transfer)).hasSize(2));
        assertThat(reserved(sender)).isEqualTo("0.00");
        assertThat(balance(recipient)).isEqualTo("155.54");
    }

    private void setAmount(UUID transfer, String amount) {
        db.sql("UPDATE transfers SET amount = ?::numeric WHERE id = ?").params(amount, transfer).update();
    }

    private static String failedTry(EventPosition event, int attempt) {
        return "Event %s-%d@%d failed on attempt %d ".formatted(event.topic(), event.partition(), event.offset(), attempt);
    }

    private ConsumerRecord<byte[], byte[]> record(EventPosition event) {
        return new ConsumerRecord<>(event.topic(), event.partition(), event.offset(), bytes(sender.id().toString()),
                bytes(SECRET));
    }

    private static Exception wrongEvent() {
        return new ListenerExecutionFailedException("failed",
                new WrongEvent(WrongEventReason.UNREADABLE_EVENT, "The event is not valid JSON"));
    }

    private static void sleep(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
