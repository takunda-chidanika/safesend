package com.safesend.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.gateway.FakeWallet;
import com.safesend.gateway.FakeWallet.Reaction;
import com.safesend.gateway.FakeWallet.Received;
import com.safesend.gateway.GatewayTest;
import com.safesend.gateway.RawHttp.Answer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GatewayRoutesTest extends GatewayTest {

    @Test
    void passesOnTheFiveCallsForCustomersToTheWalletAndNamesTheGateway() {
        for (String request : List.of(payment(), request("GET " + TRANSFER, login(token)),
                request("GET " + ACCOUNT, login(token)), request("GET " + TRANSFERS, login(token)),
                request("GET " + ACCOUNTS, login(token)))) {
            Answer answer = send(request);
            assertThat(answer.status()).isEqualTo(202);
            assertThat(answer.all("X-Served-By")).containsExactly(INSTANCE);
        }
        assertThat(WALLET.received()).extracting(Received::requestLine).containsExactly(
                "POST /api/transfers HTTP/1.1", "GET " + TRANSFER + " HTTP/1.1", "GET " + ACCOUNT + " HTTP/1.1",
                "GET /api/transfers HTTP/1.1", "GET /api/accounts HTTP/1.1");
        assertThat(CASE_SERVICE.arrived()).isZero();
        assertThat(FRAUD.arrived()).isZero();
    }

    @Test
    void passesOnTheThreeCallsForAnalystsToTheCaseService() {
        for (String request : List.of(request("GET " + CASES + "?status=OPEN", login(token)),
                request("GET " + CASE, login(token)), decision())) {
            Answer answer = send(request);
            assertThat(answer.status()).isEqualTo(202);
            assertThat(answer.all("X-Served-By")).containsExactly(INSTANCE);
        }
        assertThat(CASE_SERVICE.received()).extracting(Received::requestLine).containsExactly(
                "GET /api/cases?status=OPEN HTTP/1.1", "GET " + CASE + " HTTP/1.1", "POST " + CASE + "/resolve HTTP/1.1");
        assertThat(WALLET.arrived()).isZero();
        assertThat(FRAUD.arrived()).isZero();
    }

    @Test
    void passesOnTheTwoCallsAboutSetAsideEventsToTheCaseService() {
        for (String request : List.of(request("GET " + SET_ASIDE, login(token)), replay())) {
            Answer answer = send(request);
            assertThat(answer.status()).isEqualTo(202);
            assertThat(answer.all("X-Served-By")).containsExactly(INSTANCE);
        }
        assertThat(CASE_SERVICE.received()).extracting(Received::requestLine).containsExactly(
                "GET /api/set-aside-events HTTP/1.1", "POST " + REPLAY + " HTTP/1.1");
        assertThat(WALLET.arrived()).isZero();
        assertThat(FRAUD.arrived()).isZero();
    }

    /** As with the ID of a case, the gateway does not check it, and the case service answers. */
    @Test
    void anIdThatIsNotAUuidIsRefusedByTheCaseService() {
        for (String call : List.of("GET /api/cases/1", "POST /api/set-aside-events/1/replay")) {
            CASE_SERVICE.next(Reaction.send(FakeWallet.answer("400 Bad Request", "{\"detail\":\"from the case service\"}")));

            Answer answer = send(request(call, login(token)));

            assertThat(answer.status()).as(call).isEqualTo(400);
            assertThat(answer.body()).as(call).isEqualTo("{\"detail\":\"from the case service\"}");
        }
        assertThat(CASE_SERVICE.received()).extracting(Received::requestLine).containsExactly(
                "GET /api/cases/1 HTTP/1.1", "POST /api/set-aside-events/1/replay HTTP/1.1");
    }

    @Test
    void passesOnTheComparisonToTheFraudService() {
        Answer answer = send(comparison());

        assertThat(answer.status()).isEqualTo(202);
        assertThat(answer.all("X-Served-By")).containsExactly(INSTANCE);
        assertThat(FRAUD.received()).extracting(Received::requestLine)
                .containsExactly("GET /api/fraud/comparison HTTP/1.1");
        assertThat(WALLET.arrived()).isZero();
        assertThat(CASE_SERVICE.arrived()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "GET /", "GET /api", "GET /api/", "GET /api/unknown", "GET /api/accounts/",
            "HEAD /api/accounts", "POST /api/accounts", "PUT /api/accounts", "PATCH /api/accounts",
            "DELETE /api/accounts", "OPTIONS /api/accounts", "GET /api/Accounts", "GET /API/accounts",
            "GET /api/%61ccounts", "GET /api/account", "GET /api/transfers/", "GET /api/Transfers",
            "GET /api/%74ransfers", "GET /api/transfer", "POST /api/transfers/", "GET /api/accounts/1/", "GET /api/accounts/1/history",
            "POST /api/accounts/1", "POST /api/transfers/1", "PUT /api/transfers", "PATCH /api/transfers",
            "DELETE /api/transfers", "DELETE /api/transfers/1", "HEAD /api/accounts/1", "HEAD /api/transfers",
            "OPTIONS /api/transfers", "OPTIONS /api/accounts/1", "GET /API/accounts/1", "GET /api/Accounts/1",
            "GET /api/%61ccounts/1", "POST /api/%74ransfers", "GET /api/accounts/%31",
            "GET /api/cases/", "HEAD /api/cases", "POST /api/cases", "PUT /api/cases", "DELETE /api/cases",
            "OPTIONS /api/cases", "GET /api/cases/1/", "HEAD /api/cases/1", "POST /api/cases/1", "PUT /api/cases/1",
            "PATCH /api/cases/1", "DELETE /api/cases/1", "GET /api/cases/1/resolve", "HEAD /api/cases/1/resolve",
            "PUT /api/cases/1/resolve", "PATCH /api/cases/1/resolve", "DELETE /api/cases/1/resolve",
            "OPTIONS /api/cases/1/resolve", "POST /api/cases/1/resolve/", "POST /api/cases/1/resolve/1",
            "POST /api/cases/1/Resolve", "POST /api/cases/1/reopen", "POST /api/cases/resolve", "GET /api/Cases",
            "GET /api/case", "GET /api/%63ases?status=OPEN", "GET /api/cases/%31", "POST /api/cases/%31/resolve",
            "POST /api/cases/1/%72esolve",
            "GET /api/set-aside-events/", "HEAD /api/set-aside-events", "POST /api/set-aside-events",
            "PUT /api/set-aside-events", "PATCH /api/set-aside-events", "DELETE /api/set-aside-events",
            "OPTIONS /api/set-aside-events", "GET /api/set-aside-events/1", "POST /api/set-aside-events/1",
            "DELETE /api/set-aside-events/1", "GET /api/set-aside-events/1/", "POST /api/set-aside-events/replay",
            "GET /api/set-aside-events/1/replay", "HEAD /api/set-aside-events/1/replay",
            "PUT /api/set-aside-events/1/replay", "PATCH /api/set-aside-events/1/replay",
            "DELETE /api/set-aside-events/1/replay", "OPTIONS /api/set-aside-events/1/replay",
            "POST /api/set-aside-events/1/replay/", "POST /api/set-aside-events/1/replay/1",
            "POST /api/set-aside-events/1/2/replay", "POST /api/set-aside-events/1/Replay",
            "POST /api/set-aside-events/1/resolve", "POST /api/cases/1/replay", "GET /api/Set-Aside-Events",
            "GET /api/set-aside-event", "GET /api/%73et-aside-events", "GET /api/set%2daside-events",
            "POST /api/set-aside-events/%31/replay", "POST /api/set-aside-events/1/%72eplay",
            "GET /api/fraud", "GET /api/fraud/",
            "GET /api/fraud/comparison/", "GET /api/fraud/comparison/1", "HEAD /api/fraud/comparison",
            "POST /api/fraud/comparison", "PUT /api/fraud/comparison", "PATCH /api/fraud/comparison",
            "DELETE /api/fraud/comparison", "OPTIONS /api/fraud/comparison", "GET /api/Fraud/comparison",
            "GET /api/fraud/Comparison", "GET /api/fraud/%63omparison", "GET /api/%66raud/comparison",
            "GET /api/fraud/comparisons", "GET /api/fraud/health", "GET /api/fraud/docs", "GET /api/fraud/summary",
            "POST /api/fraud/summary", "GET /api/fraud/summaries", "POST /api/fraud/summaries",
            "GET /fraud/comparison", "GET /health", "GET /docs", "GET /openapi.json",
            "GET /actuator", "GET /actuator/env", "GET /actuator/health/",
            "GET /actuator/health/liveness", "HEAD /actuator/health", "POST /actuator/health", "GET /v3/api-docs",
            "GET /swagger-ui.html", "GET /error", "GET /login", "POST /login", "GET /logout", "POST /logout",
            "GET /.well-known/oauth-protected-resource"})
    void everythingElseIsClosed(String call) {
        assertRefused(call, 401, 404);
    }

    /** Spring's firewall or Tomcat refuses these before anybody looks at the token. */
    @ParameterizedTest
    @ValueSource(strings = {
            "GET /api//accounts", "GET //api/accounts", "GET /api/accounts;x", "GET /api/./accounts", "GET /api/accounts%2f",
            "GET /api/cases/../accounts", "GET /api/accounts%00", "GET /api//transfers", "GET /api/transfers;x",
            "GET /api/accounts/../transfers", "GET /api/transfers%2f", "PROPFIND /api/accounts", "get /api/accounts",
            "GET /api//accounts/1", "GET //api/accounts/1", "GET /api/accounts//1", "GET /api/accounts/../transfers/1",
            "GET /api/accounts/..", "GET /api/accounts/.", "GET /api/accounts/%2e%2e", "GET /api/accounts/%2E%2E/transfers/1",
            "GET /api/accounts/..%2ftransfers", "GET /api/accounts/%2f", "GET /api/accounts/%5c", "GET /api/accounts/1%00",
            "GET /api/accounts/%252e%252e", "GET /api/accounts/1;x=y", "GET /api;/accounts/1", "GET /api/accounts/1%3b",
            "POST /api/transfers;x", "GET /api/accounts/1%0d%0aX:y", "GET /api/accounts/\\..\\", "GET /api/accounts/{1}",
            "GET /api//cases", "GET /api/cases//1", "GET /api/cases/../accounts/1", "GET /api/cases/1%2fresolve",
            "POST /api/cases/1;x/resolve", "POST /api/cases/1/resolve;x", "POST /api/cases/1%2fresolve",
            "POST /api/cases//resolve", "POST /api/cases/../transfers",
            "GET /api//set-aside-events", "GET /api/set-aside-events;x", "GET /api/set-aside-events%2f",
            "GET /api/set-aside-events%00", "GET /api/set-aside-events/../cases", "POST /api/set-aside-events//replay",
            "POST /api/set-aside-events/1;x/replay", "POST /api/set-aside-events/1/replay;x",
            "POST /api/set-aside-events/1%2freplay", "POST /api/set-aside-events/1/replay%2f",
            "POST /api/set-aside-events/../transfers", "POST /api/set-aside-events/%2e%2e/replay",
            "GET /api//fraud/comparison", "GET /api/fraud//comparison", "GET /api/fraud/comparison;x",
            "GET /api/fraud;x/comparison", "GET /api/fraud/../fraud/comparison", "GET /api/fraud/comparison/../../health",
            "GET /api/fraud%2fcomparison", "GET /api/fraud/comparison%2f", "GET /api/fraud/comparison%00",
            "GET /api/accounts/%zz", "PROPFIND /api/accounts/1", "get /api/accounts/1"})
    void aStrangeAddressIsClosed(String call) {
        assertRefused(call, 400, 400);
    }

    /** This method would repeat the token in the answer. */
    @Test
    void traceIsClosed() {
        assertRefused("TRACE " + ACCOUNT, 405, 405);
    }

    @ParameterizedTest
    @ValueSource(strings = {"X-HTTP-Method-Override: GET", "X-HTTP-Method: GET", "X-Method-Override: GET",
            "X-Original-URL: /api/accounts/1", "X-Rewrite-URL: /api/accounts/1", "X-Forwarded-Prefix: /api/accounts"})
    void aHeaderDoesNotChangeTheCall(String header) {
        assertThat(send(post("/api/accounts/1", "_method=GET", login(token), header,
                "Content-Type: application/x-www-form-urlencoded")).status()).isEqualTo(404);
        assertThat(send(request("GET /", login(token), header)).status()).isEqualTo(404);
        assertThat(WALLET.arrived()).isZero();
    }

    /** Spring can treat this question of a browser as the call that it asks about. */
    @Test
    void aBrowsersQuestionAboutAnotherWebsiteIsClosed() {
        String[] question = {"Origin: http://elsewhere", "Access-Control-Request-Method: POST"};

        assertProblem(send(request("OPTIONS /api/transfers", question)), 401);
        assertProblem(send(request("OPTIONS /api/transfers", login(token), question[0], question[1])), 404);
        assertThat(WALLET.arrived()).isZero();
    }

    @Test
    void healthIsOpenAndSaysNothingElse() {
        Answer answer = send(request("GET /actuator/health"));

        assertThat(answer.status()).isEqualTo(200);
        assertThat(json(answer).propertyNames()).contains("status").doesNotContain("components", "details");
        assertThat(answer.all("X-Served-By")).containsExactly(INSTANCE);
    }

    private void assertRefused(String call, int without, int with) {
        for (String[] headers : new String[][] {{}, {login(token)}}) {
            Answer answer = send(request(call, headers));

            assertThat(answer.status()).as(call).isEqualTo(headers.length == 0 ? without : with);
            assertThat(answer.all("X-Served-By")).as(call).containsExactly(INSTANCE);
            assertThat(answer.body()).as(call).doesNotContain("Tomcat/", "Exception", "org.");
        }
        assertThat(WALLET.arrived()).isZero();
        assertThat(CASE_SERVICE.arrived()).isZero();
        assertThat(FRAUD.arrived()).isZero();
    }
}
