package com.safesend.gateway.config;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;

import com.safesend.gateway.filter.WalletAnswer;
import com.safesend.gateway.filter.WalletRequest;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RequestPredicate;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/** The only calls that reach the wallet. A new one must also be opened in {@link SecurityConfiguration}. */
@Configuration
class GatewayRoutes {

    static final String TRANSFERS = "/api/transfers";
    static final String TRANSFER = "/api/transfers/{id}";
    static final String ACCOUNT = "/api/accounts/{id}";

    @Bean
    RouterFunction<ServerResponse> toTheWallet(@Value("${WALLET_URL}") String walletUrl) {
        return route("wallet")
                .route(RequestPredicates.POST(TRANSFERS).and(plainlySpelled()), http())
                .route(RequestPredicates.GET(TRANSFER).and(plainlySpelled()), http())
                .route(RequestPredicates.GET(ACCOUNT).and(plainlySpelled()), http())
                .before(WalletRequest::of)
                .before(uri(checked(walletUrl)))
                .after(WalletAnswer::watch)
                .build();
    }

    /** None of these addresses needs encoding. Without it the gateway and the wallet cannot read one differently. */
    private static RequestPredicate plainlySpelled() {
        return request -> !request.servletRequest().getRequestURI().contains("%");
    }

    private static URI checked(String walletUrl) {
        if (walletUrl.isBlank()) {
            throw new IllegalStateException("WALLET_URL is required");
        }
        if (!walletUrl.matches("http://[A-Za-z0-9.-]+(:\\d+)?")) {
            throw new IllegalStateException("WALLET_URL must look like http://wallet:8080");
        }
        return URI.create(walletUrl);
    }
}
