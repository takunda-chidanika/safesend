package com.safesend.wallet.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.safesend.wallet.TestKeycloak;
import com.safesend.wallet.WalletTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.kafka.config.KafkaListenerContainerFactory;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.config.MethodKafkaListenerEndpoint;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.messaging.handler.annotation.support.DefaultMessageHandlerMethodFactory;
import org.testcontainers.kafka.KafkaContainer;

/** What /actuator/health says about the Kafka listeners. */
class ListenerHealthTest extends WalletTest {

    private static final String LISTENER = "dies-of-an-error";

    @Autowired
    private KafkaListenerEndpointRegistry listeners;

    @Autowired
    private KafkaListenerContainerFactory<?> factory;

    @Autowired
    private KafkaTemplate<String, String> kafka;

    /** A listener of its own, made like the real ones, so that those keep reading for the other tests. */
    @Test
    void aListenerThatDiedOfAnErrorTurnsHealthRed() throws Exception {
        var deadly = new DeadlyListener();
        listeners.registerListenerContainer(endpoint(deadly), factory, true);
        try {
            MessageListenerContainer container = listeners.getListenerContainer(LISTENER);
            await().atMost(Duration.ofSeconds(40)).until(() -> !container.getAssignedPartitions().isEmpty());
            assertThat(getWithoutToken("/actuator/health").statusCode()).isEqualTo(200);

            kafka.send(LISTENER, "event").join();

            await().atMost(Duration.ofSeconds(40)).untilAsserted(() ->
                    assertThat(getWithoutToken("/actuator/health").statusCode()).isEqualTo(503));
            assertThat(getWithoutToken("/actuator/health").body()).contains("\"status\":\"DOWN\"")
                    .doesNotContain("components", "details", "istener", LISTENER);
            assertThat(deadly.calls).as("nobody starts it again").hasValue(1);
        } finally {
            listeners.unregisterListenerContainer(LISTENER).destroy();
        }
        assertThat(getWithoutToken("/actuator/health").statusCode()).isEqualTo(200);
    }

    /** With a Kafka of its own, because the shared one would come back at another port. */
    @Test
    void healthStaysGreenAfterKafkaStopped() {
        try (var ownKafka = new KafkaContainer(KAFKA.getDockerImageName())) {
            ownKafka.start();
            try (var wallet = startWalletWithKafkaAt(ownKafka.getBootstrapServers())) {
                var its = wallet.getBean(KafkaListenerEndpointRegistry.class);
                await().atMost(Duration.ofSeconds(60)).until(() -> its.getListenerContainers().stream()
                        .noneMatch(container -> container.getAssignedPartitions().isEmpty()));

                ownKafka.stop();

                assertStaysGreen(wallet);
            }
        }
    }

    @Test
    void healthIsGreenWhenTheWalletStartsWithoutKafka() {
        try (var wallet = startWalletWithKafkaAt("127.0.0.1:1")) {
            assertStaysGreen(wallet);
        }
    }

    private static void assertStaysGreen(ConfigurableApplicationContext wallet) {
        await().during(Duration.ofSeconds(10)).atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(health(wallet).statusCode()).isEqualTo(200));
    }

    private static HttpResponse<String> health(ConfigurableApplicationContext wallet) {
        return send(HttpRequest.newBuilder(uri(wallet, "/actuator/health")).build());
    }

    private static ConfigurableApplicationContext startWalletWithKafkaAt(String address) {
        return startWallet("--spring.kafka.bootstrap-servers=" + address,
                "--" + ISSUER_PROPERTY + "=" + TestKeycloak.ISSUER, "--" + KEYS_PROPERTY + "=" + KEYCLOAK.keysUrl());
    }

    private static MethodKafkaListenerEndpoint<String, String> endpoint(DeadlyListener deadly)
            throws NoSuchMethodException {
        var methods = new DefaultMessageHandlerMethodFactory();
        methods.afterPropertiesSet();
        var endpoint = new MethodKafkaListenerEndpoint<String, String>();
        endpoint.setId(LISTENER);
        endpoint.setGroupId(LISTENER);
        endpoint.setTopics(LISTENER);
        endpoint.setBean(deadly);
        endpoint.setMethod(DeadlyListener.class.getDeclaredMethod("on", ConsumerRecord.class));
        endpoint.setMessageHandlerMethodFactory(methods);
        return endpoint;
    }

    static class DeadlyListener {

        private final AtomicInteger calls = new AtomicInteger();

        void on(ConsumerRecord<byte[], byte[]> event) {
            calls.incrementAndGet();
            callItselfForever(0);
        }

        private int callItselfForever(int depth) {
            return callItselfForever(depth + 1) + 1;
        }
    }
}
