package com.safesend.wallet.exception;

import com.safesend.wallet.service.RefusedAccessService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;

/** Spring Security refuses before any controller runs. This hands its errors to {@link ApiErrorHandler} as well. */
@Component
class SecurityErrorHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    /** The names in the audit log. Never the address itself, because it may hold an account number. */
    private static final Map<RequestMatcher, String> ACTIONS = Map.of(
            call(HttpMethod.POST, "/api/transfers"), "REQUEST_TRANSFER",
            call(HttpMethod.GET, "/api/transfers"), "LIST_TRANSFERS",
            call(HttpMethod.GET, "/api/transfers/{id}"), "READ_TRANSFER",
            call(HttpMethod.GET, "/api/accounts"), "LIST_ACCOUNTS",
            call(HttpMethod.GET, "/api/accounts/{id}"), "READ_ACCOUNT");
    private static final String OTHER_ACTION = "OTHER";

    private final RefusedAccessService refusals;
    private final HandlerExceptionResolver errors;

    SecurityErrorHandler(RefusedAccessService refusals,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        this.refusals = refusals;
        this.errors = errors;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException error)
            throws IOException {
        answer(request, response, error);
    }

    /** If the refusal cannot be recorded, the caller gets an error and not the refusal, as for a payment. */
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException refused)
            throws IOException {
        RuntimeException result = refused;
        try {
            refusals.recordWrongRole(UUID.fromString(request.getUserPrincipal().getName()), action(request));
        } catch (RuntimeException e) {
            result = e;
        }
        answer(request, response, result);
    }

    private void answer(HttpServletRequest request, HttpServletResponse response, RuntimeException error)
            throws IOException {
        boolean answered = errors.resolveException(request, response, null, error) != null;
        if (!answered && !response.isCommitted()) {
            // Otherwise the refused caller would get an empty 200.
            response.sendError(HttpStatus.INTERNAL_SERVER_ERROR.value());
        }
    }

    private static String action(HttpServletRequest request) {
        return ACTIONS.entrySet().stream().filter(call -> call.getKey().matches(request)).map(Map.Entry::getValue)
                .findFirst().orElse(OTHER_ACTION);
    }

    private static RequestMatcher call(HttpMethod method, String path) {
        return PathPatternRequestMatcher.withDefaults().matcher(method, path);
    }
}
