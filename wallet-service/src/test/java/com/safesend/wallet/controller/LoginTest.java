package com.safesend.wallet.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.safesend.wallet.TestKeycloak;
import com.safesend.wallet.WalletTest;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class LoginTest extends WalletTest {

    private record Audit(String actor, String action, String entityType, UUID entityId, String outcome,
            String reasonCode) { }

    private TestAccount sender;
    private TestAccount recipient;
    private UUID transfer;

    @BeforeEach
    void payOnce() {
        sender = openAccount("1000.00");
        recipient = openAccount(UUID.randomUUID(), "0.00");
        transfer = pending(sender, recipient, "10.00");
    }

    /** Everything that is wrong with these tokens is wrong on its own: the rest of each one is valid. */
    enum BadToken {
        EXPIRED(claims -> claims.expirationTime(inMinutes(-2))),
        WITHOUT_EXPIRY(claims -> claims.expirationTime(null)),
        NOT_YET_VALID(claims -> claims.notBeforeTime(inMinutes(2))),
        WRONG_ISSUER(claims -> claims.issuer("http://keycloak:8080/auth/realms/safesend")),
        WITHOUT_ISSUER(claims -> claims.issuer(null)),
        WRONG_AUDIENCE(claims -> claims.audience("account")),
        WITHOUT_AUDIENCE(claims -> claims.audience((String) null)),
        WITHOUT_USER(claims -> claims.subject(null)),
        USER_IS_NO_UUID(claims -> claims.subject("customer-one")),
        USER_IS_A_SHORT_UUID(claims -> claims.subject("1-1-1-1-1")),
        USER_IS_IN_CAPITALS(claims -> claims.subject("AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA")),
        WRONG_KEY(claims -> claims) {
            @Override
            String sign(JWTClaimsSet claims) {
                return TestKeycloak.sign(claims, JWSAlgorithm.RS256, TestKeycloak.KEY_ID,
                        TestKeycloak.signer(TestKeycloak.newKey("other")));
            }
        },
        UNKNOWN_KEY(claims -> claims) {
            @Override
            String sign(JWTClaimsSet claims) {
                return TestKeycloak.sign(claims, JWSAlgorithm.RS256, "other",
                        TestKeycloak.signer(TestKeycloak.newKey("other")));
            }
        },
        OTHER_RSA_ALGORITHM(claims -> claims) {
            @Override
            String sign(JWTClaimsSet claims) {
                return TestKeycloak.sign(claims, JWSAlgorithm.RS512, TestKeycloak.KEY_ID,
                        TestKeycloak.signer(KEYCLOAK.key()));
            }
        },
        /** Uses the public key as a shared secret, which everyone can do. */
        SIGNED_WITH_THE_PUBLIC_KEY(claims -> claims) {
            @Override
            String sign(JWTClaimsSet claims) throws JOSEException {
                return TestKeycloak.sign(claims, JWSAlgorithm.HS256, TestKeycloak.KEY_ID,
                        new MACSigner(KEYCLOAK.key().toRSAPublicKey().getEncoded()));
            }
        },
        UNSIGNED(claims -> claims) {
            @Override
            String sign(JWTClaimsSet claims) {
                return new PlainJWT(claims).serialize();
            }
        },
        /** The signature belongs to another customer's token. */
        CHANGED_AFTER_SIGNING(claims -> claims) {
            @Override
            String sign(JWTClaimsSet claims) {
                String signed = customerToken(UUID.randomUUID());
                String changed = KEYCLOAK.sign(claims);
                return changed.substring(0, changed.lastIndexOf('.')) + signed.substring(signed.lastIndexOf('.'));
            }
        },
        NOT_A_TOKEN(claims -> claims) {
            @Override
            String sign(JWTClaimsSet claims) {
                return "contentOfTheToken";
            }
        };

        private final UnaryOperator<JWTClaimsSet.Builder> change;

        BadToken(UnaryOperator<JWTClaimsSet.Builder> change) {
            this.change = change;
        }

        String sign(JWTClaimsSet claims) throws JOSEException {
            return KEYCLOAK.sign(claims);
        }

        String forCustomer(UUID customer) throws JOSEException {
            return sign(change.apply(TestKeycloak.claims(customer, "customer")).build());
        }

        private static Date inMinutes(int minutes) {
            return Date.from(Instant.now().plus(Duration.ofMinutes(minutes)));
        }
    }

    @ParameterizedTest
    @EnumSource(BadToken.class)
    void refusesABadTokenOnEveryCall(BadToken bad, CapturedOutput output) throws JOSEException {
        String token = bad.forCustomer(customer);

        for (HttpRequest.Builder request : everyCall()) {
            HttpResponse<String> response = send(request.header("Authorization", "Bearer " + token).build());

            assertUnauthorized(response);
            assertThat(response.headers().allValues("WWW-Authenticate")).containsExactly("Bearer error=\"invalid_token\"");
            assertThat(response.body()).doesNotContain(token);
        }
        assertThat(output.getAll()).contains("answered with 401").doesNotContain(token, customer.toString());
        assertOnlyTheFirstPayment();
    }

    @Test
    void refusesACallWithoutAToken() {
        for (HttpRequest.Builder request : everyCall()) {
            HttpResponse<String> response = send(request.build());

            assertUnauthorized(response);
            assertThat(response.headers().allValues("WWW-Authenticate")).containsExactly("Bearer");
        }
        assertOnlyTheFirstPayment();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer", "Bearer ", "Bearer a b", "Basic Y3VzdG9tZXI6cGFzc3dvcmQ=", "nothing"})
    void refusesAnotherKindOfLogin(String authorization) {
        for (HttpRequest.Builder request : everyCall()) {
            assertUnauthorized(send(request.header("Authorization", authorization).build()));
        }
        assertOnlyTheFirstPayment();
    }

    /** Looking for a fitting answer format must not change the status. */
    @ParameterizedTest
    @ValueSource(strings = {"text/html", "image/png", "not a type"})
    void refusesWhateverFormatIsAskedFor(String accept) {
        String analyst = KEYCLOAK.token(customer, "analyst");

        for (HttpRequest.Builder request : everyCall()) {
            HttpRequest.Builder asked = request.header("Accept", accept);
            assertThat(send(asked.build()).statusCode()).isEqualTo(401);
            assertThat(send(asked.header("Authorization", "Bearer " + analyst).build()).statusCode()).isEqualTo(403);
        }
        assertOnlyTheFirstPayment();
    }

    @Test
    void acceptsATokenOnlyInItsHeader() {
        assertUnauthorized(getWithoutToken("/api/accounts/" + sender.id() + "?access_token=" + customerToken(customer)));
    }

    /** Also the pages that Spring Security opens by itself, and other methods on the open pages. */
    @ParameterizedTest
    @ValueSource(strings = {"GET /", "GET /unknown", "GET /api/unknown", "GET /api/accounts", "GET /actuator",
            "GET /actuator/env", "GET /actuator/health/db", "GET /error", "GET /login", "POST /login", "GET /logout",
            "POST /logout", "GET /.well-known/oauth-protected-resource", "DELETE /api/transfers", "OPTIONS /api/transfers",
            "POST /actuator/health", "POST /v3/api-docs"})
    void everythingElseNeedsATokenByDefault(String call) {
        String[] parts = call.split(" ");
        assertUnauthorized(send(HttpRequest.newBuilder(uri(parts[1])).method(parts[0], BodyPublishers.noBody()).build()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/health", "/v3/api-docs", "/v3/api-docs/swagger-config", "/swagger-ui/index.html"})
    void healthAndTheDocumentationAreOpen(String path) {
        assertThat(getWithoutToken(path).statusCode()).isEqualTo(200);
    }

    /** Spring answers these with an internal second request to /error, which has no login of its own. */
    @Test
    void anErrorOutsideTheApiKeepsItsOwnStatus() {
        assertThat(getWithoutToken("/api//accounts").statusCode()).isEqualTo(400);
        assertThat(get("/api//accounts").statusCode()).isEqualTo(400);
        assertThat(get("/unknown").statusCode()).isEqualTo(404);
    }

    enum WrongRole {
        ANALYST(claims -> claims.claim("realm_access", Map.of("roles", List.of("analyst")))),
        INTERNAL(claims -> claims.claim("realm_access", Map.of("roles", List.of("internal")))),
        NO_ROLES(claims -> claims.claim("realm_access", Map.of("roles", List.of()))),
        NO_REALM_ACCESS(claims -> claims.claim("realm_access", null)),
        CAPITALS(claims -> claims.claim("realm_access", Map.of("roles", List.of("CUSTOMER")))),
        ROLES_IS_TEXT(claims -> claims.claim("realm_access", Map.of("roles", "customer"))),
        ROLES_ARE_NOT_TEXT(claims -> claims.claim("realm_access", Map.of("roles", List.of(1, List.of("customer"))))),
        REALM_ACCESS_IS_TEXT(claims -> claims.claim("realm_access", "customer")),
        ROLE_OF_ANOTHER_CLIENT(claims -> claims.claim("realm_access", null)
                .claim("resource_access", Map.of("account", Map.of("roles", List.of("customer"))))),
        SCOPE(claims -> claims.claim("realm_access", null).claim("scope", "customer").claim("roles", List.of("customer")));

        private final UnaryOperator<JWTClaimsSet.Builder> change;

        WrongRole(UnaryOperator<JWTClaimsSet.Builder> change) {
            this.change = change;
        }
    }

    @ParameterizedTest
    @EnumSource(WrongRole.class)
    void refusesAndRecordsAUserWithoutTheRoleOnEveryCall(WrongRole wrong, CapturedOutput output) {
        String token = KEYCLOAK.sign(wrong.change.apply(TestKeycloak.claims(customer)).build());

        for (HttpRequest.Builder request : everyCall()) {
            HttpResponse<String> response = send(request.header("Authorization", "Bearer " + token).build());

            assertProblem(response, 403);
            assertThat(response.body()).doesNotContain(token, customer.toString(), "WRONG_ROLE");
        }

        assertThat(auditedFor(customer)).containsExactly(
                new Audit(customer.toString(), "REQUEST_TRANSFER", "USER", customer, "REFUSED", "WRONG_ROLE"),
                new Audit(customer.toString(), "READ_TRANSFER", "USER", customer, "REFUSED", "WRONG_ROLE"),
                new Audit(customer.toString(), "READ_ACCOUNT", "USER", customer, "REFUSED", "WRONG_ROLE"),
                new Audit(customer.toString(), "LIST_TRANSFERS", "USER", customer, "REFUSED", "WRONG_ROLE"),
                new Audit(customer.toString(), "LIST_ACCOUNTS", "USER", customer, "REFUSED", "WRONG_ROLE"));
        assertThat(output.getAll()).doesNotContain(token);
        assertOnlyTheFirstPayment();
    }

    /** The address may hold an account number, so it must not become the name of the action. */
    @Test
    void recordsAnUnknownAddressWithoutRepeatingIt() {
        assertProblem(get("/unknown/" + sender.number(), KEYCLOAK.token(customer, "analyst")), 403);

        assertThat(auditedFor(customer)).extracting(Audit::action).containsExactly("OTHER");
    }

    @Test
    void aRefusalThatCannotBeRecordedIsAnErrorAndNeverAccess() {
        String analyst = KEYCLOAK.token(customer, "analyst");

        db.sql("ALTER TABLE audit_log ADD CONSTRAINT broken CHECK (reason_code <> 'WRONG_ROLE') NOT VALID").update();
        try {
            for (HttpRequest.Builder request : everyCall()) {
                HttpResponse<String> response = send(request.header("Authorization", "Bearer " + analyst).build());
                assertProblem(response, 500);
                assertThat(response.body()).doesNotContain("balance", "amount");
            }
        } finally {
            db.sql("ALTER TABLE audit_log DROP CONSTRAINT broken").update();
        }

        assertOnlyTheFirstPayment();
    }

    @Test
    void acceptsACustomerWhoHasMoreRolesAndAudiences() {
        String token = KEYCLOAK.sign(TestKeycloak.claims(customer, "offline_access", "customer", "analyst")
                .audience(List.of("account", TestKeycloak.AUDIENCE)).build());

        for (HttpRequest.Builder request : everyCall()) {
            assertThat(send(request.header("Authorization", "Bearer " + token).build()).statusCode()).isIn(200, 202);
        }
    }

    @Test
    void remembersNobody(CapturedOutput output) {
        HttpResponse<String> response = get("/api/accounts/" + sender.id());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
        assertThat(output.getAll()).doesNotContain(customerToken(customer), "Using generated security password");
    }

    private List<HttpRequest.Builder> everyCall() {
        return List.of(
                HttpRequest.newBuilder(uri("/api/transfers")).header("Content-Type", "application/json")
                        .header("Idempotency-Key", newKey())
                        .POST(BodyPublishers.ofString(body(sender.id(), recipient.number(), "20.00"))),
                HttpRequest.newBuilder(uri("/api/transfers/" + transfer)),
                HttpRequest.newBuilder(uri("/api/accounts/" + sender.id())),
                HttpRequest.newBuilder(uri("/api/transfers")),
                HttpRequest.newBuilder(uri("/api/accounts")));
    }

    private void assertOnlyTheFirstPayment() {
        assertThat(reserved(sender)).isEqualTo("10.00");
        assertThat(transfersOf(sender)).isEqualTo(1);
    }

    private List<Audit> auditedFor(UUID entityId) {
        return db.sql("""
                SELECT actor, action, entity_type, entity_id, outcome, reason_code
                FROM audit_log WHERE entity_id = ? ORDER BY id""").param(entityId).query(Audit.class).list();
    }

    private static void assertUnauthorized(HttpResponse<String> response) {
        assertProblem(response, 401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(value ->
                assertThat(value).startsWith("Bearer").doesNotContain("http", "description"));
        assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
    }

    private static void assertProblem(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertThat(json(response).get("status").asInt()).isEqualTo(status);
        assertThat(json(response).propertyNames()).contains("title", "detail");
    }
}
