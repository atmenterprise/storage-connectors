package uk.appsthatmatter.storage.connector.webdav;

import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.FileAttributes;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;
import uk.appsthatmatter.storage.connector.api.util.StagedData;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;
import uk.appsthatmatter.storage.connector.rest.HttpUrls;
import uk.appsthatmatter.storage.connector.rest.RemotePaths;
import uk.appsthatmatter.storage.connector.rest.RestClient;
import uk.appsthatmatter.storage.connector.rest.UrlPaths;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * One folder of a WebDAV server. Folders are walked one level at a time ({@code Depth: 1}), because many servers
 * refuse {@code Depth: infinity}. Requests only ever go to URLs built from the configured one: addresses in listings
 * are used for their names alone, and redirects are not followed.
 *
 * <p>Uploads are staged first, sent to a file under {@code .koonj-transfer/}, checked for size, and moved over the
 * target.
 */
final class WebDavConnector implements Connector {
    private static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;
    private static final Pattern ABSOLUTE_URL = Pattern.compile("(?i)https?://[^/]*(.*)", Pattern.DOTALL);
    private static final byte[] PROPERTIES = ("""
            <?xml version="1.0" encoding="utf-8"?>
            <propfind xmlns="DAV:"><prop><resourcetype/><getcontentlength/><getlastmodified/><creationdate/></prop></propfind>
            """).getBytes(StandardCharsets.UTF_8);

    /** {@code name} is empty for the resource that was asked about, or the name of one of its children. */
    private record Entry(String name, Multistatus.Response response) {}

    private final URI endpoint;
    private final String base;
    /** The decoded path segments of the endpoint. */
    private final List<String> baseSegments;
    /** The connection's folder below the endpoint: empty, or starting with a slash. */
    private final String root;
    private final AccessRole access;
    private final ConnectorContext context;
    private final RestClient client;

    WebDavConnector(ConnectionConfig config, URI endpoint, CredentialMaterial.Secrets secrets, ConnectorContext context)
            throws IOException {
        this.endpoint = endpoint;
        this.base = endpoint.toASCIIString();
        this.baseSegments = segments(endpoint.getRawPath());
        String trimmed = StoragePaths.trimSlashes(config.location());
        StoragePaths.requireSafe(trimmed);
        this.root = trimmed.isEmpty() ? "" : "/" + trimmed;
        this.access = config.access();
        this.context = context;
        // Error bodies are XML or HTML, so there is no code to show.
        this.client = new RestClient("WebDAV", request -> authenticate(request, secrets), context, body -> null);
    }

