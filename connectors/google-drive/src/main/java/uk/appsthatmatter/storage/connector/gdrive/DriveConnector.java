package uk.appsthatmatter.storage.connector.gdrive;

import com.fasterxml.jackson.databind.JsonNode;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.FileAttributes;
import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;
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
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * One folder or shared drive. Drive addresses files by ID and allows several items with the same name in a
 * folder, so the connector resolves paths one folder at a time: when names repeat, the oldest folder is used, and
 * a path that names several files is refused as a conflict rather than guessed. Google Docs, Sheets and other
 * native files have no bytes to transfer and are skipped; shortcuts are reported as links.
 *
 * <p>Uploads are staged while their MD5 is computed, sent through a resumable session that only creates the file,
 * or a new revision of it, once every byte has arrived, and then checked against the MD5 Drive reports.
 */
final class DriveConnector implements Connector {
    static final int CHUNK_GRANULARITY = 256 * 1024;
    static final int DEFAULT_CHUNK_SIZE = 32 * CHUNK_GRANULARITY;
    static final String FOLDER = "application/vnd.google-apps.folder";
    static final String SHORTCUT = "application/vnd.google-apps.shortcut";
    private static final String NATIVE = "application/vnd.google-apps.";
    private static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;
    private static final String FIELDS = "id,name,mimeType,size,modifiedTime,createdTime,md5Checksum,sha256Checksum,"
            + "shortcutDetails/targetId,owners/emailAddress,lastModifyingUser/emailAddress";
    private static final Set<String> RATE_LIMITS = Set.of("userRateLimitExceeded", "rateLimitExceeded",
            "sharingRateLimitExceeded", "backendError");

    private record CachedFolder(String id, long expiresAt) {}

    private final ConnectionConfig config;
    private final URI endpoint;
    private final String files;
    private final String rootId;
    private final String prefix;
    private final boolean sharedDrive;
    private final boolean trash;
    private final AccessRole access;
    private final ConnectorContext context;
    private final int chunkSize;
    private final long folderTtlNanos;
    private final RestClient client;
    private final Map<String, CachedFolder> folders = new ConcurrentHashMap<>();
    private final Object folderCreation = new Object();

