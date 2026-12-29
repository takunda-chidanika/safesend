package com.safesend.cases.config;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.stereotype.Component;

/**
 * After a Java Error, Spring stops the listener with all its threads, and nothing starts it again. This makes that
 * visible, and also a single thread that stopped. While Kafka is down the threads still run and wait, so health stays
 * good.
 */
@Component
class ListenerHealth implements HealthIndicator {

    private final KafkaListenerEndpointRegistry listeners;

    ListenerHealth(KafkaListenerEndpointRegistry listeners) {
        this.listeners = listeners;
    }

    @Override
    public Health health() {
        boolean allAsExpected = listeners.getListenerContainers().stream()
                .allMatch(MessageListenerContainer::isInExpectedState);
        return (allAsExpected ? Health.up() : Health.down()).build();
    }
}
