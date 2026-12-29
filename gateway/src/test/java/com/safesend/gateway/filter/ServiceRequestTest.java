package com.safesend.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.gateway.FakeWallet;
import com.safesend.gateway.FakeWallet.Reaction;
import com.safesend.gateway.FakeWallet.Received;
import com.safesend.gateway.GatewayTest;
import com.safesend.gateway.RawHttp;
import com.safesend.gateway.RawHttp.Answer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What of a request reaches the wallet, the case service or the fraud service. */
class ServiceRequestTest extends GatewayTest {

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

    @ParameterizedTest
    @ValueSource(strings = {ACCOUNTS, TRANSFERS})
    void theListsOfACustomerArriveWithoutAQueryOrAnythingElseFromTheCaller(String list) {
        send(request("GET " + list + "?userId=1&limit=1000&status=OPEN&x=%20", login(token), "Accept: application/json",
                "API-Version: 1", "X-Forwarded-For: 1.2.3.4", "X-User-Id: admin", "Cookie: session=1"));

        Received received = onlyRequest();
        assertThat(received.requestLine()).isEqualTo("GET " + list + " HTTP/1.1");
        assertThat(received.headers()).extracting(header -> header.split(":")[0].toLowerCase())
                .contains("host", "user-agent", "authorization", "accept", "api-version")
                .isSubsetOf("host", "user-agent", "authorization", "accept", "api-version", "content-length");
        assertThat(received.all("Authorization")).containsExactly("Bearer " + token);
        assertThat(received.all("Accept")).containsExactly("application/json");
        assertThat(received.all("API-Version")).containsExactly("1");
        assertThat(received.text()).isEmpty();
    }

    /** The case service has no use for the key, and nothing from the caller goes further than needed. */
    @Test
    void theCaseServiceGetsTheSameWithoutTheIdempotencyKey() {
        send(post(CASE + "/resolve?status=OPEN&note=secret", DECISION, login(token), "Content-Type: application/json",
                "Accept: application/json", "API-Version: 1", "Idempotency-Key: key", "X-Forwarded-For: 1.2.3.4",
                "X-User-Id: admin", "Cookie: session=1"));

        Received received = onlyRequest(CASE_SERVICE);
        assertThat(received.requestLine()).isEqualTo("POST " + CASE + "/resolve HTTP/1.1");
        assertThat(received.headers()).extracting(header -> header.split(":")[0].toLowerCase()).containsExactlyInAnyOrder(
                "content-length", "host", "user-agent", "authorization", "content-type", "accept", "api-version");
        assertThat(received.all("Authorization")).containsExactly("Bearer " + token);
        assertThat(received.all("API-Version")).containsExactly("1");
        assertThat("http://" + received.all("Host").getFirst()).isEqualTo(CASE_SERVICE.url());
        assertThat(received.text()).isEqualTo(DECISION);
    }

    /** The status belongs to the list of cases only. */
    @Test
    void theSetAsideEventsArriveWithoutAQueryOrAnythingElseFromTheCaller() {
        String[] headers = {login(token), "Accept: application/json", "API-Version: 1", "Idempotency-Key: key",
                "X-Forwarded-For: 1.2.3.4", "X-User-Id: admin", "Cookie: session=1"};
        send(request("GET " + SET_ASIDE + "?status=OPEN&limit=1&x=%20", headers));
        send(post(REPLAY + "?status=OPEN&force=true", "", headers));

        assertThat(CASE_SERVICE.received()).extracting(Received::requestLine)
                .containsExactly("GET " + SET_ASIDE + " HTTP/1.1", "POST " + REPLAY + " HTTP/1.1");
        assertThat(CASE_SERVICE.received()).allSatisfy(received -> {
            assertThat(received.headers()).extracting(header -> header.split(":")[0].toLowerCase())
                    .contains("host", "user-agent", "authorization", "accept", "api-version")
                    .isSubsetOf("host", "user-agent", "authorization", "accept", "api-version", "content-length");
            assertThat(received.all("Authorization")).containsExactly("Bearer " + token);
            assertThat(received.all("API-Version")).containsExactly("1");
            assertThat(received.text()).isEmpty();
        });
    }

    @Test
    void aReplayWithABodyThatIsTooLargeIsRefused() {
        assertProblem(send(post(REPLAY, "x".repeat(LIMIT + 1), login(token))), 413);
        assertThat(CASE_SERVICE.arrived()).isZero();
    }

    /** The comparison has no parameters and no body, so nothing but the token, version and format goes further. */
    @Test
    void theComparisonArrivesWithoutAQueryABodyOrAnythingElseFromTheCaller() {
        Answer answer = send(request("GET " + COMPARISON + "?status=OPEN&limit=1&access_token=secret&x=%20", login(token),
                "Accept: application/json", "API-Version: 1", "Content-Type: application/json", "Idempotency-Key: key",
                "X-Forwarded-For: 1.2.3.4", "X-User-Id: admin", "Cookie: session=1", "Content-Length: 7") + "{\"a\":1}");

        assertThat(answer.status()).isEqualTo(202);
        assertOnlyTheComparison();
    }

