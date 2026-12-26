package com.safesend.gateway.filter;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.function.ServerRequest;

/**
 * What the wallet gets to see of a request: the address without its query, the headers that it uses, and the body.
 * Everything else, such as a faked X-Forwarded-For, is left out by default.
 */
public final class WalletRequest extends HttpServletRequestWrapper {

    /** The same limit as in NGINX. */
    private static final int MAX_BODY_BYTES = 16 * 1024;
    private static final List<String> HEADERS = List.of(HttpHeaders.AUTHORIZATION, "Idempotency-Key", "API-Version",
            HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT);

    private final byte[] body;
    private final ServletInputStream input;

    private WalletRequest(HttpServletRequest request, byte[] body) {
        super(request);
        this.body = body;
        this.input = new Body(body);
    }

    /** Reads the whole body first, so the wallet never gets half a request from a caller who breaks off. */
    public static ServerRequest of(ServerRequest request) {
        HttpServletRequest original = request.servletRequest();
        return ServerRequest.create(new WalletRequest(original, readBody(original)), request.messageConverters());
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
        return Collections.enumeration(HEADERS.stream().filter(name -> super.getHeader(name) != null).toList());
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
        return isPassedOn(name) ? super.getHeaders(name) : Collections.emptyEnumeration();
    }

    @Override
    public String getHeader(String name) {
        return isPassedOn(name) ? super.getHeader(name) : null;
    }

    private static boolean isPassedOn(String name) {
        return HEADERS.stream().anyMatch(name::equalsIgnoreCase);
    }

    @Override
    public String getQueryString() {
        return null;
    }

    @Override
    public Map<String, String[]> getParameterMap() {
        return Map.of();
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
