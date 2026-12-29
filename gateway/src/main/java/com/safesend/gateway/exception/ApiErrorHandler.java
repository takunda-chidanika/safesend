package com.safesend.gateway.exception;

import com.safesend.gateway.filter.ServiceAnswer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns the gateway's own errors into problem details. Never repeats a value from the request, in the answer or in the
 * log. So it logs only the type of an error, because the message may hold the address with an account ID.
 */
@RestControllerAdvice
class ApiErrorHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiErrorHandler.class);
    private static final String CASES = "/api/cases";
    private static final String SET_ASIDE_EVENTS = "/api/set-aside-events";
    private static final String COMPARISON = "/api/fraud/comparison";

    /** The service did not answer. Its own refusals are answers, and pass through without coming here. */
    @ExceptionHandler
    ProblemDetail serviceFailed(ResourceAccessException error, HttpServletRequest request) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(error);
        if (isBeforeSending(error.getCause())) {
            return problem(HttpStatus.SERVICE_UNAVAILABLE, nothingSent(request), cause);
        }
        return error.getCause() instanceof HttpTimeoutException
                ? problem(HttpStatus.GATEWAY_TIMEOUT, resultUnknown(request), cause)
                : problem(HttpStatus.BAD_GATEWAY, resultUnknown(request), cause);
    }

    /** The service broke off in the middle of its answer. */
    @ExceptionHandler
    ProblemDetail answerBrokeOff(ServiceAnswer.BrokeOff error, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (response.isCommitted()) {
            // The status is already on its way. Tomcat then cuts the connection, so the answer does not look complete.
            throw error;
        }
        // Otherwise the length of the service's answer would cut off this one.
        response.setContentLengthLong(-1);
        return problem(HttpStatus.BAD_GATEWAY, resultUnknown(request), error);
    }

    /** Spring's own header says what exactly is wrong with the token. */
    @ExceptionHandler
    ResponseEntity<ProblemDetail> notLoggedIn(AuthenticationException error) {
        String challenge = error instanceof OAuth2AuthenticationException ? "Bearer error=\"invalid_token\"" : "Bearer";
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).header(HttpHeaders.WWW_AUTHENTICATE, challenge)
                .body(problem(HttpStatus.UNAUTHORIZED, "This call needs a valid access token", error));
    }

    @ExceptionHandler
    ProblemDetail tokenCannotBeChecked(AuthenticationServiceException error) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "The access token cannot be checked right now. Try again later.",
                NestedExceptionUtils.getMostSpecificCause(error));
    }

    /** The caller is logged in, but the address is not open. The gateway knows no roles, so this is never a 403. */
    @ExceptionHandler
    ProblemDetail closed(AccessDeniedException error) {
        return notFound(error);
    }

    @ExceptionHandler
    ProblemDetail strangeAddress(RequestRejectedException error) {
        return problem(HttpStatus.BAD_REQUEST, "The address is not valid", error);
    }

    @ExceptionHandler
    ProblemDetail unexpected(Exception error, HttpServletRequest request, HttpServletResponse response) throws Exception {
        if (response.isCommitted()) {
            throw error;
        }
        log.error("Request failed, {} at {}", error.getClass().getName(),
                Arrays.stream(error.getStackTrace()).findFirst().orElse(null));
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, resultUnknown(request));
    }

    /** Spring's own message repeats the address. */
    @Override
    protected ResponseEntity<Object> handleNoHandlerFoundException(NoHandlerFoundException error, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        return super.handleExceptionInternal(error, notFound(error), headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception error, Object body, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        log.info("Request answered with {}, {}", status.value(), error.getClass().getSimpleName());
        return super.handleExceptionInternal(error, body, headers, status, request);
    }

    private static String nothingSent(HttpServletRequest request) {
        String advice = "SafeSend is not available right now. Nothing was sent, so try again later.";
        return isAboutCases(request) || isAboutSetAsideEvents(request) || isTheComparison(request)
                ? advice : advice + " For a payment use the same Idempotency-Key.";
    }

    private static String resultUnknown(HttpServletRequest request) {
        if (isTheComparison(request)) {
            return "SafeSend did not answer completely. Reading the comparison changes nothing, so try again in a moment.";
        }
        if (isTheListOfSetAsideEvents(request)) {
            return "SafeSend did not answer completely. Reading the list changes nothing, so try again in a moment.";
        }
        if (isAboutSetAsideEvents(request)) {
            return "The result is unknown. It is safe to click again: a second click does nothing more.";
        }
        return isAboutCases(request)
                ? "The result is unknown. It is safe to send the same request again: the same decision with the same note"
                        + " is recognised and counts only once."
                : "The result is unknown. Send the same request again with the same Idempotency-Key.";
    }

    /** An address spelled in any other way reaches no service. */
    private static boolean isAboutCases(HttpServletRequest request) {
        return request.getRequestURI().equals(CASES) || request.getRequestURI().startsWith(CASES + "/");
    }

    private static boolean isTheListOfSetAsideEvents(HttpServletRequest request) {
        return request.getRequestURI().equals(SET_ASIDE_EVENTS);
    }

    private static boolean isAboutSetAsideEvents(HttpServletRequest request) {
        return isTheListOfSetAsideEvents(request) || request.getRequestURI().startsWith(SET_ASIDE_EVENTS + "/");
    }

    private static boolean isTheComparison(HttpServletRequest request) {
        return request.getRequestURI().equals(COMPARISON);
    }

    private static boolean isBeforeSending(Throwable error) {
        return error instanceof ConnectException || error instanceof HttpConnectTimeoutException;
    }

    private static ProblemDetail notFound(Exception error) {
        return problem(HttpStatus.NOT_FOUND, "Not found", error);
    }

    private static ProblemDetail problem(HttpStatus status, String detail, Throwable cause) {
        log.info("Request answered with {}, {}", status.value(), cause.getClass().getSimpleName());
        return ProblemDetail.forStatusAndDetail(status, detail);
    }
}
