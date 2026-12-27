package com.safesend.cases.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.safesend.cases.TestKeycloak;
import com.safesend.cases.TestKeycloak.State;
import java.net.MalformedURLException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class KeycloakKeysTest {

    /** What takes minutes in the service takes milliseconds here. */
    private static final Duration SOON_OLD = Duration.ofMillis(50);
    /** Never old during a test, so only an unknown key is a reason to ask again. */
    private static final Duration FRESH = Duration.ofMinutes(5);

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"FAILING", "HANGING"})
    void oldKeysStayInUseWhileKeycloakIsDown(State down) throws Exception {
        try (var keycloak = new TestKeycloak()) {
            var keys = keys(keycloak, SOON_OLD);
            assertThat(find(keys, TestKeycloak.KEY_ID)).hasSize(1);

            keycloak.become(down);
            Thread.sleep(SOON_OLD.multipliedBy(2).toMillis());

            assertThat(find(keys, TestKeycloak.KEY_ID)).hasSize(1);
            assertThat(keycloak.requests()).as("it did ask again").isGreaterThan(1);
        }
    }

    @Test
    void asksAgainForAnUnknownKeyEachTimeAndKeepsTheOthers() throws Exception {
        try (var keycloak = new TestKeycloak()) {
            var keys = keys(keycloak, FRESH);
            assertThat(find(keys, TestKeycloak.KEY_ID)).hasSize(1);
            assertThat(keycloak.requests()).isEqualTo(1);

            for (int i = 1; i <= 5; i++) {
                assertThat(find(keys, "invented-" + i)).isEmpty();
                assertThat(keycloak.requests()).as("after invented name %d", i).isEqualTo(1 + i);
            }

            assertThat(find(keys, TestKeycloak.KEY_ID)).hasSize(1);
            assertThat(keycloak.requests()).as("a known key needs no request").isEqualTo(6);
        }
    }

    @Test
    void findsANewSigningKeyAtOnceWhileTheOldOnesAreStillFresh() throws Exception {
        try (var keycloak = new TestKeycloak()) {
            var keys = keys(keycloak, FRESH);
            assertThat(find(keys, TestKeycloak.KEY_ID)).hasSize(1);

            keycloak.changeKey("new-key");

            assertThat(find(keys, "new-key")).containsExactly(keycloak.key().toPublicJWK());
            assertThat(find(keys, TestKeycloak.KEY_ID)).as("the old key is gone").isEmpty();
        }
    }

    private static JWKSource<SecurityContext> keys(TestKeycloak keycloak, Duration freshFor)
            throws MalformedURLException {
        return SecurityConfiguration.keycloakKeys(URI.create(keycloak.keysUrl()).toURL(), freshFor);
    }

    private static List<JWK> find(JWKSource<SecurityContext> keys, String id) throws JOSEException {
        return keys.get(new JWKSelector(new JWKMatcher.Builder().keyID(id).build()), null);
    }
}
