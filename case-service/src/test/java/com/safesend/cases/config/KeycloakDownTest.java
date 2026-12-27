package com.safesend.cases.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.cases.TestKeycloak;
import com.safesend.cases.TestKeycloak.State;
import com.safesend.cases.CaseTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;

@ExtendWith(OutputCaptureExtension.class)
class KeycloakDownTest extends CaseTest {

    private final TestKeycloak keycloak = new TestKeycloak();

    @AfterEach
    void stopKeycloak() {
        keycloak.close();
    }

    @Test
    void theServiceStartsWithoutKeycloakAndNeedsNoRestartWhenItIsBack(CapturedOutput output) {
        keycloak.become(State.FAILING);
        UUID opened = insertCase("5000.00", 0);
        String token = keycloak.token(analyst, "analyst");

        try (var service = startServiceWithKeysAt(keycloak.keysUrl())) {
            assertThat(keycloak.requests()).as("startup asks nothing").isZero();
            assertThat(send(HttpRequest.newBuilder(uri(service, "/actuator/health")).build()).statusCode()).isEqualTo(200);
            assertUnavailable(read(service, opened, token));

            keycloak.become(State.UP);
            assertThat(read(service, opened, token).statusCode()).isEqualTo(200);
        }
        assertThat(output.getAll()).doesNotContain(token, "Using generated security password");
    }

    @Test
    void nobodyListeningIsAlsoUnavailable() {
        try (var service = startServiceWithKeysAt("http://127.0.0.1:1/certs")) {
            assertUnavailable(read(service, insertCase("5000.00", 0), keycloak.token(analyst, "analyst")));
        }
    }

    @Test
    void knownKeysStillWorkWhileKeycloakIsDown() {
        UUID opened = insertCase("5000.00", 0);

        try (var service = startServiceWithKeysAt(keycloak.keysUrl())) {
            assertThat(read(service, opened, keycloak.token(analyst, "analyst")).statusCode()).isEqualTo(200);
            keycloak.become(State.FAILING);
            assertThat(read(service, opened, keycloak.token(analyst, "analyst")).statusCode()).isEqualTo(200);
        }
    }

    @Test
    void aHangingKeycloakDoesNotHangTheService() throws Exception {
        keycloak.become(State.HANGING);
        UUID opened = insertCase("5000.00", 0);
        String token = keycloak.token(analyst, "analyst");

        try (var service = startServiceWithKeysAt(keycloak.keysUrl())) {
            long start = System.nanoTime();
            Callable<HttpResponse<String>> read = () -> read(service, opened, token);
            List<HttpResponse<String>> responses = together(Collections.nCopies(20, read));

            assertThat(responses).allSatisfy(KeycloakDownTest::assertUnavailable);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(15));
        }
    }

    /** Without the addresses the tokens could not be checked, so there must be no service at all. */
    @ParameterizedTest
    @CsvSource({"'', http://127.0.0.1:1/certs", "' ', http://127.0.0.1:1/certs", "http://issuer, ''", "http://issuer, ' '",
            "'', ''"})
    void doesNotStartWithoutBothAddresses(String issuer, String keys) {
        assertThatThrownBy(() -> startService("--" + ISSUER_PROPERTY + "=" + issuer, "--" + KEYS_PROPERTY + "=" + keys).close())
                .hasStackTraceContaining("is required");
    }

    @Test
    void doesNotStartWithoutAnyLoginSetting() {
        assertThatThrownBy(() -> startService().close()).hasStackTraceContaining("is required");
    }

    private static ConfigurableApplicationContext startServiceWithKeysAt(String keysUrl) {
        return startService("--spring.kafka.bootstrap-servers=127.0.0.1:1", "--" + KEYS_PROPERTY + "=" + keysUrl,
                "--" + ISSUER_PROPERTY + "=" + TestKeycloak.ISSUER);
    }

    private static HttpResponse<String> read(ConfigurableApplicationContext service, UUID opened, String token) {
        return send(as(token, uri(service, "/api/cases/" + opened)).timeout(Duration.ofSeconds(20)).build());
    }

    private static void assertUnavailable(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(503);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertThat(response.body()).doesNotContain("127.0.0.1", "Connection", "certs", "amount");
    }
}