    DriveConnector(ConnectionConfig config, URI endpoint, RestClient.Auth auth, ConnectorContext context) throws IOException {
        this.config = config;
        this.endpoint = endpoint;
        this.files = endpoint + "/drive/v3/files";
        this.rootId = config.location();
        String configured = config.string("prefix");
        this.prefix = configured == null ? "" : RemotePaths.safe(StoragePaths.trimSlashes(configured));
        this.sharedDrive = GoogleDriveConnectorProvider.SHARED_DRIVE.equals(config.preset());
        this.trash = config.bool("trash", true);
        this.access = config.access();
        this.context = context;
        this.chunkSize = context.settings().integer("chunk-size", DEFAULT_CHUNK_SIZE);
        if (chunkSize < CHUNK_GRANULARITY || chunkSize % CHUNK_GRANULARITY != 0) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "chunk-size must be a positive multiple of 256 KiB");
        }
        this.folderTtlNanos = context.settings().duration("folder-cache-ttl", Duration.ofSeconds(60)).toNanos();
        this.client = new RestClient("Google Drive", auth, context, DriveConnector::reason,
                body -> RATE_LIMITS.contains(reason(body)));
    }

    private static String reason(JsonNode body) {
        JsonNode error = body.path("error");
        String reason = Json.text(error.path("errors").path(0), "reason");
        return reason != null ? reason : Json.text(error, "status");
    }

    // ---- Requests

    private static HttpRequest.Builder get(String url) {
        return HttpRequest.newBuilder(URI.create(url)).header("Accept", "application/json");
    }

    private String drives() {
        return "supportsAllDrives=true";
    }

    private String listing() {
        return drives() + "&includeItemsFromAllDrives=true"
                + (sharedDrive ? "&corpora=drive&driveId=" + UrlPaths.encode(rootId) : "");
    }

    private static String quote(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    /** Every item in a folder matching an optional extra condition, oldest first. */
    private List<JsonNode> children(String folderId, String condition, int pageSize) throws IOException {
        String query = quote(folderId) + " in parents and trashed = false" + (condition == null ? "" : " and " + condition);
        var items = new ArrayList<JsonNode>();
        String token = null;
        do {
            String url = files + "?" + listing() + "&q=" + UrlPaths.encode(query) + "&orderBy=createdTime&pageSize="
                    + pageSize + "&fields=" + UrlPaths.encode("nextPageToken,files(" + FIELDS + ")")
                    + (token == null ? "" : "&pageToken=" + UrlPaths.encode(token));
            JsonNode page = client.json("list", () -> get(url));
            page.path("files").forEach(items::add);
            token = Json.text(page, "nextPageToken");
        } while (token != null && pageSize > 1);
        return items;
    }

    private List<JsonNode> named(String folderId, String name) throws IOException {
        return children(folderId, "name = " + quote(name), 100);
    }

    /** The ID of a folder below the location, or {@code null} when it does not exist and {@code create} is off. */
    private String folderId(String path, boolean create) throws IOException {
        if (path.isEmpty()) return rootId;
        CachedFolder cached = folders.get(path);
        if (cached != null && cached.expiresAt() - System.nanoTime() > 0) return cached.id();
        String parent = folderId(RemotePaths.parent(path), create);
        if (parent == null) return null;
        String name = RemotePaths.name(path);
        String id = firstFolder(parent, name);
        if (id == null && create) {
            // One creator at a time, so this connector never makes duplicate folders itself.
            synchronized (folderCreation) {
                id = firstFolder(parent, name);
                if (id == null) {
                    var body = Json.object().put("name", name).put("mimeType", FOLDER);
                    body.putArray("parents").add(parent);
                    id = Json.text(client.json("createFolder", RestClient.Call.NOT_IDEMPOTENT,
                            () -> HttpRequest.newBuilder(URI.create(files + "?" + drives() + "&fields=id"))
                                    .header("Content-Type", "application/json").POST(Json.body(body))), "id");
                }
            }
        }
        if (id != null) folders.put(path, new CachedFolder(id, System.nanoTime() + folderTtlNanos));
        return id;
    }

    private String firstFolder(String parent, String name) throws IOException {
        for (JsonNode item : named(parent, name)) {
            if (FOLDER.equals(Json.text(item, "mimeType"))) return Json.text(item, "id");
        }
        return null;
    }

    private String full(String path) { return RemotePaths.join(prefix, path); }

    /** The item at a path, without native Google files; a folder wins over files with the same name. */
    private Optional<JsonNode> find(String path) throws IOException {
        String full = full(path);
        if (full.isEmpty()) return Optional.of(Json.object().put("id", rootId).put("mimeType", FOLDER));
        String parent = folderId(RemotePaths.parent(full), false);
        if (parent == null) return Optional.empty();
        var matches = named(parent, RemotePaths.name(full)).stream().filter(DriveConnector::transferable).toList();
        if (matches.isEmpty()) return Optional.empty();
        var folder = matches.stream().filter(item -> FOLDER.equals(Json.text(item, "mimeType"))).findFirst();
        if (folder.isPresent()) return folder;
        if (matches.size() > 1) {
            throw new StorageException(Reason.CONFLICT, "Google Drive has several files named " + RemotePaths.name(full));
        }
        return Optional.of(matches.getFirst());
    }

    private Optional<JsonNode> file(String path) throws IOException {
        return find(path).filter(item -> !FOLDER.equals(Json.text(item, "mimeType")));
    }

    private static boolean transferable(JsonNode item) {
        String type = Json.text(item, "mimeType");
        return type == null || !type.startsWith(NATIVE) || type.equals(FOLDER) || type.equals(SHORTCUT);
    }

    private static ScannedFileInfo info(String path, JsonNode item) {
        String type = Json.text(item, "mimeType");
        if (FOLDER.equals(type)) {
            return new ScannedFileInfo(path, 0, Json.instant(item, "modifiedTime"), null, null, EntryType.DIRECTORY, null);
        }
        if (SHORTCUT.equals(type)) {
            return new ScannedFileInfo(path, 0, Json.instant(item, "modifiedTime"), null, null, EntryType.SYMLINK,
                    "gdrive:" + Json.text(item.path("shortcutDetails"), "targetId"));
        }
        return new ScannedFileInfo(path, item.path("size").asLong(), Json.instant(item, "modifiedTime"), null, null,
                EntryType.FILE, null);
    }

    // ---- Connector

    @Override
    public StorageLocation location() {
        String owner = rootId.equals("root") ? "root@" + java.util.Objects.requireNonNullElse(config.string("subject"), "") : rootId;
        return new StorageLocation("gdrive:" + HttpUrls.origin(endpoint) + "/" + owner, prefix, false);
    }

    @Override
    public void checkConnectivity() throws IOException {
        var root = client.json("checkConnectivity", () -> get(files + "/" + UrlPaths.encode(rootId) + "?" + drives()
                + "&fields=id,mimeType"));
        if (!FOLDER.equals(Json.text(root, "mimeType"))) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "The location is not a Google Drive folder");
        }
    }

    @Override
    public void testAccess() throws IOException {
        checkConnectivity();
        if (access.reads()) {
            String folder = folderId(prefix, false);
            if (folder == null && !access.writes()) throw new StorageException(Reason.NOT_FOUND, "The folder does not exist");
            if (folder != null) {
                for (JsonNode child : children(folder, "mimeType != " + quote(FOLDER), 1)) {
                    if (transferable(child) && !SHORTCUT.equals(Json.text(child, "mimeType"))
                            && child.path("size").asLong() > 0) {
                        try (InputStream in = download(Json.text(child, "id"))) {
                            in.read();
                        }
                    }
                }
            }
        }
        if (access.writes()) {
            String probe = StoragePaths.STAGING_PREFIX + UUID.randomUUID();
            write(probe, new ByteArrayInputStream(new byte[]{42}), 1, WriteOptions.DEFAULT);
            try (InputStream in = openRead(probe, 1)) {
                if (in.read() != 42) throw new StorageException(Reason.OTHER, "Google Drive probe readback failed");
            } finally {
                delete(probe);
            }
        }
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        String safe = RemotePaths.safe(path);
        if (full(safe).isEmpty()) {
            return Optional.of(new ScannedFileInfo(safe, 0, null, null, null, EntryType.DIRECTORY, null));
        }
        return find(safe).map(item -> info(safe, item));
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        String start = RemotePaths.safe(subPath);
        String startFolder;
        if (full(start).isEmpty()) {
            startFolder = rootId;
        } else {
            Optional<JsonNode> item = find(start);
            if (item.isEmpty()) return;
            if (!FOLDER.equals(Json.text(item.get(), "mimeType"))) {
                if (!RemotePaths.isStaging(start)) visitor.accept(info(start, item.get()));
                return;
            }
            if (!start.isEmpty()) visitor.accept(info(start, item.get()));
            startFolder = Json.text(item.get(), "id");
        }
        var pending = new ArrayDeque<String[]>();
        pending.add(new String[]{start, startFolder});
        while (!pending.isEmpty()) {
            String[] folder = pending.poll();
            for (JsonNode child : children(folder[1], null, 1000)) {
                String childPath = RemotePaths.join(folder[0], Json.text(child, "name"));
                if (!transferable(child) || RemotePaths.isStaging(childPath)) continue;
                visitor.accept(info(childPath, child));
                if (FOLDER.equals(Json.text(child, "mimeType"))) pending.add(new String[]{childPath, Json.text(child, "id")});
            }
        }
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        JsonNode item = find(RemotePaths.safe(path))
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        return new FileAttributes(Json.text(item.path("owners").path(0), "emailAddress"), Json.instant(item, "createdTime"),
                null, null, null, Json.text(item.path("lastModifyingUser"), "emailAddress"), null);
    }

    @Override
    public List<ProviderChecksum> providerChecksums(String path) throws IOException {
        JsonNode item = file(RemotePaths.safe(path))
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        var checksums = new ArrayList<ProviderChecksum>();
        String md5 = Json.text(item, "md5Checksum");
        if (md5 != null) checksums.add(new ProviderChecksum(ProviderChecksum.MD5, md5));
        String sha256 = Json.text(item, "sha256Checksum");
        if (sha256 != null) checksums.add(new ProviderChecksum(ProviderChecksum.SHA256, sha256));
        return checksums;
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        JsonNode item = file(RemotePaths.safe(path))
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        if (SHORTCUT.equals(Json.text(item, "mimeType"))) {
            throw new StorageException(Reason.UNSUPPORTED, "Shortcuts have no content to read");
        }
        return download(Json.text(item, "id"));
    }

    private InputStream download(String id) throws IOException {
        String url = files + "/" + UrlPaths.encode(id) + "?alt=media&" + drives();
        var response = client.send("openRead", () -> get(url), BodyHandlers.ofInputStream());
        client.requireSuccess(response);
        return response.body();
    }

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        String full = full(RemotePaths.safe(path));
        if (full.isEmpty() || full.equals(prefix)) throw new StorageException(Reason.INVALID_CONFIGURATION, "Enter a file path");
        try (var staged = StagedData.stage(data, length, MEMORY_FILE_LIMIT, context.stagingDirectory(),
                List.of(ProviderChecksum.MD5))) {
            String expected = HexFormat.of().formatHex(staged.digest(ProviderChecksum.MD5));
            String name = RemotePaths.name(full);
            String parent;
            List<JsonNode> existing;
            try {
                parent = folderId(RemotePaths.parent(full), true);
                existing = named(parent, name);
            } catch (StorageException failure) {
                // A cached folder may have been removed by someone else; look it up again once.
                if (failure.reason() != Reason.NOT_FOUND) throw failure;
                folders.clear();
                parent = folderId(RemotePaths.parent(full), true);
                existing = named(parent, name);
            }
            // Only plain files are replaced; folders, shortcuts and native Google files with the name are left alone.
            var plain = existing.stream().filter(item -> !Json.text(item, "mimeType").startsWith(NATIVE)).toList();
            if (plain.size() > 1) throw new StorageException(Reason.CONFLICT, "Google Drive has several files named " + name);
            if (existing.stream().anyMatch(item -> FOLDER.equals(Json.text(item, "mimeType")))) {
                throw new StorageException(Reason.CONFLICT, "A folder named " + name + " is in the way");
            }
            String replacing = plain.isEmpty() ? null : Json.text(plain.getFirst(), "id");
            URI session = startSession(replacing, name, parent, length);
            JsonNode uploaded = upload(session, staged);
            if (uploaded.path("size").asLong(-1) != length || !expected.equals(Json.text(uploaded, "md5Checksum"))) {
                if (replacing == null) remove(Json.text(uploaded, "id"));
                throw new StorageException(Reason.OTHER, "Google Drive stored different content than was sent");
            }
        }
    }

    private URI startSession(String replacing, String name, String parent, long length) throws IOException {
        String query = "?uploadType=resumable&" + drives() + "&fields=id,size,md5Checksum";
        var metadata = Json.object();
        if (replacing == null) {
            metadata.put("name", name).putArray("parents").add(parent);
        }
        String url = endpoint + "/upload/drive/v3/files" + (replacing == null ? "" : "/" + UrlPaths.encode(replacing)) + query;
        var response = client.send("write", RestClient.Call.NOT_IDEMPOTENT, () -> HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("X-Upload-Content-Type", "application/octet-stream")
                .header("X-Upload-Content-Length", Long.toString(length))
                .method(replacing == null ? "POST" : "PATCH", Json.body(metadata)), BodyHandlers.ofByteArray());
        client.requireSuccess(response);
        URI session = client.location(response);
        // The session URL carries the upload's authority; it must stay on the API host.
        if (!HttpUrls.sameOrigin(session, endpoint)) {
            throw new StorageException(Reason.OTHER, "Google Drive returned an upload session on another host");
        }
        return session;
    }

    private JsonNode upload(URI session, StagedData staged) throws IOException {
        long total = staged.length();
        long offset = 0;
        do {
            int count = (int) Math.min(chunkSize, total - offset);
            byte[] chunk = Chunks.read(staged, offset, count);
            String range = total == 0 ? "bytes */0" : "bytes " + offset + "-" + (offset + count - 1) + "/" + total;
            var response = client.send("write", () -> HttpRequest.newBuilder(session).header("Content-Range", range)
                    .PUT(BodyPublishers.ofByteArray(chunk)), BodyHandlers.ofByteArray());
            offset += count;
            if (response.statusCode() == 200 || response.statusCode() == 201) {
                if (offset != total) throw new StorageException(Reason.OTHER, "Google Drive ended the upload early");
                return Json.parse(response.body(), client.service());
            }
            if (response.statusCode() != 308) throw client.failure(response);
        } while (offset < total);
        throw new StorageException(Reason.OTHER, "Google Drive did not complete the upload");
    }

    @Override
    public void delete(String path) throws IOException {
        Optional<JsonNode> item = find(RemotePaths.safe(path));
        if (item.isEmpty()) return;
        if (FOLDER.equals(Json.text(item.get(), "mimeType"))) {
            throw new StorageException(Reason.UNSUPPORTED, "Only files can be deleted");
        }
        remove(Json.text(item.get(), "id"));
    }

    private void remove(String id) throws IOException {
        String url = files + "/" + UrlPaths.encode(id) + "?" + drives();
        var response = trash
                ? client.send("delete", () -> HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                        .method("PATCH", Json.body(Json.object().put("trashed", true))), BodyHandlers.ofByteArray())
                : client.send("delete", () -> HttpRequest.newBuilder(URI.create(url)).DELETE(), BodyHandlers.ofByteArray());
        if (response.statusCode() != 404) client.requireSuccess(response);
    }
}
