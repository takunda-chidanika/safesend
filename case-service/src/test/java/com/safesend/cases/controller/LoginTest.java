package com.safesend.cases.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.safesend.cases.TestKeycloak;
import com.safesend.cases.CaseTest;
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
class LoginTest extends CaseTest {

    private UUID opened;
    private UUID setAside;

    @BeforeEach
    void openACaseAndSetAnEventAside() {
        opened = insertCase("5000.00", 0);
        setAside = insertEvent("transfer.scored", null, null, "1 hour");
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
        USER_IS_NO_UUID(claims -> claims.subject("analyst-one")),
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
        /** The signature belongs to another analyst's token. */
        CHANGED_AFTER_SIGNING(claims -> claims) {
            @Override
            String sign(JWTClaimsSet claims) {
                String signed = KEYCLOAK.token(UUID.randomUUID(), "analyst");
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

        String forAnalyst(UUID analyst) throws JOSEException {
            return sign(change.apply(TestKeycloak.claims(analyst, "analyst")).build());
        }

        private static Date inMinutes(int minutes) {
            return Date.from(Instant.now().plus(Duration.ofMinutes(minutes)));
        }
    }

    @ParameterizedTest
    @EnumSource(BadToken.class)
    void refusesABadTokenOnEveryCall(BadToken bad, CapturedOutput output) throws JOSEException {
        String token = bad.forAnalyst(analyst);

        for (HttpRequest.Builder request : everyCall()) {
            HttpResponse<String> response = send(request.header("Authorization", "Bearer " + token).build());

            assertUnauthorized(response);
            assertThat(response.headers().allValues("WWW-Authenticate")).containsExactly("Bearer error=\"invalid_token\"");
            assertThat(response.body()).doesNotContain(token);
        }
        assertThat(output.getAll()).contains("answered with 401").doesNotContain(token, analyst.toString());
        assertThat(auditedBy(analyst)).isEmpty();
    }

    @Test
    void refusesACallWithoutAToken() {
        for (HttpRequest.Builder request : everyCall()) {
            HttpResponse<String> response = send(request.build());

            assertUnauthorized(response);
            assertThat(response.headers().allValues("WWW-Authenticate")).containsExactly("Bearer");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer", "Bearer ", "Bearer a b", "Basic Y3VzdG9tZXI6cGFzc3dvcmQ=", "nothing"})
    void refusesAnotherKindOfLogin(String authorization) {
        for (HttpRequest.Builder request : everyCall()) {
            assertUnauthorized(send(request.header("Authorization", authorization).build()));
        }
    }

    /** Looking for a fitting answer format must not change the status. */
    @ParameterizedTest
    @ValueSource(strings = {"text/html", "image/png", "not a type"})
    void refusesWhateverFormatIsAskedFor(String accept) {
        String customer = KEYCLOAK.token(analyst, "customer");

        for (HttpRequest.Builder request : everyCall()) {
            HttpRequest.Builder asked = request.header("Accept", accept);
            assertThat(send(asked.build()).statusCode()).isEqualTo(401);
            assertThat(send(asked.header("Authorization", "Bearer " + customer).build()).statusCode()).isEqualTo(403);
        }
    }

    @Test
    void acceptsATokenOnlyInItsHeader() {
        assertUnauthorized(getWithoutToken("/api/cases/" + opened + "?access_token=" + analystToken()));
    }

    /** Also the pages that Spring Security opens by itself, and other methods on the open pages. */
    @ParameterizedTest
    @ValueSource(strings = {"GET /", "GET /unknown", "GET /api/unknown", "GET /api/cases/", "GET /actuator",
            "GET /actuator/env", "GET /actuator/health/db", "GET /error", "GET /login", "POST /login", "GET /logout",
            "POST /logout", "GET /.well-known/oauth-protected-resource", "POST /api/cases", "DELETE /api/cases",
            "OPTIONS /api/cases", "POST /api/cases/1/resolve", "POST /api/set-aside-events",
            "DELETE /api/set-aside-events", "POST /api/set-aside-events/1/replay",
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
        assertThat(getWithoutToken("/api//cases").statusCode()).isEqualTo(400);
        assertThat(get("/api//cases").statusCode()).isEqualTo(400);
        assertThat(get("/unknown").statusCode()).isEqualTo(404);
    }

    enum WrongRole {
        CUSTOMER(claims -> claims.claim("realm_access", Map.of("roles", List.of("customer")))),
        INTERNAL(claims -> claims.claim("realm_access", Map.of("roles", List.of("internal")))),
        NO_ROLES(claims -> claims.claim("realm_access", Map.of("roles", List.of()))),
        NO_REALM_ACCESS(claims -> claims.claim("realm_access", null)),
        CAPITALS(claims -> claims.claim("realm_access", Map.of("roles", List.of("ANALYST")))),
        ROLES_IS_TEXT(claims -> claims.claim("realm_access", Map.of("roles", "analyst"))),
        ROLES_ARE_NOT_TEXT(claims -> claims.claim("realm_access", Map.of("roles", List.of(1, List.of("analyst"))))),
        REALM_ACCESS_IS_TEXT(claims -> claims.claim("realm_access", "analyst")),
        ROLE_OF_ANOTHER_CLIENT(claims -> claims.claim("realm_access", null)
                .claim("resource_access", Map.of("account", Map.of("roles", List.of("analyst"))))),
        SCOPE(claims -> claims.claim("realm_access", null).claim("scope", "analyst").claim("roles", List.of("analyst")));

        private final UnaryOperator<JWTClaimsSet.Builder> change;

        WrongRole(UnaryOperator<JWTClaimsSet.Builder> change) {
            this.change = change;
        }
    }

    @ParameterizedTest
    @EnumSource(WrongRole.class)
    void refusesAndRecordsAUserWithoutTheRoleOnEveryCall(WrongRole wrong, CapturedOutput output) {
        assertRefusedAndRecorded(KEYCLOAK.sign(wrong.change.apply(TestKeycloak.claims(analyst)).build()), "WRONG_ROLE",
                output);
    }

    /** Otherwise an analyst could decide about their own payment. The order of the roles must not matter. */
    @ParameterizedTest
    @ValueSource(strings = {"analyst,customer", "customer,analyst", "offline_access,customer,internal,analyst"})
    void refusesAndRecordsAnAnalystWhoIsAlsoACustomer(String roles, CapturedOutput output) {
        assertRefusedAndRecorded(KEYCLOAK.token(analyst, roles.split(",")), "CONFLICTING_ROLES", output);
    }

    private void assertRefusedAndRecorded(String token, String reason, CapturedOutput output) {
        for (HttpRequest.Builder request : everyCall()) {
            HttpResponse<String> response = send(request.header("Authorization", "Bearer " + token).build());

            assertProblem(response, 403);
            assertThat(response.body()).doesNotContain(token, analyst.toString(), reason, "5000.00");
        }

        for (String address : List.of("/api/cases?status=OPEN", "/api/cases/" + opened, "/api/set-aside-events")) {
            assertThat(send(as(token, uri(address)).method("HEAD", BodyPublishers.noBody()).build()).statusCode())
                    .isEqualTo(403);
        }
        for (String method : List.of("HEAD", "GET", "PUT")) {
            for (String address : List.of("/api/cases/" + opened + "/resolve",
                    "/api/set-aside-events/" + setAside + "/replay")) {
                assertThat(send(as(token, uri(address)).method(method, BodyPublishers.noBody()).build()).statusCode())
                        .isEqualTo(403);
            }
        }

        assertNothingHappened();
        assertThat(auditedBy(analyst)).containsExactly(
                refusal("LIST_CASES", reason), refusal("READ_CASE", reason), refusal("RESOLVE_CASE", reason),
                refusal("LIST_SET_ASIDE_EVENTS", reason), refusal("REPLAY_EVENT", reason),
                refusal("LIST_CASES", reason), refusal("READ_CASE", reason), refusal("LIST_SET_ASIDE_EVENTS", reason),
                refusal("RESOLVE_CASE", reason), refusal("REPLAY_EVENT", reason),
                refusal("RESOLVE_CASE", reason), refusal("REPLAY_EVENT", reason),
                refusal("RESOLVE_CASE", reason), refusal("REPLAY_EVENT", reason));
        assertThat(output.getAll()).doesNotContain(token);
    }

    private void assertNothingHappened() {
        assertThat(status(opened)).isEqualTo("OPEN");
        assertThat(db.sql("SELECT requested_at IS NULL FROM set_aside_events WHERE id = ?").param(setAside)
                .query(Boolean.class).single()).isTrue();
    }

    private Audit refusal(String action, String reason) {
        return new Audit(analyst.toString(), action, "USER", analyst, "REFUSED", reason);
    }

    /** The address may hold anything, so it must not become the name of the action. */
    @Test
    void recordsAnUnknownAddressWithoutRepeatingIt() {
        assertProblem(get("/unknown/1000000001", KEYCLOAK.token(analyst, "customer")), 403);
        assertProblem(get("/unknown/1000000001", KEYCLOAK.token(analyst, "customer", "analyst")), 403);

        assertThat(auditedBy(analyst)).extracting(Audit::action).containsExactly("OTHER", "OTHER");
        assertThat(auditedBy(analyst)).extracting(Audit::reasonCode).containsExactly("WRONG_ROLE", "CONFLICTING_ROLES");
    }

    @ParameterizedTest
    @ValueSource(strings = {"customer", "customer,analyst"})
    void aRefusalThatCannotBeRecordedIsAnErrorAndNeverAccess(String roles) {
        String token = KEYCLOAK.token(analyst, roles.split(","));

        whileTheAuditLogAcceptsOnly("reason_code NOT IN ('WRONG_ROLE', 'CONFLICTING_ROLES')", () -> {
            for (HttpRequest.Builder request : everyCall()) {
                HttpResponse<String> response = send(request.header("Authorization", "Bearer " + token).build());
                assertProblem(response, 500);
                assertThat(response.body()).doesNotContain("5000.00", "cases\":", "events\":");
            }
        });
        assertNothingHappened();
    }

    @Test
    void acceptsAnAnalystWhoHasOtherRolesAndAudiences() {
        String token = KEYCLOAK.sign(TestKeycloak.claims(analyst, "offline_access", "analyst")
                .audience(List.of("account", TestKeycloak.AUDIENCE)).build());

        assertThat(everyCall()).extracting(request ->
                send(request.header("Authorization", "Bearer " + token).build()).statusCode())
                .containsExactly(200, 200, 200, 200, 202);
    }

    @Test
    void remembersNobody(CapturedOutput output) {
        HttpResponse<String> response = get("/api/cases/" + opened);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
        assertThat(output.getAll()).doesNotContain(analystToken(), "Using generated security password");
    }

    private List<HttpRequest.Builder> everyCall() {
        return List.of(HttpRequest.newBuilder(uri("/api/cases?status=OPEN")),
                HttpRequest.newBuilder(uri("/api/cases/" + opened)),
                HttpRequest.newBuilder(uri("/api/cases/" + opened + "/resolve")).header("Content-Type", "application/json")
                        .POST(BodyPublishers.ofString("{\"decision\":\"APPROVE\",\"note\":\"Checked\"}")),
                HttpRequest.newBuilder(uri("/api/set-aside-events")),
                HttpRequest.newBuilder(uri("/api/set-aside-events/" + setAside + "/replay"))
                        .POST(BodyPublishers.noBody()));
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
