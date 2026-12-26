package com.safesend.wallet.exception;

import com.safesend.wallet.domain.TransferRefused;
import com.safesend.wallet.enums.RefusalReason;
import java.util.stream.Stream;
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
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Turns errors into problem details. Never repeats a value from the request, in the answer or in the log. */
@RestControllerAdvice
class ApiErrorHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiErrorHandler.class);
    private static final String WRONG_ROLE = "Your role does not allow this";

    @ExceptionHandler
    ProblemDetail refused(TransferRefused refused) {
        // The caller must not learn that the account exists. Only the audit log and the technical log say NOT_OWNER.
        RefusalReason shown = refused.reason() == RefusalReason.NOT_OWNER
                ? RefusalReason.SENDER_NOT_FOUND : refused.reason();
        ProblemDetail problem = switch (shown) {
            case NOT_OWNER, SENDER_NOT_FOUND, RECIPIENT_NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "Account not found");
            case WRONG_ROLE -> problem(HttpStatus.FORBIDDEN, WRONG_ROLE);
            case IDEMPOTENCY_KEY_REUSED -> problem(HttpStatus.CONFLICT, "This key was used for a different payment");
            case SAME_ACCOUNT -> problem(HttpStatus.UNPROCESSABLE_CONTENT, "Sender and recipient are the same account");
            case INSUFFICIENT_FUNDS -> problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not enough money available");
        };
        problem.setProperty("code", shown);
        return problem;
    }

    /** Spring's own header says what exactly is wrong with the token, and names the wallet's internal address. */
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
        return problem(HttpStatus.FORBIDDEN, WRONG_ROLE);
    }

    @ExceptionHandler
    ProblemDetail unexpected(Exception error) {
        log.error("Request failed", error);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong. Retry with the same Idempotency-Key.");
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException error,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        error.getBody().setProperty("errors", error.getParameterValidationResults().stream()
                .flatMap(ApiErrorHandler::describe).sorted().toList());
        return super.handleHandlerMethodValidationException(error, headers, status, request);
    }

    /** Every typed value in an address is an ID. Spring's own message repeats it, and it may be an account number. */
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

    /** Only names and fixed messages, because the rejected value may be an account number. */
    private static Stream<String> describe(ParameterValidationResult result) {
        String parameter = result.getMethodParameter().getParameterName();
        return result.getResolvableErrors().stream().map(error ->
                (error instanceof FieldError field ? field.getField() : parameter) + " " + error.getDefaultMessage());
    }

    private static ProblemDetail problem(HttpStatus status, String detail) {
        return ProblemDetail.forStatusAndDetail(status, detail);
    }
}
