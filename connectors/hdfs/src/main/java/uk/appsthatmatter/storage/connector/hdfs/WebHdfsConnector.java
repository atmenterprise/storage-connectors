package uk.appsthatmatter.storage.connector.hdfs;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One HDFS directory through the WebHDFS REST API, which the NameNode, HttpFS and Knox all serve. The NameNode
 * redirects reads and writes to DataNodes; the connector follows those redirects itself, checks each DataNode host
 * with the host's allow-list, and sends credentials only to the configured endpoint.
 *
 * <p>Uploads are staged first, written to a file under {@code .koonj-transfer/}, checked for size, and renamed over
 * the target, which HDFS does atomically; servers that cannot rename over a file get the file moved aside first.
 */
final class WebHdfsConnector implements Connector {
    private static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;

    private final URI endpoint;
    private final String api;
    private final String root;
    private final AccessRole access;
    private final ConnectorContext context;
    private final HdfsAuth auth;
    private final RestClient client;
    private volatile boolean batchListing = true;

    WebHdfsConnector(ConnectionConfig config, URI endpoint, HdfsAuth auth, ConnectorContext context) {
        this.endpoint = endpoint;
        this.api = endpoint + "/webhdfs/v1";
        String trimmed = StoragePaths.trimSlashes(config.location());
        StoragePaths.requireSafe(trimmed);
        this.root = trimmed.isEmpty() ? "" : "/" + trimmed;
        this.access = config.access();
        this.context = context;
        this.auth = auth;
        this.client = new RestClient("HDFS", auth.headers, context,
                body -> Json.text(body.path("RemoteException"), "exception"));
    }

    // ---- Requests

    private String absolute(String relative) {
        String path = root + (relative.isEmpty() ? "" : "/" + relative);
        return path.isEmpty() ? "/" : path;
    }

    private URI url(String absolute, String op, String extra) throws IOException {
        return URI.create(api + UrlPaths.encodePath(absolute) + "?op=" + op + extra + auth.query.parameters());
    }

    private HttpResponse<byte[]> call(String operation, String method, String absolute, String op, String extra)
            throws IOException {
        URI uri = url(absolute, op, extra);
        boolean idempotent = !op.equals("RENAME");
        return client.send(operation, idempotent ? RestClient.Call.DEFAULT : RestClient.Call.NOT_IDEMPOTENT,
                () -> HttpRequest.newBuilder(uri).method(method, BodyPublishers.noBody()), BodyHandlers.ofByteArray());
    }

    private JsonNode json(String operation, String method, String absolute, String op, String extra) throws IOException {
        var response = call(operation, method, absolute, op, extra);
        client.requireSuccess(response);
        return Json.parse(response.body(), client.service());
    }

    /** Follows a NameNode redirect, sending credentials only back to the configured endpoint. */
    private RestClient.Call redirect(URI target) throws IOException {
        if (target.getHost() == null || !("http".equalsIgnoreCase(target.getScheme()) || "https".equalsIgnoreCase(target.getScheme()))) {
            throw new StorageException(Reason.OTHER, "HDFS sent an invalid redirect");
        }
        if (HttpUrls.sameOrigin(target, endpoint)) return RestClient.Call.DEFAULT;
        context.checkHost(target.getHost());
        return RestClient.Call.UNAUTHENTICATED;
    }

    private Optional<JsonNode> status(String absolute) throws IOException {
        var response = call("stat", "GET", absolute, "GETFILESTATUS", "");
        if (response.statusCode() == 404) return Optional.empty();
        client.requireSuccess(response);
        return Optional.of(Json.parse(response.body(), client.service()).path("FileStatus"));
    }

    private static boolean isDirectory(JsonNode status) { return "DIRECTORY".equals(Json.text(status, "type")); }

    private static ScannedFileInfo info(String relative, JsonNode status) {
        Instant modified = status.has("modificationTime") ? Instant.ofEpochMilli(status.path("modificationTime").asLong()) : null;
        return switch (String.valueOf(Json.text(status, "type"))) {
            case "DIRECTORY" -> new ScannedFileInfo(relative, 0, modified, null, null, EntryType.DIRECTORY, null);
            case "SYMLINK" -> new ScannedFileInfo(relative, 0, modified, null, null, EntryType.SYMLINK, Json.text(status, "symlink"));
            default -> new ScannedFileInfo(relative, status.path("length").asLong(), modified, null, null, EntryType.FILE, null,
                    accessed(status));
        };
    }

    /** {@code null} for clusters that do not record access times ({@code dfs.namenode.accesstime.precision=0}). */
    private static Instant accessed(JsonNode status) {
        long millis = status.path("accessTime").asLong();
        return millis > 0 ? Instant.ofEpochMilli(millis) : null;
    }

