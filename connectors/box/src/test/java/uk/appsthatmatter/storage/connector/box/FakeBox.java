package uk.appsthatmatter.storage.connector.box;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import uk.appsthatmatter.storage.connector.rest.FakeServer;
import uk.appsthatmatter.storage.connector.rest.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An in-memory Box: the content API, its upload API and token endpoint on one server, and the download host, which
 * refuses credentials, on another. Items have IDs, names are unique in a folder without regard to case, listings
 * have small pages, and upload sessions refuse small files, overlapping parts and wrong digests, as Box does.
 */
final class FakeBox implements AutoCloseable {
    static final String CLIENT_ID = "box-client";
    static final String CLIENT_SECRET = "box secret&+%";
    static final String ACCESS_TOKEN = "box-access-token";
    static final int PART_SIZE = 8 * 1024 * 1024;
    private static final int PAGE_SIZE = 3;
    private static final int SESSION_MINIMUM = 20_000_000;

    static final class Item {
        final String id;
        final String type;
        String name;
        String parent;
        byte[] content;
        final List<byte[]> versions = new ArrayList<>();
        boolean trashed;
        String modified = now();

        Item(String id, String type, String name, String parent) {
            this.id = id;
            this.type = type;
            this.name = name;
            this.parent = parent;
        }
    }

    private static final class Session {
        String fileId;
        String name;
        String parent;
        long size;
        final TreeMap<Long, byte[]> parts = new TreeMap<>();
    }

    final Map<String, Item> items = new HashMap<>();
    final Map<String, Session> sessions = new HashMap<>();
    /** {@code METHOD /path} of every request to the API, without queries. */
    final List<String> requests = new ArrayList<>();
    /** Token request forms. */
    final List<Map<String, String>> tokenRequests = new ArrayList<>();
    String clientSecret = CLIENT_SECRET;
    String validToken = ACCESS_TOKEN;

    // Faults, each counted down as it is used.
    final AtomicInteger throttle = new AtomicInteger();
    final AtomicInteger commitsPending = new AtomicInteger();
    final AtomicInteger downloadsPending = new AtomicInteger();
    final AtomicInteger failParts = new AtomicInteger();
    /** Parts and final uploads that are stored although the response is an error, as when it is lost. */
    final AtomicInteger losePartResponses = new AtomicInteger();
    final AtomicInteger loseUploadResponses = new AtomicInteger();
    final AtomicInteger failUploads = new AtomicInteger();
    final AtomicInteger corruptUploads = new AtomicInteger();
    /** Preflight checks that miss an existing file, as when it is created just afterwards. */
    final AtomicInteger blindChecks = new AtomicInteger();
    String sessionHost;
    String userId = "11";
    /** Runs once, just before the next upload is stored, as if someone else acted at the same time. */
    Runnable beforeStore;
    String downloadTarget;

    private int sequence = 100;
    private final FakeServer server;
    private final FakeServer downloads;

    FakeBox() {
        items.put("0", new Item("0", "folder", "All Files", null));
        server = new FakeServer(this::handle);
        downloads = new FakeServer(this::download);
    }

    String url() { return server.url(); }

    @Override
    public void close() {
        server.close();
        downloads.close();
    }

    synchronized Item folder(String parent, String name) { return add(parent, "folder", name, null); }

    synchronized Item file(String parent, String name, String content) {
        return add(parent, "file", name, content.getBytes(StandardCharsets.UTF_8));
    }

    synchronized Item add(String parent, String type, String name, byte[] content) {
        var item = new Item(String.valueOf(++sequence), type, name, parent);
        item.content = content;
        items.put(item.id, item);
        return item;
    }

    synchronized Item named(String name) {
        return items.values().stream().filter(item -> !item.trashed && item.name.equals(name)).findFirst().orElse(null);
    }

    synchronized void trash(Item item) { item.trashed = true; }

    synchronized int count(String request) {
        return (int) requests.stream().filter(r -> r.startsWith(request)).count();
    }

