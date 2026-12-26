package com.safesend.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.gateway.FakeWallet.Received;
import com.safesend.gateway.GatewayTest;
import com.safesend.gateway.RawHttp;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What of a request reaches the wallet. */
class WalletRequestTest extends GatewayTest {

    private static final int LIMIT = 16 * 1024;

    @Test
    void theTokenKeyVersionTypeAndBodyArriveUnchanged() {
        assertThat(send(post("/api/transfers", PAYMENT, login(token), "Idempotency-Key: Key_-1", "API-Version: 1",
                "Content-Type: application/json", "Accept: application/json, */*;q=0.1")).status()).isEqualTo(202);

        Received received = onlyRequest();
        assertThat(received.all("Authorization")).containsExactly("Bearer " + token);
        assertThat(received.all("Idempotency-Key")).containsExactly("Key_-1");
        assertThat(received.all("API-Version")).containsExactly("1");
        assertThat(received.all("Content-Type")).containsExactly("application/json");
        assertThat(received.all("Accept")).containsExactly("application/json, */*;q=0.1");
        assertThat(received.text()).isEqualTo(PAYMENT);
    }

    /** Spring reads forms and uploads by itself, which would leave the wallet an empty body. */
    @ParameterizedTest
    @ValueSource(strings = {"application/x-www-form-urlencoded", "multipart/form-data; boundary=x", "text/plain",
            "application/json;charset=ISO-8859-1", "application/JSON ; charset=\"utf-8\"", "not a type"})
    void theWalletDecidesAboutAnyOtherType(String type) {
        String body = "a=1&b=%20&a=2\r\n--x\r\n";
        send(post("/api/transfers", body, login(token), "Content-Type: " + type));

        assertThat(onlyRequest().all("Content-Type")).containsExactly(type);
        assertThat(onlyRequest().text()).isEqualTo(body);
    }

    @Test
    void aRepeatedKeyArrivesAsItWasSentSoThatTheWalletRefusesIt() {
        send(post("/api/transfers", PAYMENT, login(token), "Idempotency-Key: one", "Idempotency-Key: two"));

        assertThat(onlyRequest().all("Idempotency-Key")).containsExactly("one", "two");
    }

    @Test
    void nothingElseFromTheCallerArrives() {
        send(post("/api/transfers?access_token=secret&amount=1", PAYMENT, login(token), "Content-Type: application/json",
                "Forwarded: for=1.2.3.4;host=evil", "X-Forwarded-For: 1.2.3.4", "X-Forwarded-Host: evil",
                "X-Forwarded-Proto: https", "X-Forwarded-Port: 1", "X-Forwarded-Prefix: /evil", "X-Forwarded-User: admin",
                "X-Real-IP: 1.2.3.4", "Via: 1.1 evil", "X-User-Id: admin", "Cookie: session=1", "X-Original-URL: /evil",
                "Connection: keep-alive, X-Secret", "X-Secret: 1", "Keep-Alive: timeout=1", "TE: trailers", "Trailer: X",
                "Proxy-Authorization: Basic eA==", "Proxy-Connection: close", "Upgrade: websocket", "Expect: 100-continue"));

        Received received = onlyRequest();
        assertThat(received.requestLine()).isEqualTo("POST /api/transfers HTTP/1.1");
        assertThat(received.headers()).extracting(header -> header.split(":")[0].toLowerCase()).containsExactlyInAnyOrder(
                "content-length", "host", "user-agent", "authorization", "content-type");
        assertThat("http://" + received.all("Host").getFirst()).isEqualTo(WALLET.url());
        assertThat(received.all("User-Agent").getFirst()).startsWith("Java-http-client/");
        assertThat(received.text()).isEqualTo(PAYMENT);
    }

    @Test
    void aFakedHostDoesNotChangeWhereTheRequestGoes() {
        send(request("GET " + ACCOUNT, login(token)).replace("localhost:8080", "evil.host:99"));

        assertThat("http://" + onlyRequest().all("Host").getFirst()).isEqualTo(WALLET.url());
    }

    @Test
    void aBodyOf16KilobytesArrivesWhole() {
        String body = "x".repeat(LIMIT);

        assertThat(send(post("/api/transfers", body, login(token))).status()).isEqualTo(202);
        assertThat(onlyRequest().text()).isEqualTo(body);
    }

    @Test
    void aLargerBodyIsRefusedWithOrWithoutAnAnnouncedLength() {
        String body = "x".repeat(LIMIT + 1);

        assertProblem(send(post("/api/transfers", body, login(token))), 413);
        assertProblem(send(chunked(Integer.toHexString(body.length()) + "\r\n" + body + "\r\n0\r\n\r\n")), 413);
        assertThat(WALLET.arrived()).isZero();
    }

    @Test
    void aBodyInPiecesArrivesWhole() {
        send(chunked("5\r\n{\"a\":\r\n2\r\n1}\r\n0\r\n\r\n"));

        assertThat(onlyRequest().text()).isEqualTo("{\"a\":1}");
        assertThat(onlyRequest().all("Content-Length")).containsExactly("7");
    }

    /** Half a payment must never reach the wallet. */
    @Test
    void aBodyThatIsNotCompleteNeverArrives() {
        assertThat(send(chunked("5\r\n{\"a\":\r\nnot a length\r\n")).status()).isEqualTo(400);
        try (var http = new RawHttp(port(GATEWAY))) {
            http.write(payment().substring(0, payment().length() - 20));
        }
        assertThat(WALLET.arrived()).isZero();
    }

    private String chunked(String body) {
        return request("POST /api/transfers", login(token), "Transfer-Encoding: chunked") + body;
    }

    private static Received onlyRequest() {
        List<Received> received = WALLET.received();
        assertThat(received).hasSize(1);
        return received.getFirst();
    }
}
