package uk.appsthatmatter.storage.connector.egnyte;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import uk.appsthatmatter.storage.connector.rest.FakeServer;
import uk.appsthatmatter.storage.connector.rest.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An in-memory Egnyte domain: the File System API with folders, file versions, small listing pages, simple and chunked
 * uploads and their checksum checks. Switches make it throttle, lose replies or corrupt uploads.
 */
final class FakeEgnyte implements AutoCloseable {
    static final String TOKEN = "egnyte-test-token";
    private static final int PAGE_SIZE = 2;

    record Version(String id, byte[] content, String checksum, Instant modified) {}

    /** A folder when {@code versions} is {@code null}; the last version is the current one. */
    record Node(String id, List<Version> versions) {
        boolean folder() { return versions == null; }
        Version current() { return versions.getLast(); }
    }

    private record Upload(String path, Map<Integer, byte[]> chunks) {}

    final Map<String, Node> nodes = new ConcurrentSkipListMap<>();
    private final Map<String, Upload> uploads = new ConcurrentHashMap<>();
    private final FakeServer server;

    /** How many requests arrived, and how many of them carried a chunk. */
    final AtomicInteger requests = new AtomicInteger();
    final AtomicInteger chunkRequests = new AtomicInteger();
    /** How many of the next requests to refuse for exceeding the calls per second, as a 403, a 409 or a 429. */
    final AtomicInteger conflicts = new AtomicInteger();
    final AtomicInteger forbidden = new AtomicInteger();
    final AtomicInteger tooMany = new AtomicInteger();
    volatile boolean quotaForbidden;
    volatile boolean quotaTooMany;
    /** How many of the next committing uploads to answer with a 502, after storing the file or without doing so. */
    final AtomicInteger loseReplies = new AtomicInteger();
    final AtomicInteger failCommits = new AtomicInteger();
    volatile boolean corruptUploads;
    volatile boolean corruptChunks;
    /** Leaves the metadata out of upload replies, and runs this before sending them. */
    volatile Runnable afterBareUpload;

    FakeEgnyte() {
        for (String folder : List.of("/Shared", "/Private")) nodes.put(folder, new Node(id(), null));
        server = new FakeServer(this::handle);
    }

    String url() { return server.url(); }

    @Override
    public void close() { server.close(); }

    private static String id() { return UUID.randomUUID().toString(); }

