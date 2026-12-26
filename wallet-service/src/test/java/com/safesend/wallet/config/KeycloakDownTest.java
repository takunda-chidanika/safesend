package com.safesend.wallet.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.wallet.TestKeycloak;
import com.safesend.wallet.TestKeycloak.State;
import com.safesend.wallet.WalletTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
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
class KeycloakDownTest extends WalletTest {

    private final TestKeycloak keycloak = new TestKeycloak();

    @AfterEach
    void stopKeycloak() {
        keycloak.close();
    }

    @Test
    void theWalletStartsWithoutKeycloakAndNeedsNoRestartWhenItIsBack(CapturedOutput output) {
        keycloak.become(State.FAILING);
        TestAccount account = openAccount("1.00");
        String token = keycloak.token(customer, "customer");

        try (var wallet = startWalletWithKeysAt(keycloak.keysUrl())) {
            assertThat(keycloak.requests()).as("startup asks nothing").isZero();
            assertThat(send(HttpRequest.newBuilder(uri(wallet, "/actuator/health")).build()).statusCode()).isEqualTo(200);
            assertUnavailable(read(wallet, account, token));

            keycloak.become(State.UP);
            assertThat(read(wallet, account, token).statusCode()).isEqualTo(200);
        }
        assertThat(output.getAll()).doesNotContain(token, "Using generated security password");
    }

    @Test
    void nobodyListeningIsAlsoUnavailable() {
        try (var wallet = startWalletWithKeysAt("http://127.0.0.1:1/certs")) {
            assertUnavailable(read(wallet, openAccount("1.00"), keycloak.token(customer, "customer")));
        }
    }

    @Test
    void knownKeysStillWorkWhileKeycloakIsDown() {
        TestAccount account = openAccount("1.00");

        try (var wallet = startWalletWithKeysAt(keycloak.keysUrl())) {
            assertThat(read(wallet, account, keycloak.token(customer, "customer")).statusCode()).isEqualTo(200);
            keycloak.become(State.FAILING);
            assertThat(read(wallet, account, keycloak.token(customer, "customer")).statusCode()).isEqualTo(200);
        }
    }

    @Test
    void aHangingKeycloakDoesNotHangTheWallet() throws Exception {
        keycloak.become(State.HANGING);
        TestAccount account = openAccount("1.00");
        String token = keycloak.token(customer, "customer");

        try (var wallet = startWalletWithKeysAt(keycloak.keysUrl())) {
            long start = System.nanoTime();
            Callable<HttpResponse<String>> read = () -> read(wallet, account, token);
            List<HttpResponse<String>> responses = together(Collections.nCopies(20, read));

            assertThat(responses).allSatisfy(KeycloakDownTest::assertUnavailable);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(15));
        }
    }

    /** Without the addresses the tokens could not be checked, so there must be no wallet at all. */
    @ParameterizedTest
    @CsvSource({"'', http://127.0.0.1:1/certs", "' ', http://127.0.0.1:1/certs", "http://issuer, ''", "http://issuer, ' '",
            "'', ''"})
    void doesNotStartWithoutBothAddresses(String issuer, String keys) {
        assertThatThrownBy(() -> startWallet("--" + ISSUER_PROPERTY + "=" + issuer, "--" + KEYS_PROPERTY + "=" + keys).close())
                .hasStackTraceContaining("is required");
    }

    @Test
    void doesNotStartWithoutAnyLoginSetting() {
        assertThatThrownBy(() -> startWallet().close()).hasStackTraceContaining("is required");
    }

    private static ConfigurableApplicationContext startWalletWithKeysAt(String keysUrl) {
        return startWallet("--spring.kafka.bootstrap-servers=127.0.0.1:1", "--" + KEYS_PROPERTY + "=" + keysUrl,
                "--" + ISSUER_PROPERTY + "=" + TestKeycloak.ISSUER);
    }

    private static HttpResponse<String> read(ConfigurableApplicationContext wallet, TestAccount account, String token) {
        return send(as(token, uri(wallet, "/api/accounts/" + account.id())).timeout(Duration.ofSeconds(20)).build());
    }

    private static void assertUnavailable(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(503);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertThat(response.body()).doesNotContain("127.0.0.1", "Connection", "certs", "balance");
    }
}
