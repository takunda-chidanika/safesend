package com.safesend.gateway.filter;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.function.ServerRequest;

/**
 * What a service gets to see of a request: the address without its query, the headers that it uses, and the body.
 * Everything else, such as a faked X-Forwarded-For, is left out by default. Only the list of cases gets a parameter.
 */
public final class ServiceRequest extends HttpServletRequestWrapper {

    /** The same limit as in NGINX. */
    private static final int MAX_BODY_BYTES = 16 * 1024;
    private static final List<String> WALLET_HEADERS = List.of(HttpHeaders.AUTHORIZATION, "Idempotency-Key",
            "API-Version", HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT);
    private static final List<String> CASE_HEADERS = List.of(HttpHeaders.AUTHORIZATION, "API-Version",
            HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT);
    /** No Content-Type, because no body goes along. */
    private static final List<String> COMPARISON_HEADERS = List.of(HttpHeaders.AUTHORIZATION, "API-Version",
            HttpHeaders.ACCEPT);
    private static final String STATUS = "status";
    /** The only status that the case service can list. */
    private static final String OPEN = "OPEN";

    private final List<String> headers;
    private final Map<String, String[]> parameters;
    private final byte[] body;
    private final ServletInputStream input;

    private ServiceRequest(HttpServletRequest request, List<String> headers, Map<String, String[]> parameters,
            byte[] body) {
        super(request);
        this.headers = headers;
        this.parameters = parameters;
        this.body = body;
        this.input = new Body(body);
    }

    public static ServerRequest forTheWallet(ServerRequest request) {
        return copy(request, WALLET_HEADERS, Map.of());
    }

    public static ServerRequest forTheCaseService(ServerRequest request) {
        return copy(request, CASE_HEADERS, Map.of());
    }

    public static ServerRequest forTheListOfCases(ServerRequest request) {
        return copy(request, CASE_HEADERS, knownStatus(request.servletRequest().getQueryString()));
    }

    /** The comparison takes no body. One that is sent anyway is left out, and not even read here. */
    public static ServerRequest forTheComparison(ServerRequest request) {
        return ServerRequest.create(
                new ServiceRequest(request.servletRequest(), COMPARISON_HEADERS, Map.of(), new byte[0]),
                request.messageConverters());
    }

    /** Reads the whole body first, so a service never gets half a request from a caller who breaks off. */
    private static ServerRequest copy(ServerRequest request, List<String> headers, Map<String, String[]> parameters) {
        HttpServletRequest original = request.servletRequest();
        return ServerRequest.create(new ServiceRequest(original, headers, parameters, readBody(original)),
                request.messageConverters());
    }

    /**
     * Passes on the gateway's own text, never the caller's. Any other status is left out, and the case service answers
     * 400 because it is missing. The gateway does not refuse it itself: the case service checks the role first, and
     * would never see, or record, a customer who tries this. As in an address, nothing here needs encoding.
     */
    private static Map<String, String[]> knownStatus(String query) {
        if (query == null || query.contains("%")) {
            return Map.of();
        }
        List<String> given = Arrays.stream(query.split("&"))
                .filter(part -> part.equals(STATUS) || part.startsWith(STATUS + "=")).toList();
        return given.equals(List.of(STATUS + "=" + OPEN)) ? Map.of(STATUS, new String[] {OPEN}) : Map.of();
    }

    private static byte[] readBody(HttpServletRequest request) {
        byte[] body;
        try {
            body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The body could not be read", e);
        }
        if (body.length > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "The body is larger than 16 KB");
        }
        return body;
    }

    @Override
    public Enumeration<String> getHeaderNames() {
        return Collections.enumeration(headers.stream().filter(name -> super.getHeader(name) != null).toList());
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
        return isPassedOn(name) ? super.getHeaders(name) : Collections.emptyEnumeration();
    }

    @Override
    public String getHeader(String name) {
        return isPassedOn(name) ? super.getHeader(name) : null;
    }

    private boolean isPassedOn(String name) {
        return headers.stream().anyMatch(name::equalsIgnoreCase);
    }

    @Override
    public String getQueryString() {
        return null;
    }

    @Override
    public Map<String, String[]> getParameterMap() {
        return parameters;
    }

    /** Otherwise Spring adds the server's own character set to the Content-Type. */
    @Override
    public String getCharacterEncoding() {
        return null;
    }

    @Override
    public int getContentLength() {
        return body.length;
    }

    @Override
    public ServletInputStream getInputStream() {
        return input;
    }

    private static final class Body extends ServletInputStream {

        private final ByteArrayInputStream bytes;

        private Body(byte[] body) {
            bytes = new ByteArrayInputStream(body);
        }

        @Override
        public int read() {
            return bytes.read();
        }

        @Override
        public int read(byte[] target, int offset, int length) {
            return bytes.read(target, offset, length);
        }

        @Override
        public boolean isFinished() {
            return bytes.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
            throw new UnsupportedOperationException("The body is already here, so nobody needs to wait for it");
        }
    }
}
