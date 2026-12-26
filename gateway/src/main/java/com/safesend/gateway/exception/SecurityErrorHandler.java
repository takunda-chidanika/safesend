package com.safesend.gateway.exception;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.firewall.RequestRejectedHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;

/** Spring Security refuses before any route is looked up. This hands its errors to {@link ApiErrorHandler} as well. */
@Component
class SecurityErrorHandler implements AuthenticationEntryPoint, AccessDeniedHandler, RequestRejectedHandler {

    private final HandlerExceptionResolver errors;

    SecurityErrorHandler(@Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        this.errors = errors;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException error)
            throws IOException {
        answer(request, response, error);
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException error)
            throws IOException {
        answer(request, response, error);
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, RequestRejectedException error)
            throws IOException {
        answer(request, response, error);
    }

    private void answer(HttpServletRequest request, HttpServletResponse response, RuntimeException error)
            throws IOException {
        boolean answered = errors.resolveException(request, response, null, error) != null;
        if (!answered && !response.isCommitted()) {
            // Otherwise the refused caller would get an empty 200.
            response.sendError(HttpStatus.INTERNAL_SERVER_ERROR.value());
        }
    }
}