    @Test
    void aBodyInPiecesIsLeftOutOfTheComparisonToo() {
        send(request("GET " + COMPARISON, login(token), "Accept: application/json", "API-Version: 1",
                "Transfer-Encoding: chunked") + "7\r\n{\"a\":1}\r\n0\r\n\r\n");

        assertOnlyTheComparison();
    }

    private void assertOnlyTheComparison() {
        Received received = onlyRequest(FRAUD);
        assertThat(received.requestLine()).isEqualTo("GET /api/fraud/comparison HTTP/1.1");
        assertThat(received.headers()).extracting(header -> header.split(":")[0].toLowerCase())
                .contains("host", "user-agent", "authorization", "accept", "api-version")
                .isSubsetOf("host", "user-agent", "authorization", "accept", "api-version", "content-length");
        assertThat(received.all("Authorization")).containsExactly("Bearer " + token);
        assertThat(received.all("Accept")).containsExactly("application/json");
        assertThat(received.all("API-Version")).containsExactly("1");
        assertThat("http://" + received.all("Host").getFirst()).isEqualTo(FRAUD.url());
        assertThat(received.text()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"status=OPEN", "status=OPEN&limit=5", "access_token=x&status=OPEN&", "status=OPEN&Status=x"})
    void theListGetsOneKnownStatusAndNoOtherParameter(String query) {
        assertThat(send(request("GET " + CASES + "?" + query, login(token))).status()).isEqualTo(202);

        assertThat(onlyRequest(CASE_SERVICE).requestLine()).isEqualTo("GET /api/cases?status=OPEN HTTP/1.1");
    }

    /**
     * The case service then answers 400 for the missing status. If the gateway did that itself, a customer who tries
     * this would be missing from the audit log.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "?", "?status", "?status=", "?status=open", "?status=APPROVED", "?status=1000000001",
            "?status=OPEN,OPEN", "?status=OPEN+", "?status=OPEN=", "?status=OPEN&status=OPEN", "?status=OPEN&status=REJECTED",
            "?status=REJECTED&status=OPEN", "?status=OPEN&status", "?status=%4FPEN", "?st%61tus=OPEN",
            "?status=OPEN&st%61tus=REJECTED", "?status=OPEN%26x=1", "?status=OPEN%0d%0aX:1", "?status=OPEN%00",
            "?status=%zz", "?status=%", "?Status=OPEN", "?status=OPEN;status=OPEN", "?x?status=OPEN"})
    void anyOtherStatusIsLeftOutAndTheCaseServiceRefuses(String query) {
        CASE_SERVICE.next(Reaction.send(FakeWallet.answer("400 Bad Request", "{\"detail\":\"from the case service\"}")));

        Answer answer = send(request("GET " + CASES + query, login(token)));

        assertThat(onlyRequest(CASE_SERVICE).requestLine()).isEqualTo("GET /api/cases HTTP/1.1");
        assertThat(answer.status()).isEqualTo(400);
        assertThat(answer.body()).isEqualTo("{\"detail\":\"from the case service\"}");
    }

    /** Tomcat refuses these characters before anybody looks at the token, here and in the case service. */
    @ParameterizedTest
    @ValueSource(strings = {"?status[]=OPEN", "?status=OPEN|x", "?status=\"OPEN\"", "?status=<OPEN>"})
    void aCharacterThatIsNotAllowedInAnAddressIsRefusedAtOnce(String query) {
        assertThat(send(request("GET " + CASES + query, login(token))).status()).isEqualTo(400);
        assertThat(CASE_SERVICE.arrived()).isZero();
    }

    @Test
    void aStatusIsPassedOnOnlyForTheList() {
        send(request("GET " + CASE + "?status=OPEN", login(token)));
        send(request("GET " + ACCOUNT + "?status=OPEN", login(token)));

        assertThat(onlyRequest(CASE_SERVICE).requestLine()).isEqualTo("GET " + CASE + " HTTP/1.1");
        assertThat(onlyRequest().requestLine()).isEqualTo("GET " + ACCOUNT + " HTTP/1.1");
    }

    @Test
    void aStatusInTheBodyOfAReadIsNotTheStatus() {
        send(request("GET " + CASES, login(token), "Content-Type: application/x-www-form-urlencoded",
                "Content-Length: 11") + "status=OPEN");

        assertThat(onlyRequest(CASE_SERVICE).requestLine()).isEqualTo("GET /api/cases HTTP/1.1");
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
        return onlyRequest(WALLET);
    }

    private static Received onlyRequest(FakeWallet service) {
        List<Received> received = service.received();
        assertThat(received).hasSize(1);
        return received.getFirst();
    }
}
