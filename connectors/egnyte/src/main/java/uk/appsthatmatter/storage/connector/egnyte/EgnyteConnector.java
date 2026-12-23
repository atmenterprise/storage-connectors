package uk.appsthatmatter.storage.connector.egnyte;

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
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One Egnyte folder. Calls are scarce (by default 2 per second and 1,000 per day for each token), so folders are
 * listed in the largest pages and missing folders are only created once an upload needs them.
 *
 * <p>Uploads are staged first and sent with their SHA-512, which Egnyte checks. A small file is one request. A large
 * one is sent in chunks, which Egnyte keeps apart from the file until the last chunk creates or replaces it, and drops
 * after 24 hours if it never comes. So neither needs a staging name in Egnyte.
 */
final class EgnyteConnector implements Connector {
    private static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;
    /** The smallest chunk Egnyte takes. */
    static final int MIN_CHUNK_SIZE = 10 * 1024 * 1024;
    /** The chunk size Egnyte recommends, and the size above which it wants files to be sent in chunks. */
    static final int MAX_CHUNK_SIZE = 100 * 1024 * 1024;
    /** The largest page Egnyte returns. */
    private static final int PAGE_SIZE = 1000;
    /** How often to list a folder again because entries were removed meanwhile. */
    private static final int MAX_RESTARTS = 5;

    private final String namespace;
    private final String api;
    private final String root;
    private final AccessRole access;
    private final ConnectorContext context;
    private final EgnyteClient client;
    private final int chunkSize;

