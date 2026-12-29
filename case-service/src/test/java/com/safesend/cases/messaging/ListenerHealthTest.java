package com.safesend.cases.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.cases.TestKeycloak;
import com.safesend.cases.service.CaseOpeningService;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;

/** Health shows a listener that stopped for good, but not one that only waits for Kafka. */
class ListenerHealthTest extends EventTest {

    /** Without an annotation of Spring, so that no other test finds it. */
    static class EndlessRecursion {

        @Bean
        @Primary
        CaseOpeningService recursing() {
            return request -> recurse(0);
        }

        private static int recurse(int depth) {
            return recurse(depth + 1) + 1;
        }
    }

    @Test
    void aListenerThatDiedOfAJavaErrorTurnsHealthRed(CapturedOutput output) {
        try (var service = start(List.of(EndlessRecursion.class), KAFKA.getBootstrapServers())) {
            publish(0, scored(UUID.randomUUID(), "REVIEW"));

            waiting().until(() -> linesWith(output, "Stopping container due to an Error") > 0);
            waiting().untilAsserted(() -> assertThat(health(service)).isEqualTo(503));
            assertThat(output.getAll()).contains("java.lang.StackOverflowError");
            HttpResponse<String> answer = send(HttpRequest.newBuilder(uri(service, "/actuator/health")).build());
            assertThat(json(answer).propertyNames()).as("no details").containsOnly("status", "groups");
        }
    }

    /** Spring stops all six after an Error. This is for whatever stops only one, and leaves the listener running. */
    @Test
    void oneDeadThreadOfSixIsEnough() {
        try (var service = start(List.of(), KAFKA.getBootstrapServers())) {
            var listener = (ConcurrentMessageListenerContainer<?, ?>) service
                    .getBean(KafkaListenerEndpointRegistry.class).getListenerContainers().iterator().next();
            assertThat(health(service)).isEqualTo(200);

            listener.getContainers().get(3).stopAbnormally(() -> { });

            assertThat(health(service)).isEqualTo(503);
            assertThat(listener.isRunning()).isTrue();
        }
    }

    @Test
    void healthStaysGreenWhileKafkaIsStopped() {
        KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            for (int second = 0; second < 15; second++) {
                assertThat(getWithoutToken("/actuator/health").statusCode()).isEqualTo(200);
                sleep(Duration.ofSeconds(1));
            }
        } finally {
            KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"kafka.invalid:9092", "127.0.0.1:1"})
    void healthIsGreenIfKafkaCannotBeReachedAtTheStart(String address) {
        try (var service = start(List.of(), address)) {
            for (int second = 0; second < 5; second++) {
                assertThat(health(service)).isEqualTo(200);
                sleep(Duration.ofSeconds(1));
            }
        }
    }

    private static ConfigurableApplicationContext start(List<Class<?>> more, String kafka) {
        return startService(more, "--spring.kafka.bootstrap-servers=" + kafka,
                "--spring.kafka.consumer.group-id=" + UUID.randomUUID(),
                "--" + ISSUER_PROPERTY + "=" + TestKeycloak.ISSUER, "--" + KEYS_PROPERTY + "=" + KEYCLOAK.keysUrl());
    }
}
