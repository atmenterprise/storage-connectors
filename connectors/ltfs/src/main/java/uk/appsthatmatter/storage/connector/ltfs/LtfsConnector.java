package uk.appsthatmatter.storage.connector.ltfs;

import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.storage.Commit;
import uk.appsthatmatter.storage.connector.api.storage.FileAttributes;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageCapacity;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;
import uk.appsthatmatter.storage.connector.local.LocalConnector;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/**
 * A mounted LTFS volume. Files are handled by {@link LocalConnector}, except for what tape needs differently:
 *
 * <ul>
 *   <li>Every operation first checks that the root is on an LTFS volume, so nothing is written to the directory
 *       underneath a tape that is not mounted.
 *   <li>Data goes to tape once. {@link LocalConnector} backs up a file it replaces by copying it when hard links are
 *       missing, as on LTFS; here files are only ever renamed.
 *   <li>There are no stubs: the volume is an archive target only.
 * </ul>
 */
final class LtfsConnector implements Connector {
    /** LTFS mounts with {@code fsname=ltfs:<device>}. Its filesystem type is only the generic {@code fuse}. */
    private static final String LTFS_NAME = "ltfs:";
    // Scans of LocalConnector skip files named like its own staging files.
    private static final String TEMP_PREFIX = ".koonj-transfer-";
    private static final String TEMP_SUFFIX = ".koonj.tmp";

    /** The name of a stub marker, which {@link LocalConnector} would not read back as an ordinary file. */
    private static final String MARKER_SUFFIX = ".koonj.symlink";

    private final Path configuredRoot;
    private final LocalConnector files;
    private final FileStoreName fileStoreName;
    private final System.Logger log;
    /** Held while files are renamed, so that rolling back one transfer cannot undo another. */
    private final ReentrantLock renaming = new ReentrantLock();

    /** Reports the name of the file store holding a path, such as {@code ltfs:/dev/sg43} or {@code /dev/sda1}. */
    @FunctionalInterface
    interface FileStoreName {
        String of(Path path) throws IOException;
    }

    @FunctionalInterface
    private interface FileOperation<T> {
        T run() throws IOException;
    }

    LtfsConnector(Path root, AccessRole access, ConnectorContext context, FileStoreName fileStoreName) {
        this.configuredRoot = root;
        this.files = new LocalConnector(root, access, context);
        this.fileStoreName = fileStoreName;
        this.log = context.logger();
    }

    /** The real path of the root, checked on every call: tapes are unmounted far more often than disks. */
    private Path mountedRoot() throws IOException {
        Path root;
        try {
            root = files.root();
        } catch (StorageException missing) {
            // A folder on the tape is missing too when the tape is not mounted. Do not report that as NOT_FOUND.
            if (missing.reason() == Reason.NOT_FOUND && !parentOnLtfs()) throw notMounted(missing);
            throw missing;
        }
        if (!isLtfs(translate(() -> fileStoreName.of(root)))) throw notMounted(null);
        return root;
    }

    private boolean parentOnLtfs() {
        for (Path parent = configuredRoot.getParent(); parent != null; parent = parent.getParent()) {
            if (!Files.isDirectory(parent)) continue;
            try {
                return isLtfs(fileStoreName.of(parent));
            } catch (IOException unavailable) {
                return false;
            }
        }
        return false;
    }

    private static boolean isLtfs(String name) {
        return name != null && name.startsWith(LTFS_NAME);
    }

    private static StorageException notMounted(IOException cause) {
        return new StorageException(Reason.INVALID_CONFIGURATION,
                "The storage root is not on a mounted LTFS volume. Mount the tape with LTFS and try again", cause);
    }

    private <T> T onVolume(FileOperation<T> operation) throws IOException {
        mountedRoot();
        return translate(operation);
    }

    private static <T> T translate(FileOperation<T> operation) throws IOException {
        try {
            return operation.run();
        } catch (StorageException failure) {
            throw failure;
        } catch (NoSuchFileException | NotDirectoryException failure) {
            throw new StorageException(Reason.NOT_FOUND, "The file was not found on the LTFS volume", failure);
        } catch (AccessDeniedException failure) {
            throw new StorageException(Reason.ACCESS_DENIED, "The LTFS volume denied access", failure);
        } catch (FileAlreadyExistsException failure) {
            throw new StorageException(Reason.CONFLICT, "A file is in the way of a folder on the LTFS volume", failure);
        } catch (IOException failure) {
            // The message of a FileSystemException holds host paths; its reason does not.
            String detail = failure instanceof FileSystemException file ? file.getReason() : failure.getMessage();
            throw new StorageException(Reason.OTHER,
                    "The LTFS volume reported an error" + (detail == null ? "" : ": " + detail), failure);
        }
    }

    @Override
    public StorageLocation location() throws IOException {
        return onVolume(files::location);
    }

    @Override
    public void checkConnectivity() throws IOException {
        onVolume(() -> {
            files.checkConnectivity();
            return null;
        });
    }

    @Override
    public void testAccess() throws IOException {
        onVolume(() -> {
            files.testAccess();
            return null;
        });
    }

