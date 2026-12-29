package com.safesend.cases.config;

import com.safesend.cases.domain.NoSummary;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/** How this service asks fraud for summaries: on its own thread, with its own login and with time limits. */
@Configuration
class SummaryConfiguration {

    private static final String LOGIN = "fraud";
    private static final Duration CONNECT_LIMIT = Duration.ofSeconds(2);
    private static final Duration TOKEN_LIMIT = Duration.ofSeconds(5);

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * The other timed jobs share one thread with the relay, which sends the analysts' decisions to the wallet. A slow
     * summary there would delay money. Not a default candidate, because Spring Boot would otherwise not make that
     * shared thread, and everything would run on this one. shutdownNow interrupts a call that hangs. Spring's own
     * scheduler would wait for it when the service stops.
     */
    @Bean(defaultCandidate = false, destroyMethod = "shutdownNow")
    ScheduledExecutorService summaryThread() {
        return ownThread("summaries-");
    }

    static ScheduledExecutorService ownThread(String name) {
        var threads = new CustomizableThreadFactory(name);
        threads.setDaemon(true);
        return Executors.newSingleThreadScheduledExecutor(threads);
    }

    /** Contacts nobody yet. Spring fetches a token when it needs one, and a new one shortly before that expires. */
    @Bean
    RestClient fraud(@Value("${cases.summaries.fraud-url}") String address,
            @Value("${cases.summaries.time-limit}") Duration limit, ClientRegistrationRepository logins,
            OAuth2AuthorizedClientService tokens) {
        if (!StringUtils.hasText(logins.findByRegistrationId(LOGIN).getClientSecret())) {
            throw new IllegalStateException("spring.security.oauth2.client.registration.fraud.client-secret is required");
        }
        var login = new OAuth2ClientHttpRequestInterceptor(tokenSource(logins, tokens));
        login.setClientRegistrationIdResolver(request -> LOGIN);
        // After a 401 the token is thrown away, so the next try gets a new one.
        login.setAuthorizationFailureHandler(OAuth2ClientHttpRequestInterceptor.authorizationFailureHandler(tokens));
        return RestClient.builder().baseUrl(address).requestFactory(within(limit))
                .requestInterceptor(sayWhyThereIsNoToken()).requestInterceptor(login).build();
    }

    /** The usual one of Spring needs a web request, and this job has none. */
    private static OAuth2AuthorizedClientManager tokenSource(ClientRegistrationRepository logins,
            OAuth2AuthorizedClientService tokens) {
        var keycloak = new RestClientClientCredentialsTokenResponseClient();
        // The same as Spring's default, plus the time limits.
        keycloak.setRestClient(RestClient.builder().requestFactory(within(TOKEN_LIMIT))
                .configureMessageConverters(converters -> converters
                        .addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler()).build());
        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(logins, tokens);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(grant -> grant.accessTokenResponseClient(keycloak)).build());
        return manager;
    }

    /** Covers the whole answer, also one that arrives very slowly. HTTP 1.1, because fraud speaks nothing newer. */
    private static ClientHttpRequestFactory within(Duration limit) {
        var http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(CONNECT_LIMIT).build();
        var requests = new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(limit);
        return requests;
    }

    /** Only the error code. Spring's own message could repeat what Keycloak sent. */
    private static ClientHttpRequestInterceptor sayWhyThereIsNoToken() {
        return (request, body, execution) -> {
            try {
                return execution.execute(request, body);
            } catch (OAuth2AuthorizationException e) {
                throw new NoSummary("Keycloak gave no token, " + e.getError().getErrorCode() + ", "
                        + NestedExceptionUtils.getMostSpecificCause(e).getClass().getSimpleName());
            }
        };
    }
}
