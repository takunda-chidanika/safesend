package com.safesend.cases.messaging;

import com.safesend.cases.domain.EventPosition;
import com.safesend.cases.domain.WrongEvent;
import com.safesend.cases.enums.WrongEventReason;
import com.safesend.cases.service.RefusedEventService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sets a wrong event aside: first the audit entry, then a copy that Kafka confirmed. Only when this returns does Spring
 * move on to the next event. After any exception it tries the event again from the start.
 *
 * <p>Not Spring's own DeadLetterPublishingRecoverer, because that puts error texts and stack traces in the headers.
 */
@Component
class DeadLetters implements ConsumerRecordRecoverer {

    private static final String TOPIC = "cases.dead-letter";
    private static final Logger log = LoggerFactory.getLogger(DeadLetters.class);

    private final RefusedEventService refusedEvents;
    private final KafkaTemplate<byte[], byte[]> kafka;
    private final JsonMapper json;

    DeadLetters(RefusedEventService refusedEvents, @Qualifier("unchangedBytes") KafkaTemplate<byte[], byte[]> kafka,
            JsonMapper json) {
        this.refusedEvents = refusedEvents;
        this.kafka = kafka;
        this.json = json;
    }

    @Override
    public void accept(ConsumerRecord<?, ?> event, Exception error) {
        var wrong = (WrongEvent) error.getCause();
        var position = new EventPosition(event.topic(), event.partition(), event.offset());
        byte[] value = (byte[]) event.value();
        refusedEvents.record(position, wrong.reason(),
                TransferScoredListener.findCorrelationId(json, value).orElse(position.id()));
        copy(position, (byte[]) event.key(), value, wrong.reason());
        log.warn("Event {} was set aside, {}", position, wrong.reason());
    }

    /** Waits until Kafka confirmed. The producer's delivery timeout limits the wait. */
    private void copy(EventPosition position, byte[] key, byte[] value, WrongEventReason reason) {
        var copy = new ProducerRecord<>(TOPIC, key, value);
        addHeader(copy, "original-topic", position.topic());
        addHeader(copy, "original-partition", String.valueOf(position.partition()));
        addHeader(copy, "original-offset", String.valueOf(position.offset()));
        addHeader(copy, "reason", reason.name());
        addHeader(copy, "set-aside-at", Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());
        kafka.send(copy).join();
    }

    private static void addHeader(ProducerRecord<?, ?> copy, String name, String value) {
        copy.headers().add("safesend-" + name, value.getBytes(StandardCharsets.UTF_8));
    }
}