    /** The entries of a directory, in pages where the server supports {@code LISTSTATUS_BATCH}. */
    private void list(String absolute, Consumer<JsonNode> visitor) throws IOException {
        String after = null;
        while (true) {
            if (batchListing) {
                String extra = after == null ? "" : "&startAfter=" + UrlPaths.encode(after);
                var response = call("list", "GET", absolute, "LISTSTATUS_BATCH", extra);
                if (response.statusCode() == 404) return;
                // HttpFS and older NameNodes do not know the batch operation.
                if (response.statusCode() == 400 && after == null) {
                    batchListing = false;
                    continue;
                }
                client.requireSuccess(response);
                JsonNode listing = Json.parse(response.body(), client.service()).path("DirectoryListing");
                JsonNode entries = listing.path("partialListing").path("FileStatuses").path("FileStatus");
                entries.forEach(visitor);
                if (listing.path("remainingEntries").asLong() <= 0 || entries.isEmpty()) return;
                after = Json.text(entries.get(entries.size() - 1), "pathSuffix");
            } else {
                var response = call("list", "GET", absolute, "LISTSTATUS", "");
                if (response.statusCode() == 404) return;
                client.requireSuccess(response);
                Json.parse(response.body(), client.service()).path("FileStatuses").path("FileStatus").forEach(visitor);
                return;
            }
        }
    }

    // ---- Connector

    @Override
    public StorageLocation location() {
        return new StorageLocation("hdfs:" + HttpUrls.origin(endpoint), root, false);
    }

    @Override
    public void checkConnectivity() throws IOException {
        status(absolute(""));
    }