    private static String now() {
        // Box reports offsets rather than UTC. toString() would leave out the seconds when they are zero.
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(OffsetDateTime.now(ZoneOffset.ofHours(-8)).truncatedTo(ChronoUnit.SECONDS));
    }

    private static boolean use(AtomicInteger fault) {
        return fault.getAndUpdate(n -> Math.max(0, n - 1)) > 0;
    }

    private static FakeServer.Status error(int status, String code) {
        return new FakeServer.Status(status, errorBody(status, code));
    }

    private static ObjectNode errorBody(int status, String code) {
        return Json.object().put("type", "error").put("status", status).put("code", code).put("message", "private details");
    }

    /** An item and all its ancestors are outside the trash. */
    private boolean active(Item item) {
        for (Item i = item; i != null; i = i.parent == null ? null : items.get(i.parent)) {
            if (i.trashed) return false;
        }
        return item != null;
    }

    private Item require(String id, String type) {
        Item item = items.get(id);
        if (item == null || !item.type.equals(type)) throw error(404, "not_found");
        if (!active(item)) throw error(404, "trashed");
        return item;
    }

    private Item taken(String parent, String name) {
        return items.values().stream().filter(item -> parent.equals(item.parent) && !item.trashed
                && item.name.equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    private void requireFree(String parent, String name) {
        Item other = taken(parent, name);
        if (other == null) return;
        var body = errorBody(409, "item_name_in_use");
        var context = body.putObject("context_info");
        // Box sends an array for folders and an object for files.
        if (other.type.equals("folder")) context.putArray("conflicts").add(mini(other));
        else context.set("conflicts", mini(other));
        throw new FakeServer.Status(409, body);
    }

    private static ObjectNode mini(Item item) {
        var node = Json.object().put("type", item.type).put("id", item.id).put("name", item.name);
        if (item.content != null) {
            node.put("sha1", hex(sha1(item.content)));
            node.putObject("file_version").put("type", "file_version").put("id", item.id + "-v" + item.versions.size());
        }
        return node;
    }

    private ObjectNode json(Item item) {
        var node = mini(item);
        node.put("created_at", "2024-05-06T07:08:09-07:00").put("modified_at", item.modified)
                .put("item_status", "active");
        if (item.content != null) node.put("size", item.content.length);
        node.putObject("owned_by").put("login", "owner@example.com");
        node.putObject("created_by").put("login", "creator@example.com");
        node.putObject("modified_by").put("login", "editor@example.com");
        var ancestors = new ArrayDeque<Item>();
        for (Item i = items.get(item.parent); i != null; i = items.get(i.parent)) ancestors.push(i);
        var entries = node.putObject("path_collection").put("total_count", ancestors.size()).putArray("entries");
        ancestors.forEach(ancestor -> entries.add(mini(ancestor)));
        return node;
    }

    private ObjectNode list(Item item) {
        var body = Json.object().put("total_count", 1);
        body.putArray("entries").add(json(item));
        return body;
    }

    static byte[] sha1(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(content);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String hex(byte[] bytes) { return HexFormat.of().formatHex(bytes); }

    private void handle(HttpExchange exchange) throws IOException {
        // Read bodies first, so a slow upload does not hold the lock.
        byte[] body = exchange.getRequestBody().readAllBytes();
        synchronized (this) {
            String path = FakeServer.path(exchange);
            String method = exchange.getRequestMethod();
            requests.add(method + " " + path);
            if (path.equals("/oauth2/token")) {
                token(exchange, body);
                return;
            }
            if (!("Bearer " + validToken).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                throw error(401, "unauthorized");
            }
            if (use(throttle)) {
                exchange.getResponseHeaders().set("Retry-After", "0");
                throw error(429, "rate_limit_exceeded");
            }
            if (path.startsWith("/api/2.0/")) uploadApi(exchange, method, path.substring("/api/2.0".length()), body);
            else if (path.startsWith("/2.0/")) api(exchange, method, path.substring("/2.0".length()), body);
            else throw error(404, "not_found");
        }
    }

    private void token(HttpExchange exchange, byte[] body) throws IOException {
        var form = new HashMap<String, String>();
        for (String pair : new String(body, StandardCharsets.UTF_8).split("&")) {
            String[] parts = pair.split("=", 2);
            form.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        tokenRequests.add(form);
        if (!"client_credentials".equals(form.get("grant_type")) || !CLIENT_ID.equals(form.get("client_id"))
                || !clientSecret.equals(form.get("client_secret")) || form.get("box_subject_id") == null) {
            throw new FakeServer.Status(400, Json.object().put("error", "invalid_client")
                    .put("error_description", "private details"));
        }
        validToken = "issued-" + tokenRequests.size();
        FakeServer.sendJson(exchange, 200, Json.object().put("access_token", validToken).put("expires_in", 3600)
                .put("token_type", "bearer"));
    }

    private void api(HttpExchange exchange, String method, String path, byte[] body) throws IOException {
        String[] segments = path.substring(1).split("/");
        String route = method + " " + segments[0] + (segments.length > 2 ? "/" + String.join("/",
                Arrays.copyOfRange(segments, 2, segments.length)) : "");
        if (path.equals("/users/me")) {
            FakeServer.sendJson(exchange, 200, Json.object().put("type", "user").put("id", userId));
        } else if (path.equals("/files/content") && method.equals("OPTIONS")) {
            JsonNode wanted = Json.parse(body, "test");
            String parent = require(wanted.path("parent").path("id").asText(), "folder").id;
            requireValid(wanted.path("name").asText());
            if (!use(blindChecks)) requireFree(parent, wanted.path("name").asText());
            FakeServer.sendJson(exchange, 200, Json.object().put("upload_url", url() + "/unused"));
        } else if (path.equals("/folders") && method.equals("POST")) {
            JsonNode wanted = Json.parse(body, "test");
            String parent = require(wanted.path("parent").path("id").asText(), "folder").id;
            requireValid(wanted.path("name").asText());
            requireFree(parent, wanted.path("name").asText());
            FakeServer.sendJson(exchange, 201, json(folder(parent, wanted.path("name").asText())));
        } else if (route.equals("GET folders")) {
            FakeServer.sendJson(exchange, 200, json(require(segments[1], "folder")));
        } else if (route.equals("GET folders/items")) {
            items(exchange, require(segments[1], "folder"));
        } else if (route.equals("GET files")) {
            FakeServer.sendJson(exchange, 200, json(require(segments[1], "file")));
        } else if (route.equals("DELETE files")) {
            trash(require(segments[1], "file"));
            FakeServer.send(exchange, 204);
        } else if (route.equals("POST files/versions/current")) {
            Item item = require(segments[1], "file");
            String version = Json.parse(body, "test").path("id").asText();
            item.versions.add(item.content);
            item.content = item.versions.get(Integer.parseInt(version.substring(version.indexOf("-v") + 2)));
            FakeServer.sendJson(exchange, 201, Json.object().put("id", version));
        } else if (route.equals("GET files/content")) {
            Item item = require(segments[1], "file");
            if (use(downloadsPending)) {
                exchange.getResponseHeaders().set("Retry-After", "0");
                FakeServer.send(exchange, 202);
                return;
            }
            exchange.getResponseHeaders().set("Location",
                    downloadTarget != null ? downloadTarget : downloads.url() + "/d/" + item.id + "/download");
            FakeServer.send(exchange, 302);
        } else {
            throw error(404, "not_found");
        }
    }

    private static void requireValid(String name) {
        if (name.endsWith(" ")) throw error(400, "item_name_invalid");
    }

    private void items(HttpExchange exchange, Item folder) throws IOException {
        var query = FakeServer.query(exchange);
        if (!"true".equals(query.get("usemarker"))) throw error(400, "bad_request");
        int start = Integer.parseInt(query.getOrDefault("marker", "0"));
        var children = items.values().stream().filter(item -> folder.id.equals(item.parent) && !item.trashed)
                .sorted(Comparator.comparing(item -> Integer.parseInt(item.id))).toList();
        var body = Json.object();
        var entries = body.putArray("entries");
        children.stream().skip(start).limit(PAGE_SIZE).forEach(item -> entries.add(json(item)));
        body.put("next_marker", start + PAGE_SIZE < children.size() ? String.valueOf(start + PAGE_SIZE) : "");
        FakeServer.sendJson(exchange, 200, body);
    }

    /** The download host: links work on their own, and credentials must never reach it. */
    private void download(HttpExchange exchange) throws IOException {
        if (exchange.getRequestHeaders().containsKey("Authorization")) throw error(400, "credentials_leaked");
        byte[] content;
        synchronized (this) {
            content = require(FakeServer.path(exchange).split("/")[2], "file").content;
        }
        FakeServer.sendBytes(exchange, 200, content);
    }

    private Item store(String fileId, String parent, String name, byte[] content) {
        if (beforeStore != null) {
            Runnable action = beforeStore;
            beforeStore = null;
            action.run();
        }
        byte[] stored = content.clone();
        if (use(corruptUploads)) stored = "corrupted".getBytes(StandardCharsets.UTF_8);
        if (fileId == null) {
            requireFree(parent, name);
            return add(parent, "file", name, stored);
        }
        Item item = require(fileId, "file");
        item.versions.add(item.content);
        item.content = stored;
        item.modified = now();
        return item;
    }

    private void uploadApi(HttpExchange exchange, String method, String path, byte[] body) throws IOException {
        String[] segments = path.substring(1).split("/");
        if (path.startsWith("/files/upload_sessions/")) {
            session(exchange, method, segments[2], segments.length > 3 ? segments[3] : "", body);
            return;
        }
        String fileId = segments.length == 3 ? segments[1] : null;
        String operation = segments[segments.length - 1];
        if (!method.equals("POST")) throw error(405, "method_not_allowed");
        if (operation.equals("content")) {
            String type = exchange.getRequestHeaders().getFirst("Content-Type");
            byte[] boundary = ("--" + type.substring(type.indexOf("boundary=") + 9)).getBytes(StandardCharsets.US_ASCII);
            byte[] attributes = part(body, boundary, "attributes", 0);
            byte[] content = part(body, boundary, "file", indexOf(body, attributes, 0));
            if (!hex(sha1(content)).equals(exchange.getRequestHeaders().getFirst("Content-MD5"))) {
                throw error(400, "bad_digest");
            }
            JsonNode wanted = Json.parse(attributes, "test");
            if (use(failUploads)) throw error(500, "internal_server_error");
            Item item = store(fileId, wanted.path("parent").path("id").asText(), wanted.path("name").asText(), content);
            if (use(loseUploadResponses)) throw error(502, "bad_gateway");
            FakeServer.sendJson(exchange, 201, list(item));
        } else if (operation.equals("upload_sessions")) {
            JsonNode wanted = Json.parse(body, "test");
            var session = new Session();
            session.size = wanted.path("file_size").asLong();
            if (session.size < SESSION_MINIMUM) throw error(400, "file_size_too_small");
            session.fileId = fileId;
            session.name = wanted.path("file_name").asText();
            session.parent = wanted.path("folder_id").asText();
            if (fileId == null) {
                require(session.parent, "folder");
                requireFree(session.parent, session.name);
            } else {
                require(fileId, "file");
            }
            String id = "S" + ++sequence;
            sessions.put(id, session);
            String base = (sessionHost != null ? sessionHost : url()) + "/api/2.0/files/upload_sessions/" + id;
            var response = Json.object().put("id", id).put("type", "upload_session").put("part_size", PART_SIZE);
            response.putObject("session_endpoints").put("upload_part", base).put("commit", base + "/commit")
                    .put("abort", base).put("list_parts", base + "/parts");
            FakeServer.sendJson(exchange, 201, response);
        } else {
            throw error(404, "not_found");
        }
    }

    private void session(HttpExchange exchange, String method, String id, String operation, byte[] body) throws IOException {
        Session session = sessions.get(id);
        if (session == null) throw error(404, "not_found");
        String digest = exchange.getRequestHeaders().getFirst("Digest");
        switch (method + " " + operation) {
            case "PUT " -> {
                var range = java.util.regex.Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)")
                        .matcher(exchange.getRequestHeaders().getFirst("Content-Range"));
                if (!range.matches()) throw error(416, "range_not_satisfiable");
                long start = Long.parseLong(range.group(1));
                long end = Long.parseLong(range.group(2));
                if (start % PART_SIZE != 0 || end - start + 1 != body.length || Long.parseLong(range.group(3)) != session.size
                        || body.length != Math.min(PART_SIZE, session.size - start)) throw error(416, "range_not_satisfiable");
                if (!digest(body).equals(digest)) throw error(412, "bad_digest");
                if (use(failParts)) throw error(400, "bad_request");
                if (session.parts.putIfAbsent(start, body) != null) throw error(409, "conflict");
                if (use(losePartResponses)) throw error(502, "bad_gateway");
                FakeServer.sendJson(exchange, 200, Json.object().set("part", part(start, body)));
            }
            case "GET parts" -> {
                int offset = Integer.parseInt(FakeServer.query(exchange).getOrDefault("offset", "0"));
                var response = Json.object();
                var entries = response.putArray("entries");
                session.parts.entrySet().stream().skip(offset).limit(1)
                        .forEach(part -> entries.add(part(part.getKey(), part.getValue())));
                FakeServer.sendJson(exchange, 200, response);
            }
            case "DELETE " -> {
                sessions.remove(id);
                FakeServer.send(exchange, 204);
            }
            case "POST commit" -> {
                var content = new ByteArrayOutputStream();
                JsonNode parts = Json.parse(body, "test").path("parts");
                if (parts.size() != session.parts.size()) throw error(400, "invalid_parts_field");
                for (JsonNode part : parts) {
                    byte[] stored = session.parts.get(part.path("offset").asLong());
                    if (stored == null || !part.equals(part(part.path("offset").asLong(), stored))) {
                        throw error(400, "invalid_parts_field");
                    }
                    content.write(stored);
                }
                if (!digest(content.toByteArray()).equals(digest)) throw error(412, "bad_digest");
                if (use(commitsPending)) {
                    exchange.getResponseHeaders().set("Retry-After", "0");
                    FakeServer.send(exchange, 202);
                    return;
                }
                Item item = store(session.fileId, session.parent, session.name, content.toByteArray());
                sessions.remove(id);
                if (use(loseUploadResponses)) throw error(502, "bad_gateway");
                FakeServer.sendJson(exchange, 201, list(item));
            }
            default -> throw error(405, "method_not_allowed");
        }
    }

    private static String digest(byte[] content) {
        return "sha=" + Base64.getEncoder().encodeToString(sha1(content));
    }

    private static ObjectNode part(long offset, byte[] content) {
        // As parsed from JSON, small numbers are ints, so parts can be compared.
        return (ObjectNode) jsonCopy(Json.object().put("part_id", "P" + offset).put("offset", offset)
                .put("size", content.length).put("sha1", hex(sha1(content))));
    }

    private static JsonNode jsonCopy(JsonNode node) {
        try {
            return Json.parse(Json.bytes(node), "test");
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static byte[] part(byte[] body, byte[] boundary, String name, int from) {
        int header = indexOf(body, ("name=\"" + name + "\"").getBytes(StandardCharsets.US_ASCII), from);
        if (header < 0) throw error(400, "metadata_after_file_contents");
        int start = indexOf(body, "\r\n\r\n".getBytes(StandardCharsets.US_ASCII), header) + 4;
        int end = indexOf(body, ("\r\n" + new String(boundary, StandardCharsets.US_ASCII))
                .getBytes(StandardCharsets.US_ASCII), start - 2);
        return Arrays.copyOfRange(body, start, Math.max(start, end));
    }

    private static int indexOf(byte[] body, byte[] wanted, int from) {
        outer:
        for (int i = from; i <= body.length - wanted.length; i++) {
            for (int j = 0; j < wanted.length; j++) {
                if (body[i + j] != wanted[j]) continue outer;
            }
            return i;
        }
        return -1;
    }
}
