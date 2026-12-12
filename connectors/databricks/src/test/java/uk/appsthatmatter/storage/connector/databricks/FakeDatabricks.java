package uk.appsthatmatter.storage.connector.databricks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import uk.appsthatmatter.storage.connector.rest.FakeServer;
import uk.appsthatmatter.storage.connector.rest.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * An in-memory Databricks workspace serving the Files API ({@code /api/2.0/fs}), the DBFS API
 * ({@code /api/2.0/dbfs}) and OAuth machine-to-machine tokens, over one tree of absolute paths. Like DBFS, a file
 * being written through {@code create}/{@code add-block} is visible before it is closed.
 */
final class FakeDatabricks implements AutoCloseable {
    static final String PAT = "dapi-test";
    static final String CLIENT_ID = "sp-id";
    static final String CLIENT_SECRET = "sp-secret";
    private static final String OAUTH_TOKEN = "oauth-access";
    private static final int PAGE_SIZE = 2;

    private record Node(boolean directory, byte[] content, Instant modified) {}

    final Map<String, Node> nodes = new ConcurrentSkipListMap<>();
    private final Map<Long, String> handles = new ConcurrentHashMap<>();
    private final Map<Long, ByteArrayOutputStream> buffers = new ConcurrentHashMap<>();
    private final AtomicLong handleIds = new AtomicLong();
    private final FakeServer server;

    FakeDatabricks() {
        mkdirs("/Volumes/main/tck/files");
        mkdirs("/mnt/tck");
        server = new FakeServer(this::handle);
    }

    String url() { return server.url(); }

    @Override
    public void close() { server.close(); }

    private static FakeServer.Status error(int status, String code) {
        return new FakeServer.Status(status, Json.object().put("error_code", code).put("message", "private details"));
    }

    private void mkdirs(String path) {
        String current = "";
        for (String segment : path.substring(1).split("/")) {
            current += "/" + segment;
            Node node = nodes.get(current);
            if (node != null && !node.directory()) throw error(400, "RESOURCE_ALREADY_EXISTS");
            nodes.putIfAbsent(current, new Node(true, null, Instant.now()));
        }
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    private boolean isDirectory(String path) {
        if (path.equals("/")) return true;
        Node node = nodes.get(path);
        return node != null && node.directory();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = FakeServer.path(exchange);
        String method = exchange.getRequestMethod();
        if (path.equals("/oidc/v1/token")) {
            String expected = "Basic " + Base64.getEncoder().encodeToString((CLIENT_ID + ":" + CLIENT_SECRET)
                    .getBytes(StandardCharsets.UTF_8));
            if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                throw new FakeServer.Status(401, Json.object().put("error", "invalid_client"));
            }
            FakeServer.sendJson(exchange, 200, Json.object().put("access_token", OAUTH_TOKEN).put("expires_in", 3600));
            return;
        }
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (!("Bearer " + PAT).equals(auth) && !("Bearer " + OAUTH_TOKEN).equals(auth)) throw error(401, "UNAUTHENTICATED");
        if (path.startsWith("/api/2.0/fs/files/")) files(exchange, path.substring("/api/2.0/fs/files".length()), method);
        else if (path.startsWith("/api/2.0/fs/directories/")) directories(exchange, path.substring("/api/2.0/fs/directories".length()), method);
        else if (path.startsWith("/api/2.0/dbfs/")) dbfs(exchange, path.substring("/api/2.0/dbfs/".length()), method);
        else throw error(404, "ENDPOINT_NOT_FOUND");
    }

    private static String httpDate(Instant instant) {
        return DateTimeFormatter.RFC_1123_DATE_TIME.format(instant.atOffset(ZoneOffset.UTC));
    }

    private void files(HttpExchange exchange, String path, String method) throws IOException {
        Node node = nodes.get(path);
        switch (method) {
            case "HEAD" -> {
                if (node == null || node.directory()) throw new FakeServer.Status(404, null);
                exchange.getResponseHeaders().set("Content-Length", String.valueOf(node.content().length));
                exchange.getResponseHeaders().set("Last-Modified", httpDate(node.modified()));
                FakeServer.send(exchange, 200);
            }
            case "GET" -> {
                if (node == null || node.directory()) throw error(404, "NOT_FOUND");
                FakeServer.sendBytes(exchange, 200, node.content());
            }
            case "PUT" -> {
                if (!isDirectory(parent(path))) throw error(404, "NOT_FOUND");
                if (node != null && (node.directory() || !"true".equals(FakeServer.query(exchange).get("overwrite")))) {
                    throw error(409, "ALREADY_EXISTS");
                }
                nodes.put(path, new Node(false, exchange.getRequestBody().readAllBytes(), Instant.now()));
                FakeServer.send(exchange, 204);
            }
            case "DELETE" -> {
                if (node == null || node.directory()) throw error(404, "NOT_FOUND");
                nodes.remove(path);
                FakeServer.send(exchange, 204);
            }
            default -> throw error(405, "BAD_REQUEST");
        }
    }

