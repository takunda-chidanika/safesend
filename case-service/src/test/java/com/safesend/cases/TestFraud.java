package com.safesend.cases;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stands in for the summaries of the fraud service, and for the part of Keycloak that gives the case service its
 * token. Without another instruction every payment gets a good summary.
 */
public final class TestFraud implements AutoCloseable {

    public static final String URL_PROPERTY = "cases.summaries.fraud-url";
    public static final String TOKEN_PROPERTY = "spring.security.oauth2.client.provider.keycloak.token-uri";
    public static final String SECRET_PROPERTY = "spring.security.oauth2.client.registration.fraud.client-secret";
    /** With characters that a form or a header has to rewrite. */
    public static final String SECRET = "secret +%&=:/?#$ä";
    public static final String TEXT = "Text of the summary";

    public interface Answer {
        void send(HttpExchange exchange, UUID transferId) throws IOException, InterruptedException;
    }

    private static final JsonMapper JSON = new JsonMapper();

    private final Map<UUID, Answer> answers = new ConcurrentHashMap<>();
    private final List<UUID> asked = new CopyOnWriteArrayList<>();
    private final AtomicInteger tokens = new AtomicInteger();
    private final CountDownLatch closed = new CountDownLatch(1);
    private final HttpServer server;
    private final Set<String> accepted = ConcurrentHashMap.newKeySet();
    private volatile boolean tokensHang;
    private volatile int tokenStatus = 200;
    private volatile int tokenSeconds = 300;

    public TestFraud() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(Executors.newCachedThreadPool(work -> {
            var thread = new Thread(work);
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/token", this::token);
        server.createContext("/api/fraud/summaries", this::summary);
        server.start();
    }

    /** What a case service needs to find this server. */
    public Map<String, String> settings() {
        String address = "http://127.0.0.1:" + server.getAddress().getPort();
        return Map.of(URL_PROPERTY, address, TOKEN_PROPERTY, address + "/token", SECRET_PROPERTY, SECRET);
    }

    public String[] arguments() {
        return settings().entrySet().stream().map(setting -> "--" + setting.getKey() + "=" + setting.getValue())
                .toArray(String[]::new);
    }

    public void answer(UUID transferId, Answer answer) {
        answers.put(transferId, answer);
    }

    public int asked(UUID transferId) {
        return (int) asked.stream().filter(transferId::equals).count();
    }

    public List<UUID> asked() {
        return List.copyOf(asked);
    }

    public int tokens() {
        return tokens.get();
    }

    /** From now on Keycloak answers with this status, and its tokens last this long. */
    public void giveTokens(int status, int seconds) {
        tokensHang = false;
        tokenStatus = status;
        tokenSeconds = seconds;
    }

    /** Keycloak accepts the connection but never answers, until {@link #giveTokens} is called. */
    public void hangOnTokens() {
        tokensHang = true;
    }

    /** As after new signing keys: the tokens given out so far are refused from now on. */
    public void refuseTheCurrentToken() {
        accepted.clear();
    }

    public static Answer status(int status) {
        return (exchange, transferId) -> send(exchange, status, "{\"title\":\"" + TEXT + "\"}");
    }

    public static Answer body(String body) {
        return (exchange, transferId) -> send(exchange, 200, body);
    }

    /** Sends the headers at once and then one character at a time, for much longer than the time limit. */
    public static Answer trickling() {
        return (exchange, transferId) -> {
            exchange.sendResponseHeaders(200, 0);
            for (int i = 0; i < 100; i++) {
                exchange.getResponseBody().write(' ');
                exchange.getResponseBody().flush();
                Thread.sleep(100);
            }
        };
    }

    /** Never answers until this server is closed. */
    public Answer hanging() {
        return (exchange, transferId) -> closed.await();
    }

    /** A good answer, which a test can damage. */
    public static String good(UUID transferId) {
        return JSON.writeValueAsString(Map.of("transferId", transferId, "writtenBy", "RULES",
                "whatHappened", TEXT, "reasons", List.of(Map.of("code", "NEW_RECIPIENT", "explanation", "Why <b>new</b>"),
                        Map.of("code", "AMOUNT_UNUSUAL", "explanation", "Why unusual")),
                "whatToCheck", List.of("First point", "Second point"), "createdAt", "2026-12-28T10:15:30.123456Z"));
    }

    @Override
    public void close() {
        closed.countDown();
        server.stop(0);
    }

    private void token(HttpExchange exchange) throws IOException {
        if (tokensHang) {
            // Without closing the exchange, the caller goes on waiting.
            return;
        }
        try (exchange) {
            List<String> form = Arrays.stream(text(exchange).split("&"))
                    .map(field -> URLDecoder.decode(field, StandardCharsets.UTF_8)).toList();
            boolean known = form.contains("grant_type=client_credentials") && form.contains("client_id=case-service")
                    && form.contains("client_secret=" + SECRET);
            if (!known || tokenStatus != 200) {
                send(exchange, known ? tokenStatus : 401, "{\"error\":\"unauthorized_client\"}");
                return;
            }
            String token = "contentOfTheToken" + tokens.incrementAndGet();
            accepted.add("Bearer " + token);
            send(exchange, 200, "{\"access_token\":\"" + token + "\",\"token_type\":\"Bearer\",\"expires_in\":"
                    + tokenSeconds + "}");
        }
    }

    private void summary(HttpExchange exchange) throws IOException {
        try (exchange) {
            JsonNode request = JSON.readTree(text(exchange));
            if (!accepted.contains(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")))) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                send(exchange, 401, "{}");
                return;
            }
            if (!exchange.getRequestMethod().equals("POST") || request.size() != 1) {
                send(exchange, 400, "{}");
                return;
            }
            UUID transferId = UUID.fromString(request.get("transferId").asString());
            asked.add(transferId);
            answers.getOrDefault(transferId, (any, id) -> send(any, 200, good(id))).send(exchange, transferId);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String text(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
