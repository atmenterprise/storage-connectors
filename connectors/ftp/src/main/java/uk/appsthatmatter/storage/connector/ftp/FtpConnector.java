package uk.appsthatmatter.storage.connector.ftp;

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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One directory on an FTP server. Uploads are staged first, stored under {@code .koonj-transfer/}, checked for size,
 * and renamed over the target. Servers that do not rename over an existing file get that file moved aside first, and
 * moved back when the rename fails.
 */
final class FtpConnector implements Connector {
    private static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;
    private static final String STAGING_DIRECTORY = StoragePaths.trimTrailingSlashes(StoragePaths.STAGING_PREFIX);

    private final FtpEndpoint endpoint;
    private final String root;
    private final AccessRole access;
    private final ConnectorContext context;
    private final FtpPool pool;

    FtpConnector(ConnectionConfig config, FtpEndpoint endpoint, CredentialMaterial credentials, ConnectorContext context) {
        this.endpoint = endpoint;
        String trimmed = safe(StoragePaths.trimSlashes(config.location()));
        this.root = trimmed.isEmpty() ? "" : "/" + trimmed;
        this.access = config.access();
        this.context = context;
        this.pool = new FtpPool(() -> FtpSession.open(endpoint, credentials),
                Math.max(1, context.settings().integer("max-connections", 8)),
                context.settings().duration("connection-wait", Duration.ofMinutes(5)));
    }

    /** Checks a relative path and drops trailing slashes. A line break in a path would start another FTP command. */
    static String safe(String path) {
        String trimmed = StoragePaths.trimTrailingSlashes(path);
        StoragePaths.requireSafe(trimmed);
        if (FtpSession.breaksLine(trimmed)) throw new IllegalArgumentException("Use a storage path without line breaks");
        return trimmed;
    }

    private String absolute(String relative) {
        String path = root + (relative.isEmpty() ? "" : "/" + relative);
        return path.isEmpty() ? "/" : path;
    }

    private static boolean isStaging(String relative) {
        return relative.equals(STAGING_DIRECTORY) || relative.startsWith(StoragePaths.STAGING_PREFIX);
    }

    // ---- Connector

    @Override
    public StorageLocation location() {
        String host = endpoint.host().contains(":") ? "[" + endpoint.host() + "]" : endpoint.host();
        return new StorageLocation("ftp:" + host + ":" + endpoint.port(), root, false);
    }

    @Override
    public void checkConnectivity() throws IOException {
        try (var lease = pool.acquire()) {
            lease.session().ping();
        }
    }

