package com.safesend.cases.messaging;

import com.safesend.cases.domain.OutboxEvent;
import com.safesend.cases.repository.OutboxQueue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sends saved events to Kafka, one at a time and in order of their IDs. An event may be sent twice, but never lost. */
@Component
class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxQueue queue;
    private final KafkaTemplate<String, String> kafka;

    OutboxRelay(OutboxQueue queue, KafkaTemplate<String, String> kafka) {
        this.queue = queue;
        this.kafka = kafka;
    }

    @Scheduled(fixedDelayString = "${cases.relay.delay}")
    void publishPending() {
        try {
            for (var next = queue.nextUnsent(); next.isPresent(); next = queue.nextUnsent()) {
                publish(next.get());
            }
        } catch (RuntimeException e) {
            log.warn("The relay stopped and will try the same event again", e);
        }
    }

    /** Marks only after Kafka confirmed. The producer's delivery timeout limits the wait. */
    private void publish(OutboxEvent event) {
        kafka.send(event.topic(), event.messageKey(), event.payload()).join();
        queue.markSent(event.id());
        log.info("Sent event {} to {}", event.eventId(), event.topic());
    }
}
