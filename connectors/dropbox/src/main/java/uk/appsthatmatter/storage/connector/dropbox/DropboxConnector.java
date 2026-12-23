package uk.appsthatmatter.storage.connector.dropbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;
import uk.appsthatmatter.storage.connector.api.util.StagedData;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;
import uk.appsthatmatter.storage.connector.rest.Chunks;
import uk.appsthatmatter.storage.connector.rest.Json;
import uk.appsthatmatter.storage.connector.rest.RemotePaths;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpRequest.BodyPublishers;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One Dropbox folder. Uploads are staged first, so short and long sources are refused before anything is sent. Files
 * up to the chunk size are uploaded in one request and larger ones through an upload session. Either way the file
 * only appears, or is replaced, when Dropbox commits the whole of it, so no staging name is needed. Dropbox checks
 * each request against its content hash before accepting it, and the connector checks the stored file's hash.
 *
 * <p>Paths are case-insensitive in Dropbox: {@code A.txt} and {@code a.txt} are the same file. Folders are listed one
 * at a time, because Dropbox only reports the exact case of the last segment of each path.
 */
final class DropboxConnector implements Connector {
    /** Dropbox takes less than 150 MiB per request, and recommends multiples of 4 MiB. */
    static final int MAX_CHUNK_SIZE = 148 * 1024 * 1024;
    static final int DEFAULT_CHUNK_SIZE = 16 * 1024 * 1024;
    private static final long MAX_FILE_BYTES = (1L << 41) - (1L << 22);
    private static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;
    private static final int PAGE_SIZE = 2000;
    private static final int MAX_OFFSET_CORRECTIONS = 10;

    private final DropboxApi api;
    private final String root;
    private final AccessRole access;
    private final ConnectorContext context;
    private final int chunkSize;

    DropboxConnector(ConnectionConfig config, DropboxApi api, ConnectorContext context) throws StorageException {
        this.api = api;
        String trimmed = StoragePaths.trimSlashes(config.location());
        StoragePaths.requireSafe(trimmed);
        this.root = trimmed.isEmpty() ? "" : "/" + trimmed;
        this.access = config.access();
        this.context = context;
        this.chunkSize = context.settings().integer("chunk-size", DEFAULT_CHUNK_SIZE);
        if (chunkSize < ContentHash.BLOCK || chunkSize % ContentHash.BLOCK != 0 || chunkSize > MAX_CHUNK_SIZE) {
            throw new StorageException(Reason.INVALID_CONFIGURATION,
                    "chunk-size must be a multiple of 4 MiB, at most 148 MiB");
        }
    }

    // ---- Metadata

    /** The Dropbox path of a path relative to the connection. Dropbox's own root is the empty string. */
    private String absolute(String relative) {
        return relative.isEmpty() ? root : root + "/" + relative;
    }

    private Optional<JsonNode> find(String absolute) throws IOException {
        // Dropbox has no metadata for its root, which always exists.
        if (absolute.isEmpty()) return Optional.of(Json.object().put(".tag", "folder"));
        var reply = api.rpc("stat", "files/get_metadata", Json.object().put("path", absolute));
        if (reply.failure() != null && reply.failure().is("path.not_found")) return Optional.empty();
        return Optional.of(reply.require());
    }

    private static boolean isFolder(JsonNode entry) { return "folder".equals(Json.text(entry, ".tag")); }

    private static boolean isFile(JsonNode entry) { return "file".equals(Json.text(entry, ".tag")); }

    private static boolean isLink(JsonNode entry) { return entry.path("symlink_info").has("target"); }

    /** Google Docs and similar documents have no content of their own, only exports, so they are not files here. */
    private static boolean isVisible(JsonNode entry) {
        return isFolder(entry) || isFile(entry) && entry.path("is_downloadable").asBoolean(true);
    }

    private static ScannedFileInfo info(String relative, JsonNode entry) {
        if (isFolder(entry)) return new ScannedFileInfo(relative, 0, null, null, null, EntryType.DIRECTORY, null);
        var modified = Json.instant(entry, "server_modified");
        return isLink(entry)
                ? new ScannedFileInfo(relative, 0, modified, null, null, EntryType.SYMLINK,
                        Json.text(entry.path("symlink_info"), "target"))
                : new ScannedFileInfo(relative, entry.path("size").asLong(), modified, null, null, EntryType.FILE, null);
    }

