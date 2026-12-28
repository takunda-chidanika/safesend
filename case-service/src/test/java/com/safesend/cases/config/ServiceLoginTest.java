package com.safesend.cases.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.cases.CaseTest;
import com.safesend.cases.TestFraud;
import com.safesend.cases.TestKeycloak;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.web.SecurityFilterChain;

/** The service can now log in elsewhere itself. That must not give anybody a new way to log in here. */
class ServiceLoginTest extends CaseTest {

    @Autowired
    private ObjectProvider<SecurityFilterChain> chains;

    @ParameterizedTest
    @ValueSource(strings = {"/oauth2/authorization/fraud", "/login/oauth2/code/fraud", "/login"})
    void opensNoLoginPageAndNoSession(String path) {
        var response = getWithoutToken(path);

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().map()).doesNotContainKeys("set-cookie", "location");
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
    }

    @Test
    void addsNoFilterChainAndNoLoginFilter() {
        assertThat(chains.stream()).singleElement().satisfies(chain -> assertThat(chain.getFilters())
                .extracting(filter -> filter.getClass().getSimpleName()).contains("BearerTokenAuthenticationFilter")
                .noneMatch(name -> name.startsWith("OAuth2") || name.contains("Login")));
    }

    @Test
    void doesNotStartWithoutItsSecret() {
        assertThatThrownBy(() -> startService("--" + TestFraud.SECRET_PROPERTY + "=",
                "--" + ISSUER_PROPERTY + "=" + TestKeycloak.ISSUER, "--" + KEYS_PROPERTY + "=" + KEYCLOAK.keysUrl())
                .close()).hasStackTraceContaining("client-secret is required");
    }
}
