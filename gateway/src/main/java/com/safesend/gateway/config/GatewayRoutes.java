package com.safesend.gateway.config;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;

import com.safesend.gateway.filter.ServiceAnswer;
import com.safesend.gateway.filter.ServiceRequest;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RequestPredicate;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/** The only calls that reach a service. A new one must also be opened in {@link SecurityConfiguration}. */
@Configuration
class GatewayRoutes {

    static final String TRANSFERS = "/api/transfers";
    static final String TRANSFER = "/api/transfers/{id}";
    static final String ACCOUNTS = "/api/accounts";
    static final String ACCOUNT = "/api/accounts/{id}";
    static final String CASES = "/api/cases";
    static final String CASE = "/api/cases/{id}";
    static final String RESOLVE = "/api/cases/{id}/resolve";
    static final String SET_ASIDE_EVENTS = "/api/set-aside-events";
    static final String REPLAY = "/api/set-aside-events/{id}/replay";
    static final String COMPARISON = "/api/fraud/comparison";

    @Bean
    RouterFunction<ServerResponse> toTheWallet(@Value("${WALLET_URL}") String walletUrl) {
        return route("wallet")
                .route(RequestPredicates.POST(TRANSFERS).and(plainlySpelled()), http())
                .route(RequestPredicates.GET(TRANSFERS).and(plainlySpelled()), http())
                .route(RequestPredicates.GET(TRANSFER).and(plainlySpelled()), http())
                .route(RequestPredicates.GET(ACCOUNTS).and(plainlySpelled()), http())
                .route(RequestPredicates.GET(ACCOUNT).and(plainlySpelled()), http())
                .before(ServiceRequest::forTheWallet)
                .before(uri(checked("WALLET_URL", walletUrl)))
                .after(ServiceAnswer::watch)
                .build();
    }

    /** The list of cases has its own route, because only there a status is passed on. */
    @Bean
    RouterFunction<ServerResponse> toTheCaseService(@Value("${CASES_URL}") String casesUrl) {
        URI caseService = checked("CASES_URL", casesUrl);
        return route("list-of-cases")
                .route(RequestPredicates.GET(CASES).and(plainlySpelled()), http())
                .before(ServiceRequest::forTheListOfCases)
                .before(uri(caseService))
                .after(ServiceAnswer::watch)
                .build()
                .and(route("case")
                        .route(RequestPredicates.GET(CASE).and(plainlySpelled()), http())
                        .route(RequestPredicates.POST(RESOLVE).and(plainlySpelled()), http())
                        .route(RequestPredicates.GET(SET_ASIDE_EVENTS).and(plainlySpelled()), http())
                        .route(RequestPredicates.POST(REPLAY).and(plainlySpelled()), http())
                        .before(ServiceRequest::forTheCaseService)
                        .before(uri(caseService))
                        .after(ServiceAnswer::watch)
                        .build());
    }

    @Bean
    RouterFunction<ServerResponse> toTheFraudService(@Value("${FRAUD_URL}") String fraudUrl) {
        return route("comparison")
                .route(RequestPredicates.GET(COMPARISON).and(plainlySpelled()), http())
                .before(ServiceRequest::forTheComparison)
                .before(uri(checked("FRAUD_URL", fraudUrl)))
                .after(ServiceAnswer::watch)
                .build();
    }

    /** None of these addresses needs encoding. Without it the gateway and the service cannot read one differently. */
    private static RequestPredicate plainlySpelled() {
        return request -> !request.servletRequest().getRequestURI().contains("%");
    }

    private static URI checked(String name, String address) {
        if (address.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        if (!address.matches("http://[A-Za-z0-9.-]+(:\\d+)?")) {
            throw new IllegalStateException(name + " must look like http://name:8080");
        }
        return URI.create(address);
    }
}
