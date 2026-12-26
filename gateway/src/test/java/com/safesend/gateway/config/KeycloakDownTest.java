package com.safesend.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.gateway.GatewayTest;
import com.safesend.gateway.RawHttp.Answer;
import com.safesend.gateway.TestKeycloak;
import com.safesend.gateway.TestKeycloak.State;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;

@ExtendWith(OutputCaptureExtension.class)
class KeycloakDownTest extends GatewayTest {

    private final TestKeycloak keycloak = new TestKeycloak();
    private final String ownToken = keycloak.token(customer, "customer");

    @AfterEach
    void stopKeycloak() {
        keycloak.close();
    }

    @Test
    void theGatewayStartsWithoutKeycloakAndNeedsNoRestartWhenItIsBack(CapturedOutput output) {
        keycloak.become(State.FAILING);

        try (var gateway = startGateway(WALLET.url(), keycloak.keysUrl())) {
            assertThat(keycloak.requests()).as("startup asks nothing").isZero();
            assertThat(send(gateway, request("GET /actuator/health")).status()).isEqualTo(200);
            assertProblem(read(gateway), 503);
            assertThat(WALLET.arrived()).isZero();

            keycloak.become(State.UP);
            assertThat(read(gateway).status()).isEqualTo(202);
        }
        assertThat(output.getAll()).doesNotContain(ownToken, "Using generated security password");
    }

    @Test
    void nobodyListeningIsAlsoUnavailable() {
        try (var gateway = startGateway(WALLET.url(), "http://127.0.0.1:1/certs")) {
            assertProblem(read(gateway), 503);
        }
        assertThat(WALLET.arrived()).isZero();
    }

    @Test
    void knownKeysStillWorkWhileKeycloakIsDown() {
        try (var gateway = startGateway(WALLET.url(), keycloak.keysUrl())) {
            assertThat(read(gateway).status()).isEqualTo(202);
            keycloak.become(State.FAILING);
            assertThat(read(gateway).status()).isEqualTo(202);
        }
    }

    @Test
    void aHangingKeycloakDoesNotHangTheGateway() {
        keycloak.become(State.HANGING);

        try (var gateway = startGateway(WALLET.url(), keycloak.keysUrl());
                var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            long start = System.nanoTime();
            List<CompletableFuture<Answer>> answers = IntStream.range(0, 20)
                    .mapToObj(i -> CompletableFuture.supplyAsync(() -> read(gateway), callers)).toList();

            assertThat(answers).allSatisfy(answer -> assertProblem(answer.join(), 503));
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(15));
        }
        assertThat(WALLET.arrived()).isZero();
    }

    private Answer read(ConfigurableApplicationContext gateway) {
        return send(gateway, request("GET " + ACCOUNT, login(ownToken)));
    }
}
