package uk.appsthatmatter.storage.connector.databricks;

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
import uk.appsthatmatter.storage.connector.rest.HttpUrls;
import uk.appsthatmatter.storage.connector.rest.Json;
import uk.appsthatmatter.storage.connector.rest.RemotePaths;
import uk.appsthatmatter.storage.connector.rest.RestClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * A Databricks connector over absolute paths. Subclasses implement the storage calls; this class maps paths
 * relative to the connection to absolute ones, walks folders, checks access and stages uploads, so short and long
 * sources are refused before anything is sent.
 */
abstract class PathConnector implements Connector {
    /** One file or folder, by absolute path. */
    record Entry(String path, boolean directory, long size, Instant modified) {}

    private static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;

    protected final URI workspace;
    protected final String root;
    protected final AccessRole access;
    protected final ConnectorContext context;
    protected final RestClient client;
    private final String kind;

    PathConnector(String kind, ConnectionConfig config, URI workspace, RestClient.Auth auth, ConnectorContext context) {
        this.kind = kind;
        this.workspace = workspace;
        String trimmed = StoragePaths.trimSlashes(config.location());
        StoragePaths.requireSafe(trimmed);
        this.root = trimmed.isEmpty() ? "" : "/" + trimmed;
        this.access = config.access();
        this.context = context;
        this.client = new RestClient("Databricks", auth, context, body -> Json.text(body, "error_code"));
    }

    abstract Optional<Entry> status(String absolute) throws IOException;

    /** The entries of a folder; up to {@code limit} of them when {@code limit} is positive. Empty when it is missing. */
    abstract void list(String absolute, int limit, Consumer<Entry> visitor) throws IOException;

    abstract InputStream read(String absolute, long size) throws IOException;

    abstract void upload(String absolute, StagedData staged) throws IOException;

    abstract void remove(String absolute) throws IOException;

    /** The absolute path of a path relative to the connection. */
    String absolute(String relative) {
        String path = root + (relative.isEmpty() ? "" : "/" + relative);
        return path.isEmpty() ? "/" : path;
    }

    private String relative(String absolute) {
        String prefix = root + "/";
        if (!absolute.startsWith(prefix)) throw new IllegalStateException("Databricks returned a path outside the folder");
        return absolute.substring(prefix.length());
    }

    private static ScannedFileInfo info(String relative, Entry entry) {
        return new ScannedFileInfo(relative, entry.directory() ? 0 : entry.size(), entry.modified(), null, null,
                entry.directory() ? EntryType.DIRECTORY : EntryType.FILE, null);
    }

    @Override
    public StorageLocation location() {
        return new StorageLocation("databricks:" + HttpUrls.origin(workspace) + "/" + kind, root, false);
    }

    @Override
    public void checkConnectivity() throws IOException {
        status(absolute(""));
    }

    @Override
    public void testAccess() throws IOException {
        Optional<Entry> folder = status(absolute(""));
        if (folder.isPresent() && !folder.get().directory()) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "The location is a file, not a folder");
        }
        if (access.reads()) {
            if (folder.isEmpty() && !access.writes()) throw new StorageException(Reason.NOT_FOUND, "The folder does not exist");
            var sample = new Entry[1];
            if (folder.isPresent()) list(absolute(""), 10, entry -> { if (!entry.directory() && entry.size() > 0) sample[0] = entry; });
            if (sample[0] != null) {
                try (InputStream in = read(sample[0].path(), sample[0].size())) {
                    in.read();
                }
            }
        }
        if (access.writes()) {
            String probe = StoragePaths.STAGING_PREFIX + UUID.randomUUID();
            write(probe, new ByteArrayInputStream(new byte[]{42}), 1, WriteOptions.DEFAULT);
            try (InputStream in = openRead(probe, 1)) {
                if (in.read() != 42) throw new StorageException(Reason.OTHER, "Databricks probe readback failed");
            } finally {
                delete(probe);
            }
        }
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        String safe = RemotePaths.safe(path);
        return status(absolute(safe)).map(entry -> info(safe, entry));
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        String start = RemotePaths.safe(subPath);
        Optional<Entry> first = status(absolute(start));
        if (first.isEmpty()) return;
        if (!first.get().directory()) {
            if (!RemotePaths.isStaging(start)) visitor.accept(info(start, first.get()));
            return;
        }
        if (!start.isEmpty()) visitor.accept(info(start, first.get()));
        var folders = new ArrayDeque<String>();
        folders.add(absolute(start));
        while (!folders.isEmpty()) {
            list(folders.poll(), 0, entry -> {
                String relative = relative(entry.path());
                if (RemotePaths.isStaging(relative)) return;
                visitor.accept(info(relative, entry));
                if (entry.directory()) folders.add(entry.path());
            });
        }
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        String absolute = absolute(RemotePaths.safe(path));
        Entry entry = status(absolute).filter(found -> !found.directory())
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        return read(absolute, entry.size());
    }

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        String safe = RemotePaths.safe(path);
        if (safe.isEmpty()) throw new StorageException(Reason.INVALID_CONFIGURATION, "Enter a file path");
        try (var staged = StagedData.stage(data, length, MEMORY_FILE_LIMIT, context.stagingDirectory(), List.of())) {
            upload(absolute(safe), staged);
        }
    }

    @Override
    public void delete(String path) throws IOException {
        String absolute = absolute(RemotePaths.safe(path));
        Optional<Entry> entry = status(absolute);
        if (entry.isEmpty()) return;
        if (entry.get().directory()) throw new StorageException(Reason.UNSUPPORTED, "Only files can be deleted");
        remove(absolute);
    }

    static String parentOf(String absolute) {
        int slash = absolute.lastIndexOf('/');
        return slash <= 0 ? "/" : absolute.substring(0, slash);
    }
}
