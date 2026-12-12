package uk.appsthatmatter.storage.connector.sharepoint;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import uk.appsthatmatter.storage.connector.rest.FakeServer;
import uk.appsthatmatter.storage.connector.rest.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An in-memory Microsoft Graph with one site ({@code /sites/Finance}, library {@code Documents}) and one user
 * ({@code user@contoso.com}), both backed by the same drive. It mimics what the connector relies on: path addressing,
 * parents created by uploads, paged children, 302 downloads and pre-authenticated upload sessions that refuse
 * bearer tokens.
 */
final class FakeGraph implements AutoCloseable {
    static final String TOKEN = "test-token";
    private static final int PAGE_SIZE = 2;

    private record Node(String id, boolean folder, byte[] content, Instant created, Instant modified) {}

    private record Session(String path, long total, ByteArrayOutputStream received) {}

    private final Map<String, Node> nodes = new ConcurrentSkipListMap<>();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final AtomicInteger ids = new AtomicInteger();
    final AtomicInteger sessionUploads = new AtomicInteger();
    private final FakeServer server;

    FakeGraph() {
        nodes.put("", new Node("root", true, null, Instant.now(), Instant.now()));
        server = new FakeServer(this::handle);
    }

    String url() { return server.url(); }

    @Override
    public void close() { server.close(); }

