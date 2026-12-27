package com.safesend.gateway.filter;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.cloud.gateway.server.mvc.common.MvcUtils;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * The body of a service's answer, with its own error for when the service breaks off. Java's error for that looks to
 * Spring like a caller who has left. Spring then ends the answer normally, and half an answer would look complete.
 */
public final class ServiceAnswer extends FilterInputStream {

    /** Carries no cause, because Spring looks at that as well. */
    public static final class BrokeOff extends IOException {

        private BrokeOff(IOException cause) {
            super("The service broke off its answer, " + cause.getClass().getSimpleName());
        }
    }

    private ServiceAnswer(InputStream body) {
        super(body);
    }

    public static ServerResponse watch(ServerRequest request, ServerResponse response) {
        InputStream body = MvcUtils.getAttribute(request, MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR);
        MvcUtils.putAttribute(request, MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR, new ServiceAnswer(body));
        return response;
    }

    @Override
    public int read() throws IOException {
        try {
            return super.read();
        } catch (IOException e) {
            throw new BrokeOff(e);
        }
    }

    @Override
    public int read(byte[] target, int offset, int length) throws IOException {
        try {
            return super.read(target, offset, length);
        } catch (IOException e) {
            throw new BrokeOff(e);
        }
    }
}
