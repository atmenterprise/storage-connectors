package uk.appsthatmatter.storage.connector.dropbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import uk.appsthatmatter.storage.connector.rest.FakeServer;
import uk.appsthatmatter.storage.connector.rest.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * An in-memory Dropbox: OAuth refresh, the API and content endpoints that the connector uses, and one tree per
 * namespace with case-insensitive paths. Pages are small, errors are HTTP 409 with Dropbox's error unions, and files
 * only appear when an upload is committed. The fault switches make the next matching request fail once per count.
 */
final class FakeDropbox implements AutoCloseable {
    static final String APP_KEY = "app-key";
    static final String APP_SECRET = "app+secret/&=";
    static final String REFRESH_TOKEN = "refresh+token/&=";
    static final String PKCE_REFRESH_TOKEN = "pkce-refresh";
    static final String ACCESS_TOKEN = "user-access";
    static final String TEAM_TOKEN = "team-access";
    static final String MEMBER = "dbmid:member-1";
    static final String HOME = "100";
    static final String TEAM_FOLDER = "300";
    private static final int PAGE_SIZE = 2;

    /** A file, or a folder when {@code content} is {@code null}. */
    record Node(String name, byte[] content, String rev, Instant modified, ObjectNode extra) {}

    private record Session(ByteArrayOutputStream data) {}

    /** Per namespace, the nodes by lower-case path. */
    final Map<String, Map<String, Node>> namespaces = new ConcurrentHashMap<>();
    final List<String> calls = new CopyOnWriteArrayList<>();
    volatile String rootNamespace = "200";
    volatile String missingScope;
    /** An access token that Dropbox no longer accepts. */
    volatile String expiredToken;
    /** Requests that are carried out but answered with HTTP 500, as when the answer is lost. */
    final AtomicInteger lostAppends = new AtomicInteger();
    final AtomicInteger lostFinishes = new AtomicInteger();
    final AtomicInteger busyWrites = new AtomicInteger();
    final AtomicInteger rateLimits = new AtomicInteger();
    final AtomicInteger failedAppends = new AtomicInteger();
    final AtomicInteger corruptedUploads = new AtomicInteger();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    /** The file that each revision replaced. */
    private final Map<String, Node> previous = new ConcurrentHashMap<>();
    /** When set, the first entry of a listing is repeated on its last page, as when it changed during the scan. */
    volatile boolean repeatEntries;
    private final Map<String, List<ObjectNode>> cursors = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();
    private final AtomicInteger issued = new AtomicInteger();
    private final FakeServer server;

    FakeDropbox() {
        for (String namespace : List.of(HOME, "200", "201", TEAM_FOLDER)) {
            namespaces.put(namespace, new ConcurrentSkipListMap<>());
        }
        server = new FakeServer(this::handle);
    }

    String url() { return server.url(); }

    int tokensIssued() { return issued.get(); }

    @Override
    public void close() { server.close(); }

    private static boolean take(AtomicInteger fault) {
        return fault.getAndUpdate(count -> Math.max(0, count - 1)) > 0;
    }

    /** Builds {@code {"error_summary": "a/b/..", "error": {".tag": "a", "a": {".tag": "b"}}}} from {@code a/b}. */
    private static FakeServer.Status error(int status, String summary) {
        ObjectNode error = null;
        String[] tags = summary.split("/");
        for (int i = tags.length - 1; i >= 0; i--) {
            var outer = Json.object().put(".tag", tags[i]);
            if (error != null) outer.set(tags[i], error);
            error = outer;
        }
        return error(status, summary, error);
    }

    private static FakeServer.Status error(int status, String summary, ObjectNode error) {
        var body = Json.object().put("error_summary", summary + "/..-").put("user_message", "private details");
        body.set("error", error);
        return new FakeServer.Status(status, body);
    }

    private static String key(String path) { return path.toLowerCase(Locale.ROOT); }

    private static String parent(String path) { return path.substring(0, path.lastIndexOf('/')); }

    private static boolean isFolder(Map<String, Node> tree, String path) {
        Node node = tree.get(key(path));
        return path.isEmpty() || node != null && node.content() == null;
    }

    Node put(String namespace, String path, byte[] content, ObjectNode extra) {
        return store(namespaces.get(namespace), path, content, extra);
    }

