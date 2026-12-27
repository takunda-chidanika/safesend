package com.safesend.cases.exception;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Turns errors into problem details. Never repeats a value from the request, in the answer or in the log. */
@RestControllerAdvice
class ApiErrorHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiErrorHandler.class);

    /** Spring's own header says what exactly is wrong with the token, and names the service's internal address. */
    @ExceptionHandler
    ResponseEntity<ProblemDetail> notLoggedIn(AuthenticationException error) {
        log.info("Request answered with 401, {}", error.getClass().getSimpleName());
        String challenge = error instanceof OAuth2AuthenticationException ? "Bearer error=\"invalid_token\"" : "Bearer";
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).header(HttpHeaders.WWW_AUTHENTICATE, challenge)
                .body(problem(HttpStatus.UNAUTHORIZED, "This call needs a valid access token"));
    }

    @ExceptionHandler
    ProblemDetail tokenCannotBeChecked(AuthenticationServiceException error) {
        log.warn("Request answered with 503, because Keycloak's keys cannot be fetched: {}",
                NestedExceptionUtils.getMostSpecificCause(error).toString());
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "The access token cannot be checked right now. Try again later.");
    }

    @ExceptionHandler
    ProblemDetail wrongRole(AccessDeniedException error) {
        log.info("Request answered with 403, {}", error.getClass().getSimpleName());
        return problem(HttpStatus.FORBIDDEN, "Your role does not allow this");
    }

    @ExceptionHandler
    ProblemDetail unexpected(Exception error) {
        log.error("Request failed", error);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong. Try again later.");
    }

    /** The only typed values are the case ID and the status. Spring's own message would repeat what was sent. */
    @Override
    protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException error, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        String detail = error.getRequiredType() == UUID.class
                ? "The ID in the address must be a UUID" : "This status does not exist";
        return handleExceptionInternal(error, problem(HttpStatus.BAD_REQUEST, detail), headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception error, Object body, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        log.info("Request answered with {}, {}", status.value(), error.getClass().getSimpleName());
        return super.handleExceptionInternal(error, body, headers, status, request);
    }

    private static ProblemDetail problem(HttpStatus status, String detail) {
        return ProblemDetail.forStatusAndDetail(status, detail);
    }
}
