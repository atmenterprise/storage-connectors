package uk.appsthatmatter.storage.connector.gdrive;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import uk.appsthatmatter.storage.connector.rest.FakeServer;
import uk.appsthatmatter.storage.connector.rest.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An in-memory Drive API v3 with a My Drive ({@code root}). Items are addressed by ID, names may repeat, listings
 * use the subset of the query language the connector sends, and uploads go through resumable sessions.
 */
final class FakeDrive implements AutoCloseable {
    static final String TOKEN = "drive-token";
    private static final Pattern IN_PARENTS = Pattern.compile("'((?:[^'\\\\]|\\\\.)*)' in parents and trashed = false");
    private static final Pattern NAME = Pattern.compile("name = '((?:[^'\\\\]|\\\\.)*)'");
    private static final Pattern NOT_TYPE = Pattern.compile("mimeType != '((?:[^'\\\\]|\\\\.)*)'");

    static final class Item {
        final String id;
        final String name;
        final String mimeType;
        final String parent;
        final long order;
        volatile byte[] content;
        volatile Instant modified = Instant.now();
        volatile boolean trashed;
        String target;

        Item(String id, String name, String mimeType, String parent, long order, byte[] content) {
            this.id = id;
            this.name = name;
            this.mimeType = mimeType;
            this.parent = parent;
            this.order = order;
            this.content = content;
        }
    }

    private record Session(String fileId, String name, String parent, long total, ByteArrayOutputStream received) {}

    final Map<String, Item> items = new ConcurrentHashMap<>();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final AtomicInteger sequence = new AtomicInteger();
    /** Requests to answer with a 403 rate-limit error before serving normally. */
    final AtomicInteger throttle = new AtomicInteger();
    private final FakeServer server;

    FakeDrive() {
        items.put("root", new Item("root", "My Drive", DriveConnector.FOLDER, null, 0, null));
        server = new FakeServer(this::handle);
    }

    String url() { return server.url(); }

    @Override
    public void close() { server.close(); }

    Item add(String parent, String name, String mimeType, byte[] content) {
        var item = new Item("id" + sequence.incrementAndGet() + "xxxxxxxxxx", name, mimeType, parent,
                sequence.get(), content);
        items.put(item.id, item);
        return item;
    }

    private static FakeServer.Status error(int status, String reason) {
        var body = Json.object();
        var error = body.putObject("error").put("code", status).put("message", "private details");
        error.putArray("errors").add(Json.object().put("reason", reason));
        return new FakeServer.Status(status, body);
    }