    static String sha512(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static boolean take(AtomicInteger counter) { return counter.getAndUpdate(n -> Math.max(0, n - 1)) > 0; }

    private static FakeServer.Status error(int code) {
        return new FakeServer.Status(code, Json.object().put("message", "secret detail").put("code", "E" + code));
    }

    private void handle(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        byte[] body = exchange.getRequestBody().readAllBytes();
        var headers = exchange.getResponseHeaders();
        if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) throw error(401);
        if (quotaForbidden || take(forbidden)) {
            headers.set("X-Mashery-Error-Code", quotaForbidden ? "ERR_403_DEVELOPER_OVER_RATE" : "ERR_403_DEVELOPER_OVER_QPS");
            headers.set("Retry-After", quotaForbidden ? "36000" : "0");
            FakeServer.sendBytes(exchange, 403, "<h1>Developer Over Limit</h1>".getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (take(conflicts)) {
            headers.set("Retry-After", "0");
            throw error(409);
        }
        if (quotaTooMany || take(tooMany)) {
            headers.set("X-Accesstoken-Quota-Allotted", "1000");
            headers.set("X-Accesstoken-Quota-Current", quotaTooMany ? "1000" : "10");
            headers.set("Retry-After", "0");
            throw new FakeServer.Status(429, null);
        }
        String raw = exchange.getRequestURI().getRawPath();
        if (raw.contains("+")) throw error(400); // Ambiguous: always sent as %2B.
        String path = FakeServer.path(exchange);
        String method = exchange.getRequestMethod();
        synchronized (this) {
            if (path.startsWith("/pubapi/v1/fs/ids/file/")) {
                delete(exchange, path.substring("/pubapi/v1/fs/ids/file/".length()));
            } else if (path.startsWith("/pubapi/v1/fs/")) {
                String target = path.substring("/pubapi/v1/fs".length());
                if (method.equals("POST")) addFolder(exchange, target, Json.parse(body, "test"));
                else if (method.equals("GET")) get(exchange, target);
                else throw error(400);
            } else if (path.startsWith("/pubapi/v1/fs-content/")) {
                String target = path.substring("/pubapi/v1/fs-content".length());
                if (method.equals("POST")) upload(exchange, target, body);
                else download(exchange, target);
            } else if (path.startsWith("/pubapi/v1/fs-content-chunked/") && method.equals("POST")) {
                chunk(exchange, path.substring("/pubapi/v1/fs-content-chunked".length()), body);
            } else {
                throw error(404);
            }
        }
    }

    private Node require(String path) {
        Node node = nodes.get(path);
        if (node == null) throw error(404);
        return node;
    }

    private static String parent(String path) { return path.substring(0, path.lastIndexOf('/')); }

    private static ObjectNode describe(String path, Node node) {
        ObjectNode json = Json.object().put("path", path).put("name", path.substring(path.lastIndexOf('/') + 1))
                .put("is_folder", node.folder());
        if (node.folder()) {
            return json.put("folder_id", node.id()).put("lastModified", 1554182069000L).put("uploaded", 1554178564015L);
        }
        Version version = node.current();
        return json.put("group_id", node.id()).put("entry_id", version.id()).put("checksum", version.checksum())
                .put("size", version.content().length).put("uploaded_by", "jsmith")
                .put("last_modified", DateTimeFormatter.RFC_1123_DATE_TIME.format(version.modified().atOffset(ZoneOffset.UTC)))
                .put("uploaded", version.modified().toEpochMilli()).put("num_versions", node.versions().size());
    }

    private void get(HttpExchange exchange, String path) throws IOException {
        Node node = require(path);
        ObjectNode json = describe(path, node);
        var query = FakeServer.query(exchange);
        if (node.folder() && "true".equals(query.get("list_content"))) {
            int offset = Integer.parseInt(query.getOrDefault("offset", "0"));
            int count = Math.min(PAGE_SIZE, Integer.parseInt(query.getOrDefault("count", "100")));
            var children = nodes.entrySet().stream().filter(entry -> parent(entry.getKey()).equals(path))
                    .sorted((a, b) -> Boolean.compare(b.getValue().folder(), a.getValue().folder())).toList();
            var folders = Json.object().arrayNode();
            var files = Json.object().arrayNode();
            children.stream().skip(offset).limit(count).forEach(entry ->
                    (entry.getValue().folder() ? folders : files).add(describe(entry.getKey(), entry.getValue())));
            json.put("total_count", children.size()).put("offset", offset).put("count", folders.size() + files.size());
            if (!folders.isEmpty()) json.set("folders", folders);
            if (!files.isEmpty()) json.set("files", files);
        }
        FakeServer.sendJson(exchange, 200, json);
    }

    private void addFolder(HttpExchange exchange, String path, JsonNode request) throws IOException {
        if (!"add_folder".equals(Json.text(request, "action"))) throw error(400);
        if (parent(path).isEmpty()) throw error(403);
        if (nodes.containsKey(path)) throw error(409);
        if (!require(parent(path)).folder()) throw error(409);
        nodes.put(path, new Node(id(), null));
        FakeServer.sendJson(exchange, 201, Json.object().put("path", path));
    }

    private void delete(HttpExchange exchange, String id) throws IOException {
        if (!exchange.getRequestMethod().equals("DELETE")) throw error(400);
        var found = nodes.entrySet().stream().filter(entry -> entry.getValue().id().equals(id)
                && !entry.getValue().folder()).findFirst().orElseThrow(() -> error(404));
        String version = FakeServer.query(exchange).get("entry_id");
        if (version != null && !found.getValue().versions().removeIf(entry -> entry.id().equals(version))) throw error(404);
        if (version == null || found.getValue().versions().isEmpty()) nodes.remove(found.getKey());
        FakeServer.sendJson(exchange, 200, Json.object().put("parent_folder_path", parent(found.getKey())));
    }

    private void download(HttpExchange exchange, String path) throws IOException {
        Node node = require(path);
        if (node.folder()) throw error(400);
        FakeServer.sendBytes(exchange, 200, node.current().content());
    }

    private void upload(HttpExchange exchange, String path, byte[] body) throws IOException {
        if (nodes.get(path) instanceof Node node && node.folder()) throw error(409);
        if (!(nodes.get(parent(path)) instanceof Node folder && folder.folder())) throw error(409);
        byte[] content = part(exchange, body);
        String expected = exchange.getRequestHeaders().getFirst("X-Sha512-Checksum");
        if (expected != null && !expected.equals(sha512(content))) throw error(400);
        store(exchange, path, content, sha512(content));
    }

    /** The single part, named {@code file}, of a multipart form. */
    private static byte[] part(HttpExchange exchange, byte[] body) {
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.startsWith("multipart/form-data; boundary=")) throw error(400);
        String boundary = "--" + type.substring(type.indexOf('=') + 1);
        String text = new String(body, StandardCharsets.ISO_8859_1);
        int start = text.indexOf("\r\n\r\n") + 4;
        String end = "\r\n" + boundary + "--\r\n";
        if (!text.startsWith(boundary + "\r\n") || !text.substring(0, start).contains("name=\"file\"") || !text.endsWith(end)) {
            throw error(400);
        }
        return Arrays.copyOfRange(body, start, body.length - end.length());
    }

    private void chunk(HttpExchange exchange, String path, byte[] body) throws IOException {
        chunkRequests.incrementAndGet();
        var request = exchange.getRequestHeaders();
        if (!nodes.containsKey(parent(path))) throw error(404);
        int number = Integer.parseInt(request.getFirst("X-Egnyte-Chunk-Num"));
        boolean last = "true".equals(request.getFirst("X-Egnyte-Last-Chunk"));
        String checksum = sha512(body);
        if (!checksum.equals(request.getFirst("X-Egnyte-Chunk-Sha512-Checksum"))) throw error(400);
        if (!last && body.length < EgnyteConnector.MIN_CHUNK_SIZE) throw error(400);
        String id = request.getFirst("X-Egnyte-Upload-Id");
        if (id == null) {
            if (number != 1 || last) throw error(400);
            id = id();
            uploads.put(id, new Upload(path, new ConcurrentSkipListMap<>()));
        }
        Upload upload = uploads.get(id);
        if (upload == null || !upload.path().equals(path)) throw error(400);
        upload.chunks().put(number, body);
        exchange.getResponseHeaders().set("X-Egnyte-Upload-Id", id);
        exchange.getResponseHeaders().set("X-Egnyte-Chunk-Num", Integer.toString(number));
        exchange.getResponseHeaders().set("X-Egnyte-Chunk-Sha512-Checksum", corruptChunks ? sha512(new byte[0]) : checksum);
        if (!last) {
            FakeServer.send(exchange, 200);
            return;
        }
        int size = upload.chunks().get(1).length;
        var joined = new StringBuilder();
        var content = new ByteArrayOutputStream();
        for (int i = 1; i <= number; i++) {
            byte[] chunk = upload.chunks().get(i);
            if (chunk == null || i < number && chunk.length != size) throw error(400);
            joined.append(sha512(chunk));
            content.write(chunk);
        }
        String composite = "2-" + number + "-" + size + "-" + sha512(joined.toString().getBytes(StandardCharsets.US_ASCII));
        if (!composite.equals(request.getFirst("X-Sha512-Checksum"))) throw error(400);
        if (store(exchange, path, content.toByteArray(), composite)) uploads.remove(id);
    }

    private boolean store(HttpExchange exchange, String path, byte[] content, String checksum) throws IOException {
        if (take(failCommits)) {
            FakeServer.send(exchange, 502);
            return false;
        }
        var version = new Version(id(), content, corruptUploads ? sha512(new byte[]{1, 2, 3}) : checksum, Instant.now());
        boolean created = !nodes.containsKey(path);
        nodes.computeIfAbsent(path, key -> new Node(id(), new ArrayList<>())).versions().add(version);
        if (afterBareUpload != null) {
            afterBareUpload.run();
            FakeServer.sendJson(exchange, 200, Json.object().put("entry_id", version.id()));
        } else if (take(loseReplies)) FakeServer.send(exchange, 502);
        else FakeServer.sendJson(exchange, created ? 201 : 200, describe(path, nodes.get(path)));
        return true;
    }
}
