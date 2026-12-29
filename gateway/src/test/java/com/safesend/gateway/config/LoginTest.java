package com.safesend.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.safesend.gateway.FakeWallet;
import com.safesend.gateway.FakeWallet.Reaction;
import com.safesend.gateway.GatewayTest;
import com.safesend.gateway.RawHttp.Answer;
import com.safesend.gateway.TestKeycloak;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class LoginTest extends GatewayTest {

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
                String signed = KEYCLOAK.token(UUID.randomUUID(), "customer");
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
    void aBadTokenNeverReachesTheWallet(BadToken bad, CapturedOutput output) throws JOSEException {
        String token = bad.forCustomer(customer);

        for (String call : everyCall(login(token))) {
            Answer answer = send(call);

            assertProblem(answer, 401);
            assertThat(answer.all("WWW-Authenticate")).containsExactly("Bearer error=\"invalid_token\"");
            assertThat(answer.body()).doesNotContain(token);
        }
        assertThat(WALLET.arrived()).isZero();
        assertThat(CASE_SERVICE.arrived()).isZero();
        assertThat(FRAUD.arrived()).isZero();
        assertThat(output.getAll()).contains("answered with 401").doesNotContain(token, customer.toString());
    }

    @Test
    void aCallWithoutATokenNeverReachesTheWallet() {
        for (String call : everyCall("X-User-Id: " + customer)) {
            Answer answer = send(call);

            assertProblem(answer, 401);
            assertThat(answer.all("WWW-Authenticate")).containsExactly("Bearer");
        }
        assertThat(WALLET.arrived()).isZero();
        assertThat(CASE_SERVICE.arrived()).isZero();
        assertThat(FRAUD.arrived()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer", "Bearer ", "Bearer a b", "Basic Y3VzdG9tZXI6cGFzc3dvcmQ=", "nothing"})
    void anotherKindOfLoginNeverReachesTheWallet(String authorization) {
        for (String call : everyCall("Authorization: " + authorization)) {
            assertProblem(send(call), 401);
        }
        assertThat(WALLET.arrived()).isZero();
        assertThat(CASE_SERVICE.arrived()).isZero();
        assertThat(FRAUD.arrived()).isZero();
    }

    @Test
    void aTokenCountsOnlyInItsHeader() {
        assertProblem(send(request("GET " + ACCOUNT + "?access_token=" + token)), 401);
        assertProblem(send(post("/api/transfers", "access_token=" + token,
                "Content-Type: application/x-www-form-urlencoded")), 401);
        assertThat(WALLET.arrived()).isZero();
        assertThat(CASE_SERVICE.arrived()).isZero();
        assertThat(FRAUD.arrived()).isZero();
    }

    /** Looking for a fitting answer format must not change the status. */
    @ParameterizedTest
    @ValueSource(strings = {"text/html", "image/png", "not a type"})
    void refusesWhateverFormatIsAskedFor(String accept) {
        assertThat(send(request("GET " + ACCOUNT, "Accept: " + accept)).status()).isEqualTo(401);
        assertThat(send(request("GET /unknown", "Accept: " + accept, login(token))).status()).isEqualTo(404);
    }

    /** Otherwise the refusal would be missing from the audit log of the service. */
    @ParameterizedTest
    @ValueSource(strings = {"customer", "analyst", "internal", ""})
    void aWrongRoleReachesTheWalletWhichRefusesAndRecordsIt(String role) {
        String other = KEYCLOAK.token(customer, role);

        for (String call : everyCall(login(other))) {
            WALLET.next(Reaction.send(FakeWallet.answer("403 Forbidden", "{\"detail\":\"from the wallet\"}")));
            CASE_SERVICE.next(Reaction.send(FakeWallet.answer("403 Forbidden", "{\"detail\":\"from the wallet\"}")));
            FRAUD.next(Reaction.send(FakeWallet.answer("403 Forbidden", "{\"detail\":\"from the wallet\"}")));
            Answer answer = send(call);

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.body()).isEqualTo("{\"detail\":\"from the wallet\"}");
        }
        assertThat(WALLET.received()).hasSize(5);
        assertThat(CASE_SERVICE.received()).hasSize(5);
        assertThat(FRAUD.received()).hasSize(1);
        for (FakeWallet service : List.of(WALLET, CASE_SERVICE, FRAUD)) {
            assertThat(service.received())
                    .allSatisfy(call -> assertThat(call.all("Authorization")).containsExactly("Bearer " + other));
        }
    }

    @Test
    void acceptsATokenWithMoreAudiences() {
        String more = KEYCLOAK.sign(TestKeycloak.claims(customer, "customer")
                .audience(List.of("account", TestKeycloak.AUDIENCE)).build());

        for (String call : everyCall(login(more))) {
            assertThat(send(call).status()).isEqualTo(202);
        }
    }

    @Test
    void remembersNobody(CapturedOutput output) {
        Answer answer = send(request("GET " + ACCOUNT, login(token)));

        assertThat(answer.all("Set-Cookie")).isEmpty();
        assertProblem(send(request("GET " + ACCOUNT)), 401);
        assertThat(output.getAll()).doesNotContain(token, "Using generated security password");
    }

    private static List<String> everyCall(String header) {
        return List.of(post("/api/transfers", PAYMENT, header, "Content-Type: application/json", "Idempotency-Key: key"),
                request("GET " + TRANSFER, header), request("GET " + ACCOUNT, header),
                request("GET " + TRANSFERS, header), request("GET " + ACCOUNTS, header),
                request("GET " + CASES + "?status=OPEN", header), request("GET " + CASE, header),
                post(CASE + "/resolve", DECISION, header, "Content-Type: application/json"),
                request("GET " + SET_ASIDE, header), post(REPLAY, "", header), request("GET " + COMPARISON, header));
    }
}
