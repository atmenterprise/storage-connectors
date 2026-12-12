package uk.appsthatmatter.storage.connector.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * A small in-process HTTP server for tests: connectors' tests implement a service's REST API in memory on top of
 * it and run the conformance kit against it. Handlers throw {@link Status} to answer with an error.
 */
public class FakeServer implements AutoCloseable {
    @FunctionalInterface
    public interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    /** Thrown by handlers to answer with a status and an optional JSON body. */
    public static final class Status extends RuntimeException {
        public final int code;
        public final JsonNode body;

        public Status(int code, JsonNode body) {
            super("HTTP " + code, null, false, false);
            this.code = code;
            this.body = body;
        }
    }

    private final HttpServer server;

    public FakeServer(Handler handler) {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            try (exchange) {
                try {
                    handler.handle(exchange);
                } catch (Status status) {
                    if (status.body == null) {
                        exchange.sendResponseHeaders(status.code, -1);
                    } else {
                        sendJson(exchange, status.code, status.body);
                    }
                } catch (RuntimeException | IOException | Error bug) {
                    bug.printStackTrace();
                    exchange.sendResponseHeaders(599, -1);
                }
            }
        });
        server.start();
    }

    /** {@code http://127.0.0.1:<port>}. */
    public String url() {
        return "http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort();
    }

    @Override
    public void close() { server.stop(0); }

    public static void sendJson(HttpExchange exchange, int status, JsonNode body) throws IOException {
        byte[] bytes = Json.bytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    public static void sendBytes(HttpExchange exchange, int status, byte[] bytes) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    public static void send(HttpExchange exchange, int status) throws IOException {
        exchange.sendResponseHeaders(status, -1);
    }

    public static JsonNode readJson(HttpExchange exchange) throws IOException {
        return Json.parse(exchange.getRequestBody().readAllBytes(), "test");
    }

    /** The decoded query parameters of a request. */
    public static Map<String, String> query(HttpExchange exchange) {
        var params = new LinkedHashMap<String, String>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null) return params;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String key = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8);
            String value = eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1).replace("+", "%2B"), StandardCharsets.UTF_8);
            params.put(key, value);
        }
        return params;
    }

    /** The decoded request path. */
    public static String path(HttpExchange exchange) {
        return exchange.getRequestURI().getPath();
    }
}
