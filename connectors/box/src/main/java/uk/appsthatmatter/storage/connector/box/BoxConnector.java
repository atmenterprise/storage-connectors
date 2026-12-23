package uk.appsthatmatter.storage.connector.box;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.FileAttributes;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;
import uk.appsthatmatter.storage.connector.api.util.StagedData;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;
import uk.appsthatmatter.storage.connector.rest.Chunks;
import uk.appsthatmatter.storage.connector.rest.HttpUrls;
import uk.appsthatmatter.storage.connector.rest.Json;
import uk.appsthatmatter.storage.connector.rest.RemotePaths;
import uk.appsthatmatter.storage.connector.rest.RestClient;
import uk.appsthatmatter.storage.connector.rest.UrlPaths;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * One Box folder. Box addresses items by ID, so the connector resolves paths by listing one folder at a time and
 * remembers the IDs it finds. A remembered ID is only a hint: before it is used, Box is asked where the item is now,
 * so items that were moved, renamed, deleted or recreated are looked up again rather than used in the wrong place.
 *
 * <p>Names are unique in a folder, but Box treats names that differ only in case as the same. Paths here are exact,
 * so a write that Box would direct at such a neighbour is refused as a conflict instead of replacing it.
 *
 * <p>Uploads are staged while their SHA-1 is computed. Small files are sent in one request and larger ones through an
 * upload session; either way the file, or its new version, appears only once every byte has arrived, and Box's SHA-1
 * is then compared. {@code providerChecksums} stays empty, since the API has no SHA-1.
 */
final class BoxConnector implements Connector {
    /** Box refuses upload sessions for files under 20 MB. */
    static final long SESSION_MINIMUM = 20L * 1024 * 1024;
    private static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;
    private static final int MAX_PART_SIZE = 512 * 1024 * 1024;
    private static final int PAGE_SIZE = 1000;
    private static final int REMEMBERED_ITEMS = 10_000;
    private static final int MAX_REDIRECTS = 5;
    private static final Duration MAX_WAIT = Duration.ofSeconds(60);
    private static final String FILE = "file";
    private static final String FOLDER = "folder";
    private static final String FIELDS = "type,id,name,size,sha1,file_version,created_at,modified_at,owned_by,created_by,"
            + "modified_by,item_status,path_collection";

    /** Where an item was last seen. */
    private record Known(boolean folder, String id) {}

    /** Someone else has the name a file was to be created with; {@code item} is what Box says is there. */
    private static final class NameInUse extends Exception {
        private static final long serialVersionUID = 1L;
        private final transient JsonNode item;

        NameInUse(JsonNode item) {
            super("Name in use", null, false, false);
            this.item = item;
        }
    }

