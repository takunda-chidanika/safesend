package com.safesend.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.gateway.RawHttp.Answer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Starts the real gateway once, between a real socket on each side. */
public abstract class GatewayTest {

    protected static final String ISSUER_PROPERTY = "spring.security.oauth2.resourceserver.jwt.issuer-uri";
    protected static final String KEYS_PROPERTY = "spring.security.oauth2.resourceserver.jwt.jwk-set-uri";
    protected static final String INSTANCE = "gateway-1";
    protected static final String ACCOUNTS = "/api/accounts";
    protected static final String TRANSFERS = "/api/transfers";
    protected static final String ACCOUNT = "/api/accounts/11111111-1111-4111-8111-111111111111";
    protected static final String TRANSFER = "/api/transfers/33333333-3333-4333-8333-333333333333";
    protected static final String CASES = "/api/cases";
    protected static final String CASE = "/api/cases/44444444-4444-4444-8444-444444444444";
    protected static final String SET_ASIDE = "/api/set-aside-events";
    protected static final String REPLAY = SET_ASIDE + "/55555555-5555-4555-8555-555555555555/replay";
    protected static final String COMPARISON = "/api/fraud/comparison";
    protected static final String NOTE = "The customer was on holiday";
    protected static final String DECISION = "{\"decision\":\"APPROVE\",\"note\":\"" + NOTE + "\"}";
    protected static final String PAYMENT = """
            { "senderAccountId": "11111111-1111-4111-8111-111111111111",  "amount": "100.00", "note": "é" }
            """;

    protected static final TestKeycloak KEYCLOAK = new TestKeycloak();
    protected static final FakeWallet WALLET = new FakeWallet();
    protected static final FakeWallet CASE_SERVICE = new FakeWallet();
    protected static final FakeWallet FRAUD = new FakeWallet();
    protected static final ConfigurableApplicationContext GATEWAY = startGateway(WALLET.url(), KEYCLOAK.keysUrl());

    protected final UUID customer = UUID.randomUUID();
    protected final String token = KEYCLOAK.token(customer, "customer");

    @BeforeEach
    void forgetEarlierRequests() {
        WALLET.forget();
        CASE_SERVICE.forget();
        FRAUD.forget();
    }

    protected static ConfigurableApplicationContext startGateway(String walletUrl, String keysUrl) {
        return startGateway(walletUrl, CASE_SERVICE.url(), keysUrl);
    }

    protected static ConfigurableApplicationContext startGateway(String walletUrl, String casesUrl, String keysUrl) {
        return startGateway(walletUrl, casesUrl, FRAUD.url(), keysUrl);
    }

    protected static ConfigurableApplicationContext startGateway(String walletUrl, String casesUrl, String fraudUrl,
            String keysUrl) {
        return start("--WALLET_URL=" + walletUrl, "--CASES_URL=" + casesUrl, "--FRAUD_URL=" + fraudUrl,
                "--INSTANCE_NAME=" + INSTANCE,
                "--" + KEYS_PROPERTY + "=" + keysUrl, "--" + ISSUER_PROPERTY + "=" + TestKeycloak.ISSUER);
    }

    protected static ConfigurableApplicationContext start(String... settings) {
        var application = new SpringApplication(GatewayApplication.class);
        application.setDefaultProperties(Map.of("server.port", "0"));
        return application.run(settings);
    }

    protected static int port(ConfigurableApplicationContext gateway) {
        return ((WebServerApplicationContext) gateway).getWebServer().getPort();
    }

    protected static Answer send(String request) {
        return send(GATEWAY, request);
    }

    protected static Answer send(ConfigurableApplicationContext gateway, String request) {
        try (var http = new RawHttp(port(gateway))) {
            return http.send(request);
        }
    }

    protected static String login(String token) {
        return "Authorization: Bearer " + token;
    }

    protected static String request(String call, String... headers) {
        return call + " HTTP/1.1\r\nHost: localhost:8080\r\n"
                + (headers.length == 0 ? "" : String.join("\r\n", headers) + "\r\n") + "\r\n";
    }

    protected static String post(String path, String body, String... headers) {
        var all = new ArrayList<>(List.of(headers));
        all.add("Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length);
        return request("POST " + path, all.toArray(String[]::new)) + body;
    }

    /** A good payment with its own key. */
    protected String payment() {
        return post("/api/transfers", PAYMENT, login(token), "Content-Type: application/json",
                "Idempotency-Key: " + UUID.randomUUID());
    }

    protected String decision() {
        return post(CASE + "/resolve", DECISION, login(token), "Content-Type: application/json");
    }

    /** Without a body, so with a length of 0, as a browser sends it. */
    protected String replay() {
        return post(REPLAY, "", login(token));
    }

    protected String comparison() {
        return request("GET " + COMPARISON, login(token));
    }

    protected static JsonNode json(Answer answer) {
        return JsonMapper.shared().readTree(answer.body());
    }

    /** Made by the gateway, in the same shape as the wallet's errors. */
    protected static void assertProblem(Answer answer, int status) {
        assertThat(answer.status()).as(answer.body()).isEqualTo(status);
        assertThat(answer.complete()).isTrue();
        assertThat(answer.all("Content-Type")).containsExactly("application/problem+json");
        assertThat(json(answer).get("status").asInt()).isEqualTo(status);
        assertThat(json(answer).propertyNames()).contains("title", "detail");
        assertThat(answer.all("X-Served-By")).containsExactly(INSTANCE);
        assertThat(answer.all("Set-Cookie")).isEmpty();
        assertThat(answer.body()).doesNotContain("127.0.0.1", "Exception", "springframework", "java.");
    }
}
