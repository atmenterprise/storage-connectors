package uk.appsthatmatter.storage.connector.local;

import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.storage.Commit;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.FileAttributes;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageCapacity;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/**
 * A directory on the host. Archived files become symbolic links whose target is the archive reference; on
 * filesystems without links, a {@code <name>.koonj.symlink} marker file is recognised instead. Writes are staged
 * in the destination directory and moved into place atomically, and every replacement keeps a backup until the
 * host's commit succeeds.
 */
public class LocalConnector implements Connector {
    /** Prefix of archive references written as link targets. */
    public static final String ARCHIVE_REFERENCE = "koonj-ref://";
    private static final String STUB_SUFFIX = ".koonj.symlink";
    private static final String STUB_HEADER = "KOONJ-SYMLINK\n";
    private static final String WINDOWS_REFERENCE = ".koonj-ref-";
    private static final String TEMP_PREFIX = ".koonj-transfer-";
    private static final String TEMP_SUFFIX = ".koonj.tmp";
    private static final String UUID_PATTERN = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final List<String> INSPECTED_ATTRIBUTES = List.of(
            "author", "created-by", "last-modified-by", "last-accessed-by", "created-at", "last-accessed-at");

    private final Path configuredRoot;
    private final AccessRole access;
    private final System.Logger log;
    private final String requiredFilesystem;
    private final Predicate<String> acceptedType;
    private final FilesystemType filesystemType;
    private volatile boolean filesystemVerified;

    /** Reports the type of the filesystem holding a path, such as {@code nfs}, {@code nfs4} or {@code ext4}. */
    @FunctionalInterface
    interface FilesystemType {
        String of(Path path) throws IOException;
    }

    public LocalConnector(Path configuredRoot, AccessRole access, ConnectorContext context) {
        this(configuredRoot, access, context, null);
    }

    /**
     * @param requiredFilesystem when set, the root must be on a filesystem whose type starts with this value, for
     *                           example {@code nfs}, which matches {@code nfs} and {@code nfs4}
     */
    public LocalConnector(Path configuredRoot, AccessRole access, ConnectorContext context, String requiredFilesystem) {
        this(configuredRoot, access, context, requiredFilesystem, LocalConnector::mountedType);
    }

    LocalConnector(Path configuredRoot, AccessRole access, ConnectorContext context, String requiredFilesystem,
                   FilesystemType filesystemType) {
        this(configuredRoot, access, context, requiredFilesystem,
                requiredFilesystem == null ? null : type -> type.startsWith(requiredFilesystem), filesystemType);
    }

    private LocalConnector(Path configuredRoot, AccessRole access, ConnectorContext context, String requiredFilesystem,
                           Predicate<String> acceptedType, FilesystemType filesystemType) {
        this.configuredRoot = configuredRoot;
        this.access = access;
        this.log = context.logger();
        this.requiredFilesystem = requiredFilesystem;
        this.acceptedType = acceptedType;
        this.filesystemType = filesystemType;
    }

    /**
     * A directory whose root must be on a filesystem of one of the given types. Unlike the constructor's prefix, a
     * type must match in full, so a filesystem can have several names, such as {@code ceph} for the kernel client and
     * {@code fuse.ceph-fuse} for the FUSE one.
     *
     * @param filesystem the name of the filesystem in messages
     * @param types      the accepted types in lower case, as {@code /proc/mounts} reports them
     */
    public static LocalConnector onFilesystem(Path configuredRoot, AccessRole access, ConnectorContext context,
                                              String filesystem, Set<String> types) {
        return onFilesystem(configuredRoot, access, context, filesystem, types, LocalConnector::mountedType);
    }

    static LocalConnector onFilesystem(Path configuredRoot, AccessRole access, ConnectorContext context,
                                       String filesystem, Set<String> types, FilesystemType filesystemType) {
        return new LocalConnector(configuredRoot, access, context, filesystem, Set.copyOf(types)::contains, filesystemType);
    }