    @Override
    public void testAccess() throws IOException {
        Optional<JsonNode> folder = status(absolute(""));
        if (folder.isPresent() && !isDirectory(folder.get())) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "The location is a file, not a directory");
        }
        if (access.reads()) {
            if (folder.isEmpty() && !access.writes()) throw new StorageException(Reason.NOT_FOUND, "The directory does not exist");
            var sample = new String[1];
            if (folder.isPresent()) {
                list(absolute(""), entry -> {
                    if (sample[0] == null && "FILE".equals(Json.text(entry, "type")) && entry.path("length").asLong() > 0) {
                        sample[0] = Json.text(entry, "pathSuffix");
                    }
                });
            }
            if (sample[0] != null) {
                try (InputStream in = openRead(sample[0], -1)) {
                    in.read();
                }
            }
        }
        if (access.writes()) {
            String probe = StoragePaths.STAGING_PREFIX + UUID.randomUUID();
            write(probe, new ByteArrayInputStream(new byte[]{42}), 1, WriteOptions.DEFAULT);
            try (InputStream in = openRead(probe, 1)) {
                if (in.read() != 42) throw new StorageException(Reason.OTHER, "HDFS probe readback failed");
            } finally {
                delete(probe);
            }
        }
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        String safe = RemotePaths.safe(path);
        return status(absolute(safe)).map(status -> info(safe, status));
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        String start = RemotePaths.safe(subPath);
        Optional<JsonNode> first = status(absolute(start));
        if (first.isEmpty()) return;
        if (!isDirectory(first.get())) {
            if (!RemotePaths.isStaging(start)) visitor.accept(info(start, first.get()));
            return;
        }
        if (!start.isEmpty()) visitor.accept(info(start, first.get()));
        var folders = new ArrayDeque<String>();
        folders.add(start);
        while (!folders.isEmpty()) {
            String folder = folders.poll();
            list(absolute(folder), entry -> {
                String relative = RemotePaths.join(folder, Json.text(entry, "pathSuffix"));
                if (RemotePaths.isStaging(relative)) return;
                visitor.accept(info(relative, entry));
                if (isDirectory(entry)) folders.add(relative);
            });
        }
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        JsonNode status = status(absolute(RemotePaths.safe(path)))
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        return new FileAttributes(Json.text(status, "owner"), null, accessed(status), null, null, null, null);
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        URI uri = url(absolute(RemotePaths.safe(path)), "OPEN", "");
        var response = client.send("openRead", () -> HttpRequest.newBuilder(uri), BodyHandlers.ofInputStream());
        if (response.statusCode() == 307 || response.statusCode() == 302) {
            RestClient.discard(response);
            URI dataNode = client.location(response);
            response = client.send("openRead", redirect(dataNode), () -> HttpRequest.newBuilder(dataNode),
                    BodyHandlers.ofInputStream());
        }
        if (response.statusCode() == 404) {
            RestClient.discard(response);
            throw new StorageException(Reason.NOT_FOUND, "File not found");
        }
        client.requireSuccess(response);
        return response.body();
    }

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        String target = absolute(RemotePaths.safe(path));
        if (RemotePaths.safe(path).isEmpty()) throw new StorageException(Reason.INVALID_CONFIGURATION, "Enter a file path");
        try (var staged = StagedData.stage(data, length, MEMORY_FILE_LIMIT, context.stagingDirectory(), List.of())) {
            String staging = absolute(StoragePaths.STAGING_PREFIX + UUID.randomUUID());
            try {
                create(staging, staged);
                long written = status(staging).map(status -> status.path("length").asLong()).orElse(-1L);
                if (written != length) throw new StorageException(Reason.OTHER, "HDFS stored a different size than was sent");
                replace(staging, target);
            } catch (IOException | RuntimeException failure) {
                try {
                    remove(staging);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
    }

    /** The two-step WebHDFS create: the NameNode names a DataNode, which receives the bytes. */
    private void create(String absolute, StagedData staged) throws IOException {
        var first = call("write", "PUT", absolute, "CREATE", "&overwrite=true");
        URI destination;
        if (first.statusCode() == 307 || first.statusCode() == 302) {
            destination = client.location(first);
        } else {
            client.requireSuccess(first);
            throw new StorageException(Reason.OTHER, "HDFS did not name a DataNode for the upload");
        }
        var response = client.send("write", redirect(destination), () -> HttpRequest.newBuilder(destination)
                .header("Content-Type", "application/octet-stream")
                .PUT(staged.inMemory() ? BodyPublishers.ofByteArray(staged.bytes()) : BodyPublishers.ofFile(staged.file())),
                BodyHandlers.ofByteArray());
        client.requireSuccess(response);
    }

    private void replace(String staging, String target) throws IOException {
        Optional<JsonNode> existing = status(target);
        if (existing.isPresent() && !"FILE".equals(Json.text(existing.get(), "type"))) {
            throw new StorageException(Reason.CONFLICT, "A directory or link is in the way");
        }
        String parent = target.substring(0, Math.max(1, target.lastIndexOf('/')));
        if (!json("write", "PUT", parent, "MKDIRS", "").path("boolean").asBoolean()) {
            throw new StorageException(Reason.OTHER, "HDFS could not create the directory");
        }
        if (rename(staging, target, true)) return;
        if (existing.isEmpty()) throw new StorageException(Reason.OTHER, "HDFS refused to move the upload into place");
        // Servers that ignore rename options refuse to replace a file; move it aside first.
        String previous = staging + "-previous";
        if (!rename(target, previous, false)) throw new StorageException(Reason.OTHER, "HDFS could not replace the file");
        try {
            if (!rename(staging, target, false)) throw new StorageException(Reason.OTHER, "HDFS could not replace the file");
        } catch (IOException | RuntimeException failure) {
            try {
                rename(previous, target, false);
            } catch (IOException rollback) {
                failure.addSuppressed(rollback);
                context.logger().log(System.Logger.Level.ERROR, "HDFS kept the previous file at {0}", previous);
            }
            throw failure;
        }
        try {
            remove(previous);
        } catch (IOException leftover) {
            context.logger().log(System.Logger.Level.WARNING, "Could not remove the replaced HDFS file {0}", previous);
        }
    }

    private boolean rename(String source, String destination, boolean overwrite) throws IOException {
        String extra = "&destination=" + UrlPaths.encode(destination) + (overwrite ? "&renameoptions=OVERWRITE" : "");
        var response = call("write", "PUT", source, "RENAME", extra);
        // Rename with options answers with an empty body; plain rename with {"boolean": ...}.
        client.requireSuccess(response);
        JsonNode body = Json.parse(response.body(), client.service());
        return !body.has("boolean") || body.path("boolean").asBoolean();
    }

    @Override
    public void delete(String path) throws IOException {
        String absolute = absolute(RemotePaths.safe(path));
        Optional<JsonNode> status = status(absolute);
        if (status.isEmpty()) return;
        if (isDirectory(status.get())) throw new StorageException(Reason.UNSUPPORTED, "Only files can be deleted");
        remove(absolute);
    }

    private void remove(String absolute) throws IOException {
        var response = call("delete", "DELETE", absolute, "DELETE", "&recursive=false");
        if (response.statusCode() != 404) client.requireSuccess(response);
    }

    @Override
    public void close() throws IOException {
        try {
            auth.close();
        } catch (Exception failure) {
            context.logger().log(System.Logger.Level.WARNING, "Could not remove the Kerberos keytab file", failure);
        }
    }
}
