package uk.appsthatmatter.storage.connector.sftp;

import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.SftpClient.OpenMode;
import org.apache.sshd.sftp.client.extensions.openssh.OpenSSHPosixRenameExtension;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.storage.Commit;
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
import java.io.OutputStream;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * One directory on an SFTP server. Archived files become symbolic links whose target is the archive reference.
 *
 * <p>Uploads are staged first, written to a hidden name next to the target, checked for size and renamed into place.
 * Staging in the same directory keeps the rename within one filesystem, wherever others are mounted below the root.
 * Every replacement that a commit can undo keeps the previous file until the commit has succeeded.
 */
final class SftpConnector implements Connector {
    /** Prefix of archive references written as link targets. */
    static final String ARCHIVE_REFERENCE = "koonj-ref://";
    private static final String STAGING_PREFIX = ".koonj-transfer-";
    private static final String STAGING_SUFFIX = ".koonj.tmp";
    private static final String STAGING_DIRECTORY = StoragePaths.trimTrailingSlashes(StoragePaths.STAGING_PREFIX);
    /** Servers may collapse the slashes of a reference, since they treat link targets as paths. */
    private static final Pattern REFERENCE = Pattern.compile("koonj-ref:/+([^/]+)");
    private static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;
    private static final int PRIVATE = SftpConstants.S_IRUSR | SftpConstants.S_IWUSR;
    private static final int ALL_PERMISSIONS = 0777;
    /** Stands in for the bytes of a name that is not valid UTF-8. */
    private static final char REPLACEMENT = '\uFFFD';

    private final Endpoint endpoint;
    private final String root;
    private final AccessRole access;
    private final ConnectorContext context;
    private final SshConnection connection;
    /** Whether a listing has described the target of a link instead of the link. */
    private volatile boolean listingsFollowLinks;

    /** What the server says about one path, without following links. */
    private record Entry(EntryType type, long size, Instant modified, Instant accessed, Integer userId,
                         int permissions) { }

    /** A failure while undoing or tidying up, which must not hide the original one. */
    @FunctionalInterface
    private interface Cleanup {
        void run() throws IOException;
    }

    SftpConnector(ConnectionConfig config, Endpoint endpoint, SshConnection connection, ConnectorContext context) {
        String trimmed = StoragePaths.trimSlashes(config.location());
        StoragePaths.requireSafe(trimmed);
        this.root = trimmed.isEmpty() ? "" : "/" + trimmed;
        this.endpoint = endpoint;
        this.access = config.access();
        this.connection = connection;
        this.context = context;
    }

    // ---- Paths

    private String absolute(String relative) {
        String path = relative.isEmpty() ? root : root + "/" + relative;
        return path.isEmpty() ? "/" : path;
    }

    private static String parentOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private static boolean isStaging(String relative) {
        if (relative.equals(STAGING_DIRECTORY) || relative.startsWith(StoragePaths.STAGING_PREFIX)) return true;
        String name = relative.substring(relative.lastIndexOf('/') + 1);
        return name.startsWith(STAGING_PREFIX) && name.endsWith(STAGING_SUFFIX);
    }

    /** A new hidden name in the directory of {@code relative}. */
    private static String stagingFor(String relative) {
        return StoragePaths.join(parentOf(relative), STAGING_PREFIX + UUID.randomUUID() + STAGING_SUFFIX);
    }

    private static String requireFilePath(String path) throws StorageException {
        StoragePaths.requireSafe(path);
        if (path.isEmpty()) throw new StorageException(Reason.INVALID_CONFIGURATION, "Enter a file path");
        return path;
    }

    // ---- Looking things up

    /** The entry at an already checked path, or {@code null}. */
    private Entry entry(String relative) throws IOException {
        SftpClient.Attributes attributes;
        try {
            attributes = connection.read("stat", sftp -> sftp.lstat(absolute(relative)));
        } catch (StorageException failure) {
            if (failure.reason() == Reason.NOT_FOUND) return null;
            throw failure;
        }
        if ((attributes.getPermissions() & SftpConstants.S_IFMT) == 0) {
            throw new StorageException(Reason.UNSUPPORTED, "The SFTP server does not say which entries are files");
        }
        return entry(attributes);
    }