    private void directories(HttpExchange exchange, String path, String method) throws IOException {
        switch (method) {
            case "HEAD" -> {
                if (!isDirectory(path)) throw new FakeServer.Status(404, null);
                FakeServer.send(exchange, 200);
            }
            case "PUT" -> {
                mkdirs(path);
                FakeServer.send(exchange, 204);
            }
            case "GET" -> {
                if (!isDirectory(path)) throw error(404, "NOT_FOUND");
                var query = FakeServer.query(exchange);
                var children = children(path);
                int start = Integer.parseInt(query.getOrDefault("page_token", "0"));
                int size = Math.min(PAGE_SIZE, Integer.parseInt(query.getOrDefault("page_size", "1000")));
                var body = Json.object();
                var contents = body.putArray("contents");
                for (int i = start; i < Math.min(children.size(), start + size); i++) {
                    String child = children.get(i);
                    Node node = nodes.get(child);
                    contents.add(Json.object().put("path", node.directory() ? child + "/" : child)
                            .put("is_directory", node.directory()).put("name", child.substring(child.lastIndexOf('/') + 1))
                            .put("file_size", node.directory() ? 0 : node.content().length)
                            .put("last_modified", node.modified().toEpochMilli()));
                }
                if (start + size < children.size()) body.put("next_page_token", String.valueOf(start + size));
                FakeServer.sendJson(exchange, 200, body);
            }
            default -> throw error(405, "BAD_REQUEST");
        }
    }

    private ArrayList<String> children(String path) {
        String prefix = path.equals("/") ? "/" : path + "/";
        var children = new ArrayList<String>();
        for (String key : nodes.keySet()) {
            if (key.startsWith(prefix) && key.length() > prefix.length() && key.indexOf('/', prefix.length()) < 0) children.add(key);
        }
        return children;
    }

    private ObjectNode status(String path, Node node) {
        return Json.object().put("path", path).put("is_dir", node.directory())
                .put("file_size", node.directory() ? 0 : node.content().length)
                .put("modification_time", node.modified().toEpochMilli());
    }

    private void dbfs(HttpExchange exchange, String operation, String method) throws IOException {
        var query = FakeServer.query(exchange);
        JsonNode body = method.equals("POST") ? FakeServer.readJson(exchange) : Json.object();
        switch (operation) {
            case "get-status" -> {
                Node node = nodes.get(query.get("path"));
                if (node == null) throw error(404, "RESOURCE_DOES_NOT_EXIST");
                FakeServer.sendJson(exchange, 200, status(query.get("path"), node));
            }
            case "list" -> {
                String path = query.get("path");
                if (!isDirectory(path)) throw error(404, "RESOURCE_DOES_NOT_EXIST");
                var response = Json.object();
                var files = response.putArray("files");
                for (String child : children(path)) files.add(status(child, nodes.get(child)));
                FakeServer.sendJson(exchange, 200, response);
            }
            case "read" -> {
                Node node = nodes.get(query.get("path"));
                if (node == null || node.directory()) throw error(404, "RESOURCE_DOES_NOT_EXIST");
                int offset = Integer.parseInt(query.get("offset"));
                int length = Math.min(Integer.parseInt(query.get("length")), DbfsConnector.BLOCK);
                int end = Math.min(node.content().length, offset + length);
                byte[] chunk = offset >= end ? new byte[0] : java.util.Arrays.copyOfRange(node.content(), offset, end);
                FakeServer.sendJson(exchange, 200, Json.object().put("bytes_read", chunk.length)
                        .put("data", Base64.getEncoder().encodeToString(chunk)));
            }
            case "mkdirs" -> {
                mkdirs(body.path("path").asText());
                FakeServer.sendJson(exchange, 200, Json.object());
            }
            case "create" -> {
                String path = body.path("path").asText();
                if (!isDirectory(parent(path))) mkdirs(parent(path));
                if (nodes.containsKey(path) && !body.path("overwrite").asBoolean()) throw error(400, "RESOURCE_ALREADY_EXISTS");
                long handle = handleIds.incrementAndGet();
                handles.put(handle, path);
                buffers.put(handle, new ByteArrayOutputStream());
                nodes.put(path, new Node(false, new byte[0], Instant.now()));
                FakeServer.sendJson(exchange, 200, Json.object().put("handle", handle));
            }
            case "add-block" -> {
                long handle = body.path("handle").asLong();
                String path = handles.get(handle);
                if (path == null) throw error(400, "INVALID_STATE");
                byte[] block = Base64.getDecoder().decode(body.path("data").asText());
                if (block.length > DbfsConnector.BLOCK) throw error(400, "MAX_BLOCK_SIZE_EXCEEDED");
                buffers.get(handle).write(block);
                nodes.put(path, new Node(false, buffers.get(handle).toByteArray(), Instant.now()));
                FakeServer.sendJson(exchange, 200, Json.object());
            }
            case "close" -> {
                long handle = body.path("handle").asLong();
                if (handles.remove(handle) == null) throw error(400, "INVALID_STATE");
                buffers.remove(handle);
                FakeServer.sendJson(exchange, 200, Json.object());
            }
            case "move" -> {
                String source = body.path("source_path").asText();
                String destination = body.path("destination_path").asText();
                Node node = nodes.get(source);
                if (node == null || node.directory()) throw error(404, "RESOURCE_DOES_NOT_EXIST");
                if (nodes.containsKey(destination)) throw error(400, "RESOURCE_ALREADY_EXISTS");
                if (!isDirectory(parent(destination))) throw error(404, "RESOURCE_DOES_NOT_EXIST");
                nodes.put(destination, node);
                nodes.remove(source);
                FakeServer.sendJson(exchange, 200, Json.object());
            }
            case "delete" -> {
                String path = body.path("path").asText();
                Node node = nodes.get(path);
                if (node != null && node.directory() && !children(path).isEmpty()) throw error(400, "IO_ERROR");
                nodes.remove(path);
                FakeServer.sendJson(exchange, 200, Json.object());
            }
            default -> throw error(404, "ENDPOINT_NOT_FOUND");
        }
    }
}