    private static void authenticate(HttpRequest.Builder request, CredentialMaterial.Secrets secrets) {
        // One snapshot, so a rotation cannot pair a user name with another password.
        var values = secrets.current();
        var snapshot = new CredentialMaterial.Secrets(secrets.kind(), () -> values);
        String pair = snapshot.require("username") + ":" + snapshot.require("password");
        request.setHeader("Authorization", "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8)));
    }

    // ---- Requests

    /** {@code relative} below the endpoint: empty for the endpoint itself, otherwise starting with a slash. */
    private String absolute(String relative) { return root + (relative.isEmpty() ? "" : "/" + relative); }

    private URI url(String absolute) { return URI.create(base + UrlPaths.encodePath(absolute)); }

    private static HttpRequest.Builder request(URI uri) {
        // Over plain HTTP the JDK would otherwise ask every server to upgrade to HTTP/2, which some mishandle.
        return HttpRequest.newBuilder(uri).version(HttpClient.Version.HTTP_1_1);
    }

    /** Fails unless the request succeeded for every resource it affected: a 207 can carry failures. */
    private void requireDone(HttpResponse<byte[]> response) throws IOException {
        refuseRedirect(response);
        client.requireSuccess(response);
        if (response.statusCode() != 207) return;
        for (var part : Multistatus.parse(response.body())) {
            if (part.status() >= 300) throw client.failure(part.status(), null);
        }
    }

    private static void refuseRedirect(HttpResponse<?> response) throws StorageException {
        int status = response.statusCode();
        if (status < 300 || status >= 400) return;
        RestClient.discard(response);
        throw new StorageException(Reason.INVALID_CONFIGURATION,
                "The WebDAV server redirected the request; enter the final WebDAV URL", status, null);
    }

    /** The properties of a resource and, with {@code depth} 1, its children. Empty when it does not exist. */
    private Optional<List<Entry>> find(String absolute, int depth) throws IOException {
        URI uri = url(absolute + (absolute.isEmpty() || depth > 0 ? "/" : ""));
        var response = find(uri, depth);
        if (isSlashRedirect(response, uri)) response = find(URI.create(uri + "/"), depth);
        int status = response.statusCode();
        if (status == 404 || status == 410) return Optional.empty();
        refuseRedirect(response);
        if (status == 405 || status == 501 || status >= 200 && status < 300 && status != 207) {
            throw new StorageException(Reason.INVALID_CONFIGURATION,
                    "The server does not offer WebDAV at this address; check the WebDAV URL", status, null);
        }
        client.requireSuccess(response);
        var parent = new ArrayList<>(baseSegments);
        parent.addAll(segments(UrlPaths.encodePath(absolute)));
        var entries = new ArrayList<Entry>();
        for (var part : Multistatus.parse(response.body())) {
            Optional<String> name = name(parent, part.href());
            if (name.isEmpty()) continue;
            if (part.status() == 404 || part.status() == 410) {
                if (name.get().isEmpty()) return Optional.empty();
                continue;
            }
            if (part.status() >= 300) throw client.failure(part.status(), null);
            entries.add(new Entry(name.get(), part));
        }
        return Optional.of(entries);
    }

    private HttpResponse<byte[]> find(URI uri, int depth) throws IOException {
        return client.send("propfind", () -> request(uri).header("Depth", String.valueOf(depth))
                .header("Content-Type", "application/xml; charset=utf-8")
                .method("PROPFIND", BodyPublishers.ofByteArray(PROPERTIES)), BodyHandlers.ofByteArray());
    }

    /** Whether the server only wants a trailing slash, as Apache does for folders. */
    private boolean isSlashRedirect(HttpResponse<?> response, URI uri) throws IOException {
        int status = response.statusCode();
        if (status < 300 || status >= 400 || uri.getRawPath().endsWith("/")
                || response.headers().firstValue("Location").isEmpty()) return false;
        String target = client.location(response).getRawPath();
        return target != null && target.endsWith("/") && segments(target).equals(segments(uri.getRawPath()));
    }

    /**
     * The name of the child of {@code parent} that {@code href} addresses: empty text for the parent itself, and
     * nothing for deeper descendants, which some servers list as well. Fails for addresses outside the parent.
     */
    private Optional<String> name(List<String> parent, String href) throws IOException {
        String path = href;
        var absolute = ABSOLUTE_URL.matcher(href);
        if (absolute.matches()) {
            // Behind a proxy the server may not know its public scheme and port, so only the host is compared.
            String authority = href.substring(href.indexOf("//") + 2, absolute.start(1));
            String host = authority.replaceFirst(":\\d*$", "");
            if (!host.equalsIgnoreCase(endpoint.getHost())) throw outside();
            path = absolute.group(1);
        } else if (!href.startsWith("/")) {
            throw outside();
        }
        int query = path.indexOf('?');
        List<String> segments = segments(query < 0 ? path : path.substring(0, query));
        if (segments.size() < parent.size()) throw outside();
        for (int i = 0; i < parent.size(); i++) {
            // Servers that ignore case may answer with the case they stored.
            if (!segments.get(i).equalsIgnoreCase(parent.get(i))) throw outside();
        }
        if (segments.size() > parent.size() + 1) return Optional.empty();
        return Optional.of(segments.size() == parent.size() ? "" : segments.getLast());
    }

    private static StorageException outside() {
        return new StorageException(Reason.OTHER, "The WebDAV server listed an address outside the requested folder");
    }

    /** The decoded segments of a percent-encoded URL path, without empty ones. */
    private static List<String> segments(String rawPath) throws StorageException {
        var segments = new ArrayList<String>();
        if (rawPath == null) return segments;
        for (String raw : rawPath.split("/")) {
            if (raw.isEmpty()) continue;
            String segment = decode(raw);
            if (segment.equals(".") || segment.equals("..") || segment.indexOf('/') >= 0 || segment.indexOf('\0') >= 0) {
                throw outside();
            }
            segments.add(segment);
        }
        return segments;
    }

    private static String decode(String segment) throws StorageException {
        byte[] bytes = segment.getBytes(StandardCharsets.UTF_8);
        var out = new ByteArrayOutputStream(bytes.length);
        for (int i = 0; i < bytes.length; i++) {
            int high = bytes[i] == '%' && i + 2 < bytes.length ? Character.digit(bytes[i + 1], 16) : -1;
            int low = high >= 0 ? Character.digit(bytes[i + 2], 16) : -1;
            if (low >= 0) {
                out.write(high << 4 | low);
                i += 2;
            } else {
                out.write(bytes[i]);
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
        } catch (CharacterCodingException invalid) {
            throw new StorageException(Reason.OTHER, "The WebDAV server listed a name that is not valid UTF-8");
        }
    }

    private Optional<Multistatus.Response> status(String absolute) throws IOException {
        var entries = find(absolute, 0);
        if (entries.isEmpty()) return Optional.empty();
        return Optional.of(entries.get().stream().filter(entry -> entry.name().isEmpty()).findFirst()
                .orElseThrow(() -> new StorageException(Reason.OTHER, "The WebDAV server did not describe the file")).response());
    }

    /** The status of the connection's folder. Fails when it is missing because the endpoint is. */
    private Optional<Multistatus.Response> folder() throws IOException {
        var folder = status(root);
        if (folder.isEmpty() && (root.isEmpty() || status("").isEmpty())) {
            throw new StorageException(Reason.NOT_FOUND, "There is no WebDAV folder at the WebDAV URL");
        }
        return folder;
    }

    private static ScannedFileInfo info(String relative, Multistatus.Response response) throws StorageException {
        Instant modified = modified(response.properties().get("getlastmodified"));
        if (response.collection()) {
            return new ScannedFileInfo(relative, 0, modified, null, null, EntryType.DIRECTORY, null);
        }
        return ScannedFileInfo.file(relative, size(response), modified);
    }

    private static long size(Multistatus.Response response) throws StorageException {
        try {
            long size = Long.parseLong(response.properties().getOrDefault("getcontentlength", ""));
            if (size >= 0) return size;
        } catch (NumberFormatException missing) {
            // Reported below: a made-up size could pass for an empty file.
        }
        throw new StorageException(Reason.OTHER, "The WebDAV server did not report the size of a file");
    }

    private static Instant modified(String value) {
        try {
            return value == null ? null : ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    /** {@code null} also for the epoch, which servers send when they do not know the date. */
    private static Instant created(String value) {
        try {
            Instant created = value == null ? null : OffsetDateTime.parse(value).toInstant();
            return created == null || created.getEpochSecond() <= 0 ? null : created;
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    // ---- Connector

    @Override
    public StorageLocation location() {
        String path = (baseSegments.isEmpty() ? "" : "/" + String.join("/", baseSegments)) + root;
        return new StorageLocation("webdav:" + HttpUrls.origin(endpoint), path, false);
    }

    @Override
    public void checkConnectivity() throws IOException {
        folder();
    }

    @Override
    public void testAccess() throws IOException {
        var folder = folder();
        if (folder.isPresent() && !folder.get().collection()) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "The location is a file, not a folder");
        }
        if (access.reads()) {
            if (folder.isEmpty() && !access.writes()) throw new StorageException(Reason.NOT_FOUND, "The folder does not exist");
            for (Entry entry : folder.isPresent() ? find(root, 1).orElse(List.of()) : List.<Entry>of()) {
                if (entry.name().isEmpty() || entry.response().collection() || size(entry.response()) == 0) continue;
                try (InputStream in = read(absolute(entry.name()), -1)) {
                    in.read();
                }
                break;
            }
        }
        if (access.writes()) {
            String probe = StoragePaths.STAGING_PREFIX + UUID.randomUUID();
            write(probe, new ByteArrayInputStream(new byte[]{42}), 1, WriteOptions.DEFAULT);
            try (InputStream in = openRead(probe, 1)) {
                if (in.read() != 42) throw new StorageException(Reason.OTHER, "WebDAV probe readback failed");
            } finally {
                delete(probe);
            }
        }
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        String safe = RemotePaths.safe(path);
        var status = status(absolute(safe));
        return status.isEmpty() ? Optional.empty() : Optional.of(info(safe, status.get()));
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        String start = RemotePaths.safe(subPath);
        if (RemotePaths.isStaging(start)) return;
        var first = status(absolute(start));
        if (first.isEmpty()) return;
        if (!start.isEmpty() || !first.get().collection()) visitor.accept(info(start, first.get()));
        if (!first.get().collection()) return;
        var folders = new ArrayDeque<String>();
        folders.add(start);
        while (!folders.isEmpty()) {
            String folder = folders.poll();
            for (Entry entry : find(absolute(folder), 1).orElse(List.of())) {
                String relative = RemotePaths.join(folder, entry.name());
                if (entry.name().isEmpty() || RemotePaths.isStaging(relative)) continue;
                if (entry.name().indexOf('\\') >= 0) {
                    context.logger().log(System.Logger.Level.WARNING,
                            "Skipped a WebDAV entry whose name contains a backslash, in folder {0}", "/" + folder);
                    continue;
                }
                visitor.accept(info(relative, entry.response()));
                if (entry.response().collection()) folders.add(relative);
            }
        }
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        var status = status(absolute(RemotePaths.safe(path)))
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        return new FileAttributes(null, created(status.properties().get("creationdate")), null, null, null, null, null);
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        String absolute = absolute(file(path));
        // Some servers answer GET on a folder with a page about it. With a known size, that cannot pass for the file.
        if (size < 0 && status(absolute).filter(Multistatus.Response::collection).isPresent()) throw notAFile();
        return read(absolute, size);
    }

    private static StorageException notAFile() {
        return new StorageException(Reason.UNSUPPORTED, "Only files can be read");
    }

    private static String file(String path) throws StorageException {
        String safe = RemotePaths.safe(path);
        if (safe.isEmpty()) throw new StorageException(Reason.INVALID_CONFIGURATION, "Enter a file path");
        return safe;
    }

    private InputStream read(String absolute, long size) throws IOException {
        URI uri = url(absolute);
        var response = client.send("openRead", () -> request(uri), BodyHandlers.ofInputStream());
        if (isSlashRedirect(response, uri)) {
            RestClient.discard(response);
            throw notAFile();
        }
        refuseRedirect(response);
        if (response.statusCode() == 404) {
            RestClient.discard(response);
            throw new StorageException(Reason.NOT_FOUND, "File not found");
        }
        client.requireSuccess(response);
        long length = response.headers().firstValueAsLong("Content-Length").orElse(-1);
        if (size >= 0 && length >= 0 && length != size) {
            RestClient.discard(response);
            throw new StorageException(Reason.CONFLICT, "The file no longer has the expected size");
        }
        return new SizedInputStream(response.body(), size >= 0 ? size : length);
    }

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        String target = absolute(file(path));
        try (var staged = StagedData.stage(data, length, MEMORY_FILE_LIMIT, context.stagingDirectory(), List.of())) {
            createFolder(absolute(RemotePaths.STAGING_DIRECTORY));
            String staging = absolute(StoragePaths.STAGING_PREFIX + UUID.randomUUID());
            try {
                upload(staging, staged);
                var stored = status(staging);
                if (stored.isEmpty() || size(stored.get()) != length) {
                    throw new StorageException(Reason.OTHER, "The WebDAV server stored a different size than was sent");
                }
                createFolder(RemotePaths.parent(target));
                replace(staging, target);
            } catch (IOException | RuntimeException failure) {
                // An interrupted transfer could not send the request that removes its upload.
                boolean interrupted = Thread.interrupted();
                try {
                    remove(staging);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                } finally {
                    if (interrupted) Thread.currentThread().interrupt();
                }
                throw failure;
            }
        }
    }

    private void upload(String absolute, StagedData staged) throws IOException {
        URI uri = url(absolute);
        requireDone(client.send("write", () -> request(uri).header("Content-Type", "application/octet-stream")
                .PUT(staged.inMemory() ? BodyPublishers.ofByteArray(staged.bytes()) : BodyPublishers.ofFile(staged.file())),
                BodyHandlers.ofByteArray()));
    }

    /** Creates a folder and the ones above it, which servers do not do themselves. */
    private void createFolder(String absolute) throws IOException {
        var existing = status(absolute);
        if (existing.isPresent()) {
            if (!existing.get().collection()) throw new StorageException(Reason.CONFLICT, "A file is in the way of a folder");
            return;
        }
        if (absolute.isEmpty()) throw new StorageException(Reason.NOT_FOUND, "There is no WebDAV folder at the WebDAV URL");
        createFolder(RemotePaths.parent(absolute));
        URI uri = url(absolute + "/");
        var response = client.send("write", () -> request(uri).method("MKCOL", BodyPublishers.noBody()), BodyHandlers.ofByteArray());
        // 405: something is there already, such as the folder another transfer has just created.
        if (response.statusCode() != 405) requireDone(response);
    }

    /**
     * Moves the upload over the target. Replacing deletes whatever is at the target, folders included, so the server
     * is only allowed to replace what was seen to be a file.
     */
    private void replace(String staging, String target) throws IOException {
        for (int attempt = 0; ; attempt++) {
            var existing = status(target);
            if (existing.isPresent() && existing.get().collection()) {
                throw new StorageException(Reason.CONFLICT, "A folder is in the way");
            }
            var response = client.send("write", RestClient.Call.NOT_IDEMPOTENT, () -> request(url(staging))
                    .header("Destination", url(target).toString()).header("Overwrite", existing.isPresent() ? "T" : "F")
                    .method("MOVE", BodyPublishers.noBody()), BodyHandlers.ofByteArray());
            // Another writer created the target in the meantime; look again.
            if (response.statusCode() == 412 && existing.isEmpty() && attempt < 2) continue;
            requireDone(response);
            return;
        }
    }

    @Override
    public void delete(String path) throws IOException {
        String absolute = absolute(RemotePaths.safe(path));
        var status = status(absolute);
        if (status.isEmpty()) return;
        if (status.get().collection()) throw new StorageException(Reason.UNSUPPORTED, "Only files can be deleted");
        remove(absolute);
    }

    private void remove(String absolute) throws IOException {
        URI uri = url(absolute);
        var response = client.send("delete", () -> request(uri).DELETE(), BodyHandlers.ofByteArray());
        if (response.statusCode() != 404) requireDone(response);
    }
}
