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
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** What an analyst sees when the case service refuses, or does not answer. */
@ExtendWith(OutputCaptureExtension.class)
class CaseErrorsTest extends GatewayTest {

    @ParameterizedTest
    @CsvSource({"400 Bad Request", "403 Forbidden", "404 Not Found", "409 Conflict", "500 Internal Server Error",
            "503 Service Unavailable"})
    void theRefusalOfTheCaseServicePassesUnchanged(String status) {
        String problem = "{\"title\":\"From the case service\",  \"code\":\"ALREADY_RESOLVED\"}";
        CASE_SERVICE.next(Reaction.send(FakeWallet.answer(status, problem)));

        Answer answer = send(decision());

        assertThat(answer.status()).isEqualTo(Integer.parseInt(status.substring(0, 3)));
        assertThat(answer.body()).isEqualTo(problem);
    }

    @Test
    void nobodyListeningIs503AndSaysNothingAboutPayments(CapturedOutput output) {
        try (var gateway = startGateway(WALLET.url(), "http://127.0.0.1:1", KEYCLOAK.keysUrl())) {
            for (String call : everyCall()) {
                Answer answer = send(gateway, call);

                assertProblem(answer, 503);
                assertThat(detail(answer)).contains("Nothing was sent");
                assertNotAboutPayments(answer.body());
            }
        }
        assertNothingPrivate(output);
    }

    /** The case service recognises a repeated decision, so the analyst can safely try again. */
    @Test
    void anUnknownResultSaysThatTheSameDecisionCanBeSentAgain(CapturedOutput output) {
        for (String call : everyCall()) {
            // Java's client sends a read once more.
            CASE_SERVICE.next(Reaction.reset(), Reaction.reset());
            Answer answer = send(call);
            CASE_SERVICE.forget();

            assertProblem(answer, 502);
            assertThat(detail(answer)).contains("unknown", "safe to send", "same decision", "same note");
            assertNotAboutPayments(answer.body());
        }
        assertNothingPrivate(output);
    }

    @Test
    void theGatewaysOwnFailureSaysItToo(CapturedOutput output) throws Exception {
        ProblemDetail problem = new ApiErrorHandler().unexpected(new IllegalStateException(NOTE),
                new MockHttpServletRequest("POST", CASE + "/resolve"), new MockHttpServletResponse());

        assertThat(problem.getStatus()).isEqualTo(500);
        assertThat(problem.getDetail()).contains("safe to send", "same decision");
        assertNotAboutPayments(problem.getDetail());
        assertNothingPrivate(output);
    }

    @Test
    void aNoteThatTheGatewayRefusesIsNotRepeated(CapturedOutput output) {
        Answer tooLarge = send(post(CASE + "/resolve", NOTE.repeat(1_000), login(token)));
        Answer broken = send(request("POST " + CASE + "/resolve", login(token), "Transfer-Encoding: chunked")
                + "1b\r\n" + NOTE + "\r\nnot a length\r\n");

        assertProblem(tooLarge, 413);
        assertThat(broken.status()).isEqualTo(400);
        assertThat(CASE_SERVICE.arrived()).isZero();
        assertThat(tooLarge.body() + broken.body()).doesNotContain(NOTE);
        assertNotAboutPayments(tooLarge.body() + broken.body());
        assertNothingPrivate(output);
    }

    private List<String> everyCall() {
        return List.of(request("GET " + CASES + "?status=OPEN", login(token)), request("GET " + CASE, login(token)),
                decision());
    }

    private static String detail(Answer answer) {
        return json(answer).get("detail").asString();
    }

    private static void assertNotAboutPayments(String text) {
        assertThat(text).doesNotContainIgnoringCase("payment").doesNotContainIgnoringCase("idempotency")
                .doesNotContain(NOTE);
    }

    private void assertNothingPrivate(CapturedOutput output) {
        assertThat(output.getAll()).containsAnyOf("answered with", "Request failed")
                .doesNotContain(NOTE, token, customer.toString(), "44444444-4444");
    }
}