    /** The visible entries of a folder, or of its first page only. A folder that is missing has none. */
    private void list(String absolute, int pageSize, boolean firstPageOnly, Consumer<JsonNode> visitor) throws IOException {
        var reply = api.rpc("list", "files/list_folder", Json.object().put("path", absolute).put("limit", pageSize)
                .put("include_non_downloadable_files", false));
        while (true) {
            if (reply.failure() != null) {
                // The folder may be removed during the scan.
                if (reply.failure().is("path.not_found")) return;
                if (reply.failure().is("reset")) {
                    throw new StorageException(Reason.CONFLICT, "The Dropbox folder changed while it was listed; try again");
                }
            }
            JsonNode page = reply.require();
            for (JsonNode entry : page.path("entries")) {
                if (isVisible(entry) && Json.text(entry, "name") != null) visitor.accept(entry);
            }
            if (firstPageOnly || !page.path("has_more").asBoolean()) return;
            reply = api.rpc("list", "files/list_folder/continue", Json.object().put("cursor", Json.text(page, "cursor")));
        }
    }

    // ---- Connector

    @Override
    public StorageLocation location() throws IOException {
        return new StorageLocation("dropbox:" + api.namespace(), root.toLowerCase(Locale.ROOT), false);
    }

    @Override
    public void checkConnectivity() throws IOException {
        if (root.isEmpty()) list(root, 1, true, entry -> { });
        else find(root);
    }

