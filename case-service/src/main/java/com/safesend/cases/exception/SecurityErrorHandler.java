package com.safesend.cases.exception;

import com.safesend.cases.enums.RefusalReason;
import com.safesend.cases.service.RefusedAccessService;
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

    /** The names in the audit log. Never the address itself, because it may hold anything. */
    private static final Map<RequestMatcher, String> ACTIONS = Map.of(
            call(HttpMethod.GET, "/api/cases"), "LIST_CASES",
            call(HttpMethod.GET, "/api/cases/{id}"), "READ_CASE",
            // Spring answers HEAD like GET, without the body.
            call(HttpMethod.HEAD, "/api/cases"), "LIST_CASES",
            call(HttpMethod.HEAD, "/api/cases/{id}"), "READ_CASE",
            call(HttpMethod.GET, "/api/set-aside-events"), "LIST_SET_ASIDE_EVENTS",
            call(HttpMethod.HEAD, "/api/set-aside-events"), "LIST_SET_ASIDE_EVENTS",
            // With any method.
            PathPatternRequestMatcher.withDefaults().matcher("/api/cases/{id}/resolve"), "RESOLVE_CASE",
            PathPatternRequestMatcher.withDefaults().matcher("/api/set-aside-events/{id}/replay"), "REPLAY_EVENT");
    private static final String OTHER_ACTION = "OTHER";
    private static final String ANALYST = "analyst";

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

    /** If the refusal cannot be recorded, the caller gets an error and not the refusal. */
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException refused)
            throws IOException {
        RuntimeException result = refused;
        try {
            refusals.record(UUID.fromString(request.getUserPrincipal().getName()), action(request), reason(request));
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

    /** An analyst is refused only for being a customer as well. */
    private static RefusalReason reason(HttpServletRequest request) {
        return request.isUserInRole(ANALYST) ? RefusalReason.CONFLICTING_ROLES : RefusalReason.WRONG_ROLE;
    }

    private static String action(HttpServletRequest request) {
        return ACTIONS.entrySet().stream().filter(call -> call.getKey().matches(request)).map(Map.Entry::getValue)
                .findFirst().orElse(OTHER_ACTION);
    }

    private static RequestMatcher call(HttpMethod method, String path) {
        return PathPatternRequestMatcher.withDefaults().matcher(method, path);
    }
}