    private static Entry entry(SftpClient.Attributes attributes) {
        EntryType type = attributes.isSymbolicLink() ? EntryType.SYMLINK
                : attributes.isDirectory() ? EntryType.DIRECTORY
                : attributes.isRegularFile() ? EntryType.FILE : null;
        var flags = attributes.getFlags();
        return new Entry(type, flags.contains(SftpClient.Attribute.Size) ? attributes.getSize() : -1,
                instant(attributes.getModifyTime()), reported(instant(attributes.getAccessTime())),
                flags.contains(SftpClient.Attribute.UidGid) ? attributes.getUserId() : null,
                attributes.getPermissions() & ALL_PERMISSIONS);
    }

    private static Instant instant(FileTime time) { return time == null ? null : time.toInstant(); }

    /** Servers that do not record access times report zero. */
    private static Instant reported(Instant time) { return Instant.EPOCH.equals(time) ? null : time; }

    /**
     * Fails when the root is missing. An unmounted or renamed root must not look like storage whose files were all
     * deleted.
     */
    private void requireRoot() throws IOException {
        SftpClient.Attributes attributes;
        try {
            attributes = connection.read("stat", sftp -> sftp.stat(absolute("")));
        } catch (StorageException failure) {
            if (failure.reason() != Reason.NOT_FOUND) throw failure;
            throw new StorageException(Reason.NOT_FOUND, "The directory does not exist on the SFTP server");
        }
        if (!attributes.isDirectory()) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "The location is not a directory");
        }
    }

    /**
     * The entry at {@code path}, or {@code null}. Every directory on the way is checked, because the server follows
     * links in the middle of a path, and one of them could lead out of the root.
     */
    private Entry lookup(String path) throws IOException {
        StoragePaths.requireSafe(path);
        if (path.isEmpty()) {
            requireRoot();
            return new Entry(EntryType.DIRECTORY, 0, null, null, null, 0);
        }
        for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
            String parent = path.substring(0, slash);
            Entry entry = entry(parent);
            if (entry == null && parent.indexOf('/') < 0) requireRoot();
            if (entry == null) return null;
            requireNotLink(entry);
            if (entry.type() != EntryType.DIRECTORY) return null;
        }
        Entry entry = entry(path);
        if (entry == null && path.indexOf('/') < 0) requireRoot();
        return entry;
    }

    private static void requireNotLink(Entry entry) throws StorageException {
        if (entry.type() == EntryType.SYMLINK) {
            throw new StorageException(Reason.UNSUPPORTED, "The storage path goes through a symbolic link");
        }
    }

    /** Creates the missing directories above {@code path}. */
    private void createParents(String path) throws IOException {
        for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
            String parent = path.substring(0, slash);
            Entry entry = entry(parent);
            if (entry == null) {
                if (parent.indexOf('/') < 0) requireRoot();
                try {
                    change("mkdir", sftp -> sftp.mkdir(absolute(parent)));
                } catch (StorageException failure) {
                    // Another transfer may have created it in the meantime.
                    entry = entry(parent);
                    if (entry == null) throw failure;
                }
            }
            if (entry == null) continue;
            requireNotLink(entry);
            if (entry.type() != EntryType.DIRECTORY) throw new StorageException(Reason.CONFLICT, "A file is in the way");
        }
        if (path.indexOf('/') < 0) requireRoot();
    }

    @FunctionalInterface
    private interface Change {
        void send(SftpClient sftp) throws IOException;
    }

    private void change(String operation, Change change) throws IOException {
        connection.change(operation, sftp -> {
            change.send(sftp);
            return null;
        });
    }

    // ---- Connector

    /** Asks the server, because the configured path may lead through links to the same place as another one. */
    @Override
    public StorageLocation location() throws IOException {
        String path = connection.read("realpath", sftp -> sftp.canonicalPath(absolute("")));
        return new StorageLocation("sftp:" + endpoint, StoragePaths.trimTrailingSlashes(path), false);
    }

    @Override
    public void checkConnectivity() throws IOException {
        requireRoot();
    }

    @Override
    public void testAccess() throws IOException {
        requireRoot();
        if (access.reads()) {
            var sample = new String[1];
            list("", (name, entry) -> {
                if (entry.type() == EntryType.FILE && entry.size() > 0 && !isStaging(name)) {
                    // The listing may have followed a link.
                    Entry actual = entry(name);
                    if (actual != null && actual.type() == EntryType.FILE) sample[0] = name;
                }
                return sample[0] == null;
            });
            if (sample[0] != null) {
                try (InputStream in = openRead(sample[0], -1)) {
                    in.read();
                }
            }
        }
        if (access.writes()) {
            String probe = stagingFor("");
            write(probe, new ByteArrayInputStream(new byte[]{42}), 1, WriteOptions.DEFAULT);
            delete(probe);
        }
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        Entry entry = lookup(path);
        return entry == null ? Optional.empty() : Optional.ofNullable(info(path, entry));
    }

    /** {@code null} for devices, sockets and pipes, which are not storage, and for links that have just gone. */
    private ScannedFileInfo info(String path, Entry entry) throws IOException {
        if (entry.type() == null) return null;
        return switch (entry.type()) {
            case FILE -> new ScannedFileInfo(path, Math.max(0, entry.size()), entry.modified(), null, null,
                    EntryType.FILE, null, entry.accessed());
            case SYMLINK -> {
                String target = linkTarget(path);
                yield target == null ? null
                        : new ScannedFileInfo(path, 0, entry.modified(), null, null, EntryType.SYMLINK, target);
            }
            default -> new ScannedFileInfo(path, 0, entry.modified(), null, null, entry.type(), null);
        };
    }

    /** The target of a link as {@link #canonicalTarget} gives it, or {@code null} when there is no link any more. */
    private String linkTarget(String path) throws IOException {
        try {
            return canonicalTarget(path, connection.read("readlink", sftp -> sftp.readLink(absolute(path))));
        } catch (StorageException failure) {
            if (failure.reason() == Reason.NOT_FOUND) return null;
            throw failure;
        }
    }

    /** Archive references as {@code koonj-ref://<id>}, and other targets as an absolute path on the server. */
    private String canonicalTarget(String link, String target) {
        var reference = REFERENCE.matcher(target);
        if (reference.matches()) return ARCHIVE_REFERENCE + reference.group(1);
        var parts = new ArrayDeque<String>();
        String full = target.startsWith("/") ? target : absolute(parentOf(link)) + "/" + target;
        for (String part : full.split("/")) {
            if (part.equals("..")) {
                parts.pollLast();
            } else if (!part.isEmpty() && !part.equals(".")) {
                parts.addLast(part);
            }
        }
        return "/" + String.join("/", parts);
    }

    @FunctionalInterface
    private interface EntryVisitor {
        /** Returns whether to go on. */
        boolean visit(String path, Entry entry) throws IOException;
    }

    /** Visits what is directly in {@code folder}. A folder that has gone is empty. */
    private void list(String folder, EntryVisitor visitor) throws IOException {
        SftpClient.CloseableHandle handle;
        var opened = new SftpClient[1];
        try {
            handle = connection.read("list", sftp -> {
                opened[0] = sftp;
                return sftp.openDir(absolute(folder));
            });
        } catch (StorageException failure) {
            if (failure.reason() != Reason.NOT_FOUND) throw failure;
            if (folder.isEmpty()) requireRoot();
            return;
        }
        // The handle belongs to this session, so the listing cannot move to another one.
        SftpClient sftp = opened[0];
        try {
            while (true) {
                List<SftpClient.DirEntry> page;
                try {
                    page = sftp.readDir(handle);
                } catch (IOException | RuntimeException failure) {
                    throw connection.failed("list", sftp, failure);
                }
                if (page == null) return;
                for (SftpClient.DirEntry item : page) {
                    String name = item.getFilename();
                    // A name is never a path, whatever the server says.
                    if (name.isEmpty() || name.equals(".") || name.equals("..") || name.indexOf('/') >= 0) continue;
                    String path = StoragePaths.join(folder, name);
                    Entry entry = entry(item.getAttributes());
                    EntryType listed = entry.type();
                    // Some servers follow links in listings. Look at directories themselves, so that the walk cannot
                    // follow one out of the root or in circles, and at entries that came without attributes.
                    if (entry.type() == EntryType.DIRECTORY || entry.type() == null
                            || entry.type() == EntryType.FILE && (entry.size() < 0 || listingsFollowLinks)
                            || name.indexOf(REPLACEMENT) >= 0) {
                        entry = entry(path);
                        if (entry == null && name.indexOf(REPLACEMENT) >= 0) {
                            context.logger().log(System.Logger.Level.WARNING,
                                    "Skipped an SFTP entry whose name is not valid UTF-8: {0}", path);
                        }
                        if (listed != null && entry != null && entry.type() == EntryType.SYMLINK) {
                            listingsFollowLinks |= listed != EntryType.SYMLINK;
                        }
                    }
                    if (entry != null && !visitor.visit(path, entry)) return;
                }
            }
        } finally {
            try {
                handle.close();
            } catch (IOException | RuntimeException ignored) {
                // The server closes handles with the session.
            }
        }
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        Entry start = lookup(subPath);
        if (start == null || isStaging(subPath)) return;
        if (!subPath.isEmpty()) {
            ScannedFileInfo info = info(subPath, start);
            if (info != null) visitor.accept(info);
        }
        if (start.type() != EntryType.DIRECTORY) return;
        var folders = new ArrayDeque<String>();
        folders.add(subPath);
        while (!folders.isEmpty()) {
            list(folders.poll(), (path, entry) -> {
                if (isStaging(path)) return true;
                ScannedFileInfo info = info(path, entry);
                if (info != null) visitor.accept(info);
                if (entry.type() == EntryType.DIRECTORY) folders.add(path);
                return true;
            });
        }
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        Entry entry = lookup(path);
        if (entry == null) throw new StorageException(Reason.NOT_FOUND, "File not found");
        if (entry.type() != EntryType.FILE) return FileAttributes.EMPTY;
        String owner = entry.userId() == null ? null : Integer.toUnsignedString(entry.userId());
        return new FileAttributes(owner, null, entry.accessed(), null, null, null, null);
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        Entry entry = lookup(path);
        if (entry == null) throw new StorageException(Reason.NOT_FOUND, "File not found");
        if (entry.type() != EntryType.FILE) throw new StorageException(Reason.UNSUPPORTED, "Only files can be read");
        if (size >= 0 && entry.size() >= 0 && entry.size() != size) throw changed();
        return connection.read("read", sftp -> new Download(sftp, sftp.read(absolute(path)), size));
    }

    private static StorageException changed() {
        return new StorageException(Reason.CONFLICT, "The file no longer has the expected size");
    }

    /** Translates the failures of the library's stream, and notices files that end before their expected size. */
    private final class Download extends InputStream {
        private final SftpClient sftp;
        private final InputStream in;
        private final long expected;
        private long count;
        private boolean closed;

        private Download(SftpClient sftp, InputStream in, long expected) {
            this.sftp = sftp;
            this.in = in;
            this.expected = expected;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, buffer.length);
            if (length == 0) return 0;
            if (closed) throw new IOException("The stream is closed");
            int read;
            try {
                read = in.read(buffer, offset, length);
            } catch (IOException | RuntimeException failure) {
                throw connection.failed("read", sftp, failure);
            }
            if (read > 0) count += read;
            if (read < 0 && expected >= 0 && count != expected) throw changed();
            return read;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            try {
                in.close();
            } catch (IOException | RuntimeException failure) {
                // What was read is complete, and the server closes the file with the session.
                context.logger().log(System.Logger.Level.DEBUG, "Could not close an SFTP file: {0}",
                        SftpErrors.describe(failure));
            }
        }
    }

    // ---- Writing

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        restore(path, data, length, Commit.NONE);
    }

    @Override
    public void restore(String path, InputStream data, long length, Commit commit) throws IOException {
        requireFilePath(path);
        try (var staged = StagedData.stage(data, length, MEMORY_FILE_LIMIT, context.stagingDirectory(), List.of())) {
            createParents(path);
            Entry existing = entry(path);
            if (existing != null && existing.type() != EntryType.FILE && existing.type() != EntryType.SYMLINK) {
                throw new StorageException(Reason.CONFLICT, "A directory or special file is in the way");
            }
            String staging = stagingFor(path);
            try {
                upload(staging, staged, existing != null && existing.type() == EntryType.FILE
                        ? existing.permissions() : PRIVATE);
                replace(staging, path, existing, commit);
            } catch (IOException | RuntimeException failure) {
                cleanUp(failure, () -> remove(staging));
                throw failure;
            }
        }
    }

    private void upload(String staging, StagedData staged, int permissions) throws IOException {
        try (InputStream in = staged.open()) {
            change("write", sftp -> {
                try (OutputStream out = sftp.write(absolute(staging),
                        EnumSet.of(OpenMode.Write, OpenMode.Create, OpenMode.Exclusive))) {
                    // Before there is anything to read.
                    restrict(sftp, staging, permissions);
                    byte[] buffer = new byte[64 * 1024];
                    for (int read = readStaged(in, buffer); read >= 0; read = readStaged(in, buffer)) {
                        out.write(buffer, 0, read);
                    }
                }
            });
        }
        Entry written = entry(staging);
        if (written == null || written.size() != staged.length()) {
            throw new StorageException(Reason.OTHER, "The SFTP server stored a different size than was sent");
        }
    }

    /** Keeps a failure of the host's disk apart from one of the session, which other transfers share. */
    private static int readStaged(InputStream in, byte[] buffer) throws StorageException {
        try {
            return in.read(buffer);
        } catch (IOException failure) {
            throw new StorageException(Reason.OTHER, "Could not read the staged upload", failure);
        }
    }

    private void restrict(SftpClient sftp, String path, int permissions) throws IOException {
        try {
            sftp.setStat(absolute(path), new SftpClient.Attributes().perms(permissions));
        } catch (SftpException refused) {
            // Servers in front of object storage have no permissions to set.
            context.logger().log(System.Logger.Level.DEBUG, "The SFTP server did not set permissions, status={0}",
                    refused.getStatus());
        }
    }

    @Override
    public void writeStub(String path, String reference, Commit commit) throws IOException {
        requireFilePath(path);
        if (!REFERENCE.matcher(reference).matches()) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "Stubs need a reference such as koonj-ref://<id>");
        }
        Entry existing = lookup(path);
        if (existing == null) throw new StorageException(Reason.NOT_FOUND, "File not found");
        if (existing.type() != EntryType.FILE) {
            throw new StorageException(Reason.CONFLICT, "Only a file can be replaced with a stub");
        }
        String staging = stagingFor(path);
        try {
            link(staging, reference);
            replace(staging, path, existing, commit);
        } catch (IOException | RuntimeException failure) {
            cleanUp(failure, () -> remove(staging));
            throw failure;
        }
    }

    /** Creates a link and reads it back, before the file it will replace is touched. */
    private void link(String path, String target) throws IOException {
        change("symlink", sftp -> {
            try {
                sftp.symLink(absolute(path), target);
            } catch (SftpException refused) {
                // Servers without links answer with any of these, OpenSSH with "permission denied" or "failure".
                switch (refused.getStatus()) {
                    case SftpConstants.SSH_FX_OP_UNSUPPORTED, SftpConstants.SSH_FX_PERMISSION_DENIED,
                         SftpConstants.SSH_FX_FAILURE, SftpConstants.SSH_FX_BAD_MESSAGE ->
                            throw new StorageException(Reason.UNSUPPORTED,
                                    "The SFTP server refused to create a symbolic link, which stubs need",
                                    refused.getStatus(), null);
                    default -> throw refused;
                }
            }
        });
        if (!canonicalTarget(path, target).equals(linkTarget(path))) {
            throw new StorageException(Reason.UNSUPPORTED, "The SFTP server does not keep the targets of symbolic links");
        }
    }

    @Override
    public Optional<String> readStub(String path) throws IOException {
        Entry entry = lookup(path);
        if (entry == null || entry.type() != EntryType.SYMLINK) return Optional.empty();
        return Optional.ofNullable(linkTarget(path)).filter(target -> target.startsWith(ARCHIVE_REFERENCE));
    }

    private static boolean overwrites(SftpClient sftp) { return posixRename(sftp).isSupported(); }

    private static OpenSSHPosixRenameExtension posixRename(SftpClient sftp) {
        return sftp.getExtension(OpenSSHPosixRenameExtension.class);
    }

    /** Renames without replacing: most servers refuse this when {@code to} exists. */
    private void move(String from, String to) throws IOException {
        change("rename", sftp -> sftp.rename(absolute(from), absolute(to)));
    }

    /** Renames over whatever is at {@code to}, in one step where the server can. */
    private void moveOver(String from, String to) throws IOException {
        if (connection.read("rename", SftpConnector::overwrites)) {
            change("rename", sftp -> posixRename(sftp).posixRename(absolute(from), absolute(to)));
        } else {
            remove(to);
            move(from, to);
        }
    }

    /**
     * Puts {@code staging} at {@code target}, where {@code existing} is now, and runs {@code commit}. If either fails,
     * the previous file or link is back at {@code target} afterwards. A server that cannot say whether a rename
     * happened, because the connection broke, is asked again on a new connection.
     */
    private void replace(String staging, String target, Entry existing, Commit commit) throws IOException {
        if (existing == null) {
            Entry created = null;
            try {
                try {
                    move(staging, target);
                } catch (StorageException refused) {
                    // Another transfer may have created the file in the meantime, which this one then replaces.
                    if (refused.reason() != Reason.COMMUNICATION) created = entry(target);
                    if (created == null || created.type() != EntryType.FILE) throw refused;
                }
                if (created == null) commit.run();
            } catch (IOException | RuntimeException failure) {
                cleanUp(failure, () -> {
                    if (entry(staging) == null) remove(target);
                });
                throw failure;
            }
            if (created != null) replace(staging, target, created, commit);
            return;
        }
        boolean overwrites = connection.read("rename", SftpConnector::overwrites);
        if (overwrites && commit == Commit.NONE) {
            moveOver(staging, target);
            return;
        }
        String previous = stagingFor(target);
        // With a copy, there is always something at the target. Without one, the target is missing for a moment.
        try {
            boolean copied = overwrites && keepCopy(target, previous, existing);
            if (!copied) move(target, previous);
            if (copied) {
                moveOver(staging, target);
            } else {
                move(staging, target);
            }
            commit.run();
        } catch (IOException | RuntimeException failure) {
            cleanUp(failure, () -> putBack(previous, target));
            throw failure;
        }
        try {
            uninterrupted(() -> remove(previous));
        } catch (IOException leftover) {
            // The change is committed; scans skip the old file.
            context.logger().log(System.Logger.Level.WARNING, "Could not remove the replaced SFTP file {0}", previous);
        }
    }

    /** Makes a second link to a file, or a copy of a symbolic link. Returns whether the server could. */
    private boolean keepCopy(String path, String copy, Entry entry) throws IOException {
        try {
            if (entry.type() == EntryType.SYMLINK) {
                String target = connection.read("readlink", sftp -> sftp.readLink(absolute(path)));
                change("symlink", sftp -> sftp.symLink(absolute(copy), target));
                if (target.equals(connection.read("readlink", sftp -> sftp.readLink(absolute(copy))))) return true;
                remove(copy);
                return false;
            }
            return connection.change("link", sftp -> {
                var extension = new HardLinkExtension(sftp);
                if (extension.isSupported()) extension.link(absolute(path), absolute(copy));
                return extension.isSupported();
            });
        } catch (StorageException refused) {
            if (refused.reason() == Reason.COMMUNICATION) throw refused;
            return false;
        }
    }

    private void putBack(String previous, String target) throws IOException {
        try {
            if (entry(previous) == null) return;
            moveOver(previous, target);
            // Renaming one link to a file over another link to the same file does nothing, so it may be left.
            remove(previous);
        } catch (IOException | RuntimeException failure) {
            context.logger().log(System.Logger.Level.ERROR, "The previous SFTP file {0} is kept as {1}", target, previous);
            throw failure;
        }
    }

    /** Runs {@code cleanup} and adds its failure to {@code failure}. */
    private static void cleanUp(Exception failure, Cleanup cleanup) {
        try {
            uninterrupted(cleanup);
        } catch (IOException | RuntimeException suppressed) {
            failure.addSuppressed(suppressed);
        }
    }

    /** Requests fail on an interrupted thread, so the interrupt waits until {@code cleanup} is done. */
    private static void uninterrupted(Cleanup cleanup) throws IOException {
        boolean interrupted = Thread.interrupted();
        try {
            cleanup.run();
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    @Override
    public void delete(String path) throws IOException {
        requireFilePath(path);
        Entry entry = lookup(path);
        if (entry == null) return;
        if (entry.type() != EntryType.FILE) throw new StorageException(Reason.UNSUPPORTED, "Only files can be deleted");
        remove(path);
    }

    @Override
    public boolean deleteEmptyDirectory(String path) throws IOException {
        requireFilePath(path);
        Entry entry = lookup(path);
        if (entry == null || entry.type() != EntryType.DIRECTORY) return false;
        // Servers report a directory with content as a generic failure, so look before asking.
        boolean[] empty = {true};
        list(path, (child, ignored) -> empty[0] = false);
        if (!empty[0]) return false;
        change("delete", sftp -> sftp.rmdir(absolute(path)));
        return true;
    }

    /** Removes a file or link if it is there. */
    private void remove(String path) throws IOException {
        Change removal = sftp -> sftp.remove(absolute(path));
        try {
            if (isStaging(path)) {
                // Nothing else ever has this name, so it is safe to repeat the request when the session was lost.
                connection.read("delete", sftp -> {
                    removal.send(sftp);
                    return null;
                });
            } else {
                change("delete", removal);
            }
        } catch (StorageException failure) {
            if (failure.reason() != Reason.NOT_FOUND) throw failure;
        }
    }

    @Override
    public void close() {
        connection.close();
    }
}
