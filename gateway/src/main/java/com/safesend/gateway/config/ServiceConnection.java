package com.safesend.gateway.config;

import java.net.http.HttpClient;
import java.net.http.HttpClient.Redirect;
import java.net.http.HttpClient.Version;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;

/**
 * How the gateway talks to the services. A payment or a decision is never sent twice: there is no
 * retry filter, and this client is chosen by hand, because Java's older one can send a POST again when a kept connection
 * turns out to be closed.
 *
 * <p>All services share the client, and one that hangs does not hold up the other. Java keeps the connections of each
 * address apart and does not limit their number, and the time limits count for each call.
 */
@Configuration
class ServiceConnection {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(1);
    /** For the whole call. Shorter than the 15 seconds of NGINX, so that the customer gets the gateway's clear answer. */
    private static final Duration ANSWER_TIMEOUT = Duration.ofSeconds(10);

    // Java reads these once, when the first client is made. They cannot be set on the client itself.
    static {
        // The default, but a setting from outside must not be able to switch on that a POST is sent again.
        System.setProperty("jdk.httpclient.enableAllMethodRetry", "false");
        System.setProperty("jdk.httpclient.disableRetryConnect", "true");
        // Seconds. The wallet and the case service close an idle connection after 20, and a payment sent at that moment
        // would be lost.
        System.setProperty("jdk.httpclient.keepalive.timeout", "10");
    }

    /** Spring Cloud Gateway uses this instead of choosing a client by what is on the classpath. */
    @Bean
    ClientHttpRequestFactory serviceClient() {
        HttpClient client = HttpClient.newBuilder()
                // HTTP/2 has a case in which Java sends a POST again.
                .version(Version.HTTP_1_1)
                .followRedirects(Redirect.NEVER)
                // Otherwise a proxy setting of the machine would send the tokens there.
                .proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(ANSWER_TIMEOUT);
        // Otherwise Spring asks for a compressed answer and unpacks it.
        factory.enableCompression(false);
        return factory;
    }
}