    private static FakeServer.Status error(int status, String code) {
        var body = Json.object();
        body.putObject("error").put("code", code).put("message", "details that must not reach users");
        return new FakeServer.Status(status, body);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = FakeServer.path(exchange);
        String method = exchange.getRequestMethod();
        boolean authorized = ("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"));
        if (path.startsWith("/upload/") || path.startsWith("/download/")) {
            if (exchange.getRequestHeaders().containsKey("Authorization")) throw error(401, "unauthenticated");
            if (path.startsWith("/upload/")) upload(exchange, path.substring("/upload/".length()), method);
            else download(exchange, path.substring("/download/".length()));
            return;
        }
        if (!authorized) throw error(401, "InvalidAuthenticationToken");
        if (!path.startsWith("/v1.0/")) throw error(404, "notFound");
        String rest = path.substring("/v1.0/".length());
        if (rest.equals("sites/contoso.sharepoint.com:/sites/Finance:")) {
            FakeServer.sendJson(exchange, 200, Json.object().put("id", "site-1"));
        } else if (rest.equals("sites/site-1/drive") || rest.equals("users/user@contoso.com/drive")) {
            FakeServer.sendJson(exchange, 200, Json.object().put("id", "drive-1"));
        } else if (rest.equals("sites/site-1/drives")) {
            var body = Json.object();
            body.putArray("value").add(Json.object().put("id", "drive-0").put("name", "Site Assets"))
                    .add(Json.object().put("id", "drive-1").put("name", "Documents"));
            FakeServer.sendJson(exchange, 200, body);
        } else if (rest.equals("drives/drive-1")) {
            var body = Json.object();
            body.putObject("quota").put("total", 1000L).put("used", 100L).put("remaining", 900L);
            FakeServer.sendJson(exchange, 200, body);
        } else if (rest.startsWith("drives/drive-1/items/") && method.equals("DELETE")) {
            String id = rest.substring("drives/drive-1/items/".length());
            String key = nodes.entrySet().stream().filter(e -> e.getValue().id().equals(id)).map(Map.Entry::getKey)
                    .findFirst().orElseThrow(() -> error(404, "itemNotFound"));
            nodes.remove(key);
            FakeServer.send(exchange, 204);
        } else if (rest.startsWith("drives/drive-1/root")) {
            item(exchange, rest.substring("drives/drive-1/root".length()), method);
        } else {
            throw error(400, "invalidRequest");
        }
    }

    private void item(HttpExchange exchange, String address, String method) throws IOException {
        String path;
        String action;
        if (address.isEmpty() || address.startsWith("/")) {
            path = "";
            action = address;
        } else if (address.startsWith(":/")) {
            String rest = address.substring(2);
            int colon = rest.indexOf(':');
            path = colon < 0 ? rest : rest.substring(0, colon);
            action = colon < 0 ? "" : rest.substring(colon + 1);
        } else {
            throw error(400, "invalidRequest");
        }
        switch (action) {
            case "" -> FakeServer.sendJson(exchange, 200, json(path, existing(path)));
            case "/children" -> children(exchange, path);
            case "/content" -> {
                if (method.equals("PUT")) {
                    byte[] body = exchange.getRequestBody().readAllBytes();
                    FakeServer.sendJson(exchange, 201, json(path, store(path, body)));
                } else {
                    Node node = existing(path);
                    if (node.folder()) throw error(400, "notSupported");
                    exchange.getResponseHeaders().set("Location", url() + "/download/" + node.id());
                    FakeServer.send(exchange, 302);
                }
            }
            case "/createUploadSession" -> {
                String id = UUID.randomUUID().toString();
                sessions.put(id, new Session(path, -1, new ByteArrayOutputStream()));
                FakeServer.sendJson(exchange, 200, Json.object().put("uploadUrl", url() + "/upload/" + id));
            }
            default -> throw error(400, "invalidRequest");
        }
    }

    private Node existing(String path) {
        Node node = nodes.get(path);
        if (node == null) throw error(404, "itemNotFound");
        return node;
    }

    private Node store(String path, byte[] content) {
        String parent = "";
        for (String segment : path.substring(0, Math.max(0, path.lastIndexOf('/'))).split("/")) {
            if (segment.isEmpty()) continue;
            parent = parent.isEmpty() ? segment : parent + "/" + segment;
            Node existing = nodes.get(parent);
            if (existing != null && !existing.folder()) throw error(409, "nameAlreadyExists");
            nodes.putIfAbsent(parent, new Node("folder-" + ids.incrementAndGet(), true, null, Instant.now(), Instant.now()));
        }
        Node previous = nodes.get(path);
        if (previous != null && previous.folder()) throw error(409, "nameAlreadyExists");
        Node node = new Node(previous == null ? "file-" + ids.incrementAndGet() : previous.id(), false, content,
                previous == null ? Instant.now() : previous.created(), Instant.now());
        nodes.put(path, node);
        return node;
    }

    private void children(HttpExchange exchange, String path) throws IOException {
        if (!existing(path).folder()) throw error(400, "notFolder");
        String prefix = path.isEmpty() ? "" : path + "/";
        var names = new ArrayList<String>();
        for (String key : nodes.keySet()) {
            if (!key.isEmpty() && key.startsWith(prefix) && key.indexOf('/', prefix.length()) < 0) names.add(key);
        }
        int skip = Integer.parseInt(FakeServer.query(exchange).getOrDefault("$skiptoken", "0"));
        var body = Json.object();
        var value = body.putArray("value");
        for (int i = skip; i < Math.min(names.size(), skip + PAGE_SIZE); i++) value.add(json(names.get(i), nodes.get(names.get(i))));
        if (skip + PAGE_SIZE < names.size()) {
            String query = exchange.getRequestURI().getRawQuery().replaceAll("&?\\$skiptoken=\\d+", "");
            body.put("@odata.nextLink", url() + exchange.getRequestURI().getRawPath() + "?" + query
                    + "&$skiptoken=" + (skip + PAGE_SIZE));
        }
        FakeServer.sendJson(exchange, 200, body);
    }

    private JsonNode json(String path, Node node) {
        ObjectNode item = Json.object().put("id", node.id()).put("name", path.isEmpty() ? "root" : path.substring(path.lastIndexOf('/') + 1))
                .put("createdDateTime", node.created().toString()).put("lastModifiedDateTime", node.modified().toString());
        item.putObject("createdBy").putObject("user").put("displayName", "Test User").put("email", "test@contoso.com");
        if (node.folder()) {
            item.put("size", 0);
            item.putObject("folder").put("childCount", 0);
        } else {
            item.put("size", node.content().length);
            item.putObject("file").putObject("hashes").put("quickXorHash", QuickXorHash.of(node.content()));
        }
        return item;
    }

    private void upload(HttpExchange exchange, String id, String method) throws IOException {
        Session session = sessions.get(id);
        if (session == null) throw error(404, "itemNotFound");
        if (method.equals("DELETE")) {
            sessions.remove(id);
            FakeServer.send(exchange, 204);
            return;
        }
        var range = exchange.getRequestHeaders().getFirst("Content-Range");
        var match = java.util.regex.Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)").matcher(range == null ? "" : range);
        if (!match.matches()) throw error(400, "invalidRange");
        long start = Long.parseLong(match.group(1));
        long total = Long.parseLong(match.group(3));
        byte[] chunk = exchange.getRequestBody().readAllBytes();
        if (start != session.received().size() || chunk.length != Long.parseLong(match.group(2)) - start + 1) {
            throw error(416, "invalidRange");
        }
        session.received().write(chunk);
        if (session.received().size() < total) {
            FakeServer.sendJson(exchange, 202, Json.object());
            return;
        }
        sessions.remove(id);
        sessionUploads.incrementAndGet();
        FakeServer.sendJson(exchange, 201, json(session.path(), store(session.path(), session.received().toByteArray())));
    }

    private void download(HttpExchange exchange, String id) throws IOException {
        Node node = nodes.values().stream().filter(candidate -> candidate.id().equals(id)).findFirst()
                .orElseThrow(() -> error(404, "itemNotFound"));
        FakeServer.sendBytes(exchange, 200, node.content());
    }
}
