package com.safesend.wallet.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.safesend.wallet.TestKeycloak;
import com.safesend.wallet.TestKeycloak.State;
import java.net.MalformedURLException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** What takes minutes in the wallet, with keys that are old after 50 milliseconds. */
class KeycloakKeysTest {

    private static final Duration FRESH_FOR = Duration.ofMillis(50);

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"FAILING", "HANGING"})
    void oldKeysStayInUseWhileKeycloakIsDown(State down) throws Exception {
        try (var keycloak = new TestKeycloak()) {
            var keys = keys(keycloak);
            assertThat(find(keys, TestKeycloak.KEY_ID)).hasSize(1);

            keycloak.become(down);
            Thread.sleep(FRESH_FOR.multipliedBy(2));

            assertThat(find(keys, TestKeycloak.KEY_ID)).hasSize(1);
            assertThat(keycloak.requests()).as("it did ask again").isGreaterThan(1);
        }
    }

    @Test
    void asksAgainForAnUnknownKeyEachTimeAndKeepsTheOthers() throws Exception {
        try (var keycloak = new TestKeycloak()) {
            var keys = keys(keycloak);
            for (int i = 0; i < 5; i++) {
                assertThat(find(keys, "invented-" + i)).isEmpty();
            }
            assertThat(find(keys, TestKeycloak.KEY_ID)).hasSize(1);
        }
    }

    private static JWKSource<SecurityContext> keys(TestKeycloak keycloak) throws MalformedURLException {
        return SecurityConfiguration.keycloakKeys(URI.create(keycloak.keysUrl()).toURL(), FRESH_FOR);
    }

    private static List<JWK> find(JWKSource<SecurityContext> keys, String id) throws JOSEException {
        return keys.get(new JWKSelector(new JWKMatcher.Builder().keyID(id).build()), null);
    }
}
