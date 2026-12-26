package com.safesend.wallet.exception;

import com.safesend.wallet.domain.TransferRefused;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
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

    @ExceptionHandler
    ProblemDetail refused(TransferRefused refused) {
        ProblemDetail problem = switch (refused.reason()) {
            case SENDER_NOT_FOUND, RECIPIENT_NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "Account not found");
            case IDEMPOTENCY_KEY_REUSED -> problem(HttpStatus.CONFLICT, "This key was used for a different payment");
            case SAME_ACCOUNT -> problem(HttpStatus.UNPROCESSABLE_CONTENT, "Sender and recipient are the same account");
            case INSUFFICIENT_FUNDS -> problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not enough money available");
        };
        problem.setProperty("code", refused.reason());
        return problem;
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
