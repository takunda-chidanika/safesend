package com.safesend.gateway.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.gateway.FakeWallet;
import com.safesend.gateway.FakeWallet.Reaction;
import com.safesend.gateway.GatewayTest;
import com.safesend.gateway.RawHttp.Answer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** What an analyst sees on the page with set-aside events when the case service refuses, or does not answer. */
@ExtendWith(OutputCaptureExtension.class)
class SetAsideErrorsTest extends GatewayTest {

    @ParameterizedTest
    @ValueSource(strings = {"400 Bad Request", "403 Forbidden", "404 Not Found", "500 Internal Server Error",
            "503 Service Unavailable"})
    void theRefusalOfTheCaseServicePassesUnchanged(String status) {
        String problem = "{\"title\":\"From the case service\",  \"status\":0}";
        for (String call : List.of(list(), replay())) {
            CASE_SERVICE.next(Reaction.send(FakeWallet.answer(status, problem)));

            Answer answer = send(call);

            assertThat(answer.status()).isEqualTo(Integer.parseInt(status.substring(0, 3)));
            assertThat(answer.body()).isEqualTo(problem);
        }
    }

    @Test
    void nobodyListeningIs503(CapturedOutput output) {
        try (var gateway = startGateway(WALLET.url(), "http://127.0.0.1:1", KEYCLOAK.keysUrl())) {
            for (String call : List.of(list(), replay())) {
                Answer answer = send(gateway, call);

                assertProblem(answer, 503);
                assertThat(detail(answer)).contains("Nothing was sent", "try again later");
                assertOnlyAboutEvents(detail(answer));
            }
        }
        assertNothingPrivate(output);
    }

    @Test
    void aBrokenConnectionIs502(CapturedOutput output) {
        // Java's client sends a read once more.
        CASE_SERVICE.next(Reaction.reset(), Reaction.reset());
        assertAboutReading(send(list()), 502);
        CASE_SERVICE.forget();

        CASE_SERVICE.next(Reaction.reset());
        assertAboutReplaying(send(replay()), 502);
        assertThat(CASE_SERVICE.arrived()).isEqualTo(1);
        assertNothingPrivate(output);
    }

    @Test
    void noAnswerIs504AndIsNotAskedAgain(CapturedOutput output) {
        CASE_SERVICE.next(CASE_SERVICE.hang(), CASE_SERVICE.hang());

        assertAboutReading(send(list()), 504);
        assertAboutReplaying(send(replay()), 504);
        assertThat(CASE_SERVICE.arrived()).isEqualTo(2);
        assertNothingPrivate(output);
    }

    @Test
    void theGatewaysOwnFailureSaysItToo() throws Exception {
        var problem = new ApiErrorHandler().unexpected(new IllegalStateException("private"),
                new MockHttpServletRequest("POST", REPLAY), new MockHttpServletResponse());

        assertThat(problem.getStatus()).isEqualTo(500);
        assertThat(problem.getDetail()).contains("safe to click again");
        assertOnlyAboutEvents(problem.getDetail());
    }

    private String list() {
        return request("GET " + SET_ASIDE, login(token));
    }

    private static void assertAboutReading(Answer answer, int status) {
        assertProblem(answer, status);
        assertThat(detail(answer)).contains("changes nothing", "try again").doesNotContain("result is unknown", "click");
        assertOnlyAboutEvents(detail(answer));
    }

    private static void assertAboutReplaying(Answer answer, int status) {
        assertProblem(answer, status);
        assertThat(detail(answer)).contains("result is unknown", "safe to click again", "second click does nothing more");
        assertOnlyAboutEvents(detail(answer));
    }

    private static String detail(Answer answer) {
        return json(answer).get("detail").asString();
    }

    /** Advice about a payment, a decision or the comparison would be wrong here. */
    private static void assertOnlyAboutEvents(String text) {
        assertThat(text).doesNotContainIgnoringCase("payment").doesNotContainIgnoringCase("idempotency")
                .doesNotContainIgnoringCase("decision").doesNotContain("comparison", "private");
    }

    private void assertNothingPrivate(CapturedOutput output) {
        assertThat(output.getAll()).contains("answered with")
                .doesNotContain(token, customer.toString(), "55555555-5555");
    }
}
