package com.safesend.wallet.config;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.stereotype.Component;

/**
 * Down once a Java Error has stopped a Kafka listener. Spring does not start it again, so decisions would wait unnoticed.
 * While Kafka is down the listeners still run and wait, so that alone keeps the wallet healthy.
 */
@Component
class ListenerHealth implements HealthIndicator {

    private final KafkaListenerEndpointRegistry listeners;

    ListenerHealth(KafkaListenerEndpointRegistry listeners) {
        this.listeners = listeners;
    }

    @Override
    public Health health() {
        boolean allRun = listeners.getListenerContainers().stream().allMatch(MessageListenerContainer::isInExpectedState);
        return (allRun ? Health.up() : Health.down()).build();
    }
}