    private final URI api;
    private final URI uploads;
    private final boolean customEndpoint;
    private final String rootId;
    private final String prefix;
    private final AccessRole access;
    private final ConnectorContext context;
    private final Duration processingTimeout;
    private final int maxRetries;
    private final RestClient client;
    private volatile String accountId;
    private final Map<String, Known> known = Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Known> eldest) { return size() > REMEMBERED_ITEMS; }
    });

    BoxConnector(ConnectionConfig config, URI api, URI uploads, RestClient.Auth auth, ConnectorContext context) {
        this.api = api;
        this.uploads = uploads;
        this.customEndpoint = config.endpoint() != null;
        this.rootId = config.location();
        String configured = config.string("prefix");
        this.prefix = configured == null ? "" : RemotePaths.safe(StoragePaths.trimSlashes(configured));
        this.access = config.access();
        this.context = context;
        this.processingTimeout = context.settings().duration("processing-timeout", Duration.ofMinutes(10));
        this.maxRetries = context.settings().integer("max-retries", 6);
        this.client = new RestClient("Box", auth, context, body -> Json.text(body, "code"));
    }

    // ---- Requests

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(api + "/2.0" + path));
    }

    private HttpRequest.Builder uploadRequest(String path) {
        return HttpRequest.newBuilder(URI.create(uploads + "/api/2.0" + path));
    }

    private HttpResponse<byte[]> send(String operation, RestClient.Call call, RestClient.RequestFactory request) throws IOException {
        return client.send(operation, call, request, BodyHandlers.ofByteArray());
    }

    private static boolean succeeded(HttpResponse<?> response) {
        return response.statusCode() >= 200 && response.statusCode() < 300;
    }

    private JsonNode success(HttpResponse<byte[]> response) throws IOException {
        if (!succeeded(response)) throw failure(response);
        return Json.parse(response.body(), client.service());
    }

    private StorageException failure(HttpResponse<byte[]> response) {
        String code = Json.text(error(response), "code");
        if ("item_name_invalid".equals(code) || "item_name_too_long".equals(code)) {
            return new StorageException(Reason.UNSUPPORTED, "Box does not allow this file or folder name. Names can have"
                    + " up to 255 characters and no trailing spaces or unprintable characters", response.statusCode(), null);
        }
        return client.failure(response);
    }

    private JsonNode error(HttpResponse<byte[]> response) {
        try {
            return Json.parse(response.body(), client.service());
        } catch (StorageException notJson) {
            return Json.object();
        }
    }

    private static ObjectNode childOf(String parent, String name) {
        var body = Json.object().put("name", name);
        body.putObject("parent").put("id", parent);
        return body;
    }

    /** Waits as long as a 202 response asks, or fails once {@code deadline} has passed. */
    private void waitForProcessing(HttpResponse<?> response, long deadline, String what) throws IOException {
        Duration wait = retryAfter(response).orElse(Duration.ofSeconds(1));
        if (System.nanoTime() + wait.toNanos() - deadline > 0) {
            throw new StorageException(Reason.COMMUNICATION, "Box took too long to " + what);
        }
        pause(wait);
    }

    private static Optional<Duration> retryAfter(HttpResponse<?> response) {
        try {
            return response.headers().firstValue("Retry-After").map(value -> Duration.ofSeconds(
                    Math.min(MAX_WAIT.toSeconds(), Math.max(0, Long.parseLong(value.strip())))));
        } catch (NumberFormatException notSeconds) {
            return Optional.empty();
        }
    }

    private static void pause(Duration wait) throws InterruptedIOException {
        try {
            // Never spin, even if Box asks for no delay.
            Thread.sleep(Math.max(100, wait.toMillis()));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Box request was interrupted");
        }
    }

    // ---- Finding items

    private static boolean isFolder(JsonNode item) { return FOLDER.equals(Json.text(item, "type")); }

    private static boolean isFile(JsonNode item) { return FILE.equals(Json.text(item, "type")); }

    private String full(String path) { return RemotePaths.join(prefix, path); }

    private void remember(String full, JsonNode item) {
        if (isFile(item) || isFolder(item)) known.put(full, new Known(isFolder(item), Json.text(item, "id")));
    }

    /** Visits a folder's items, a page at a time, until {@code visitor} returns false. */
    private void visitChildren(String folderId, int pageSize, Predicate<JsonNode> visitor) throws IOException {
        String marker = null;
        do {
            String path = "/folders/" + folderId + "/items?usemarker=true&limit=" + pageSize + "&fields=" + FIELDS
                    + (marker == null ? "" : "&marker=" + UrlPaths.encode(marker));
            JsonNode page = success(send("list", RestClient.Call.DEFAULT, () -> request(path)));
            for (JsonNode item : page.path("entries")) {
                if (!visitor.test(item)) return;
            }
            marker = Json.text(page, "next_marker");
        } while (marker != null && !marker.isEmpty());
    }

    private JsonNode child(String folderId, String name) throws IOException {
        var found = new JsonNode[1];
        visitChildren(folderId, PAGE_SIZE, item -> {
            if (name.equals(Json.text(item, "name"))) found[0] = item;
            return found[0] == null;
        });
        return found[0];
    }

    /** The item remembered for a path if it is still there, or {@code null}. */
    private JsonNode remembered(String full) throws IOException {
        Known hint = known.get(full);
        if (hint == null) return null;
        var response = send("find", RestClient.Call.DEFAULT, () -> request((hint.folder() ? "/folders/" : "/files/")
                + UrlPaths.encode(hint.id()) + "?fields=" + FIELDS));
        int status = response.statusCode();
        if (status != 403 && status != 404) {
            JsonNode item = success(response);
            if (full.equals(pathOf(item))) return item;
        }
        known.remove(full, hint);
        return null;
    }

    /** Where an item is below the location now, or {@code null} when it is elsewhere or in the trash. */
    private String pathOf(JsonNode item) {
        String status = Json.text(item, "item_status");
        if (status != null && !status.equals("active")) return null;
        StringBuilder path = null;
        for (JsonNode ancestor : item.path("path_collection").path("entries")) {
            if (path != null) path.append(Json.text(ancestor, "name")).append('/');
            else if (rootId.equals(Json.text(ancestor, "id"))) path = new StringBuilder();
        }
        return path == null ? null : path.append(Json.text(item, "name")).toString();
    }

    /** The item at a path from the location, with exactly that name. */
    private Optional<JsonNode> find(String full) throws IOException {
        if (full.isEmpty()) return Optional.of(Json.object().put("type", FOLDER).put("id", rootId));
        JsonNode item = remembered(full);
        if (item == null) {
            String parent = folderId(RemotePaths.parent(full), false);
            if (parent == null) return Optional.empty();
            item = child(parent, RemotePaths.name(full));
            if (item == null) return Optional.empty();
            remember(full, item);
        }
        return Optional.of(item);
    }

    /** The ID of a folder, or {@code null} when it does not exist and {@code create} is off. */
    private String folderId(String full, boolean create) throws IOException {
        if (full.isEmpty()) return rootId;
        JsonNode item = remembered(full);
        if (item == null) {
            String parent = folderId(RemotePaths.parent(full), create);
            if (parent == null) return null;
            String name = RemotePaths.name(full);
            item = child(parent, name);
            if (item == null) {
                if (!create) return null;
                item = createFolder(parent, name);
            }
            remember(full, item);
        }
        if (isFolder(item)) return Json.text(item, "id");
        if (create) throw inTheWay(RemotePaths.name(full));
        return null;
    }

    private JsonNode createFolder(String parent, String name) throws IOException {
        // Safe to repeat: names are unique, so a second attempt finds the first one's folder.
        var response = send("createFolder", RestClient.Call.DEFAULT, () -> request("/folders?fields=" + FIELDS)
                .header("Content-Type", "application/json").POST(Json.body(childOf(parent, name))));
        JsonNode conflict = nameInUse(response, parent, name);
        return conflict != null ? conflict : success(response);
    }

    /** The item a 409 response says already has {@code name}, or {@code null} when that is not what it says. */
    private JsonNode nameInUse(HttpResponse<byte[]> response, String parent, String name) throws IOException {
        if (response.statusCode() != 409) return null;
        JsonNode error = error(response);
        if (!"item_name_in_use".equals(Json.text(error, "code"))) return null;
        // An object for files, and an array for folders.
        JsonNode item = error.path("context_info").path("conflicts");
        if (item.isArray()) item = item.path(0);
        if (Json.text(item, "id") == null || Json.text(item, "type") == null || Json.text(item, "name") == null) {
            item = child(parent, name);
            if (item == null) throw failure(response);
        }
        if (!name.equals(Json.text(item, "name"))) {
            throw new StorageException(Reason.CONFLICT, "Box treats " + name + " as the same name as an item that is"
                    + " already in the folder; rename one of them");
        }
        return item;
    }

    private static StorageException inTheWay(String name) {
        return new StorageException(Reason.CONFLICT, "An item named " + name + " is in the way");
    }

    private static ScannedFileInfo info(String path, JsonNode item) {
        var modified = Json.instant(item, "modified_at");
        if (isFolder(item)) return new ScannedFileInfo(path, 0, modified, null, null, EntryType.DIRECTORY, null);
        if (isFile(item)) {
            return new ScannedFileInfo(path, item.path("size").asLong(), modified, null, null, EntryType.FILE, null);
        }
        return new ScannedFileInfo(path, 0, modified, null, null, EntryType.SYMLINK, "box:" + Json.text(item, "type") + "/"
                + Json.text(item, "id"));
    }

    // ---- Connector

    @Override
    public StorageLocation location() throws IOException {
        // Folder IDs are unique in Box, but folder 0 is a different folder for each account.
        return new StorageLocation("box:" + HttpUrls.origin(api) + "/" + rootId + (rootId.equals("0") ? "@" + account() : ""),
                prefix, false);
    }

    private String account() throws IOException {
        if (accountId == null) {
            accountId = Json.text(success(send("location", RestClient.Call.DEFAULT, () -> request("/users/me?fields=id"))), "id");
        }
        return accountId;
    }

    @Override
    public void checkConnectivity() throws IOException {
        success(send("checkConnectivity", RestClient.Call.DEFAULT, () -> request("/folders/" + rootId + "?fields=id")));
    }

    @Override
    public void testAccess() throws IOException {
        checkConnectivity();
        if (access.reads()) {
            String folder = folderId(prefix, false);
            if (folder == null && !access.writes()) throw new StorageException(Reason.NOT_FOUND, "The folder does not exist");
            if (folder != null) {
                var sample = new JsonNode[1];
                // One page is enough to prove listing works, and usually offers a file to read.
                var seen = new int[1];
                visitChildren(folder, 100, item -> {
                    if (isFile(item) && item.path("size").asLong() > 0) sample[0] = item;
                    return sample[0] == null && ++seen[0] < 100;
                });
                if (sample[0] != null) {
                    try (InputStream in = download(Json.text(sample[0], "id"))) {
                        in.read();
                    }
                }
            }
        }
        if (access.writes()) {
            String probe = StoragePaths.STAGING_PREFIX + UUID.randomUUID();
            write(probe, new ByteArrayInputStream(new byte[]{42}), 1, WriteOptions.DEFAULT);
            try (InputStream in = openRead(probe, 1)) {
                if (in.read() != 42) throw new StorageException(Reason.OTHER, "Box probe readback failed");
            } finally {
                delete(probe);
            }
        }
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        String safe = RemotePaths.safe(path);
        return find(full(safe)).map(item -> info(safe, item));
    }

    private record Pending(String path, String id) {}

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        String start = RemotePaths.safe(subPath);
        Optional<JsonNode> item = find(full(start));
        if (item.isEmpty()) return;
        if (!start.isEmpty() && (isFolder(item.get()) || !RemotePaths.isStaging(start))) visitor.accept(info(start, item.get()));
        if (!isFolder(item.get())) return;
        var pending = new ArrayDeque<Pending>();
        pending.add(new Pending(start, Json.text(item.get(), "id")));
        while (!pending.isEmpty()) {
            Pending folder = pending.poll();
            try {
                visitChildren(folder.id(), PAGE_SIZE, child -> {
                    String path = RemotePaths.join(folder.path(), Json.text(child, "name"));
                    if (RemotePaths.isStaging(path)) return true;
                    remember(full(path), child);
                    visitor.accept(info(path, child));
                    if (isFolder(child)) pending.add(new Pending(path, Json.text(child, "id")));
                    return true;
                });
            } catch (StorageException failure) {
                // A folder deleted during the scan is no longer part of it; a missing location is a real failure.
                if (failure.reason() != Reason.NOT_FOUND || folder.id().equals(rootId)) throw failure;
            }
        }
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        JsonNode item = find(full(RemotePaths.safe(path)))
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        return new FileAttributes(Json.text(item.path("owned_by"), "login"), Json.instant(item, "created_at"), null, null,
                Json.text(item.path("created_by"), "login"), Json.text(item.path("modified_by"), "login"), null);
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        JsonNode item = find(full(RemotePaths.safe(path)))
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        if (!isFile(item)) throw new StorageException(Reason.UNSUPPORTED, "Only files can be read");
        if (size >= 0 && item.path("size").asLong() != size) {
            throw new StorageException(Reason.CONFLICT, "The file has changed size in Box");
        }
        return download(Json.text(item, "id"));
    }

    /** Follows Box's redirect to its download host, which must not be sent the credentials. */
    private InputStream download(String id) throws IOException {
        long deadline = System.nanoTime() + processingTimeout.toNanos();
        HttpResponse<InputStream> response;
        while (true) {
            response = client.send("openRead", () -> request("/files/" + UrlPaths.encode(id) + "/content"),
                    BodyHandlers.ofInputStream());
            if (response.statusCode() != 202) break;
            RestClient.discard(response);
            waitForProcessing(response, deadline, "prepare the file for download");
        }
        for (int redirects = 0; response.statusCode() >= 300 && response.statusCode() < 400; redirects++) {
            RestClient.discard(response);
            if (redirects == MAX_REDIRECTS) throw new StorageException(Reason.OTHER, "Box redirected the download too often");
            URI target = client.location(response);
            requireHttps(target);
            context.checkHost(target.getHost());
            response = client.send("openRead", RestClient.Call.UNAUTHENTICATED, () -> HttpRequest.newBuilder(target),
                    BodyHandlers.ofInputStream());
        }
        client.requireSuccess(response);
        return response.body();
    }

    /** Plain HTTP is only for test endpoints on this machine, which can only refer to this machine. */
    private void requireHttps(URI target) throws StorageException {
        boolean test = "http".equalsIgnoreCase(api.getScheme()) && "http".equalsIgnoreCase(target.getScheme())
                && HttpUrls.isLoopback(target.getHost());
        if (target.getHost() == null || !test && !"https".equalsIgnoreCase(target.getScheme())) {
            throw new StorageException(Reason.OTHER, "Box sent an address that is not an https URL");
        }
    }

    // ---- Writing

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        String full = full(RemotePaths.safe(path));
        if (full.equals(prefix)) throw new StorageException(Reason.INVALID_CONFIGURATION, "Enter a file path");
        var digest = sha1();
        try (var staged = StagedData.stage(new DigestInputStream(data, digest), length, MEMORY_FILE_LIMIT,
                context.stagingDirectory(), List.of())) {
            byte[] sha1 = digest.digest();
            String name = RemotePaths.name(full);
            String parent = folderId(RemotePaths.parent(full), true);
            // Asking first avoids sending a small file twice. Creating an upload session makes the same check.
            JsonNode replacing = length < SESSION_MINIMUM ? preflight(parent, name, length) : null;
            JsonNode stored = null;
            for (int attempt = 0; stored == null; attempt++) {
                try {
                    if (replacing != null) replacing = withVersion(replacing);
                    stored = upload(full, parent, replacing, staged, sha1);
                } catch (NameInUse taken) {
                    // Another writer created the file first, so this becomes its next version.
                    if (attempt == 2) throw inTheWay(name);
                    replacing = taken.item;
                } catch (StorageException failure) {
                    // The file being replaced was deleted, so this becomes a new one.
                    if (attempt == 2 || replacing == null || failure.reason() != Reason.NOT_FOUND) throw failure;
                    replacing = null;
                    parent = folderId(RemotePaths.parent(full), true);
                }
            }
            if (!matches(stored, length, sha1)) {
                undo(Json.text(stored, "id"), replacing);
                throw new StorageException(Reason.OTHER, "Box stored different content than was sent");
            }
            remember(full, stored);
            if (!full.equals(pathOf(stored)) && !isAt(full, stored)) {
                undo(Json.text(stored, "id"), replacing);
                throw new StorageException(Reason.CONFLICT, "The file or its folder was moved in Box during the upload");
            }
        }
    }

    /** Checks that Box would accept a new file, and returns the item that already has its name, if any. */
    private JsonNode preflight(String parent, String name, long length) throws IOException {
        var response = send("write", RestClient.Call.DEFAULT, () -> request("/files/content")
                .header("Content-Type", "application/json")
                .method("OPTIONS", Json.body(childOf(parent, name).put("size", length))));
        JsonNode taken = nameInUse(response, parent, name);
        if (taken == null) success(response);
        return taken;
    }

    /** Looks an item up by its path, without relying on what Box said about where it is. */
    private boolean isAt(String full, JsonNode item) throws IOException {
        known.remove(full);
        return find(full).filter(found -> Objects.equals(Json.text(found, "id"), Json.text(item, "id"))).isPresent();
    }

    /** A file with the ID of its current version, which conflict details may leave out. */
    private JsonNode withVersion(JsonNode item) throws IOException {
        if (!isFile(item) || Json.text(item.path("file_version"), "id") != null) return item;
        return success(send("write", RestClient.Call.DEFAULT, () -> request("/files/"
                + UrlPaths.encode(Json.text(item, "id")) + "?fields=" + FIELDS)));
    }

    private JsonNode upload(String full, String parent, JsonNode replacing, StagedData staged, byte[] sha1)
            throws IOException, NameInUse {
        if (replacing != null && !isFile(replacing)) throw inTheWay(RemotePaths.name(full));
        String existing = replacing == null ? null : Json.text(replacing, "id");
        return staged.length() < SESSION_MINIMUM ? uploadWhole(full, parent, existing, staged, sha1)
                : uploadParts(full, parent, existing, staged, sha1);
    }

    private JsonNode uploadWhole(String full, String parent, String existing, StagedData staged, byte[] sha1)
            throws IOException, NameInUse {
        String name = RemotePaths.name(full);
        String boundary = "box-" + UUID.randomUUID();
        // Box requires the attributes before the content.
        byte[] head = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"attributes\"\r\n"
                + "Content-Type: application/json\r\n\r\n"
                + new String(Json.bytes(existing == null ? childOf(parent, name) : Json.object().put("name", name)),
                        StandardCharsets.UTF_8)
                + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"file\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        String address = (existing == null ? "/files/content" : "/files/" + UrlPaths.encode(existing) + "/content")
                + "?fields=" + FIELDS;
        var outcome = settle(full, staged.length(), sha1, () -> uploadRequest(address)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("Content-MD5", HexFormat.of().formatHex(sha1)) // Despite its name, a SHA-1.
                .POST(BodyPublishers.concat(BodyPublishers.ofByteArray(head),
                        staged.inMemory() ? BodyPublishers.ofByteArray(staged.bytes()) : BodyPublishers.ofFile(staged.file()),
                        BodyPublishers.ofByteArray(tail))));
        if (outcome.stored() != null) return outcome.stored();
        return storedFile(outcome.response(), existing, parent, name);
    }

    /** The file in the response to a final request. */
    private JsonNode storedFile(HttpResponse<byte[]> response, String existing, String parent, String name)
            throws IOException, NameInUse {
        JsonNode taken = existing == null ? nameInUse(response, parent, name) : null;
        if (taken != null) throw new NameInUse(taken);
        return success(response).path("entries").path(0);
    }

    /** Box's answer to a final request, or the file it stored when that answer was lost. */
    private record Outcome(HttpResponse<byte[]> response, JsonNode stored) {}

    /**
     * Sends the request that makes an upload visible. When its outcome is unknown, such as after a lost response, it
     * succeeded if Box now has exactly this content at the path; only otherwise is it sent again.
     */
    private Outcome settle(String full, long length, byte[] sha1, RestClient.RequestFactory request) throws IOException {
        for (int attempt = 0; ; attempt++) {
            StorageException failure;
            Duration wait = Duration.ofMillis(Math.min(MAX_WAIT.toMillis(), 500L << Math.min(attempt, 7)));
            try {
                var response = send("write", RestClient.Call.NOT_IDEMPOTENT, request);
                int status = response.statusCode();
                if (status < 500) {
                    // An earlier attempt may have finished late, so this one found its session or name taken.
                    JsonNode stored = attempt > 0 && (status == 404 || status == 409) ? stored(full, length, sha1) : null;
                    return new Outcome(response, stored);
                }
                failure = failure(response);
                wait = retryAfter(response).orElse(wait);
            } catch (StorageException unknown) {
                if (unknown.reason() != Reason.COMMUNICATION) throw unknown;
                failure = unknown;
            }
            try {
                JsonNode stored = stored(full, length, sha1);
                if (stored != null) return new Outcome(null, stored);
            } catch (StorageException lookup) {
                failure.addSuppressed(lookup);
                throw failure;
            }
            if (attempt >= maxRetries) throw failure;
            pause(wait);
        }
    }

    /** The file at the path if it has exactly this content, or {@code null}. */
    private JsonNode stored(String full, long length, byte[] sha1) throws IOException {
        return find(full).filter(item -> matches(item, length, sha1)).orElse(null);
    }

    private JsonNode uploadParts(String full, String parent, String existing, StagedData staged, byte[] sha1)
            throws IOException, NameInUse {
        String name = RemotePaths.name(full);
        long length = staged.length();
        var body = Json.object().put("file_size", length).put("file_name", name);
        if (existing == null) body.put("folder_id", parent);
        String address = existing == null ? "/files/upload_sessions"
                : "/files/" + UrlPaths.encode(existing) + "/upload_sessions";
        var response = send("write", RestClient.Call.DEFAULT, () -> uploadRequest(address)
                .header("Content-Type", "application/json").POST(Json.body(body)));
        JsonNode taken = existing == null ? nameInUse(response, parent, name) : null;
        if (taken != null) throw new NameInUse(taken);
        JsonNode session = success(response);
        JsonNode endpoints = session.path("session_endpoints");
        URI parts = sessionUrl(endpoints, "upload_part");
        URI commit = sessionUrl(endpoints, "commit");
        URI abort = sessionUrl(endpoints, "abort");
        try {
            URI listParts = sessionUrl(endpoints, "list_parts");
            long partSize = session.path("part_size").asLong();
            if (partSize < 1 || partSize > MAX_PART_SIZE) {
                throw new StorageException(Reason.OTHER, "Box asked for an unsupported part size");
            }
            var uploaded = Json.object();
            var list = uploaded.putArray("parts");
            for (long offset = 0; offset < length; offset += partSize) {
                byte[] chunk = Chunks.read(staged, offset, (int) Math.min(partSize, length - offset));
                list.add(uploadPart(parts, listParts, chunk, offset, length));
            }
            return commit(full, commit, uploaded, length, sha1, existing, parent);
        } catch (IOException | RuntimeException | NameInUse failure) {
            abort(abort, failure);
            throw failure;
        }
    }

    /**
     * An address Box gave for an upload session. Requests to it carry the credentials, so it must be a Box host, or
     * the configured endpoint, and one the host allows.
     */
    private URI sessionUrl(JsonNode endpoints, String name) throws IOException {
        URI url;
        try {
            url = URI.create(String.valueOf(Json.text(endpoints, name)));
        } catch (IllegalArgumentException invalid) {
            throw new StorageException(Reason.OTHER, "Box sent an invalid upload address");
        }
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        boolean trusted = url.getScheme() != null && !host.isEmpty() && url.getRawUserInfo() == null
                && (HttpUrls.sameOrigin(url, uploads) || !customEndpoint && url.getScheme().equalsIgnoreCase("https")
                && url.getPort() == -1 && (host.endsWith(".box.com") || host.endsWith(".boxcloud.com")));
        if (!trusted) throw new StorageException(Reason.OTHER, "Box sent an upload address on an unexpected host");
        context.checkHost(host);
        return url;
    }

    private JsonNode uploadPart(URI address, URI listParts, byte[] chunk, long offset, long total) throws IOException {
        byte[] sha1 = sha1().digest(chunk);
        String range = "bytes " + offset + "-" + (offset + chunk.length - 1) + "/" + total;
        var response = send("write", RestClient.Call.DEFAULT, () -> HttpRequest.newBuilder(address)
                .header("Content-Type", "application/octet-stream").header("Digest", digest(sha1))
                .header("Content-Range", range).PUT(BodyPublishers.ofByteArray(chunk)));
        String id;
        if (response.statusCode() == 409) {
            // Parts cannot be sent twice, so a retry after a lost response is refused although the part is there.
            id = storedPart(listParts, offset, chunk.length, sha1);
            if (id == null) throw failure(response);
        } else {
            id = Json.text(success(response).path("part"), "part_id");
        }
        return Json.object().put("part_id", id).put("offset", offset).put("size", chunk.length)
                .put("sha1", HexFormat.of().formatHex(sha1));
    }

    private String storedPart(URI listParts, long offset, int size, byte[] sha1) throws IOException {
        String expected = HexFormat.of().formatHex(sha1);
        int seen = 0;
        while (true) {
            URI page = URI.create(listParts + "?limit=" + PAGE_SIZE + "&offset=" + seen);
            JsonNode entries = success(send("write", RestClient.Call.DEFAULT, () -> HttpRequest.newBuilder(page))).path("entries");
            if (entries.isEmpty()) return null;
            for (JsonNode part : entries) {
                if (part.path("offset").asLong(-1) == offset && part.path("size").asLong(-1) == size
                        && expected.equalsIgnoreCase(Json.text(part, "sha1"))) return Json.text(part, "part_id");
            }
            seen += entries.size();
        }
    }

    private JsonNode commit(String full, URI address, JsonNode parts, long length, byte[] sha1, String existing, String parent)
            throws IOException, NameInUse {
        long deadline = System.nanoTime() + processingTimeout.toNanos();
        while (true) {
            var outcome = settle(full, length, sha1, () -> HttpRequest.newBuilder(address)
                    .header("Content-Type", "application/json").header("Digest", digest(sha1)).POST(Json.body(parts)));
            if (outcome.stored() != null) return outcome.stored();
            if (outcome.response().statusCode() != 202) {
                return storedFile(outcome.response(), existing, parent, RemotePaths.name(full));
            }
            waitForProcessing(outcome.response(), deadline, "assemble the upload");
        }
    }

    /** Discards a failed session. If that fails too, Box discards it when it expires; it never becomes a file. */
    private void abort(URI address, Exception failure) {
        try {
            var response = send("abort", RestClient.Call.DEFAULT, () -> HttpRequest.newBuilder(address).DELETE());
            if (response.statusCode() != 404 && response.statusCode() != 410) success(response);
        } catch (IOException | RuntimeException abortFailure) {
            failure.addSuppressed(abortFailure);
        }
    }

    private static boolean matches(JsonNode item, long length, byte[] sha1) {
        return isFile(item) && item.path("size").asLong(-1) == length
                && HexFormat.of().formatHex(sha1).equalsIgnoreCase(Json.text(item, "sha1"));
    }

    /** Removes a new file with the wrong content, or puts the previous version of a replaced one back. */
    private void undo(String id, JsonNode replaced) throws IOException {
        if (id == null) return;
        String version = replaced == null ? null : Json.text(replaced.path("file_version"), "id");
        if (replaced == null) {
            remove(id);
        } else if (version != null) {
            success(send("write", RestClient.Call.NOT_IDEMPOTENT, () -> request("/files/" + UrlPaths.encode(id) + "/versions/current")
                    .header("Content-Type", "application/json")
                    .POST(Json.body(Json.object().put("type", "file_version").put("id", version)))));
        }
    }

    @Override
    public void delete(String path) throws IOException {
        String full = full(RemotePaths.safe(path));
        Optional<JsonNode> item = find(full);
        if (item.isEmpty()) return;
        if (!isFile(item.get())) throw new StorageException(Reason.UNSUPPORTED, "Only files can be deleted");
        remove(Json.text(item.get(), "id"));
        known.remove(full);
    }

    private void remove(String id) throws IOException {
        var response = send("delete", RestClient.Call.DEFAULT, () -> request("/files/" + UrlPaths.encode(id)).DELETE());
        if (response.statusCode() != 404) success(response);
    }

    private static String digest(byte[] sha1) {
        return "sha=" + Base64.getEncoder().encodeToString(sha1);
    }

    private static MessageDigest sha1() {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
