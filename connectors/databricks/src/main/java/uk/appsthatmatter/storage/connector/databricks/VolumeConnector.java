package uk.appsthatmatter.storage.connector.databricks;

import com.fasterxml.jackson.databind.JsonNode;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.util.StagedData;
import uk.appsthatmatter.storage.connector.rest.Json;
import uk.appsthatmatter.storage.connector.rest.RestClient;
import uk.appsthatmatter.storage.connector.rest.UrlPaths;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * A Unity Catalog volume through the Files API. An upload replaces the file in one request, which the volume's
 * cloud storage applies atomically; the Files API accepts files of up to {@value #MAX_UPLOAD_BYTES} bytes.
 */
final class VolumeConnector extends PathConnector {
    static final long MAX_UPLOAD_BYTES = 5L * 1024 * 1024 * 1024;

    private final String api;

    VolumeConnector(ConnectionConfig config, URI workspace, RestClient.Auth auth, ConnectorContext context) {
        super("volume", config, workspace, auth, context);
        this.api = workspace + "/api/2.0/fs";
    }

    private URI files(String absolute) { return URI.create(api + "/files" + UrlPaths.encodePath(absolute)); }

    private URI directories(String absolute, String query) {
        return URI.create(api + "/directories" + UrlPaths.encodePath(absolute) + query);
    }

    @Override
    Optional<Entry> status(String absolute) throws IOException {
        var file = client.send("stat", () -> HttpRequest.newBuilder(files(absolute)).method("HEAD", BodyPublishers.noBody()),
                BodyHandlers.discarding());
        if (file.statusCode() == 200) {
            long size = file.headers().firstValueAsLong("Content-Length").orElse(0);
            Instant modified = file.headers().firstValue("Last-Modified").map(VolumeConnector::httpDate).orElse(null);
            return Optional.of(new Entry(absolute, false, size, modified));
        }
        // HEAD answers have no body, so the status alone tells a missing file from a failure.
        if (file.statusCode() != 404) throw client.failure(file.statusCode(), null);
        var directory = client.send("stat", () -> HttpRequest.newBuilder(directories(absolute, ""))
                .method("HEAD", BodyPublishers.noBody()), BodyHandlers.discarding());
        if (directory.statusCode() == 404) return Optional.empty();
        if (directory.statusCode() != 200) throw client.failure(directory.statusCode(), null);
        return Optional.of(new Entry(absolute, true, 0, null));
    }

    private static Instant httpDate(String value) {
        try {
            return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }

    @Override
    void list(String absolute, int limit, Consumer<Entry> visitor) throws IOException {
        String token = null;
        do {
            String query = "?page_size=" + (limit > 0 ? limit : 1000) + (token == null ? "" : "&page_token=" + UrlPaths.encode(token));
            var response = client.send("list", () -> HttpRequest.newBuilder(directories(absolute, query)),
                    BodyHandlers.ofByteArray());
            if (response.statusCode() == 404) return;
            client.requireSuccess(response);
            JsonNode page = Json.parse(response.body(), client.service());
            for (JsonNode item : page.path("contents")) {
                boolean directory = item.path("is_directory").asBoolean();
                String path = Json.text(item, "path");
                if (path == null) continue;
                visitor.accept(new Entry(directory ? stripSlash(path) : path, directory, item.path("file_size").asLong(),
                        item.has("last_modified") ? Instant.ofEpochMilli(item.path("last_modified").asLong()) : null));
            }
            token = limit > 0 ? null : Json.text(page, "next_page_token");
        } while (token != null);
    }

    private static String stripSlash(String path) {
        return path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    @Override
    InputStream read(String absolute, long size) throws IOException {
        var response = client.send("openRead", () -> HttpRequest.newBuilder(files(absolute)), BodyHandlers.ofInputStream());
        client.requireSuccess(response);
        return response.body();
    }

    @Override
    void upload(String absolute, StagedData staged) throws IOException {
        if (staged.length() > MAX_UPLOAD_BYTES) {
            throw new StorageException(Reason.UNSUPPORTED, "The Databricks Files API accepts files of up to 5 GiB");
        }
        // Creating a directory that exists succeeds, and creates its missing parents.
        String parent = parentOf(absolute);
        client.requireSuccess(client.send("write", () -> HttpRequest.newBuilder(directories(parent, ""))
                .PUT(BodyPublishers.noBody()), BodyHandlers.ofByteArray()));
        var response = client.send("write", () -> HttpRequest.newBuilder(URI.create(files(absolute) + "?overwrite=true"))
                .header("Content-Type", "application/octet-stream")
                .PUT(staged.inMemory() ? BodyPublishers.ofByteArray(staged.bytes()) : BodyPublishers.ofFile(staged.file())),
                BodyHandlers.ofByteArray());
        client.requireSuccess(response);
    }

    @Override
    void remove(String absolute) throws IOException {
        var response = client.send("delete", () -> HttpRequest.newBuilder(files(absolute)).DELETE(), BodyHandlers.ofByteArray());
        if (response.statusCode() != 404) client.requireSuccess(response);
    }
}