    private synchronized Node store(Map<String, Node> tree, String path, byte[] content, ObjectNode extra) {
        String current = "";
        for (String segment : parent(path).split("/")) {
            if (segment.isEmpty()) continue;
            current += "/" + segment;
            Node node = tree.get(key(current));
            if (node != null && node.content() != null) throw error(409, "path/conflict/file_ancestor");
            tree.putIfAbsent(key(current), new Node(segment, null, null, null, Json.object()));
        }
        if (isFolder(tree, path)) throw error(409, "path/conflict/folder");
        var node = new Node(path.substring(path.lastIndexOf('/') + 1), content, "rev" + ids.incrementAndGet(),
                Instant.now().truncatedTo(ChronoUnit.SECONDS), extra);
        Node replaced = tree.put(key(path), node);
        if (replaced != null) previous.put(node.rev(), replaced);
        return node;
    }

    private static ObjectNode metadata(String path, Node node) {
        // As Dropbox warns, only the last segment of the display path has the right case.
        var json = Json.object().put(".tag", node.content() == null ? "folder" : "file").put("name", node.name())
                .put("path_lower", key(path)).put("path_display", key(parent(path)) + "/" + node.name()).put("id", "id:" + path.hashCode());
        if (node.content() != null) {
            json.put("rev", node.rev()).put("size", node.content().length).put("is_downloadable", true)
                    .put("server_modified", node.modified().toString()).put("client_modified", node.modified().toString())
                    .put("content_hash", ContentHash.of(node.content()));
        }
        json.setAll(node.extra());
        return json;
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = FakeServer.path(exchange);
        calls.add(path);
        if (!exchange.getRequestMethod().equals("POST")) throw new FakeServer.Status(405, null);
        if (path.equals("/oauth2/token")) {
            token(exchange);
            return;
        }
        if (!path.startsWith("/2/")) throw new FakeServer.Status(404, null);
        authorize(exchange);
        if (take(rateLimits)) {
            exchange.getResponseHeaders().set("Retry-After", "0");
            throw error(429, "too_many_requests");
        }
        String route = path.substring("/2/".length());
        if (route.equals("users/get_current_account")) {
            var account = Json.object();
            account.putObject("root_info").put(".tag", "team").put("root_namespace_id", rootNamespace).put("home_namespace_id", HOME);
            FakeServer.sendJson(exchange, 200, account);
            return;
        }
        var tree = namespaces.get(namespace(exchange));
        switch (route) {
            case "files/get_metadata" -> getMetadata(exchange, tree);
            case "files/list_folder" -> list(exchange, tree);
            case "files/list_folder/continue" -> page(exchange, FakeServer.readJson(exchange).path("cursor").asText());
            case "files/delete_v2" -> delete(exchange, tree);
            case "files/list_revisions" -> revisions(exchange);
            case "files/restore" -> restore(exchange, tree);
            case "files/download" -> download(exchange, tree);
            case "files/upload" -> upload(exchange, tree);
            case "files/upload_session/start" -> {
                argument(exchange);
                String id = "session-" + ids.incrementAndGet();
                sessions.put(id, new Session(new ByteArrayOutputStream()));
                FakeServer.sendJson(exchange, 200, Json.object().put("session_id", id));
            }
            case "files/upload_session/append_v2" -> append(exchange);
            case "files/upload_session/finish" -> finish(exchange, tree);
            default -> throw new FakeServer.Status(404, null);
        }
    }

