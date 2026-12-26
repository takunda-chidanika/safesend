package com.safesend.gateway;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * One connection to the gateway. Java's own client would tidy up a strange address or header before sending it, and it
 * would read its settings before the gateway has set them.
 */
public final class RawHttp implements AutoCloseable {

    /** complete is false when the connection ended before the announced end of the answer. */
    public record Answer(int status, List<String> headers, String body, boolean complete) {

        public List<String> all(String name) {
            return headers.stream().filter(line -> line.toLowerCase().startsWith(name.toLowerCase() + ":"))
                    .map(line -> line.substring(name.length() + 1).strip()).toList();
        }
    }

    private final Socket socket;
    private final InputStream in;

    public RawHttp(int port) {
        try {
            socket = new Socket(InetAddress.getLoopbackAddress(), port);
            socket.setSoTimeout(30_000);
            in = new BufferedInputStream(socket.getInputStream());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Answer send(String request) {
        write(request);
        return read();
    }

    public void write(String request) {
        try {
            socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Answer read() {
        try {
            List<String> head = head(in);
            if (head.isEmpty()) {
                throw new IllegalStateException("The gateway closed the connection without an answer");
            }
            if (head.getFirst().startsWith("HTTP/1.1 100")) {
                return read();
            }
            var answer = new Answer(Integer.parseInt(head.getFirst().split(" ")[1]), head.subList(1, head.size()), "", true);
            var body = new ByteArrayOutputStream();
            boolean complete = copyBody(in, answer.all("Transfer-Encoding").contains("chunked"),
                    answer.all("Content-Length").stream().findFirst().map(Integer::valueOf).orElse(0), body);
            return new Answer(answer.status(), answer.headers(), body.toString(StandardCharsets.UTF_8), complete);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The lines before the body, or nothing if the connection has ended. */
    static List<String> head(InputStream in) throws IOException {
        var lines = new ArrayList<String>();
        for (String line = line(in); line != null && !line.isEmpty(); line = line(in)) {
            lines.add(line);
        }
        return lines;
    }

    /** False if the connection ended too early. */
    static boolean copyBody(InputStream in, boolean chunked, int length, ByteArrayOutputStream body) throws IOException {
        if (!chunked) {
            return copy(in, length, body);
        }
        while (true) {
            String size = line(in);
            if (size == null || size.isEmpty()) {
                return false;
            }
            int bytes = Integer.parseInt(size, 16);
            if (!copy(in, bytes, body) || line(in) == null) {
                return false;
            }
            if (bytes == 0) {
                return true;
            }
        }
    }

    private static boolean copy(InputStream in, int length, ByteArrayOutputStream body) throws IOException {
        try {
            byte[] bytes = in.readNBytes(length);
            body.write(bytes);
            return bytes.length == length;
        } catch (IOException e) {
            return false;
        }
    }

    private static String line(InputStream in) throws IOException {
        var line = new ByteArrayOutputStream();
        for (int next = in.read(); next != '\n'; next = in.read()) {
            if (next == -1) {
                return null;
            }
            if (next != '\r') {
                line.write(next);
            }
        }
        return line.toString(StandardCharsets.ISO_8859_1);
    }
}
