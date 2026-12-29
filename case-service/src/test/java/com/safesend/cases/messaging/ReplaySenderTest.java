package com.safesend.cases.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.safesend.cases.SetAsideTest;
import com.safesend.cases.service.SetAsideEventService;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/** Uses case.resolved, which this service does not read itself. */
@ExtendWith(OutputCaptureExtension.class)
class ReplaySenderTest extends SetAsideTest {

    private static final byte[] NOT_UTF8 = {'{', (byte) 0xC3, 0x28, (byte) 0xFF, 0, '}'};

    @Autowired
    private ReplaySender sender;

    @Autowired
    private SetAsideEventService events;

    @Autowired
    @Qualifier("unchangedBytes")
    private KafkaTemplate<byte[], byte[]> unchangedBytes;

    @Autowired
    private ScheduledTaskHolder schedule;

    private Map<TopicPartition, Long> before;

    @BeforeEach
    void rememberWhatIsAlreadyThere() {
        try (var consumer = consumer()) {
            before = consumer.endOffsets(partitions(consumer));
        }
    }

    @Test
    void sendsTheSameBytesWithoutAnyHeadersOnlyAfterAClickAndOnlyOnce() {
        List<byte[]> contents = new ArrayList<>(List.of(NOT_UTF8, new byte[0]));
        contents.add(null);
        var ids = new ArrayList<UUID>();
        contents.forEach(key -> contents.forEach(value -> ids.add(insertEvent(RESOLVED, key, value, "1 hour"))));
        sender.sendRequested();
        assertThat(sent()).as("nobody clicked").isEmpty();
        ids.forEach(this::replay);
        ids.forEach(this::replay);

        sender.sendRequested();
        sender.sendRequested();

        List<ConsumerRecord<byte[], byte[]>> sent = sent();
        assertThat(sent).hasSize(9).allSatisfy(event -> assertThat(event.headers()).isEmpty());
        contents.forEach(key -> contents.forEach(value -> assertThat(sent).satisfiesOnlyOnce(event -> {
            assertThat(event.key()).isEqualTo(key);
            assertThat(event.value()).isEqualTo(value);
        })));
        assertThat(ids).extracting(this::statusOf).containsOnly("SENT");
    }

    /** Another copy of the service read its list before this one sent the event. */
    @Test
    void aSecondSenderWithAnOldListSendsNothingTwice() {
        UUID id = insertEvent(RESOLVED, NOT_UTF8, NOT_UTF8, "1 hour");
        replay(id);
        SetAsideEventService oldList = mock(SetAsideEventService.class, delegatesTo(events));
        doReturn(events.requestedReplays()).when(oldList).requestedReplays();

        sender.sendRequested();
        new ReplaySender(oldList, unchangedBytes).sendRequested();

        verify(oldList).requestedReplays();
        assertThat(sent()).hasSize(1);
    }

    /** Also not in the log, where Spring puts key and value by default when sending fails. */
    @Test
    void whileKafkaIsDownAnEventWaitsAndIsSentAfterwards(CapturedOutput output) {
        byte[] secret = "contentOfTheEvent".getBytes(StandardCharsets.UTF_8);
        UUID id = insertEvent(RESOLVED, secret, secret, "1 hour");
        KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            assertThat(replay(id).statusCode()).isEqualTo(202);
            sender.sendRequested();
            assertThat(statusOf(id)).isEqualTo("SENDING");
        } finally {
            KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }

        sender.sendRequested();

        assertThat(statusOf(id)).isEqualTo("SENT");
        // The attempt that timed out may still arrive.
        assertThat(sent()).isNotEmpty().allSatisfy(event -> assertThat(event.value()).isEqualTo(secret));
        assertThat(output.getAll()).contains(id + " is not confirmed").doesNotContain("contentOfTheEvent",
                Arrays.toString(secret).replaceAll("[\\[\\]]", ""));
    }

    /** Larger than the original topic takes, so it cannot come from there. It must not hold up the others for ever. */
    @Test
    void anEventThatKafkaAlwaysRefusesHoldsUpNoOther() {
        byte[] tooLarge = new byte[1_500_000];
        ThreadLocalRandom.current().nextBytes(tooLarge);
        UUID refused = insertEvent(RESOLVED, null, tooLarge, "1 hour");
        UUID good = insertEvent(RESOLVED, NOT_UTF8, NOT_UTF8, "1 hour");
        replay(refused);
        replay(good);

        sender.sendRequested();

        assertThat(statusOf(refused)).isEqualTo("SENDING");
        assertThat(statusOf(good)).isEqualTo("SENT");
    }

    @Test
    void isSwitchedOn() {
        assertThat(schedule.getScheduledTasks()).anyMatch(task -> task.toString().contains("ReplaySender.sendRequested"));
    }

    private List<ConsumerRecord<byte[], byte[]>> sent() {
        try (var consumer = consumer()) {
            List<TopicPartition> partitions = partitions(consumer);
            consumer.assign(partitions);
            before.forEach(consumer::seek);
            var ends = consumer.endOffsets(partitions);
            var events = new ArrayList<ConsumerRecord<byte[], byte[]>>();
            while (partitions.stream().anyMatch(each -> consumer.position(each) < ends.get(each))) {
                consumer.poll(Duration.ofSeconds(1)).forEach(events::add);
            }
            return events;
        }
    }

    private static List<TopicPartition> partitions(KafkaConsumer<?, ?> consumer) {
        return consumer.partitionsFor(RESOLVED).stream()
                .map(partition -> new TopicPartition(RESOLVED, partition.partition())).toList();
    }

    private static KafkaConsumer<byte[], byte[]> consumer() {
        return new KafkaConsumer<>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()),
                new ByteArrayDeserializer(), new ByteArrayDeserializer());
    }
}