    /**
     * Checks the mount type once per connector, and again on every connectivity or access check, so an unmounted
     * share is not silently replaced by the empty directory underneath it.
     */
    private void verifyFilesystem(Path root, boolean always) throws IOException {
        if (requiredFilesystem == null || (filesystemVerified && !always)) return;
        String type = filesystemType.of(root);
        if (type == null || !acceptedType.test(type.toLowerCase(Locale.ROOT))) {
            filesystemVerified = false;
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                    "Expected a " + requiredFilesystem + " mount at the storage root but found " + type);
        }
        filesystemVerified = true;
    }

    /**
     * The type of the filesystem mounted at a path. With systemd or autofs automounting, Linux lists the
     * {@code autofs} trigger and then the real filesystem at the same directory, and Java reports the first of them.
     */
    private static String mountedType(Path path) throws IOException {
        String type = Files.getFileStore(path).type();
        if (!"autofs".equals(type)) return type;
        checkReadable(path); // Opening the directory mounts the filesystem.
        return topmostType(path, new String(Files.readAllBytes(Path.of("/proc/mounts")), StandardCharsets.UTF_8), type);
    }

    /** The type of the last entry in {@code /proc/mounts} for the mount point holding {@code path}. */
    static String topmostType(Path path, String mounts, String fallback) {
        String type = fallback;
        Path mountPoint = null;
        for (String line : mounts.split("\n")) {
            String[] fields = line.split(" ");
            if (fields.length < 3) continue;
            // The kernel writes these characters in mount points as octal escapes.
            Path directory = Path.of(fields[1].replace("\\040", " ").replace("\\011", "\t").replace("\\012", "\n")
                    .replace("\\043", "#").replace("\\134", "\\"));
            if (path.startsWith(directory) && (mountPoint == null || directory.startsWith(mountPoint))) {
                mountPoint = directory;
                type = fields[2];
            }
        }
        return type;
    }

    /** The real path of the root directory, after resolving links. */
    public Path root() throws IOException {
        Path root;
        try {
            root = configuredRoot.toRealPath();
        } catch (IOException missing) {
            throw new StorageException(StorageException.Reason.NOT_FOUND, "Storage root is not available", missing);
        }
        if (!Files.isDirectory(root)) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION, "Storage root must be a directory");
        }
        verifyFilesystem(root, false);
        return root;
    }

    private Path resolve(Path root, String relativePath) throws IOException {
        StoragePaths.requireSafe(relativePath);
        Path relative = Path.of(relativePath);
        Path path = root.resolve(relative);
        if (relative.isAbsolute() || !path.startsWith(root)) throw new IOException("Expected a path under the storage root");
        for (Path parent = path.getParent(); parent != null && !parent.equals(root) && parent.startsWith(root);
             parent = parent.getParent()) {
            if (Files.isSymbolicLink(parent)) throw new IOException("Storage path traverses a symbolic link");
        }
        return path;
    }

    @Override
    public StorageLocation location() throws IOException {
        return new StorageLocation("mount", root().toString().replace('\\', '/'), true);
    }

    @Override
    public void checkConnectivity() throws IOException {
        Path root = root();
        verifyFilesystem(root, true);
        checkReadable(root);
    }

    @Override
    public Optional<StorageCapacity> capacity() throws IOException {
        var store = Files.getFileStore(root());
        long total = store.getTotalSpace();
        if (total <= 0) return Optional.empty();
        long free = Math.clamp(store.getUnallocatedSpace(), 0, total);
        long available = Math.clamp(store.getUsableSpace(), 0, free);
        return Optional.of(new StorageCapacity(total, total - free, available));
    }

    private static void checkReadable(Path root) throws IOException {
        try (var entries = Files.newDirectoryStream(root)) {
            entries.iterator().hasNext();
        }
    }

    @Override
    public void testAccess() throws IOException {
        Path root = root();
        verifyFilesystem(root, true);
        checkReadable(root);
        if (access.writes()) Files.delete(Files.createTempFile(root, TEMP_PREFIX, TEMP_SUFFIX));
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        Path root = root();
        Path entry = resolve(root, path);
        if (Files.isDirectory(entry, NOFOLLOW_LINKS)) {
            if (entry.equals(root)) return Optional.empty();
            var modified = Files.getLastModifiedTime(entry, NOFOLLOW_LINKS).toInstant();
            return Optional.of(new ScannedFileInfo(path, 0, modified, null, null, EntryType.DIRECTORY, null));
        }
        return listFiles(path).stream().filter(item -> path.equals(item.path())).findFirst();
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        Path root = root();
        Path start = resolve(root, subPath);
        if (Files.notExists(start, NOFOLLOW_LINKS)) {
            if (subPath.isEmpty() || stubTarget(stub(start)) == null) return;
            start = stub(start);
        }
        // The default walk options leave symlinks, including directory links, untraversed.
        Files.walkFileTree(start, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                if (!directory.equals(root)) add(directory, attributes, EntryType.DIRECTORY, null);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                String name = file.getFileName().toString();
                if (name.startsWith(TEMP_PREFIX) && name.endsWith(TEMP_SUFFIX)) return FileVisitResult.CONTINUE;
                if (attributes.isSymbolicLink()) {
                    add(file, attributes, EntryType.SYMLINK, linkTarget(file));
                } else if (attributes.isRegularFile()) {
                    String target = stubTarget(file);
                    if (target == null) {
                        add(file, attributes, EntryType.FILE, null);
                    } else {
                        Path logical = file.resolveSibling(name.substring(0, name.length() - STUB_SUFFIX.length()));
                        if (Files.notExists(logical, NOFOLLOW_LINKS)) add(logical, attributes, EntryType.SYMLINK, target);
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            private void add(Path path, BasicFileAttributes attributes, EntryType type, String target) {
                visitor.accept(new ScannedFileInfo(root.relativize(path).toString().replace(File.separatorChar, '/'),
                        type == EntryType.FILE ? attributes.size() : 0,
                        attributes.lastModifiedTime().toInstant(), null, null, type, target,
                        type == EntryType.FILE ? reportedTime(attributes.lastAccessTime()) : null));
            }
        });
    }

    /** The canonical target of a link: archive references as {@code koonj-ref://<id>}, other targets resolved. */
    private static String linkTarget(Path file) throws IOException {
        Path link = Files.readSymbolicLink(file);
        String target = link.toString();
        if (target.startsWith("koonj-ref:/") || target.startsWith(WINDOWS_REFERENCE)) {
            String id = target.startsWith(WINDOWS_REFERENCE) ? target.substring(WINDOWS_REFERENCE.length())
                    : target.substring("koonj-ref:".length()).replaceFirst("^/+", "");
            if (id.matches(UUID_PATTERN)) return ARCHIVE_REFERENCE + id;
            return file.getParent().resolve(link).normalize().toString();
        }
        if (target.startsWith("s3:/")) return "s3://" + target.substring(4).replaceFirst("^/+", "");
        return file.getParent().resolve(link).normalize().toString();
    }

    @Override
    public FileAttributes attributes(String relativePath) throws IOException {
        Path path = resolve(root(), relativePath);
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) return FileAttributes.EMPTY;
        String owner = null;
        try {
            owner = Files.getOwner(path, NOFOLLOW_LINKS).getName();
        } catch (IOException | UnsupportedOperationException ignored) {
            // The mount may expose timestamps without sharing owner information.
        }
        return FileAttributes.from(owner, reportedTime(attributes.creationTime()), reportedTime(attributes.lastAccessTime()),
                userAttributes(path));
    }

    private static Instant reportedTime(FileTime time) {
        Instant value = time.toInstant();
        return Instant.EPOCH.equals(value) ? null : value;
    }

    private static Map<String, String> userAttributes(Path path) {
        var view = Files.getFileAttributeView(path, UserDefinedFileAttributeView.class, NOFOLLOW_LINKS);
        if (view == null) return Map.of();
        Map<String, String> values = new HashMap<>();
        try {
            var names = view.list();
            for (String name : INSPECTED_ATTRIBUTES) {
                if (!names.contains(name)) continue;
                int length = view.size(name);
                if (length == 0 || length > 4096) continue;
                var content = ByteBuffer.allocate(length);
                view.read(name, content);
                String value = StandardCharsets.UTF_8.decode(content.flip()).toString().strip();
                if (!value.isEmpty()) values.put(name, value);
            }
        } catch (IOException | UnsupportedOperationException ignored) {
            // Optional user attributes are independent of the basic file attributes.
        }
        return values;
    }

    @Override
    public InputStream openRead(String relativePath, long size) throws IOException {
        Path path = resolve(root(), relativePath);
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || stubTarget(path) != null) throw new IOException("Expected a regular file");
        return new BufferedInputStream(Files.newInputStream(path, NOFOLLOW_LINKS));
    }

    @Override
    public Optional<String> readStub(String relativePath) throws IOException {
        Path path = resolve(root(), relativePath);
        if (Files.isSymbolicLink(path)) return Optional.of(linkTarget(path));
        if (Files.notExists(path, NOFOLLOW_LINKS)) return Optional.ofNullable(stubTarget(stub(path)));
        return Optional.empty();
    }

    /** Replaces whatever is at {@code relativePath}, other than a directory, with a link to {@code targetReference}. */
    public void createLink(String relativePath, String targetReference) throws IOException {
        Path path = resolve(root(), relativePath);
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) throw new IOException("Cannot replace a directory with a symbolic link");
        try (var temporary = new TemporaryFiles(path.getParent())) {
            Path staged = temporary.reserve();
            // Windows Path rejects the URI colon. Store a relative UUID marker in the
            // NTFS reparse point and expose the same canonical reference in scans.
            String nativeTarget = File.separatorChar == '\\' && targetReference.startsWith(ARCHIVE_REFERENCE)
                    ? WINDOWS_REFERENCE + targetReference.substring(ARCHIVE_REFERENCE.length())
                    : targetReference;
            Files.createSymbolicLink(staged, Path.of(nativeTarget));
            Files.move(staged, path, ATOMIC_MOVE, REPLACE_EXISTING);
        }
    }

    @Override
    public void writeStub(String relativePath, String reference, Commit commit) throws IOException {
        Path path = resolve(root(), relativePath);
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw new IOException("Expected a regular file");
        try (var temporary = new TemporaryFiles(path.getParent())) {
            Path backup = backup(path, temporary);
            createLink(relativePath, reference);
            try {
                commit.run();
            } catch (IOException | RuntimeException failure) {
                rollback(temporary, backup, path, failure);
                try {
                    Path marker = stub(path);
                    if (stubTarget(marker) != null) Files.delete(marker);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
    }

    @Override
    public void write(String relativePath, InputStream data, long length, WriteOptions options) throws IOException {
        restore(relativePath, data, length, Commit.NONE);
    }

    @Override
    public void restore(String relativePath, InputStream data, long length, Commit commit) throws IOException {
        Path destination = resolve(root(), relativePath);
        Files.createDirectories(destination.getParent());
        try (var temporary = new TemporaryFiles(destination.getParent())) {
            Path staging = temporary.create();
            long written = Files.copy(data, staging, REPLACE_EXISTING);
            if (written != length) throw new IOException("Source length changed during transfer");

            Path marker = stub(destination);
            Path original = Files.exists(destination, NOFOLLOW_LINKS) ? destination
                    : stubTarget(marker) != null ? marker : null;
            Path backup = original == null ? null : backup(original, temporary);
            Files.move(staging, destination, ATOMIC_MOVE, REPLACE_EXISTING);
            try {
                if (marker.equals(original)) Files.delete(marker);
                commit.run();
            } catch (IOException | RuntimeException failure) {
                if (backup != null) rollback(temporary, backup, original, failure);
                if (!destination.equals(original)) {
                    try {
                        Files.deleteIfExists(destination);
                    } catch (IOException cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                }
                throw failure;
            }
        }
    }

    private static Path backup(Path original, TemporaryFiles temporary) throws IOException {
        if (Files.isDirectory(original, NOFOLLOW_LINKS)) throw new IOException("Cannot replace a directory");
        Path backup = temporary.reserve();
        if (!Files.isSymbolicLink(original)) {
            try {
                return Files.createLink(backup, original);
            } catch (IOException | UnsupportedOperationException unavailable) {
                // Some mounted filesystems cannot create hard links.
            }
        }
        return Files.copy(original, backup, NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES);
    }

    private static void rollback(TemporaryFiles temporary, Path backup, Path original, Exception failure) {
        try {
            Files.move(backup, original, ATOMIC_MOVE, REPLACE_EXISTING);
        } catch (IOException cleanup) {
            temporary.preserve(backup);
            failure.addSuppressed(cleanup);
        }
    }

    @Override
    public void delete(String relativePath) throws IOException {
        Path path = resolve(root(), relativePath);
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw new IOException("Expected a regular file");
        Files.delete(path);
    }

    @Override
    public boolean deleteEmptyDirectory(String relativePath) throws IOException {
        Path root = root();
        Path path = resolve(root, relativePath);
        if (path.equals(root) || !Files.isDirectory(path, NOFOLLOW_LINKS)) return false;
        try {
            Files.delete(path);
            return true;
        } catch (DirectoryNotEmptyException | NoSuchFileException kept) {
            return false;
        }
    }

    private static Path stub(Path path) {
        return path.resolveSibling(path.getFileName() + STUB_SUFFIX);
    }

    private static String stubTarget(Path path) throws IOException {
        if (!path.getFileName().toString().endsWith(STUB_SUFFIX) || !Files.isRegularFile(path, NOFOLLOW_LINKS)) return null;
        try (InputStream stream = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(16 * 1024);
            if (bytes.length == 16 * 1024) return null;
            String contents = new String(bytes, StandardCharsets.UTF_8);
            return contents.startsWith(STUB_HEADER + "s3://") ? contents.substring(STUB_HEADER.length()) : null;
        }
    }

    private final class TemporaryFiles implements AutoCloseable {
        private final Path directory;
        private final List<Path> paths = new ArrayList<>();

        private TemporaryFiles(Path directory) { this.directory = directory; }

        private Path create() throws IOException {
            Path path = Files.createTempFile(directory, TEMP_PREFIX, TEMP_SUFFIX);
            paths.add(path);
            return path;
        }

        private Path reserve() throws IOException {
            Path path = create();
            Files.delete(path);
            return path;
        }

        private void preserve(Path path) { paths.remove(path); }

        @Override
        public void close() {
            for (Path path : paths) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException failure) {
                    log.log(System.Logger.Level.WARNING, "Could not remove storage transfer temporary file", failure);
                }
            }
        }
    }
}
