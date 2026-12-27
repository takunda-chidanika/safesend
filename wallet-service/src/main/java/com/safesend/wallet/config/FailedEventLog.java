package com.safesend.wallet.config;

import com.safesend.wallet.domain.EventPosition;
import com.safesend.wallet.domain.WrongEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.listener.RetryListener;

/** Says in the log which event failed. Never its content. */
class FailedEventLog implements RetryListener {

    private static final Logger log = LoggerFactory.getLogger(FailedEventLog.class);

    @Override
    public void failedDelivery(ConsumerRecord<?, ?> event, Exception error, int attempt) {
        if (error.getCause() instanceof WrongEvent wrong) {
            log.warn("Event {} is wrong, try {} of 4: {}", position(event), attempt, wrong.getMessage());
        } else {
            log.error("Event {}-{}@{} failed on attempt {} and will be tried again", event.topic(), event.partition(),
                    event.offset(), attempt, error);
        }
    }

    /** Spring logs the cause itself, with its stack trace. */
    @Override
    public void recoveryFailed(ConsumerRecord<?, ?> event, Exception error, Exception failure) {
        log.error("Event {} could not be set aside and will be tried again", position(event));
    }

    private static EventPosition position(ConsumerRecord<?, ?> event) {
        return new EventPosition(event.topic(), event.partition(), event.offset());
    }
}
