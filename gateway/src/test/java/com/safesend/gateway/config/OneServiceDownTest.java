package com.safesend.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.safesend.gateway.FakeWallet;
import com.safesend.gateway.GatewayTest;
import com.safesend.gateway.RawHttp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Analysts must be able to work while the wallet is down, and customers must be able to pay without the case service
 * and the fraud service.
 */
class OneServiceDownTest extends GatewayTest {

    /** More than the 200 threads that Tomcat has by default, because one waiting call would hold one thread. */
    private static final int WAITING_CALLS = 250;
    /** Few enough for the queue of new connections of the fake. */
    private static final int AT_ONCE = 25;

    @Test
    void paymentsWorkWhileTheCaseServiceHangs() {
        assertStillAnswers(CASE_SERVICE, decision(), WALLET, payment());
    }

    @Test
    void decisionsWorkWhileTheWalletHangs() {
        assertStillAnswers(WALLET, payment(), CASE_SERVICE, decision());
    }

    @Test
    void paymentsWorkWhileNobodyListensAtTheCaseService() {
        try (var gateway = startGateway(WALLET.url(), "http://127.0.0.1:1", KEYCLOAK.keysUrl())) {
            assertProblem(send(gateway, decision()), 503);
            assertThat(send(gateway, payment()).status()).isEqualTo(202);
        }
    }

    @Test
    void decisionsWorkWhileNobodyListensAtTheWallet() {
        try (var gateway = startGateway("http://127.0.0.1:1", KEYCLOAK.keysUrl())) {
            assertProblem(send(gateway, payment()), 503);
            assertThat(send(gateway, decision()).status()).isEqualTo(202);
        }
    }

    /** The wallet keeps the payment until fraud is back, so the gateway must not stand in the way. */
    @Test
    void paymentsWorkWhileTheFraudServiceHangs() {
        assertStillAnswers(FRAUD, comparison(), WALLET, payment());
    }

    @Test
    void everythingElseWorksWhileNobodyListensAtTheFraudService() {
        try (var gateway = startGateway(WALLET.url(), CASE_SERVICE.url(), "http://127.0.0.1:1", KEYCLOAK.keysUrl())) {
            assertProblem(send(gateway, comparison()), 503);
            assertThat(send(gateway, payment()).status()).isEqualTo(202);
            assertThat(send(gateway, decision()).status()).isEqualTo(202);
        }
    }

    private static void assertStillAnswers(FakeWallet hanging, String waiting, FakeWallet healthy, String call) {
        List<RawHttp> callers = new ArrayList<>();
        try {
            while (callers.size() < WAITING_CALLS) {
                for (int i = 0; i < AT_ONCE; i++) {
                    hanging.next(hanging.hang());
                    var caller = new RawHttp(port(GATEWAY));
                    callers.add(caller);
                    caller.write(waiting);
                }
                await().atMost(Duration.ofSeconds(3)).untilAsserted(
                        () -> assertThat(hanging.arrived()).as("calls that wait").isEqualTo(callers.size()));
            }
            long start = System.nanoTime();

            assertThat(send(call).status()).isEqualTo(202);

            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
            assertThat(healthy.arrived()).isEqualTo(1);
            callers.forEach(caller -> assertProblem(caller.read(), 504));
            assertThat(hanging.arrived()).as("none was sent again").isEqualTo(WAITING_CALLS);
        } finally {
            callers.forEach(RawHttp::close);
        }
    }
}
