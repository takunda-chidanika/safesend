package com.safesend.cases.messaging;

import com.safesend.cases.domain.Replay;
import com.safesend.cases.service.SetAsideEventService;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sends an event back to its original topic after an analyst asked for it, with the same key and value and without any
 * headers. It can leave twice whenever Kafka may have it but it is not marked, for example after a stop in between, a
 * late confirmation or a failure of the database. That moves no money twice, because the event ID stays the same.
 */
@Component
class ReplaySender {

    private static final Logger log = LoggerFactory.getLogger(ReplaySender.class);

    private final SetAsideEventService events;
    private final KafkaTemplate<byte[], byte[]> kafka;

    ReplaySender(SetAsideEventService events, @Qualifier("unchangedBytes") KafkaTemplate<byte[], byte[]> kafka) {
        this.events = events;
        this.kafka = kafka;
    }

    @Scheduled(scheduler = "replayThread", initialDelayString = "${cases.replays.delay}",
            fixedDelayString = "${cases.replays.delay}")
    void sendRequested() {
        try {
            events.requestedReplays().forEach(this::trySending);
        } catch (RuntimeException e) {
            log.warn("The requested replays cannot be read and will be looked for again, {}", nameOf(e));
        }
    }

    /** Goes on after a failure. Otherwise one event that Kafka always refuses would hold up all the others. */
    private void trySending(UUID id) {
        if (Thread.currentThread().isInterrupted()) {
            return; // The service is shutting down.
        }
        try {
            events.findReplay(id).ifPresent(replay -> send(id, replay));
        } catch (RuntimeException e) {
            log.warn("The replay of event {} is not confirmed and will be tried again, {}", id, nameOf(e));
        }
    }

    /** Marks only after Kafka confirmed. The producer's delivery timeout limits the wait. */
    private void send(UUID id, Replay replay) {
        kafka.send(replay.position().topic(), replay.key(), replay.value()).join();
        events.markSent(id);
        log.info("Sent event {} from {} again", id, replay.position());
    }

    /** Without the message, which could repeat something of the event. */
    private static String nameOf(RuntimeException error) {
        return NestedExceptionUtils.getMostSpecificCause(error).getClass().getSimpleName();
    }
}