    private void token(HttpExchange exchange) throws IOException {
        String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        var fields = new java.util.HashMap<String, String>();
        for (String pair : form.split("&")) {
            int eq = pair.indexOf('=');
            fields.put(pair.substring(0, eq), java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        boolean confidential = REFRESH_TOKEN.equals(fields.get("refresh_token")) && APP_SECRET.equals(fields.get("client_secret"));
        boolean pkce = PKCE_REFRESH_TOKEN.equals(fields.get("refresh_token")) && !fields.containsKey("client_secret");
        if (!"refresh_token".equals(fields.get("grant_type")) || !APP_KEY.equals(fields.get("client_id")) || !confidential && !pkce) {
            throw new FakeServer.Status(400, Json.object().put("error", "invalid_grant").put("error_description", "private details"));
        }
        FakeServer.sendJson(exchange, 200, Json.object().put("access_token", "refreshed-" + issued.incrementAndGet())
                .put("token_type", "bearer").put("expires_in", 14400));
    }

    private void authorize(HttpExchange exchange) {
        String header = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"));
        String member = exchange.getRequestHeaders().getFirst("Dropbox-API-Select-User");
        if (member == null) member = exchange.getRequestHeaders().getFirst("Dropbox-API-Select-Admin");
        String token = header.startsWith("Bearer ") ? header.substring("Bearer ".length()) : "";
        if (token.equals(expiredToken)) throw error(401, "expired_access_token");
        if (token.equals(TEAM_TOKEN)) {
            if (member == null) throw new FakeServer.Status(400, null);
            if (!member.equals(MEMBER)) throw error(401, "invalid_select_user");
        } else if (!token.equals(ACCESS_TOKEN) && !token.startsWith("refreshed-")) {
            throw error(401, "invalid_access_token");
        }
        if (missingScope != null) {
            throw error(401, "missing_scope", Json.object().put(".tag", "missing_scope").put("required_scope", missingScope));
        }
    }

    private String namespace(HttpExchange exchange) throws IOException {
        String header = exchange.getRequestHeaders().getFirst("Dropbox-API-Path-Root");
        if (header == null) return HOME;
        JsonNode root = Json.parse(header.getBytes(StandardCharsets.UTF_8), "test");
        switch (root.path(".tag").asText()) {
            case "root" -> {
                if (rootNamespace.equals(root.path("root").asText())) return rootNamespace;
                throw error(422, "invalid_root");
            }
            case "namespace_id" -> {
                String namespace = root.path("namespace_id").asText();
                if (namespaces.containsKey(namespace)) return namespace;
                throw error(422, "no_permission");
            }
            default -> throw new FakeServer.Status(400, null);
        }
    }

    /** The JSON argument of an upload or download, which has to be plain ASCII. */
    private static JsonNode argument(HttpExchange exchange) throws IOException {
        String header = exchange.getRequestHeaders().getFirst("Dropbox-API-Arg");
        if (header == null || !header.chars().allMatch(c -> c >= 0x20 && c < 0x7F)) throw new FakeServer.Status(400, null);
        return Json.parse(header.getBytes(StandardCharsets.UTF_8), "test");
    }

    private static String pathOf(JsonNode argument) {
        String path = argument.path("path").asText();
        if (!path.isEmpty() && !path.startsWith("/") || path.endsWith("/") || path.endsWith(" ")) {
            throw error(409, "path/malformed_path");
        }
        return path;
    }

    private void getMetadata(HttpExchange exchange, Map<String, Node> tree) throws IOException {
        String path = pathOf(FakeServer.readJson(exchange));
        // Metadata for the root folder is unsupported.
        if (path.isEmpty()) throw new FakeServer.Status(400, null);
        Node node = tree.get(key(path));
        if (node == null) throw error(409, "path/not_found");
        FakeServer.sendJson(exchange, 200, metadata(path, node));
    }

    private void list(HttpExchange exchange, Map<String, Node> tree) throws IOException {
        JsonNode argument = FakeServer.readJson(exchange);
        String path = pathOf(argument);
        Node folder = tree.get(key(path));
        if (folder != null && folder.extra().path("sharing_info").path("no_access").asBoolean()) {
            throw error(409, "path/restricted_content");
        }
        if (!isFolder(tree, path)) throw error(409, tree.containsKey(key(path)) ? "path/not_folder" : "path/not_found");
        var entries = new ArrayList<ObjectNode>();
        String prefix = key(path) + "/";
        tree.forEach((key, node) -> {
            if (key.startsWith(prefix) && key.indexOf('/', prefix.length()) < 0) entries.add(metadata(key, node));
        });
        if (repeatEntries && !entries.isEmpty()) entries.add(entries.getFirst());
        String cursor = "cursor-" + ids.incrementAndGet();
        cursors.put(cursor, entries);
        page(exchange, cursor);
    }

    private void page(HttpExchange exchange, String cursor) throws IOException {
        List<ObjectNode> entries = cursors.remove(cursor);
        if (entries == null) throw error(409, "reset");
        var body = Json.object();
        var page = body.putArray("entries");
        entries.stream().limit(PAGE_SIZE).forEach(page::add);
        String next = "cursor-" + ids.incrementAndGet();
        cursors.put(next, entries.subList(Math.min(PAGE_SIZE, entries.size()), entries.size()));
        FakeServer.sendJson(exchange, 200, body.put("cursor", next).put("has_more", entries.size() > PAGE_SIZE));
    }

    private void delete(HttpExchange exchange, Map<String, Node> tree) throws IOException {
        JsonNode argument = FakeServer.readJson(exchange);
        String path = pathOf(argument);
        Node node = tree.get(key(path));
        if (node == null) throw error(409, "path_lookup/not_found");
        if (!argument.path("parent_rev").asText().equals(node.rev())) throw error(409, "path_write/conflict/file");
        tree.remove(key(path));
        FakeServer.sendJson(exchange, 200, Json.object());
    }

    private void revisions(HttpExchange exchange) throws IOException {
        JsonNode argument = FakeServer.readJson(exchange);
        Node node = previous.get(argument.path("before_rev").asText());
        var body = Json.object().put("is_deleted", false);
        var entries = body.putArray("entries");
        if (node != null) entries.add(metadata(pathOf(argument), node));
        FakeServer.sendJson(exchange, 200, body);
    }

    private void restore(HttpExchange exchange, Map<String, Node> tree) throws IOException {
        JsonNode argument = FakeServer.readJson(exchange);
        String path = pathOf(argument);
        Node node = previous.values().stream().filter(old -> argument.path("rev").asText().equals(old.rev())).findFirst()
                .orElseThrow(() -> error(409, "invalid_revision"));
        FakeServer.sendJson(exchange, 200, metadata(path, store(tree, path, node.content(), node.extra())));
    }

    private void download(HttpExchange exchange, Map<String, Node> tree) throws IOException {
        Node node = tree.get(key(pathOf(argument(exchange))));
        if (node == null) throw error(409, "path/not_found");
        if (node.content() == null) throw error(409, "path/not_file");
        if (!node.extra().path("is_downloadable").asBoolean(true)) throw error(409, "unsupported_file");
        exchange.getResponseHeaders().set("Dropbox-API-Result", DropboxApi.headerSafe(metadata("/" + node.name(), node)));
        FakeServer.sendBytes(exchange, 200, node.content());
    }

    private byte[] checkedBody(HttpExchange exchange, JsonNode argument) throws IOException {
        byte[] body = exchange.getRequestBody().readAllBytes();
        if (argument.has("content_hash") && !argument.path("content_hash").asText().equals(ContentHash.of(body))) {
            throw error(409, "content_hash_mismatch");
        }
        return body;
    }

    private ObjectNode commit(Map<String, Node> tree, JsonNode commit, byte[] content) {
        if (take(busyWrites)) throw error(409, "path/too_many_write_operations");
        if (!commit.path("mode").asText().equals("overwrite") || commit.path("autorename").asBoolean()) {
            throw new FakeServer.Status(400, null);
        }
        String path = pathOf(commit);
        byte[] stored = take(corruptedUploads) ? Arrays.copyOf(content, content.length + 1) : content;
        return metadata(path, store(tree, path, stored, Json.object()));
    }

    private void upload(HttpExchange exchange, Map<String, Node> tree) throws IOException {
        JsonNode argument = argument(exchange);
        FakeServer.sendJson(exchange, 200, commit(tree, argument, checkedBody(exchange, argument)));
    }

    private void append(HttpExchange exchange) throws IOException {
        JsonNode argument = argument(exchange);
        byte[] body = checkedBody(exchange, argument);
        if (take(failedAppends)) throw error(409, "not_found");
        Session session = sessions.get(argument.path("cursor").path("session_id").asText());
        if (session == null) throw error(409, "not_found");
        if (argument.path("cursor").path("offset").asLong() != session.data().size()) {
            throw error(409, "incorrect_offset", Json.object().put(".tag", "incorrect_offset").put("correct_offset", session.data().size()));
        }
        session.data().write(body);
        if (take(lostAppends)) throw new FakeServer.Status(500, null);
        FakeServer.sendJson(exchange, 200, Json.object().nullNode());
    }

    private void finish(HttpExchange exchange, Map<String, Node> tree) throws IOException {
        JsonNode argument = argument(exchange);
        String id = argument.path("cursor").path("session_id").asText();
        Session session = sessions.get(id);
        if (session == null) throw error(409, "lookup_failed/closed");
        if (argument.path("cursor").path("offset").asLong() != session.data().size()) throw error(409, "lookup_failed/incorrect_offset");
        ObjectNode stored = commit(tree, argument.path("commit"), session.data().toByteArray());
        sessions.remove(id);
        if (take(lostFinishes)) throw new FakeServer.Status(500, null);
        FakeServer.sendJson(exchange, 200, stored);
    }
}
