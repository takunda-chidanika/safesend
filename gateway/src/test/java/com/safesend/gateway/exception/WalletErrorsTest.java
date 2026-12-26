package com.safesend.gateway.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.gateway.FakeWallet;
import com.safesend.gateway.FakeWallet.Reaction;
import com.safesend.gateway.GatewayTest;
import com.safesend.gateway.RawHttp;
import com.safesend.gateway.RawHttp.Answer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** What the customer sees when the wallet refuses, or does not answer. */
@ExtendWith(OutputCaptureExtension.class)
class WalletErrorsTest extends GatewayTest {

    /** More than Tomcat keeps back, so the gateway has already sent the status when the wallet breaks off. */
    private static final int LARGE = 100_000;

    @ParameterizedTest
    @CsvSource({"400 Bad Request", "401 Unauthorized", "403 Forbidden", "404 Not Found", "409 Conflict",
            "422 Unprocessable Content", "500 Internal Server Error", "503 Service Unavailable"})
    void theWalletsRefusalPassesUnchanged(String status) {
        String problem = "{\"title\":\"From the wallet\",  \"code\":\"INSUFFICIENT_FUNDS\"}";
        WALLET.next(Reaction.send("HTTP/1.1 " + status + "\r\nContent-Type: application/problem+json\r\nContent-Length: "
                + problem.length() + "\r\nWWW-Authenticate: Bearer error=\"invalid_token\"\r\nCache-Control: no-store\r\n"
                + "X-Content-Type-Options: nosniff\r\nDate: Sat, 26 Dec 2026 10:00:00 GMT\r\nX-Custom: one\r\nX-Custom: two\r\n"
                + "Keep-Alive: timeout=20\r\nConnection: keep-alive\r\n\r\n" + problem));

        Answer answer = send(payment());

        assertThat(answer.status()).isEqualTo(Integer.parseInt(status.substring(0, 3)));
        assertThat(answer.body()).isEqualTo(problem);
        assertThat(answer.all("Content-Type")).containsExactly("application/problem+json");
        assertThat(answer.all("WWW-Authenticate")).containsExactly("Bearer error=\"invalid_token\"");
        assertThat(answer.all("Cache-Control")).containsExactly("no-store");
        assertThat(answer.all("X-Content-Type-Options")).containsExactly("nosniff");
        assertThat(answer.all("X-Custom")).containsExactly("one", "two");
        assertThat(answer.all("Date")).hasSize(1);
        assertThat(answer.all("Keep-Alive")).as("belongs to the other connection").doesNotContain("timeout=20");
        assertThat(answer.all("X-Served-By")).containsExactly(INSTANCE);
    }

    @Test
    void aLargeAnswerPassesUnchanged() {
        String body = "x".repeat(LARGE);
        WALLET.next(Reaction.send(FakeWallet.answer("200 OK", body)));

        assertThat(send(request("GET " + ACCOUNT, login(token))).body()).isEqualTo(body);
    }

    @Test
    void nobodyListeningIs503AndNothingWasSent(CapturedOutput output) {
        try (var gateway = startGateway("http://127.0.0.1:1", KEYCLOAK.keysUrl())) {
            assertProblem(send(gateway, payment()), 503);
            assertProblem(send(gateway, request("GET " + ACCOUNT, login(token))), 503);
        }
        assertThat(output.getAll()).contains("ConnectException");
        assertNothingPrivate(output);
    }

    /** Linux ignores new connections when the queue is full, just like a host that does not answer. */
    @Test
    void aWalletThatDoesNotEvenConnectIs503AfterOneSecond() throws IOException {
        var waiting = new ArrayList<SocketChannel>();
        try (var full = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                var gateway = startGateway("http://127.0.0.1:" + full.getLocalPort(), KEYCLOAK.keysUrl())) {
            for (int i = 0; i < 5; i++) {
                SocketChannel caller = SocketChannel.open();
                caller.configureBlocking(false);
                caller.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), full.getLocalPort()));
                waiting.add(caller);
            }
            long start = System.nanoTime();

            assertProblem(send(gateway, payment()), 503);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(900), Duration.ofSeconds(3));
        } finally {
            for (SocketChannel caller : waiting) {
                caller.close();
            }
        }
    }

    @Test
    void givesUpAfterTenSecondsAlsoWhenTheAnswerHasBegun(CapturedOutput output) {
        WALLET.next(WALLET.hang(), caller -> {
            Reaction.send("HTTP/1.1 202 Accepted\r\nContent-Length: 50\r\n\r\n{").to(caller);
            WALLET.hang().to(caller);
        });
        for (int status : new int[] {504, 502}) {
            long start = System.nanoTime();

            assertProblem(send(payment()), status);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofSeconds(9), Duration.ofSeconds(12));
        }
        assertNothingPrivate(output);
    }

    /** The status 200 is already gone, so the only honest sign is a broken connection. */
    @ParameterizedTest
    @ValueSource(strings = {"Content-Length: 200000\r\n\r\n", "Transfer-Encoding: chunked\r\n\r\n30d40\r\n"})
    void anAnswerThatBreaksOffHalfwayDoesNotLookComplete(String framing, CapturedOutput output) {
        WALLET.next(Reaction.sendThenClose("HTTP/1.1 200 OK\r\n" + framing + "x".repeat(LARGE)));

        Answer answer = send(request("GET " + ACCOUNT, login(token)));

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.complete()).isFalse();
        assertNothingPrivate(output);
    }

    @Test
    void keepsAnIdleConnectionLongerThanNginxDoes() throws InterruptedException {
        try (var nginx = new RawHttp(port(GATEWAY))) {
            assertThat(nginx.send(request("GET /actuator/health")).status()).isEqualTo(200);
            Thread.sleep(Duration.ofSeconds(31));
            assertThat(nginx.send(request("GET /actuator/health")).status()).isEqualTo(200);
        }
    }

    /** Tomcat repeats a line that it cannot read in its log, unless it is told not to. */
    @Test
    void aBrokenRequestIsNotRepeatedInTheLog(CapturedOutput output) {
        String account = ACCOUNT.substring(ACCOUNT.lastIndexOf('/') + 1);
        send(request("GET " + ACCOUNT + "?token=" + token + "|{}", login(token)));
        send(request("GET " + ACCOUNT + "?%zz=" + token + "&=&%", login(token)));
        send(request("GET /unknown/" + account, login(token), "Bad Header " + token));
        send(request("GET /api//" + account, login(token)));
        send(request("GET /api/%61ccounts/" + account, login(token)));
        send(post("/api/transfers", "%zz=" + token + "&%", login(token), "Content-Type: application/x-www-form-urlencoded"));

        assertNothingPrivate(output);
    }

    private void assertNothingPrivate(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(token, token.substring(token.lastIndexOf('.')), customer.toString(),
                "11111111-1111", "Idempotency-Key:", "senderAccountId");
    }
}
