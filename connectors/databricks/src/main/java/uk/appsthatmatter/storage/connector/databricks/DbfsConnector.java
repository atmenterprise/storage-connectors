package uk.appsthatmatter.storage.connector.databricks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.util.StagedData;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;
import uk.appsthatmatter.storage.connector.rest.Chunks;
import uk.appsthatmatter.storage.connector.rest.Json;
import uk.appsthatmatter.storage.connector.rest.RestClient;
import uk.appsthatmatter.storage.connector.rest.UrlPaths;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * DBFS through the DBFS API 2.0, which moves data in base64 blocks of at most {@value #BLOCK} bytes. A file being
 * written through it is visible while it grows, so uploads go to a staging file under {@code .koonj-transfer/}
 * first, are checked for size, and are then moved into place; a file being replaced is moved aside first and put
 * back if the move fails.
 */
final class DbfsConnector extends PathConnector {
    static final int BLOCK = 1024 * 1024;

    private final String api;

    DbfsConnector(ConnectionConfig config, URI workspace, RestClient.Auth auth, ConnectorContext context) {
        super("dbfs", config, workspace, auth, context);
        this.api = workspace + "/api/2.0/dbfs";
    }

    private HttpRequest.Builder get(String operation, String absolute, String extra) {
        return HttpRequest.newBuilder(URI.create(api + "/" + operation + "?path=" + UrlPaths.encode(absolute) + extra));
    }

    private JsonNode post(String operation, RestClient.Call call, ObjectNode body) throws IOException {
        return client.json(operation, call, () -> HttpRequest.newBuilder(URI.create(api + "/" + operation))
                .header("Content-Type", "application/json").POST(Json.body(body)));
    }

    private static String plain(String path) {
        return path != null && path.startsWith("dbfs:") ? path.substring("dbfs:".length()) : path;
    }

    private static Entry entry(JsonNode status) {
        return new Entry(plain(Json.text(status, "path")), status.path("is_dir").asBoolean(), status.path("file_size").asLong(),
                status.has("modification_time") ? Instant.ofEpochMilli(status.path("modification_time").asLong()) : null);
    }

    @Override
    Optional<Entry> status(String absolute) throws IOException {
        var response = client.send("stat", () -> get("get-status", absolute, ""), BodyHandlers.ofByteArray());
        if (response.statusCode() == 404) return Optional.empty();
        client.requireSuccess(response);
        return Optional.of(entry(Json.parse(response.body(), client.service())));
    }

    @Override
    void list(String absolute, int limit, Consumer<Entry> visitor) throws IOException {
        var response = client.send("list", () -> get("list", absolute, ""), BodyHandlers.ofByteArray());
        if (response.statusCode() == 404) return;
        client.requireSuccess(response);
        int count = 0;
        for (JsonNode item : Json.parse(response.body(), client.service()).path("files")) {
            if (limit > 0 && count++ >= limit) return;
            visitor.accept(entry(item));
        }
    }

    @Override
    InputStream read(String absolute, long size) {
        return new InputStream() {
            private long offset;
            private byte[] block = new byte[0];
            private int position;

            private boolean fill() throws IOException {
                if (position < block.length) return true;
                if (offset >= size) return false;
                long start = offset;
                JsonNode chunk = client.json("openRead", () -> get("read", absolute, "&offset=" + start + "&length=" + BLOCK));
                block = Base64.getDecoder().decode(Json.text(chunk, "data") == null ? "" : Json.text(chunk, "data"));
                position = 0;
                if (block.length == 0) throw new StorageException(Reason.CONFLICT, "The file is shorter than expected");
                offset += block.length;
                return true;
            }

            @Override
            public int read() throws IOException {
                return fill() ? block[position++] & 0xFF : -1;
            }

            @Override
            public int read(byte[] buffer, int off, int len) throws IOException {
                if (len == 0) return 0;
                if (!fill()) return -1;
                int count = Math.min(len, block.length - position);
                System.arraycopy(block, position, buffer, off, count);
                position += count;
                return count;
            }
        };
    }

    @Override
    void upload(String absolute, StagedData staged) throws IOException {
        String staging = absolute(StoragePaths.STAGING_PREFIX + UUID.randomUUID());
        post("mkdirs", RestClient.Call.DEFAULT, Json.object().put("path", parentOf(staging)));
        try {
            long handle = post("create", RestClient.Call.DEFAULT, Json.object().put("path", staging).put("overwrite", true))
                    .path("handle").asLong();
            for (long offset = 0; offset < staged.length(); offset += BLOCK) {
                byte[] block = Chunks.read(staged, offset, (int) Math.min(BLOCK, staged.length() - offset));
                // Repeating an add-block would append the block twice, so it is never retried after a failure.
                post("add-block", RestClient.Call.NOT_IDEMPOTENT, Json.object().put("handle", handle)
                        .put("data", Base64.getEncoder().encodeToString(block)));
            }
            post("close", RestClient.Call.NOT_IDEMPOTENT, Json.object().put("handle", handle));
            long written = status(staging).map(Entry::size).orElse(-1L);
            if (written != staged.length()) throw new StorageException(Reason.OTHER, "DBFS stored a different size than was sent");
            post("mkdirs", RestClient.Call.DEFAULT, Json.object().put("path", parentOf(absolute)));
            replace(staging, absolute);
        } catch (IOException | RuntimeException failure) {
            try {
                remove(staging);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /** Moves {@code staging} to {@code target}; DBFS moves refuse an existing destination, so it is moved aside first. */
    private void replace(String staging, String target) throws IOException {
        Optional<Entry> existing = status(target);
        if (existing.isEmpty()) {
            move(staging, target);
            return;
        }
        if (existing.get().directory()) throw new StorageException(Reason.CONFLICT, "A folder is in the way");
        String previous = staging + "-previous";
        move(target, previous);
        try {
            move(staging, target);
        } catch (IOException | RuntimeException failure) {
            try {
                move(previous, target);
            } catch (IOException rollback) {
                failure.addSuppressed(rollback);
                context.logger().log(System.Logger.Level.ERROR, "DBFS kept the previous file at {0}", previous);
            }
            throw failure;
        }
        try {
            remove(previous);
        } catch (IOException leftover) {
            // The new file is in place; the old one stays in the staging folder, which scans skip.
            context.logger().log(System.Logger.Level.WARNING, "Could not remove the replaced DBFS file {0}", previous);
        }
    }

    private void move(String source, String destination) throws IOException {
        post("move", RestClient.Call.NOT_IDEMPOTENT, Json.object().put("source_path", source).put("destination_path", destination));
    }

    @Override
    void remove(String absolute) throws IOException {
        var response = client.send("delete", () -> HttpRequest.newBuilder(URI.create(api + "/delete"))
                .header("Content-Type", "application/json")
                .POST(Json.body(Json.object().put("path", absolute).put("recursive", false))), BodyHandlers.ofByteArray());
        if (response.statusCode() != 404) client.requireSuccess(response);
    }
}