    @Override
    public void testAccess() throws IOException {
        Optional<FtpEntry> folder = find(absolute(""));
        if (folder.isPresent() && folder.get().type() == EntryType.FILE) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "The location is a file, not a directory");
        }
        if (access.reads()) {
            if (folder.isEmpty() && !access.writes()) throw new StorageException(Reason.NOT_FOUND, "The directory does not exist");
            Optional<FtpEntry> sample = folder.isEmpty() ? Optional.empty() : members(absolute("")).stream()
                    .filter(entry -> entry.type() == EntryType.FILE && entry.size() > 0 && addressable(entry.name()))
                    .findFirst();
            if (sample.isPresent()) {
                try (InputStream in = openRead(sample.get().name(), -1)) {
                    in.read();
                }
            }
        }
        if (access.writes()) {
            String probe = StoragePaths.STAGING_PREFIX + UUID.randomUUID();
            write(probe, new ByteArrayInputStream(new byte[]{42}), 1, WriteOptions.DEFAULT);
            try (InputStream in = openRead(probe, 1)) {
                if (in.read() != 42) throw new StorageException(Reason.OTHER, "FTP probe readback failed");
            } finally {
                delete(probe);
            }
        }
    }

    /** Whether a listed name can be asked for: it is a valid path, and was UTF-8. */
    private static boolean addressable(String name) {
        try {
            return !safe(name).isEmpty() && name.indexOf('\uFFFD') < 0;
        } catch (IllegalArgumentException unsafe) {
            return false;
        }
    }

    private Optional<FtpEntry> find(String absolute) throws IOException {
        try (var lease = pool.acquire()) {
            return lease.session().stat(absolute);
        }
    }

    private List<FtpEntry> members(String absolute) throws IOException {
        try (var lease = pool.acquire()) {
            return lease.session().list(absolute);
        }
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        String safe = safe(path);
        return find(absolute(safe)).map(entry -> entry.info(safe));
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        String start = safe(subPath);
        Optional<FtpEntry> first;
        try (var lease = pool.acquire()) {
            // A link is not followed, except the connection's own directory, which is what the user chose.
            Optional<FtpEntry> link = start.isEmpty() ? Optional.empty() : lease.session().link(absolute(start));
            first = link.isPresent() ? link : lease.session().stat(absolute(start));
            if (first.isEmpty()) lease.session().requireMissing(absolute(start));
        }
        if (first.isEmpty()) return;
        boolean descend = first.get().type() == EntryType.DIRECTORY || start.isEmpty() && first.get().type() == EntryType.SYMLINK;
        if (!isStaging(start) && !(start.isEmpty() && descend)) visitor.accept(first.get().info(start));
        if (!descend) return;
        var folders = new ArrayDeque<String>();
        folders.add(start);
        while (!folders.isEmpty()) {
            String folder = folders.poll();
            // The visitor runs without a connection held, so it can use the connector itself.
            for (FtpEntry entry : members(absolute(folder))) {
                String name = entry.name();
                if (name.isEmpty() || name.indexOf('/') >= 0 || name.equals(".") || name.equals("..")) {
                    throw new StorageException(Reason.COMMUNICATION, "The FTP server listed an invalid file name");
                }
                String relative = StoragePaths.join(folder, name);
                if (isStaging(relative)) continue;
                visitor.accept(entry.info(relative));
                if (entry.type() == EntryType.DIRECTORY) folders.add(relative);
            }
        }
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        FtpEntry entry = find(absolute(safe(path)))
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        return new FileAttributes(entry.owner(), null, null, null, null, null, null);
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        String absolute = absolute(safe(path));
        var lease = pool.acquire();
        try {
            FtpSession session = lease.session();
            return new FtpInputStream(lease, session, session.read(absolute), size);
        } catch (IOException | RuntimeException failure) {
            lease.close();
            throw failure;
        }
    }

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        String safe = safe(path);
        if (safe.isEmpty()) throw new StorageException(Reason.INVALID_CONFIGURATION, "Enter a file path");
        String target = absolute(safe);
        String staging = absolute(StoragePaths.STAGING_PREFIX + UUID.randomUUID());
        // One connection does all of it, so that a finished upload does not wait for another connection.
        try (var staged = StagedData.stage(data, length, MEMORY_FILE_LIMIT, context.stagingDirectory(), List.of());
             var lease = pool.acquire()) {
            try {
                lease.session().makeDirectories(absolute(STAGING_DIRECTORY));
                lease.session().write(staging, staged);
                replace(lease, staging, target, length);
            } catch (IOException | RuntimeException failure) {
                try {
                    lease.session().delete(staging);
                } catch (IOException | RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
    }

    private void replace(FtpPool.Lease lease, String staging, String target, long length) throws IOException {
        Optional<FtpEntry> existing = lease.session().stat(target);
        if (existing.isPresent() && (existing.get().type() != EntryType.FILE || lease.session().link(target).isPresent())) {
            throw new StorageException(Reason.CONFLICT, "A directory or link is in the way");
        }
        lease.session().makeDirectories(target.substring(0, target.lastIndexOf('/')));
        if (move(lease, staging, target, length)) return;
        if (existing.isEmpty()) throw lease.session().refusal("move the upload into place");
        // Many servers refuse to rename over a file; move it aside first.
        String previous = staging + "-previous";
        long previousLength = existing.get().size();
        try {
            if (!move(lease, target, previous, previousLength)) throw lease.session().refusal("replace the file");
            if (!move(lease, staging, target, length)) throw lease.session().refusal("replace the file");
        } catch (IOException | RuntimeException failure) {
            rollBack(lease, previous, target, previousLength, failure);
            throw failure;
        }
        try {
            lease.session().delete(previous);
        } catch (IOException | RuntimeException leftover) {
            context.logger().log(System.Logger.Level.WARNING, "Could not remove the replaced FTP file {0}", previous);
        }
    }

    private void rollBack(FtpPool.Lease lease, String previous, String target, long length, Exception failure) {
        try {
            if (lease.session().stat(previous).isEmpty()) return; // It was not moved.
            if (move(lease, previous, target, length)) return;
        } catch (IOException | RuntimeException rollback) {
            failure.addSuppressed(rollback);
        }
        context.logger().log(System.Logger.Level.ERROR, "The previous FTP file may still be at {0}", previous);
    }

    /**
     * Renames a file; returns whether the server did. When the connection breaks before the server answers, looks for
     * the file to find out.
     */
    private boolean move(FtpPool.Lease lease, String from, String to, long length) throws IOException {
        FtpSession session = lease.session();
        try {
            return session.rename(from, to);
        } catch (IOException failure) {
            if (!session.broken()) throw failure;
            try {
                FtpSession fresh = lease.session();
                if (fresh.stat(from).isEmpty() && fresh.stat(to).filter(entry -> entry.size() == length).isPresent()) return true;
            } catch (IOException | RuntimeException unknown) {
                failure.addSuppressed(unknown);
            }
            throw failure;
        }
    }

    @Override
    public void delete(String path) throws IOException {
        String absolute = absolute(safe(path));
        try (var lease = pool.acquire()) {
            Optional<FtpEntry> entry = lease.session().stat(absolute);
            if (lease.session().link(absolute).isPresent() || entry.isPresent() && entry.get().type() != EntryType.FILE) {
                throw new StorageException(Reason.UNSUPPORTED, "Only files can be deleted");
            }
            if (entry.isEmpty()) {
                lease.session().requireMissing(absolute);
                return;
            }
            lease.session().delete(absolute);
        }
    }

    @Override
    public void close() { pool.close(); }
}
