package com.safesend.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.safesend.gateway.FakeWallet;
import com.safesend.gateway.FakeWallet.Reaction;
import com.safesend.gateway.FakeWallet.Received;
import com.safesend.gateway.GatewayTest;
import com.safesend.gateway.RawHttp.Answer;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The most important rule: a payment that may have reached the wallet is never sent again by the gateway. */
class NeverTwiceTest extends GatewayTest {

    /** Long enough for a client that tries again at once, on another thread. */
    private static final Duration TIME_FOR_ANOTHER_TRY = Duration.ofMillis(700);

    enum Failure {
        CLOSES(502, () -> Reaction.sendThenClose("")),
        RESETS(502, Reaction::reset),
        CLOSES_IN_THE_FIRST_LINE(502, () -> Reaction.sendThenClose("HTTP/1.1 20")),
        CLOSES_IN_THE_HEADERS(502, () -> Reaction.sendThenClose("HTTP/1.1 202 Accepted\r\nContent-Le")),
        CLOSES_IN_THE_BODY(502, () -> Reaction.sendThenClose("HTTP/1.1 202 Accepted\r\nContent-Length: 50\r\n\r\n{\"sta")),
        CLOSES_IN_A_CHUNK(502, () -> Reaction.sendThenClose(
                "HTTP/1.1 202 Accepted\r\nTransfer-Encoding: chunked\r\n\r\n32\r\n{\"sta")),
        ANSWERS_NONSENSE(502, () -> Reaction.sendThenClose("nonsense\r\n\r\n")),
        HANGS(504, WALLET::hang),
        ANSWERS_503(503, () -> Reaction.send(FakeWallet.answer("503 Service Unavailable", "{}", "Retry-After: 0"))),
        ANSWERS_408(408, () -> Reaction.sendThenClose(
                FakeWallet.answer("408 Request Timeout", "{}", "Connection: close"))),
        ANSWERS_425(425, () -> Reaction.send(FakeWallet.answer("425 Too Early", "{}"))),
        ANSWERS_401(401, () -> Reaction.send(FakeWallet.answer("401 Unauthorized", "{}", "WWW-Authenticate: Bearer"))),
        REDIRECTS(307, () -> Reaction.send(
                FakeWallet.answer("307 Temporary Redirect", "{}", "Location: " + WALLET.url() + "/api/transfers")));

        private final int status;
        private final Supplier<Reaction> reaction;

        Failure(int status, Supplier<Reaction> reaction) {
            this.status = status;
            this.reaction = reaction;
        }
    }

    @ParameterizedTest
    @EnumSource(Failure.class)
    void aPaymentArrivesOnceOnAFreshConnection(Failure failure) throws InterruptedException {
        int used = endTheKeptConnection();
        service().next(failure.reaction.get());

        Answer answer = send(change());

        Thread.sleep(TIME_FOR_ANOTHER_TRY);
        assertThat(service().arrived()).as("payments that arrived").isEqualTo(1);
        assertThat(answer.status()).as(answer.body()).isEqualTo(failure.status);
        assertThat(service().received().getFirst().connection()).as("a fresh connection").isNotEqualTo(used);
        assertAdvice(answer);
    }

    /** A client that repeats payments does it in exactly this case. */
    @ParameterizedTest
    @EnumSource(Failure.class)
    void aPaymentArrivesOnceOnAReusedConnection(Failure failure) throws InterruptedException {
        service().next(Reaction.send(FakeWallet.ACCEPTED), failure.reaction.get());
        assertThat(send(change()).status()).isEqualTo(202);

        Answer answer = send(change());

        Thread.sleep(TIME_FOR_ANOTHER_TRY);
        assertThat(service().arrived()).as("the first payment and one more").isEqualTo(2);
        assertThat(answer.status()).as(answer.body()).isEqualTo(failure.status);
        List<Received> received = service().received();
        assertThat(received.get(1).connection()).as("the same connection").isEqualTo(received.get(0).connection());
        assertAdvice(answer);
    }

    /** The wallet restarts between two payments. Nothing was sent on the dead connection, so the next one gets a new one. */
    @Test
    void aPaymentAfterTheWalletClosedAnIdleConnectionArrivesOnce() throws InterruptedException {
        service().next(caller -> {
            Reaction.send(FakeWallet.ACCEPTED).to(caller);
            caller.close();
        });
        assertThat(send(change()).status()).isEqualTo(202);
        Thread.sleep(200);

        assertThat(send(change()).status()).isEqualTo(202);
        assertThat(service().received()).extracting(Received::connection).doesNotHaveDuplicates().hasSize(2);
    }

    /** What Java's client does, and cannot be told not to do. Reading twice is harmless. */
    @Test
    void onlyAReadIsSentAgainAndAtMostOnce() {
        service().next(Reaction.sendThenClose(""), Reaction.sendThenClose(""), Reaction.sendThenClose(""));

        assertThat(send(request("GET " + read(), login(token))).status()).isEqualTo(502);
        assertThat(service().arrived()).isEqualTo(2);
    }

    /**
     * The wallet closes an idle connection after 20 seconds. A payment sent at that moment would be lost. Java looks for
     * old connections every 3 seconds at the latest, so one that may be idle for 10 is gone after 13.
     */
    @Test
    void closesAnIdleConnectionLongBeforeTheWalletDoes() {
        send(change());
        int kept = service().received().getFirst().connection();
        assertThat(service().ended()).doesNotContain(kept);

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(service().ended()).contains(kept));

        assertThat(send(change()).status()).isEqualTo(202);
        assertThat(service().received().get(1).connection()).isNotEqualTo(kept);
    }

    /** {@link ResolveNeverTwiceTest} runs the same tests for the case service. */
    FakeWallet service() {
        return WALLET;
    }

    String change() {
        return payment();
    }

    String read() {
        return ACCOUNT;
    }

    String[] advice() {
        return new String[] {"unknown", "same Idempotency-Key"};
    }

    /** Requests run one at a time, so there is at most one idle connection. This uses it up. */
    private int endTheKeptConnection() throws InterruptedException {
        service().next(Reaction.sendThenClose(FakeWallet.answer("202 Accepted", "{}", "Connection: close")));
        send(change());
        Thread.sleep(100);
        int used = service().received().getFirst().connection();
        service().forget();
        return used;
    }

    private void assertAdvice(Answer answer) {
        if (answer.status() == 502 || answer.status() == 504) {
            assertProblem(answer, answer.status());
            assertThat(json(answer).get("detail").asString()).contains(advice());
        }
    }
}
