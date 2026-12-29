package com.safesend.cases.exception;

import com.safesend.cases.domain.CaseRefused;
import com.safesend.cases.domain.InvalidNote;
import com.safesend.cases.enums.RefusalReason;
import java.util.List;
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
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Turns errors into problem details. Never repeats a value from the request, in the answer or in the log. */
@RestControllerAdvice
class ApiErrorHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiErrorHandler.class);

    @ExceptionHandler
    ProblemDetail refused(CaseRefused refused) {
        ProblemDetail problem = refused.reason() == RefusalReason.CASE_NOT_FOUND
                ? problem(HttpStatus.NOT_FOUND, "Case not found")
                : problem(HttpStatus.CONFLICT, "Someone has already decided about this case. Read it to see how.");
        problem.setProperty("code", refused.reason());
        return problem;
    }

    @ExceptionHandler
    ProblemDetail badNote(InvalidNote error) {
        log.info("Request answered with 400, {}", error.getClass().getSimpleName());
        return invalid(List.of("note " + error.getMessage()));
    }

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

    /** Only names and fixed messages, because the rejected value may hold anything. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException error,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = invalid(error.getFieldErrors().stream()
                .map(field -> field.getField() + " " + field.getDefaultMessage()).sorted().toList());
        return handleExceptionInternal(error, problem, headers, status, request);
    }

    /** The only typed values are the IDs of a case or an event. Spring's own message would repeat what was sent. */
    @Override
    protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException error, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "The ID in the address must be a UUID");
        return handleExceptionInternal(error, problem, headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception error, Object body, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        log.info("Request answered with {}, {}", status.value(), error.getClass().getSimpleName());
        return super.handleExceptionInternal(error, body, headers, status, request);
    }

    private static ProblemDetail invalid(List<String> errors) {
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "The request is not valid");
        problem.setProperty("errors", errors);
        return problem;
    }

    private static ProblemDetail problem(HttpStatus status, String detail) {
        return ProblemDetail.forStatusAndDetail(status, detail);
    }
}
