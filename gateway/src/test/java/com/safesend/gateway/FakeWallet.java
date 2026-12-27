package com.safesend.gateway;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

/** A wallet on a raw socket, which also plays the case service and the fraud service. It records every byte that arrives, and can break a connection at any moment. */
public final class FakeWallet implements AutoCloseable {

    public static final String ACCEPTED = answer("202 Accepted", "{\"status\":\"PENDING\"}");

    /** What the wallet does after it has read one whole request. */
    @FunctionalInterface
    public interface Reaction {
        void to(Socket caller) throws IOException;

        static Reaction send(String answer) {
            return caller -> caller.getOutputStream().write(answer.getBytes(StandardCharsets.ISO_8859_1));
        }

        static Reaction sendThenClose(String start) {
            return caller -> {
                send(start).to(caller);
                caller.close();
            };
        }

        static Reaction reset() {
            return caller -> {
                caller.setSoLinger(true, 0);
                caller.close();
            };
        }
    }

    /** One request. The connections are numbered from 1. */
    public record Received(int connection, String requestLine, List<String> headers, byte[] body) {

        public List<String> all(String name) {
            return headers.stream().filter(line -> line.toLowerCase().startsWith(name.toLowerCase() + ":"))
                    .map(line -> line.substring(name.length() + 1).strip()).toList();
        }

        public String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    private final ServerSocket server;
    private final AtomicInteger connections = new AtomicInteger();
    private final List<Integer> ended = new CopyOnWriteArrayList<>();
    private final AtomicInteger arrived = new AtomicInteger();
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private final BlockingQueue<Reaction> reactions = new LinkedBlockingQueue<>();
    private final CountDownLatch closed = new CountDownLatch(1);

    public FakeWallet() {
        try {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Thread.ofVirtual().start(this::acceptAll);
    }

    public static String answer(String status, String body, String... headers) {
        return "HTTP/1.1 " + status + "\r\nContent-Type: application/json\r\nContent-Length: " + body.length() + "\r\n"
                + String.join("", List.of(headers).stream().map(header -> header + "\r\n").toList()) + "\r\n" + body;
    }

    public String url() {
        return "http://127.0.0.1:" + server.getLocalPort();
    }

    /** The reactions to the next requests, in this order. After them every request is accepted. */
    public void next(Reaction... next) {
        reactions.addAll(List.of(next));
    }

    public Reaction hang() {
        return caller -> {
            try {
                closed.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
    }

    /** Counts every request as soon as its headers are here, also one whose body never comes. */
    public int arrived() {
        return arrived.get();
    }

    /** The complete requests. */
    public List<Received> received() {
        return List.copyOf(received);
    }

    /** The connections that have ended, whoever closed them. */
    public List<Integer> ended() {
        return List.copyOf(ended);
    }

    public void forget() {
        arrived.set(0);
        received.clear();
        reactions.clear();
    }

    @Override
    public void close() throws IOException {
        closed.countDown();
        server.close();
    }

    private void acceptAll() {
        while (!server.isClosed()) {
            try {
                Socket caller = server.accept();
                int number = connections.incrementAndGet();
                Thread.ofVirtual().start(() -> serve(caller, number));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket caller, int number) {
        try (caller) {
            var in = new BufferedInputStream(caller.getInputStream());
            for (Received request = read(in, number); request != null; request = read(in, number)) {
                received.add(request);
                Reaction reaction = reactions.poll();
                (reaction == null ? Reaction.send(ACCEPTED) : reaction).to(caller);
                if (caller.isClosed()) {
                    break;
                }
            }
        } catch (IOException e) {
            // The gateway or the reaction broke the connection. The tests look at what was received before that.
        } finally {
            ended.add(number);
        }
    }

    private Received read(InputStream in, int number) throws IOException {
        List<String> head = RawHttp.head(in);
        if (head.isEmpty()) {
            return null;
        }
        arrived.incrementAndGet();
        var request = new Received(number, head.getFirst(), head.subList(1, head.size()), new byte[0]);
        var body = new ByteArrayOutputStream();
        if (!RawHttp.copyBody(in, request.all("Transfer-Encoding").contains("chunked"),
                request.all("Content-Length").stream().findFirst().map(Integer::valueOf).orElse(0), body)) {
            throw new IOException("The body is not complete");
        }
        return new Received(number, request.requestLine(), request.headers(), body.toByteArray());
    }
}