    EgnyteConnector(ConnectionConfig config, URI domain, EgnyteClient client, ConnectorContext context)
            throws StorageException {
        this.namespace = "egnyte:" + HttpUrls.origin(domain);
        this.api = domain + "/pubapi/v1";
        String trimmed = StoragePaths.trimSlashes(config.location());
        StoragePaths.requireSafe(trimmed);
        this.root = "/" + trimmed;
        this.access = config.access();
        this.context = context;
        this.client = client;
        this.chunkSize = context.settings().integer("chunk-size", MAX_CHUNK_SIZE);
        if (chunkSize < MIN_CHUNK_SIZE || chunkSize > MAX_CHUNK_SIZE) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "chunk-size must be between " + MIN_CHUNK_SIZE
                    + " and " + MAX_CHUNK_SIZE + " bytes");
        }
    }

    // ---- Requests

    private String absolute(String relative) { return relative.isEmpty() ? root : root + "/" + relative; }

    private URI url(String resource, String absolute, String query) {
        return URI.create(api + "/" + resource + UrlPaths.encodePath(absolute) + query);
    }

    /** What Egnyte knows about a file or folder, or empty when there is none. */
    private Optional<JsonNode> metadata(String operation, String absolute, String query) throws IOException {
        URI uri = url("fs", absolute, query);
        var response = client.send(operation, () -> HttpRequest.newBuilder(uri));
        return response.statusCode() == 404 ? Optional.empty() : Optional.of(client.json(response));
    }

    private Optional<JsonNode> status(String absolute) throws IOException { return metadata("stat", absolute, ""); }

    /** A page of a folder's entries, along with the folder's own metadata; just the metadata for a file. */
    private Optional<JsonNode> page(String absolute, long offset) throws IOException {
        return metadata("list", absolute, "?list_content=true&sort_by=name&sort_direction=ascending&count=" + PAGE_SIZE
                + "&offset=" + offset);
    }

    private static boolean isFolder(JsonNode entry) { return entry.path("is_folder").asBoolean(); }

    private static ScannedFileInfo info(String relative, JsonNode entry) {
        return isFolder(entry)
                ? new ScannedFileInfo(relative, 0, millis(entry, "lastModified"), null, null, EntryType.DIRECTORY, null)
                : ScannedFileInfo.file(relative, entry.path("size").asLong(), modified(entry));
    }

    /** Files report {@code last_modified} as an HTTP date, and the upload time in milliseconds. */
    private static Instant modified(JsonNode file) {
        String value = Json.text(file, "last_modified");
        if (value != null) {
            try {
                return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            } catch (DateTimeParseException invalid) {
                // Use the upload time.
            }
        }
        return millis(file, "uploaded");
    }

    private static Instant millis(JsonNode entry, String field) {
        long millis = entry.path(field).asLong();
        return millis > 0 ? Instant.ofEpochMilli(millis) : null;
    }

    // ---- Connector

    /** In lower case, since Egnyte ignores case in paths and hosts compare locations to find connections that overlap. */
    @Override
    public StorageLocation location() { return new StorageLocation(namespace, root.toLowerCase(Locale.ROOT), false); }

    @Override
    public void checkConnectivity() throws IOException { status(root); }

    @Override
    public void testAccess() throws IOException {
        if (access.reads()) {
            Optional<JsonNode> folder = page(root, 0);
            if (folder.isEmpty() && !access.writes()) throw new StorageException(Reason.NOT_FOUND, "The folder does not exist");
            if (folder.isPresent()) {
                requireFolder(folder.get());
                for (JsonNode file : folder.get().path("files")) {
                    if (file.path("size").asLong() <= 0) continue;
                    try (InputStream in = openRead(Json.text(file, "name"), -1)) {
                        in.read();
                    }
                    break;
                }
            }
        } else {
            Optional<JsonNode> folder = status(root);
            if (folder.isPresent()) requireFolder(folder.get());
        }
        if (access.writes()) {
            String probe = StoragePaths.STAGING_PREFIX + UUID.randomUUID();
            write(probe, new ByteArrayInputStream(new byte[]{42}), 1, WriteOptions.DEFAULT);
            try (InputStream in = openRead(probe, 1)) {
                if (in.read() != 42) throw new StorageException(Reason.OTHER, "Egnyte probe readback failed");
            } finally {
                delete(probe);
            }
        }
    }

    private static void requireFolder(JsonNode entry) throws StorageException {
        if (!isFolder(entry)) throw new StorageException(Reason.INVALID_CONFIGURATION, "The location is a file, not a folder");
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        String safe = RemotePaths.safe(path);
        return status(absolute(safe)).map(entry -> info(safe, entry));
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        String start = RemotePaths.safe(subPath);
        if (RemotePaths.isStaging(start)) return;
        var folders = new ArrayDeque<String>();
        folders.add(start);
        while (!folders.isEmpty()) {
            String folder = folders.poll();
            var seen = new HashSet<String>();
            long total = 0;
            int restarts = 0;
            for (long offset = 0; ; ) {
                Optional<JsonNode> found = page(absolute(folder), offset);
                // Missing, or removed while the scan ran.
                if (found.isEmpty()) break;
                JsonNode page = found.get();
                // The first page of the starting point also describes it, which saves a call.
                if (offset == 0 && restarts == 0 && folder.equals(start) && !(start.isEmpty() && isFolder(page))) {
                    visitor.accept(info(start, page));
                }
                if (!isFolder(page)) break;
                // Removing an entry moves later ones to a page that was already read, so read them all again.
                long previous = total;
                total = page.path("total_count").asLong();
                if (offset > 0 && total < previous) {
                    if (++restarts > MAX_RESTARTS) {
                        throw new StorageException(Reason.CONFLICT, "A folder kept changing while it was listed; try again later");
                    }
                    offset = 0;
                    continue;
                }
                for (JsonNode child : page.path("folders")) {
                    String relative = child(folder, child);
                    if (RemotePaths.isStaging(relative) || !seen.add(relative)) continue;
                    visitor.accept(info(relative, child));
                    folders.add(relative);
                }
                for (JsonNode child : page.path("files")) {
                    String relative = child(folder, child);
                    if (seen.add(relative)) visitor.accept(info(relative, child));
                }
                int count = page.path("folders").size() + page.path("files").size();
                offset += count;
                if (count == 0 || offset >= page.path("total_count").asLong(count < PAGE_SIZE ? 0 : Long.MAX_VALUE)) break;
            }
        }
    }

    private static String child(String folder, JsonNode entry) throws StorageException {
        String name = Json.text(entry, "name");
        if (name == null || name.isEmpty()) throw new StorageException(Reason.OTHER, "Egnyte listed an entry without a name");
        return RemotePaths.join(folder, name);
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        JsonNode entry = status(absolute(RemotePaths.safe(path)))
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        return new FileAttributes(null, null, null, null, null, Json.text(entry, "uploaded_by"), null);
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        URI uri = url("fs-content", absolute(RemotePaths.safe(path)), "");
        var response = client.send("openRead", RestClient.Call.DEFAULT, () -> HttpRequest.newBuilder(uri),
                BodyHandlers.ofInputStream());
        if (response.statusCode() == 404) {
            RestClient.discard(response);
            throw new StorageException(Reason.NOT_FOUND, "File not found");
        }
        client.requireSuccess(response);
        return response.body();
    }

    // ---- Writing

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        String safe = RemotePaths.safe(path);
        if (safe.isEmpty()) throw new StorageException(Reason.INVALID_CONFIGURATION, "Enter a file path");
        String target = absolute(safe);
        try (var staged = StagedData.stage(data, length, MEMORY_FILE_LIMIT, context.stagingDirectory(), List.of())) {
            UploadChecksums checksums;
            try (InputStream in = staged.open()) {
                checksums = UploadChecksums.of(in, chunkSize);
            }
            JsonNode stored = length > chunkSize ? uploadChunks(target, staged, checksums) : uploadFile(target, staged, checksums);
            verify(target, stored, checksums);
        }
    }

    /** Uploads a file in one request, creating its folder only when Egnyte refuses because it is missing. */
    private JsonNode uploadFile(String target, StagedData staged, UploadChecksums checksums) throws IOException {
        String boundary = "connector-" + UUID.randomUUID();
        byte[] head = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"file\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII);
        URI uri = url("fs-content", target, "");
        RestClient.RequestFactory request = () -> HttpRequest.newBuilder(uri)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("X-Sha512-Checksum", checksums.file())
                .POST(BodyPublishers.concat(BodyPublishers.ofByteArray(head), staged.inMemory()
                        ? BodyPublishers.ofByteArray(staged.bytes()) : BodyPublishers.ofFile(staged.file()),
                        BodyPublishers.ofByteArray(tail)));
        try {
            return commit(target, checksums, request);
        } catch (StorageException failure) {
            // Egnyte answers alike when a folder is missing and when one is in the way.
            if (failure.providerStatus() != 404 && failure.providerStatus() != 409) throw failure;
            requireNoFolder(target);
            createFolder(parent(target));
        }
        return commit(target, checksums, request);
    }

    private JsonNode uploadChunks(String target, StagedData staged, UploadChecksums checksums) throws IOException {
        // Find problems before sending a large file rather than after.
        requireNoFolder(target);
        createFolder(parent(target));
        URI uri = url("fs-content-chunked", target, "");
        String uploadId = null;
        int last = checksums.chunks().size();
        try (var file = FileChannel.open(staged.file(), StandardOpenOption.READ)) {
            for (int number = 1; number < last; number++) {
                String id = uploadId;
                int chunk = number;
                var response = client.send("write", () -> chunk(uri, file, staged.length(), chunk, id, checksums));
                client.requireSuccess(response);
                String received = response.headers().firstValue("X-Egnyte-Chunk-Sha512-Checksum").orElse(null);
                if (received != null && !received.equalsIgnoreCase(checksums.chunks().get(chunk - 1))) throw corrupted();
                if (uploadId == null) {
                    uploadId = response.headers().firstValue("X-Egnyte-Upload-Id").orElseThrow(() ->
                            new StorageException(Reason.OTHER, "Egnyte did not start the chunked upload"));
                }
            }
            String id = uploadId;
            return commit(target, checksums, () -> chunk(uri, file, staged.length(), last, id, checksums)
                    .header("X-Egnyte-Last-Chunk", "true")
                    .header("X-Sha512-Checksum", checksums.composite()));
        }
    }

    private HttpRequest.Builder chunk(URI uri, FileChannel file, long length, int number, String uploadId,
                                      UploadChecksums checksums) {
        long offset = (long) (number - 1) * chunkSize;
        var request = HttpRequest.newBuilder(uri)
                .header("Content-Type", "application/octet-stream")
                .header("X-Egnyte-Chunk-Num", Integer.toString(number))
                .header("X-Egnyte-Chunk-Sha512-Checksum", checksums.chunks().get(number - 1))
                .POST(range(file, offset, Math.min(chunkSize, length - offset)));
        return uploadId == null ? request : request.header("X-Egnyte-Upload-Id", uploadId);
    }

    /** Streams part of a file, since chunks are too large to hold in memory. */
    private static BodyPublisher range(FileChannel file, long offset, long length) {
        return BodyPublishers.fromPublisher(BodyPublishers.ofInputStream(() -> new InputStream() {
            private long position = offset;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
            }

            @Override
            public int read(byte[] target, int start, int count) throws IOException {
                if (count == 0) return 0;
                long left = offset + length - position;
                if (left <= 0) return -1;
                int read = file.read(ByteBuffer.wrap(target, start, (int) Math.min(count, left)), position);
                if (read > 0) position += read;
                return read;
            }
        }), length);
    }

    /**
     * Sends the request that creates or replaces the file. When its outcome is unknown, because the connection broke or
     * Egnyte failed, looks for the file before sending it again: a write must not be reported as failed when it left a
     * file, nor add a second version. Returns the metadata of the stored file.
     */
    private JsonNode commit(String target, UploadChecksums checksums, RestClient.RequestFactory request) throws IOException {
        for (int attempt = 0; ; attempt++) {
            StorageException failure;
            boolean refused = false;
            try {
                var response = client.send("write", RestClient.Call.NOT_IDEMPOTENT, request, BodyHandlers.ofByteArray());
                int status = response.statusCode();
                if (status < 300) return client.json(response);
                failure = client.failure(response);
                // Once an earlier attempt may have arrived, a refusal can mean that it did.
                if (status < 500 && attempt == 0) throw failure;
                refused = status < 500;
            } catch (StorageException broken) {
                if (broken.reason() != Reason.COMMUNICATION) throw broken;
                failure = broken;
            }
            try {
                Optional<JsonNode> stored = status(target);
                if (stored.isPresent() && checksums.matches(Json.text(stored.get(), "checksum"))) return stored.get();
            } catch (IOException unknown) {
                failure.addSuppressed(unknown);
                throw failure;
            }
            if (refused || attempt >= client.maxRetries()) throw failure;
            EgnyteClient.pause(Duration.ZERO, attempt);
        }
    }

    /** Egnyte rejects uploads that do not match their checksum; this makes sure, and removes a version that is wrong. */
    private void verify(String target, JsonNode uploaded, UploadChecksums checksums) throws IOException {
        String version = Json.text(uploaded, "entry_id");
        JsonNode stored = uploaded;
        if (Json.text(stored, "checksum") == null) {
            stored = status(target).orElseThrow(() -> new StorageException(Reason.OTHER, "Egnyte did not keep the uploaded file"));
        }
        if (checksums.matches(Json.text(stored, "checksum"))) return;
        // Someone else has already replaced the file. Egnyte accepted this upload's checksum, and their version stays.
        boolean own = version != null && version.equals(Json.text(stored, "entry_id"));
        if (version != null && !own) return;
        StorageException failure = corrupted();
        String group = Json.text(stored, "group_id");
        if (group != null && own) {
            try {
                // Only this version, so that a file that was there before stays.
                remove(group, "?entry_id=" + UrlPaths.encode(version));
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
        }
        throw failure;
    }

    private static StorageException corrupted() {
        return new StorageException(Reason.OTHER, "Egnyte stored different content than was sent");
    }

    private void requireNoFolder(String target) throws IOException {
        Optional<JsonNode> existing = status(target);
        if (existing.isPresent() && isFolder(existing.get())) {
            throw new StorageException(Reason.CONFLICT, "A folder is in the way");
        }
    }

    private static String parent(String absolute) { return absolute.substring(0, absolute.lastIndexOf('/')); }

    /** Creates a folder and its missing parents. Does nothing when it is there already. */
    private void createFolder(String absolute) throws IOException {
        Optional<JsonNode> existing = status(absolute);
        if (existing.isPresent()) {
            if (!isFolder(existing.get())) throw new StorageException(Reason.CONFLICT, "A file is in the way of a folder");
            return;
        }
        String parent = parent(absolute);
        if (parent.isEmpty()) throw new StorageException(Reason.NOT_FOUND, "Egnyte has no top-level folder with that name");
        createFolder(parent);
        URI uri = url("fs", absolute, "");
        var response = client.send("createFolder", () -> HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                .POST(Json.body(Json.object().put("action", "add_folder"))));
        if (response.statusCode() >= 300) {
            // Another transfer, or an earlier attempt whose answer was lost, may have created it.
            Optional<JsonNode> created = status(absolute);
            if (created.isEmpty() || !isFolder(created.get())) throw client.failure(response);
        }
    }

    // ---- Deleting

    @Override
    public void delete(String path) throws IOException {
        Optional<JsonNode> entry = status(absolute(RemotePaths.safe(path)));
        if (entry.isEmpty()) return;
        if (isFolder(entry.get())) throw new StorageException(Reason.UNSUPPORTED, "Only files can be deleted");
        String group = Json.text(entry.get(), "group_id");
        if (group == null) throw new StorageException(Reason.OTHER, "Egnyte did not identify the file");
        remove(group, "");
    }

    /** Deletes by file ID: deleting by path would remove a whole folder that took the file's place meanwhile. */
    private void remove(String group, String query) throws IOException {
        URI uri = URI.create(api + "/fs/ids/file/" + UrlPaths.encode(group) + query);
        var response = client.send("delete", () -> HttpRequest.newBuilder(uri).DELETE());
        if (response.statusCode() != 404) client.requireSuccess(response);
    }
}
