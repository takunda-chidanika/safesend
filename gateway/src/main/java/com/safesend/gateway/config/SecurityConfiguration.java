package com.safesend.gateway.config;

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
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.AuthenticationEntryPointFailureHandler;
import org.springframework.util.StringUtils;

/**
 * Who may pass the gateway. Copied from the wallet, because services share only contracts/. The service behind it still
 * checks every token again.
 */
@Configuration
class SecurityConfiguration {

    private static final String AUDIENCE = "safesend-api";

    private static final Duration KEYS_FRESH_FOR = Duration.ofMinutes(5);
    private static final int CONNECT_TIMEOUT_MILLIS = 1_000;
    private static final int READ_TIMEOUT_MILLIS = 2_000;
    /** Longer than one attempt, so that those who wait can use its result. */
    private static final long WAIT_FOR_OTHER_REQUEST_MILLIS = 4_000;

    /**
     * Checks no roles. The services refuse a wrong role and write that to their audit logs. If the gateway refused it
     * first, they would never see the attempt, and the entry would be missing.
     */
    @Bean
    SecurityFilterChain closedByDefault(HttpSecurity http, JwtDecoder decoder, AuthenticationEntryPoint notLoggedIn,
            AccessDeniedHandler closed) {
        return http
                .authorizeHttpRequests(calls -> calls
                        // The answer to a request that was already refused or failed, not a new request.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.POST, GatewayRoutes.TRANSFERS).authenticated()
                        .requestMatchers(HttpMethod.GET, GatewayRoutes.TRANSFERS, GatewayRoutes.TRANSFER).authenticated()
                        .requestMatchers(HttpMethod.GET, GatewayRoutes.ACCOUNTS, GatewayRoutes.ACCOUNT).authenticated()
                        .requestMatchers(HttpMethod.GET, GatewayRoutes.CASES, GatewayRoutes.CASE).authenticated()
                        .requestMatchers(HttpMethod.POST, GatewayRoutes.RESOLVE).authenticated()
                        .requestMatchers(HttpMethod.GET, GatewayRoutes.SET_ASIDE_EVENTS).authenticated()
                        .requestMatchers(HttpMethod.POST, GatewayRoutes.REPLAY).authenticated()
                        .requestMatchers(HttpMethod.GET, GatewayRoutes.COMPARISON).authenticated()
                        .anyRequest().denyAll())
                .addFilter(tokenFilter(decoder, notLoggedIn))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(notLoggedIn).accessDeniedHandler(closed))
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Another website can make a browser send a cookie, but not this token. There is no cookie to protect.
                .csrf(AbstractHttpConfigurer::disable)
                // Spring answers /logout without a token by default.
                .logout(AbstractHttpConfigurer::disable)
                .build();
    }

    /**
     * Spring's own filter, without its oauth2ResourceServer shortcut. That one also opens
     * /.well-known/oauth-protected-resource to everyone, and answers 500 when the keys cannot be fetched.
     */
    private static BearerTokenAuthenticationFilter tokenFilter(JwtDecoder decoder, AuthenticationEntryPoint notLoggedIn) {
        var failures = new AuthenticationEntryPointFailureHandler(notLoggedIn);
        failures.setRethrowAuthenticationServiceException(false);
        var filter = new BearerTokenAuthenticationFilter(new ProviderManager(new JwtAuthenticationProvider(decoder)));
        filter.setAuthenticationEntryPoint(notLoggedIn);
        filter.setAuthenticationFailureHandler(failures);
        return filter;
    }

    /** Contacts nobody yet. The issuer is only compared, because the gateway cannot reach the browser's address. */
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
