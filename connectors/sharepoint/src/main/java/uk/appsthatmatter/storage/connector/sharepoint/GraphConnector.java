package uk.appsthatmatter.storage.connector.sharepoint;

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
import uk.appsthatmatter.storage.connector.api.storage.StorageCapacity;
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
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One document library or OneDrive, optionally limited to a folder, through Microsoft Graph. Items are addressed
 * by path. Uploads are staged first, so short and long sources are refused before anything is sent; files up to
 * {@value #SIMPLE_UPLOAD_LIMIT} bytes are uploaded in one request and larger ones through an upload session, which
 * only creates or replaces the file once every byte has arrived. Every upload is checked against the QuickXorHash
 * that SharePoint computes.
 */
final class GraphConnector implements Connector {
    static final int SIMPLE_UPLOAD_LIMIT = 4 * 1024 * 1024;
    static final int CHUNK_GRANULARITY = 320 * 1024;
    static final int DEFAULT_CHUNK_SIZE = 32 * CHUNK_GRANULARITY;
    private static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;
    private static final String ITEM_FIELDS = "id,name,size,lastModifiedDateTime,createdDateTime,file,folder,"
            + "createdBy,lastModifiedBy";

    private final ConnectionConfig config;
    private final boolean oneDrive;
    private final URI graph;
    private final String api;
    private final String prefix;
    private final AccessRole access;
    private final ConnectorContext context;
    private final int chunkSize;
    private final RestClient client;
    private volatile String driveId;

    GraphConnector(ConnectionConfig config, URI graph, RestClient.Auth auth, ConnectorContext context) throws IOException {
        this.config = config;
        this.oneDrive = SharePointConnectorProvider.ONEDRIVE.equals(config.preset());
        this.graph = graph;
        this.api = graph + "/v1.0";
        String configured = config.string("prefix");
        this.prefix = configured == null ? "" : RemotePaths.safe(StoragePaths.trimSlashes(configured));
        this.access = config.access();
        this.context = context;
        this.chunkSize = context.settings().integer("chunk-size", DEFAULT_CHUNK_SIZE);
        if (chunkSize < CHUNK_GRANULARITY || chunkSize % CHUNK_GRANULARITY != 0 || chunkSize > 60 * 1024 * 1024) {
            throw new StorageException(Reason.INVALID_CONFIGURATION,
                    "chunk-size must be a multiple of 320 KiB, at most 60 MiB");
        }
        this.client = new RestClient("Microsoft Graph", auth, context,
                body -> Json.text(body.get("error"), "code"));
    }

    // ---- Addressing

    private HttpRequest.Builder get(String url) {
        return HttpRequest.newBuilder(URI.create(url)).header("Accept", "application/json");
    }

    /** The drive, resolved on first use from the site and library, or the user. */
    private String drive() throws IOException {
        String id = driveId;
        if (id != null) return id;
        synchronized (this) {
            if (driveId != null) return driveId;
            JsonNode drive;
            if (oneDrive) {
                drive = client.json("resolveDrive", () -> get(api + "/users/" + UrlPaths.encode(config.location())
                        + "/drive?$select=id"));
            } else {
                URI site = URI.create(config.location());
                String sitePath = site.getRawPath() == null ? "" : StoragePaths.trimSlashes(site.getRawPath());
                String siteUrl = api + "/sites/" + site.getHost() + (sitePath.isEmpty() ? "" : ":/" + sitePath + ":");
                String siteId = Json.text(client.json("resolveSite", () -> get(siteUrl + "?$select=id")), "id");
                String library = config.string("library");
                if (library == null) {
                    drive = client.json("resolveDrive", () -> get(api + "/sites/" + siteId + "/drive?$select=id"));
                } else {
                    drive = null;
                    String next = api + "/sites/" + siteId + "/drives?$select=id,name";
                    while (next != null && drive == null) {
                        String page = next;
                        JsonNode drives = client.json("resolveDrive", () -> get(page));
                        for (JsonNode candidate : drives.path("value")) {
                            if (library.equalsIgnoreCase(Json.text(candidate, "name"))) drive = candidate;
                        }
                        next = nextLink(drives);
                    }
                    if (drive == null) throw new StorageException(Reason.NOT_FOUND, "Document library not found");
                }
            }
            driveId = Json.text(drive, "id");
            if (driveId == null) throw new StorageException(Reason.OTHER, "Microsoft Graph did not return a drive id");
            return driveId;
        }
    }

    private String full(String path) { return RemotePaths.join(prefix, path); }

    /** The item URL for a path relative to the connection, with an optional action such as {@code /children}. */
    private String item(String path, String action) throws IOException {
        String drive = api + "/drives/" + drive();
        String full = full(path);
        if (full.isEmpty()) return drive + "/root" + action;
        return drive + "/root:/" + UrlPaths.encodePath(full) + (action.isEmpty() ? "" : ":" + action);
    }

    private String nextLink(JsonNode page) throws StorageException {
        String next = Json.text(page, "@odata.nextLink");
        if (next == null) return null;
        // Paging links come from Graph; never follow one to another host with our token.
        if (!HttpUrls.sameOrigin(URI.create(next), graph)) {
            throw new StorageException(Reason.OTHER, "Microsoft Graph returned a paging link to another host");
        }
        return next;
    }

    // ---- Connector

    @Override
    public StorageLocation location() {
        String target = oneDrive ? "user/" + config.location().toLowerCase(Locale.ROOT)
                : siteKey() + "/" + Optional.ofNullable(config.string("library")).orElse("").toLowerCase(Locale.ROOT);
        return new StorageLocation("m365:" + graph.getHost().toLowerCase(Locale.ROOT) + "/" + target, prefix, false);
    }

    private String siteKey() {
        URI site = URI.create(config.location());
        return "site/" + site.getHost().toLowerCase(Locale.ROOT)
                + StoragePaths.trimTrailingSlashes(site.getPath() == null ? "" : site.getPath()).toLowerCase(Locale.ROOT);
    }

    @Override
    public void checkConnectivity() throws IOException {
        drive();
    }

    @Override
    public void testAccess() throws IOException {
        if (access.reads()) {
            Optional<JsonNode> root = find("");
            // A connection that writes creates its folder on the first write.
            if (root.isEmpty() && !access.writes()) throw new StorageException(Reason.NOT_FOUND, "The folder does not exist");
            if (root.isPresent()) {
                String url = item("", "/children") + "?$top=1&$select=" + ITEM_FIELDS;
                for (JsonNode child : client.json("testAccess", () -> get(url)).path("value")) {
                    if (child.has("file") && child.path("size").asLong() > 0) {
                        try (InputStream in = openRead(Json.text(child, "name"), -1)) {
                            in.read();
                        }
                    }
                }
            }
        }
        if (access.writes()) {
            String probe = StoragePaths.STAGING_PREFIX + UUID.randomUUID();
            write(probe, new ByteArrayInputStream(new byte[]{42}), 1, WriteOptions.DEFAULT);
            try {
                try (InputStream in = openRead(probe, 1)) {
                    if (in.read() != 42) throw new StorageException(Reason.OTHER, "SharePoint probe readback failed");
                }
            } finally {
                delete(probe);
            }
        }
    }

    @Override
    public Optional<StorageCapacity> capacity() throws IOException {
        String drive = drive();
        var quota = client.json("capacity", () -> get(api + "/drives/" + drive + "?$select=quota")).path("quota");
        if (!quota.has("total")) return Optional.empty();
        long total = quota.path("total").asLong();
        long used = quota.path("used").asLong();
        long remaining = quota.has("remaining") ? quota.path("remaining").asLong() : Math.max(0, total - used);
        return Optional.of(new StorageCapacity(total, used, Math.max(0, remaining)));
    }

    private Optional<JsonNode> find(String path) throws IOException {
        String url = item(path, "") + "?$select=" + ITEM_FIELDS;
        var response = client.send("stat", () -> get(url), BodyHandlers.ofByteArray());
        if (response.statusCode() == 404) return Optional.empty();
        client.requireSuccess(response);
        return Optional.of(Json.parse(response.body(), client.service()));
    }

    private static ScannedFileInfo info(String path, JsonNode item) {
        boolean folder = item.has("folder");
        return new ScannedFileInfo(path, folder ? 0 : item.path("size").asLong(),
                Json.instant(item, "lastModifiedDateTime"), null, null,
                folder ? EntryType.DIRECTORY : EntryType.FILE, null);
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        String safe = RemotePaths.safe(path);
        return find(safe).filter(item -> item.has("file") || item.has("folder")).map(item -> info(safe, item));
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        String start = RemotePaths.safe(subPath);
        Optional<JsonNode> root = find(start);
        if (root.isEmpty()) return;
        if (root.get().has("file")) {
            if (!RemotePaths.isStaging(start)) visitor.accept(info(start, root.get()));
            return;
        }
        if (!root.get().has("folder")) return;
        if (!start.isEmpty()) visitor.accept(info(start, root.get()));
        var folders = new ArrayDeque<String>();
        folders.add(start);
        while (!folders.isEmpty()) {
            String folder = folders.poll();
            String next = item(folder, "/children") + "?$top=999&$select=" + ITEM_FIELDS;
            while (next != null) {
                String page = next;
                var response = client.send("visitFiles", () -> get(page), BodyHandlers.ofByteArray());
                // A folder removed during the scan has no children.
                if (response.statusCode() == 404) break;
                client.requireSuccess(response);
                JsonNode children = Json.parse(response.body(), client.service());
                for (JsonNode child : children.path("value")) {
                    String childPath = RemotePaths.join(folder, Json.text(child, "name"));
                    if (RemotePaths.isStaging(childPath)) continue;
                    // Items that are neither, such as OneNote notebooks (packages), are not files.
                    if (child.has("folder")) {
                        visitor.accept(info(childPath, child));
                        folders.add(childPath);
                    } else if (child.has("file")) {
                        visitor.accept(info(childPath, child));
                    }
                }
                next = nextLink(children);
            }
        }
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        JsonNode item = find(RemotePaths.safe(path))
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        String createdBy = person(item.path("createdBy"));
        return new FileAttributes(createdBy, Json.instant(item, "createdDateTime"), null, null, createdBy,
                person(item.path("lastModifiedBy")), null);
    }

    private static String person(JsonNode identitySet) {
        JsonNode user = identitySet.path("user");
        String email = Json.text(user, "email");
        return email != null ? email : Json.text(user, "displayName");
    }

    @Override
    public List<ProviderChecksum> providerChecksums(String path) throws IOException {
        JsonNode item = find(RemotePaths.safe(path))
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        // Business drives keep only QuickXorHash, which has no ProviderChecksum algorithm; some keep SHA-256 too.
        String sha256 = Json.text(item.path("file").path("hashes"), "sha256Hash");
        return sha256 == null ? List.of() : List.of(new ProviderChecksum(ProviderChecksum.SHA256, sha256));
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        String url = item(RemotePaths.safe(path), "/content");
        var response = client.send("openRead", () -> get(url), BodyHandlers.ofInputStream());
        int status = response.statusCode();
        if (status == 200) return response.body();
        RestClient.discard(response);
        if (status != 302 && status != 301 && status != 303 && status != 307) {
            if (status == 404) throw new StorageException(Reason.NOT_FOUND, "File not found");
            throw client.failure(response);
        }
        // The download URL is pre-authenticated and short-lived; Graph's token must not be sent to it.
        URI download = client.location(response);
        if (!"https".equalsIgnoreCase(download.getScheme()) && !HttpUrls.sameOrigin(download, graph)) {
            throw new StorageException(Reason.OTHER, "Microsoft Graph returned an insecure download URL");
        }
        var content = client.send("openRead", RestClient.Call.UNAUTHENTICATED,
                () -> HttpRequest.newBuilder(download), BodyHandlers.ofInputStream());
        client.requireSuccess(content);
        return content.body();
    }

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        String safe = RemotePaths.safe(path);
        if (safe.isEmpty()) throw new StorageException(Reason.INVALID_CONFIGURATION, "Enter a file path");
        var hashing = new QuickXorHash.Tracking(data);
        try (var staged = StagedData.stage(hashing, length, MEMORY_FILE_LIMIT, context.stagingDirectory(), List.of())) {
            String expected = hashing.hash.base64();
            JsonNode item = length <= SIMPLE_UPLOAD_LIMIT ? simpleUpload(safe, staged) : sessionUpload(safe, staged);
            String actual = Json.text(item.path("file").path("hashes"), "quickXorHash");
            long size = item.path("size").asLong(-1);
            if (size != length || actual != null && !actual.equals(expected)) {
                String id = Json.text(item, "id");
                if (id != null) {
                    client.send("write", () -> HttpRequest.newBuilder(URI.create(api + "/drives/" + driveId + "/items/"
                            + UrlPaths.encode(id))).DELETE(), BodyHandlers.discarding());
                }
                throw new StorageException(Reason.OTHER, "SharePoint stored different content than was sent");
            }
        }
    }

    private JsonNode simpleUpload(String path, StagedData staged) throws IOException {
        String url = item(path, "/content") + "?@microsoft.graph.conflictBehavior=replace";
        return client.json("write", () -> HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/octet-stream")
                .PUT(staged.inMemory() ? BodyPublishers.ofByteArray(staged.bytes()) : BodyPublishers.ofFile(staged.file())));
    }

    private JsonNode sessionUpload(String path, StagedData staged) throws IOException {
        var request = Json.object();
        request.putObject("item").put("@microsoft.graph.conflictBehavior", "replace");
        String url = item(path, "/createUploadSession");
        JsonNode session = client.json("write", () -> HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json").POST(Json.body(request)));
        URI upload = URI.create(require(Json.text(session, "uploadUrl"), "an upload URL"));
        if (!"https".equalsIgnoreCase(upload.getScheme()) && !HttpUrls.sameOrigin(upload, graph)) {
            throw new StorageException(Reason.OTHER, "Microsoft Graph returned an insecure upload URL");
        }
        try {
            long total = staged.length();
            for (long offset = 0; ; ) {
                int count = (int) Math.min(chunkSize, total - offset);
                byte[] chunk = Chunks.read(staged, offset, count);
                String range = "bytes " + offset + "-" + (offset + count - 1) + "/" + total;
                // Upload URLs are pre-authenticated; sending the Graph token to them is refused.
                var response = client.send("write", RestClient.Call.UNAUTHENTICATED,
                        () -> HttpRequest.newBuilder(upload).header("Content-Range", range)
                                .PUT(BodyPublishers.ofByteArray(chunk)), BodyHandlers.ofByteArray());
                client.requireSuccess(response);
                offset += count;
                if (response.statusCode() == 200 || response.statusCode() == 201) {
                    if (offset != total) throw new StorageException(Reason.OTHER, "SharePoint ended the upload early");
                    return Json.parse(response.body(), client.service());
                }
                if (offset >= total) throw new StorageException(Reason.OTHER, "SharePoint did not complete the upload");
            }
        } catch (IOException | RuntimeException failure) {
            try {
                client.send("write", RestClient.Call.UNAUTHENTICATED, () -> HttpRequest.newBuilder(upload).DELETE(),
                        BodyHandlers.discarding());
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    @Override
    public void delete(String path) throws IOException {
        String safe = RemotePaths.safe(path);
        Optional<JsonNode> item = find(safe);
        if (item.isEmpty()) return;
        if (!item.get().has("file")) throw new StorageException(Reason.UNSUPPORTED, "Only files can be deleted");
        String id = Json.text(item.get(), "id");
        var response = client.send("delete", () -> HttpRequest.newBuilder(URI.create(api + "/drives/" + drive()
                + "/items/" + UrlPaths.encode(id))).DELETE(), BodyHandlers.ofByteArray());
        if (response.statusCode() != 404) client.requireSuccess(response);
    }

    private static String require(String value, String what) throws StorageException {
        if (value == null) throw new StorageException(Reason.OTHER, "Microsoft Graph did not return " + what);
        return value;
    }
}
