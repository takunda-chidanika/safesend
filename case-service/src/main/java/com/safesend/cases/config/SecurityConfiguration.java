package com.safesend.cases.config;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import jakarta.servlet.DispatcherType;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.AuthenticationEntryPointFailureHandler;
import org.springframework.util.StringUtils;

/** Who may call the case service: an analyst who is not also a customer. */
@Configuration
class SecurityConfiguration {

    private static final String AUDIENCE = "safesend-api";
    private static final String ANALYST = "analyst";
    private static final String CUSTOMER = "customer";

    private static final Duration KEYS_FRESH_FOR = Duration.ofMinutes(5);
    private static final int CONNECT_TIMEOUT_MILLIS = 1_000;
    private static final int READ_TIMEOUT_MILLIS = 2_000;
    /** Longer than one attempt, so that those who wait can use its result. */
    private static final long WAIT_FOR_OTHER_REQUEST_MILLIS = 4_000;

    @Bean
    SecurityFilterChain onlyAnalystsByDefault(HttpSecurity http, JwtDecoder decoder, AuthenticationEntryPoint notLoggedIn,
            AccessDeniedHandler wrongRole) {
        return http
                .authorizeHttpRequests(calls -> calls
                        // The answer to a request that was already refused or failed, not a new request.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/v3/api-docs/**", "/swagger-ui.html",
                                "/swagger-ui/**").permitAll()
                        .anyRequest().access(analystWhoIsNoCustomer()))
                .addFilter(tokenFilter(decoder, notLoggedIn))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(notLoggedIn).accessDeniedHandler(wrongRole))
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Another website can make a browser send a cookie, but not this token. There is no cookie to protect.
                .csrf(AbstractHttpConfigurer::disable)
                // Spring answers /logout without a token by default.
                .logout(AbstractHttpConfigurer::disable)
                .build();
    }

    /** With both roles, someone could decide about their own payment. */
    private static AuthorizationManager<RequestAuthorizationContext> analystWhoIsNoCustomer() {
        return AuthorizationManagers.allOf(AuthorityAuthorizationManager.hasRole(ANALYST),
                AuthorizationManagers.not(AuthorityAuthorizationManager.hasRole(CUSTOMER)));
    }

    /**
     * Spring's own filter, without its oauth2ResourceServer shortcut. That one also opens
     * /.well-known/oauth-protected-resource to everyone, and answers 500 when the keys cannot be fetched.
     */
    private static BearerTokenAuthenticationFilter tokenFilter(JwtDecoder decoder, AuthenticationEntryPoint notLoggedIn) {
        var user = new JwtAuthenticationConverter();
        user.setJwtGrantedAuthoritiesConverter(new KeycloakRoles());
        var provider = new JwtAuthenticationProvider(decoder);
        provider.setJwtAuthenticationConverter(user);
        var failures = new AuthenticationEntryPointFailureHandler(notLoggedIn);
        failures.setRethrowAuthenticationServiceException(false);
        var filter = new BearerTokenAuthenticationFilter(new ProviderManager(provider));
        filter.setAuthenticationEntryPoint(notLoggedIn);
        filter.setAuthenticationFailureHandler(failures);
        return filter;
    }

    /** Contacts nobody yet. The issuer is only compared, because this service cannot reach the browser's address. */
    @Bean
    JwtDecoder tokenChecks(OAuth2ResourceServerProperties properties) {
        String issuer = required(properties.getJwt().getIssuerUri(), "issuer-uri");
        String keys = required(properties.getJwt().getJwkSetUri(), "jwk-set-uri");
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSource(keycloakKeys(url(keys), KEYS_FRESH_FOR))
                .jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(claims(issuer));
        return decoder;
    }

    /**
     * Keeps the keys and asks again when they are old or a token names an unknown one. While Keycloak is down the old
     * keys stay in use, for at most 55 minutes after the last successful answer: Nimbus falls back on them for ten times
     * freshFor, and the last fallback counts as fresh once more. Keycloak's last tokens expire long before that.
     */
    static JWKSource<SecurityContext> keycloakKeys(URL address, Duration freshFor) {
        var limits = new DefaultResourceRetriever(CONNECT_TIMEOUT_MILLIS, READ_TIMEOUT_MILLIS,
                JWKSourceBuilder.DEFAULT_HTTP_SIZE_LIMIT);
        return JWKSourceBuilder.create(address, limits)
                .cache(freshFor.toMillis(), WAIT_FOR_OTHER_REQUEST_MILLIS)
                .refreshAheadCache(false)
                // With a limit, two tokens with invented key names would block a real new key for 30 seconds.
                .rateLimited(false)
                .outageTolerant(true)
                .build();
    }

    private static OAuth2TokenValidator<Jwt> claims(String issuer) {
        var time = new JwtTimestampValidator();
        time.setAllowEmptyExpiryClaim(false);
        return JwtValidators.createDefaultWithValidators(List.of(time, new JwtIssuerValidator(issuer),
                new JwtAudienceValidator(AUDIENCE),
                new JwtClaimValidator<String>(JwtClaimNames.SUB, SecurityConfiguration::isUuid)));
    }

    /** Java also reads short forms such as 1-1-1-1-1. One user must have only one spelling. */
    private static boolean isUuid(String user) {
        try {
            return user != null && UUID.fromString(user).toString().equals(user);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String required(String value, String name) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalStateException("spring.security.oauth2.resourceserver.jwt." + name
                    + " is required, because without it no token can be checked");
        }
        return value;
    }

    private static URL url(String address) {
        try {
            return URI.create(address).toURL();
        } catch (MalformedURLException e) {
            throw new IllegalArgumentException("The address of the keys is not a URL", e);
        }
    }
}