    private void handle(HttpExchange exchange) throws IOException {
        if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            throw error(401, "authError");
        }
        if (throttle.getAndUpdate(n -> Math.max(0, n - 1)) > 0) throw error(403, "userRateLimitExceeded");
        String path = FakeServer.path(exchange);
        String method = exchange.getRequestMethod();
        var query = FakeServer.query(exchange);
        if (path.startsWith("/upload/drive/v3/files")) {
            upload(exchange, path.substring("/upload/drive/v3/files".length()), method, query);
        } else if (path.equals("/drive/v3/files") && method.equals("GET")) {
            list(exchange, query);
        } else if (path.equals("/drive/v3/files") && method.equals("POST")) {
            JsonNode body = FakeServer.readJson(exchange);
            var item = add(body.path("parents").path(0).asText(), body.path("name").asText(),
                    body.path("mimeType").asText(), null);
            FakeServer.sendJson(exchange, 200, json(item));
        } else if (path.startsWith("/drive/v3/files/")) {
            Item item = items.get(path.substring("/drive/v3/files/".length()));
            if (item == null || item.trashed && !method.equals("GET")) throw error(404, "notFound");
            switch (method) {
                case "GET" -> {
                    if ("media".equals(query.get("alt"))) FakeServer.sendBytes(exchange, 200, item.content);
                    else FakeServer.sendJson(exchange, 200, json(item));
                }
                case "PATCH" -> {
                    item.trashed = FakeServer.readJson(exchange).path("trashed").asBoolean();
                    FakeServer.sendJson(exchange, 200, json(item));
                }
                case "DELETE" -> {
                    items.remove(item.id);
                    FakeServer.send(exchange, 204);
                }
                default -> throw error(405, "badRequest");
            }
        } else {
            throw error(404, "notFound");
        }
    }

    private void list(HttpExchange exchange, Map<String, String> query) throws IOException {
        String q = query.get("q");
        Matcher parents = IN_PARENTS.matcher(q);
        if (!parents.find()) throw error(400, "invalidQuery");
        String parent = unescape(parents.group(1));
        Matcher name = NAME.matcher(q);
        String wantedName = name.find() ? unescape(name.group(1)) : null;
        Matcher notType = NOT_TYPE.matcher(q);
        String excluded = notType.find() ? unescape(notType.group(1)) : null;
        List<Item> matches = new ArrayList<>(items.values().stream()
                .filter(item -> parent.equals(item.parent) && !item.trashed)
                .filter(item -> wantedName == null || wantedName.equals(item.name))
                .filter(item -> excluded == null || !excluded.equals(item.mimeType)).toList());
        matches.sort(java.util.Comparator.comparingLong(item -> item.order));
        int pageSize = Math.min(Integer.parseInt(query.getOrDefault("pageSize", "100")), 3);
        int start = Integer.parseInt(query.getOrDefault("pageToken", "0"));
        var body = Json.object();
        var files = body.putArray("files");
        for (int i = start; i < Math.min(matches.size(), start + pageSize); i++) files.add(json(matches.get(i)));
        if (start + pageSize < matches.size()) body.put("nextPageToken", String.valueOf(start + pageSize));
        FakeServer.sendJson(exchange, 200, body);
    }

    private static String unescape(String quoted) {
        return quoted.replaceAll("\\\\(.)", "$1");
    }

    private ObjectNode json(Item item) {
        var node = Json.object().put("id", item.id).put("name", item.name).put("mimeType", item.mimeType)
                .put("createdTime", Instant.EPOCH.plusSeconds(item.order).toString())
                .put("modifiedTime", item.modified.toString());
        node.putArray("owners").add(Json.object().put("emailAddress", "owner@example.com"));
        if (item.content != null) node.put("size", String.valueOf(item.content.length)).put("md5Checksum", md5(item.content));
        if (item.target != null) node.putObject("shortcutDetails").put("targetId", item.target);
        return node;
    }

    private static String md5(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(content));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private void upload(HttpExchange exchange, String address, String method, Map<String, String> query) throws IOException {
        if (!"resumable".equals(query.get("uploadType"))) throw error(400, "badRequest");
        String sessionId = query.get("upload_id");
        if (sessionId == null) {
            long total = Long.parseLong(exchange.getRequestHeaders().getFirst("X-Upload-Content-Length"));
            JsonNode metadata = FakeServer.readJson(exchange);
            String fileId = address.isEmpty() ? null : address.substring(1);
            if (fileId != null && (!method.equals("PATCH") || !items.containsKey(fileId))) throw error(404, "notFound");
            String parent = fileId == null ? metadata.path("parents").path(0).asText() : null;
            if (fileId == null && !items.containsKey(parent)) throw error(404, "notFound");
            String id = UUID.randomUUID().toString();
            sessions.put(id, new Session(fileId, metadata.path("name").asText(), parent, total, new ByteArrayOutputStream()));
            exchange.getResponseHeaders().set("Location", url() + "/upload/drive/v3/files?uploadType=resumable&upload_id=" + id);
            FakeServer.send(exchange, 200);
            return;
        }
        Session session = sessions.get(sessionId);
        if (session == null) throw error(404, "notFound");
        byte[] chunk = exchange.getRequestBody().readAllBytes();
        String range = exchange.getRequestHeaders().getFirst("Content-Range");
        if (!range.equals("bytes */0")) {
            var match = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)").matcher(range);
            if (!match.matches() || Long.parseLong(match.group(1)) != session.received().size()
                    || Long.parseLong(match.group(3)) != session.total()) throw error(400, "badContentRange");
            session.received().write(chunk);
        }
        if (session.received().size() < session.total()) {
            exchange.getResponseHeaders().set("Range", "bytes=0-" + (session.received().size() - 1));
            FakeServer.send(exchange, 308);
            return;
        }
        sessions.remove(sessionId);
        Item item;
        if (session.fileId() != null) {
            item = items.get(session.fileId());
            item.content = session.received().toByteArray();
            item.modified = Instant.now();
        } else {
            item = add(session.parent(), session.name(), "application/octet-stream", session.received().toByteArray());
        }
        FakeServer.sendJson(exchange, 200, json(item));
    }
}