    @Override
    public void testAccess() throws IOException {
        Optional<JsonNode> folder = find(root);
        if (folder.isPresent() && !isFolder(folder.get())) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "The location is a file, not a folder");
        }
        if (access.reads()) {
            // A connection that writes creates its folder on the first write.
            if (folder.isEmpty() && !access.writes()) throw new StorageException(Reason.NOT_FOUND, "The folder does not exist");
            var sample = new String[1];
            list(root, 10, true, entry -> {
                if (isFile(entry) && !isLink(entry) && entry.path("size").asLong() > 0) sample[0] = Json.text(entry, "name");
            });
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
                if (in.read() != 42) throw new StorageException(Reason.OTHER, "Dropbox probe readback failed");
            } finally {
                delete(probe);
            }
        }
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        String safe = RemotePaths.safe(path);
        return find(absolute(safe)).filter(DropboxConnector::isVisible).map(entry -> info(safe, entry));
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        String start = RemotePaths.safe(subPath);
        Optional<JsonNode> first = find(absolute(start)).filter(DropboxConnector::isVisible);
        if (first.isEmpty() || RemotePaths.isStaging(start)) return;
        if (!start.isEmpty()) visitor.accept(info(start, first.get()));
        if (!isFolder(first.get())) return;
        var folders = new ArrayDeque<String>();
        folders.add(start);
        while (!folders.isEmpty()) {
            String folder = folders.poll();
            // Later pages repeat entries that change during the scan.
            var seen = new HashSet<String>();
            list(absolute(folder), PAGE_SIZE, false, entry -> {
                String name = Json.text(entry, "name");
                String relative = RemotePaths.join(folder, name);
                if (RemotePaths.isStaging(relative) || !seen.add(name.toLowerCase(Locale.ROOT))) return;
                visitor.accept(info(relative, entry));
                if (!isFolder(entry)) return;
                if (entry.path("sharing_info").path("no_access").asBoolean()) {
                    context.logger().log(System.Logger.Level.WARNING,
                            "Skipped a Dropbox folder that the account cannot open: {0}", relative);
                } else {
                    folders.add(relative);
                }
            });
        }
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        return api.download("openRead", Json.object().put("path", absolute(RemotePaths.safe(path)))).require();
    }

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        String safe = RemotePaths.safe(path);
        if (safe.isEmpty()) throw new StorageException(Reason.INVALID_CONFIGURATION, "Enter a file path");
        if (length > MAX_FILE_BYTES) throw new StorageException(Reason.UNSUPPORTED, "Dropbox takes files of up to 2 TiB");
        var hashing = new ContentHash.Tracking(data);
        try (var staged = StagedData.stage(hashing, length, MEMORY_FILE_LIMIT, context.stagingDirectory(), List.of())) {
            String target = absolute(safe);
            String hash = hashing.hash.hex();
            JsonNode stored = length <= chunkSize ? simpleUpload(target, staged, hash) : sessionUpload(target, staged, hash);
            if (!matches(stored, length, hash)) {
                undo(target, Json.text(stored, "rev"));
                throw new StorageException(Reason.OTHER, "Dropbox stored different content than was sent");
            }
        }
    }

    /** Whether a file has this content. Dropbox declares its hash optional, though it always sends one. */
    private static boolean matches(JsonNode file, long length, String hash) {
        String actual = Json.text(file, "content_hash");
        return file.path("size").asLong(-1) == length && (actual == null || actual.equals(hash));
    }

    /** Puts back the file that a wrongly stored revision replaced, or deletes the revision when it replaced none. */
    private void undo(String target, String revision) throws IOException {
        if (revision != null) {
            var earlier = api.rpc("write", "files/list_revisions", Json.object().put("path", target).put("mode", "path")
                    .put("before_rev", revision).put("limit", 1));
            // Files that were deleted before this upload have earlier revisions too, but are not to come back.
            if (earlier.failure() == null && !earlier.value().path("is_deleted").asBoolean()) {
                String previous = Json.text(earlier.value().path("entries").path(0), "rev");
                if (previous != null && api.rpc("write", "files/restore", Json.object().put("path", target)
                        .put("rev", previous)).failure() == null) return;
            }
        }
        removeRevision(target, revision);
    }

    private static ObjectNode commit(String target) {
        return Json.object().put("path", target).put("mode", "overwrite").put("autorename", false).put("mute", true);
    }

    private JsonNode simpleUpload(String target, StagedData staged, String hash) throws IOException {
        return api.upload("write", "files/upload", commit(target).put("content_hash", hash),
                () -> staged.inMemory() ? BodyPublishers.ofByteArray(staged.bytes()) : BodyPublishers.ofFile(staged.file()))
                .require();
    }

    /** Sends the data in chunks, then commits it. A session that is never committed expires without leaving a file. */
    private JsonNode sessionUpload(String target, StagedData staged, String hash) throws IOException {
        String session = Json.text(api.upload("write", "files/upload_session/start", Json.object().put("close", false),
                BodyPublishers::noBody).require(), "session_id");
        if (session == null) throw new StorageException(Reason.OTHER, "Dropbox did not start an upload session");
        long total = staged.length();
        int corrections = 0;
        for (long offset = 0; offset < total; ) {
            byte[] chunk = Chunks.read(staged, offset, (int) Math.min(chunkSize, total - offset));
            var argument = Json.object();
            argument.putObject("cursor").put("session_id", session).put("offset", offset);
            argument.put("close", false).put("content_hash", ContentHash.of(chunk));
            var reply = api.upload("write", "files/upload_session/append_v2", argument, () -> BodyPublishers.ofByteArray(chunk));
            if (reply.failure() == null) {
                offset += chunk.length;
                continue;
            }
            // Dropbox kept a chunk whose answer was lost: go on from where it is.
            long correct = reply.failure().error().path("correct_offset").asLong(-1);
            if (!reply.failure().is("incorrect_offset") || correct < 0 || correct > total
                    || ++corrections > MAX_OFFSET_CORRECTIONS) {
                throw uploadFailure(reply.failure());
            }
            offset = correct;
        }
        var argument = Json.object();
        argument.putObject("cursor").put("session_id", session).put("offset", total);
        argument.set("commit", commit(target));
        var reply = api.upload("write", "files/upload_session/finish", argument, BodyPublishers::noBody);
        if (reply.failure() != null && reply.failure().is("lookup_failed")) {
            // The session is gone when an earlier attempt committed it but its answer was lost.
            Optional<JsonNode> stored = find(target).filter(file -> isFile(file) && file.has("content_hash")
                    && matches(file, total, hash));
            if (stored.isPresent()) return stored.get();
        }
        return reply.require();
    }

    /** Session errors reuse tags such as {@code not_found}, which here do not mean the file. */
    private static StorageException uploadFailure(DropboxApi.Failure failure) {
        return new StorageException(Reason.OTHER, "Dropbox did not accept the upload"
                + (failure.code().isEmpty() ? "" : " (" + failure.code() + ")"), failure.status(), null);
    }

    @Override
    public void delete(String path) throws IOException {
        String target = absolute(RemotePaths.safe(path));
        Optional<JsonNode> entry = find(target);
        if (entry.isEmpty()) return;
        if (!isFile(entry.get()) || !isVisible(entry.get()) || isLink(entry.get())) {
            throw new StorageException(Reason.UNSUPPORTED, "Only files can be deleted");
        }
        removeRevision(target, Json.text(entry.get(), "rev"));
    }

    /** Deletes one revision of a file, so that a folder or newer file that took its place meanwhile is kept. */
    private void removeRevision(String target, String revision) throws IOException {
        if (revision == null) throw new StorageException(Reason.OTHER, "Dropbox did not return the file's revision");
        var reply = api.rpc("delete", "files/delete_v2", Json.object().put("path", target).put("parent_rev", revision));
        if (reply.failure() != null && !reply.failure().is("path_lookup.not_found")) throw reply.failure().exception();
    }
}
