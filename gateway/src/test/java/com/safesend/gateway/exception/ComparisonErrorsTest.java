package com.safesend.gateway.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.gateway.FakeWallet;
import com.safesend.gateway.FakeWallet.Reaction;
import com.safesend.gateway.GatewayTest;
import com.safesend.gateway.RawHttp.Answer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** What an analyst sees when the fraud service refuses, or does not answer. */
@ExtendWith(OutputCaptureExtension.class)
class ComparisonErrorsTest extends GatewayTest {

    @ParameterizedTest
    @ValueSource(strings = {"401 Unauthorized", "403 Forbidden", "404 Not Found", "500 Internal Server Error",
            "503 Service Unavailable"})
    void theRefusalOfTheFraudServicePassesUnchanged(String status) {
        String problem = "{\"title\":\"From the fraud service\",  \"status\":0}";
        FRAUD.next(Reaction.send(FakeWallet.answer(status, problem)));

        Answer answer = send(comparison());

        assertThat(answer.status()).isEqualTo(Integer.parseInt(status.substring(0, 3)));
        assertThat(answer.body()).isEqualTo(problem);
    }

    @Test
    void nobodyListeningIs503(CapturedOutput output) {
        try (var gateway = startGateway(WALLET.url(), CASE_SERVICE.url(), "http://127.0.0.1:1", KEYCLOAK.keysUrl())) {
            Answer answer = send(gateway, comparison());

            assertProblem(answer, 503);
            assertThat(detail(answer)).contains("Nothing was sent", "try again later");
            assertOnlyAboutReading(detail(answer));
        }
        assertNothingPrivate(output);
    }

    @Test
    void aBrokenConnectionIs502AfterAtMostTwoTries(CapturedOutput output) {
        // Java's client sends a read once more.
        FRAUD.next(Reaction.reset(), Reaction.reset(), Reaction.reset());

        Answer answer = send(comparison());

        assertProblem(answer, 502);
        assertThat(FRAUD.arrived()).isEqualTo(2);
        assertThat(detail(answer)).contains("changes nothing", "try again");
        assertOnlyAboutReading(detail(answer));
        assertNothingPrivate(output);
    }

    @Test
    void anAnswerThatBreaksOffIs502() {
        FRAUD.next(Reaction.sendThenClose("HTTP/1.1 200 OK\r\nContent-Length: 50\r\n\r\n{\"mode"));

        Answer answer = send(comparison());

        assertProblem(answer, 502);
        assertOnlyAboutReading(detail(answer));
    }

    @Test
    void noAnswerIs504AndIsNotAskedAgain(CapturedOutput output) {
        FRAUD.next(FRAUD.hang());

        Answer answer = send(comparison());

        assertProblem(answer, 504);
        assertThat(FRAUD.arrived()).isEqualTo(1);
        assertOnlyAboutReading(detail(answer));
        assertNothingPrivate(output);
    }

    @Test
    void theGatewaysOwnFailureIsOnlyAboutReadingToo() throws Exception {
        var problem = new ApiErrorHandler().unexpected(new IllegalStateException("private"),
                new MockHttpServletRequest("GET", COMPARISON), new MockHttpServletResponse());

        assertThat(problem.getStatus()).isEqualTo(500);
        assertOnlyAboutReading(problem.getDetail());
    }

    private static String detail(Answer answer) {
        return json(answer).get("detail").asString();
    }

    /** Advice about a payment or a decision would be wrong here, because nothing can have been booked or decided. */
    private static void assertOnlyAboutReading(String text) {
        assertThat(text).doesNotContainIgnoringCase("payment").doesNotContainIgnoringCase("idempotency")
                .doesNotContainIgnoringCase("decision").doesNotContain("result is unknown", "private");
    }

    private void assertNothingPrivate(CapturedOutput output) {
        assertThat(output.getAll()).contains("answered with").doesNotContain(token, customer.toString());
    }
}