    @Override
    public Optional<StorageCapacity> capacity() throws IOException {
        return onVolume(files::capacity);
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        onVolume(() -> {
            files.visitFiles(subPath, visitor);
            return null;
        });
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        return onVolume(() -> files.stat(path));
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        return onVolume(() -> files.attributes(path));
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        StoragePaths.requireSafe(path);
        var attributes = find(mountedRoot().resolve(path));
        if (attributes == null) throw new StorageException(Reason.NOT_FOUND, "The file was not found on the LTFS volume");
        if (!attributes.isRegularFile()) {
            throw new StorageException(Reason.UNSUPPORTED, "Only files can be read, not folders or links");
        }
        return translate(() -> files.openRead(path, size));
    }

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        Path target = target(path);
        Path staging = stage(path, target, data, length);
        renaming.lock();
        try {
            translate(() -> Files.move(staging, target, ATOMIC_MOVE, REPLACE_EXISTING));
        } catch (Throwable failure) {
            remove(staging);
            throw failure;
        } finally {
            renaming.unlock();
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>The previous file waits under a hidden staging name until the commit succeeds. If the process stops before
     * then, it stays there.
     */
    @Override
    public void restore(String path, InputStream data, long length, Commit commit) throws IOException {
        Path target = target(path);
        Path staging = stage(path, target, data, length);
        renaming.lock();
        try {
            install(staging, target, commit);
        } finally {
            renaming.unlock();
        }
    }

    private void install(Path staging, Path target, Commit commit) throws IOException {
        Path previous = null;
        boolean replaced = false;
        try {
            if (find(target) != null) {
                Path aside = target.resolveSibling(temporaryName());
                translate(() -> Files.move(target, aside, ATOMIC_MOVE));
                previous = aside;
            }
            translate(() -> Files.move(staging, target, ATOMIC_MOVE, REPLACE_EXISTING));
            replaced = true;
            commit.run();
        } catch (Throwable failure) {
            try {
                if (previous != null) {
                    Files.move(previous, target, ATOMIC_MOVE, REPLACE_EXISTING);
                } else if (replaced) {
                    Files.deleteIfExists(target);
                }
            } catch (IOException | RuntimeException rollback) {
                failure.addSuppressed(rollback);
                if (previous != null) {
                    log.log(System.Logger.Level.ERROR, "Could not put back the previous file on the LTFS volume. It is "
                            + "kept as " + previous.getFileName() + " in the same folder", rollback);
                }
            }
            if (!replaced) remove(staging);
            throw failure;
        }
        if (previous != null) remove(previous);
    }

    /** The absolute path to write to. {@link LocalConnector} checks its parent folders when the data is staged. */
    private Path target(String path) throws IOException {
        StoragePaths.requireSafe(path);
        Path target = mountedRoot().resolve(path);
        if (target.getFileName().toString().endsWith(MARKER_SUFFIX)) {
            throw new StorageException(Reason.UNSUPPORTED,
                    "Files named *" + MARKER_SUFFIX + " are stub markers and cannot be stored on tape");
        }
        var existing = find(target);
        if (existing != null && existing.isDirectory()) {
            throw new StorageException(Reason.CONFLICT, "Cannot replace a folder with a file");
        }
        return target;
    }

    /** The attributes of the entry itself, not of a link's target, or {@code null} when there is none. */
    private static BasicFileAttributes find(Path path) throws IOException {
        return translate(() -> {
            try {
                return Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
            } catch (NoSuchFileException missing) {
                return null;
            } catch (FileSystemException failure) {
                // Nothing exists below a file, but the platform reports that as a general error.
                if (Files.isRegularFile(path.getParent(), NOFOLLOW_LINKS)) return null;
                throw failure;
            }
        });
    }

    /** Writes the data next to {@code target}, where it can be renamed into place. Leaves nothing behind on failure. */
    private Path stage(String path, Path target, InputStream data, long length) throws IOException {
        String name = temporaryName();
        String staging = path.substring(0, path.lastIndexOf('/') + 1) + name;
        var source = new SourceStream(data, length);
        try {
            translate(() -> {
                files.write(staging, source, length, WriteOptions.DEFAULT);
                return null;
            });
        } catch (IOException failure) {
            if (source.failure != null) throw source.failure;
            throw failure;
        }
        return target.resolveSibling(name);
    }

    private static String temporaryName() {
        return TEMP_PREFIX + UUID.randomUUID() + TEMP_SUFFIX;
    }

    private void remove(Path temporary) {
        try {
            Files.deleteIfExists(temporary);
        } catch (IOException failure) {
            log.log(System.Logger.Level.WARNING, "Could not remove a temporary file from the LTFS volume", failure);
        }
    }

    @Override
    public void delete(String path) throws IOException {
        StoragePaths.requireSafe(path);
        Path target = mountedRoot().resolve(path);
        renaming.lock();
        try {
            var attributes = find(target);
            if (attributes == null) return;
            if (!attributes.isRegularFile()) {
                throw new StorageException(Reason.UNSUPPORTED, "Only files can be deleted, not folders or links");
            }
            translate(() -> {
                files.delete(path);
                return null;
            });
        } finally {
            renaming.unlock();
        }
    }

    /**
     * The data to write. It fails as soon as the length turns out to be wrong, so that a source that has grown does not
     * use up tape, and remembers its failures, so that they are not blamed on the volume.
     */
    private static final class SourceStream extends InputStream {
        private final InputStream data;
        private long remaining;
        private IOException failure;

        private SourceStream(InputStream data, long length) {
            this.data = data;
            this.remaining = length;
        }

        @Override
        public int read() throws IOException {
            byte[] single = new byte[1];
            return read(single, 0, 1) < 0 ? -1 : single[0] & 0xff;
        }

        @Override
        public int read(byte[] buffer, int offset, int count) throws IOException {
            if (count == 0) return 0;
            try {
                if (remaining == 0) {
                    if (data.read() < 0) return -1;
                    throw new StorageException(Reason.CONFLICT, "The source is longer than expected. It may have changed");
                }
                int read = data.read(buffer, offset, (int) Math.min(count, remaining));
                if (read < 0) {
                    throw new StorageException(Reason.CONFLICT, "The source is shorter than expected. It may have changed");
                }
                remaining -= read;
                return read;
            } catch (IOException failed) {
                failure = failed;
                throw failed;
            }
        }
    }
}
