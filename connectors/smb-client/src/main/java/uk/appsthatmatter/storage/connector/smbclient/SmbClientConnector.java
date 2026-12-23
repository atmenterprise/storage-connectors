package uk.appsthatmatter.storage.connector.smbclient;

import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.msdtyp.FileTime;
import com.hierynomus.msfscc.fileinformation.FileAllInformation;
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2CreateOptions;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.smbj.share.Directory;
import com.hierynomus.smbj.share.File;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.FileAttributes;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageCapacity;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;
import uk.appsthatmatter.storage.connector.api.util.StagedData;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;
import uk.appsthatmatter.storage.connector.smbclient.SmbLinks.Link;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * One folder of an SMB share. Uploads are staged first, written next to the target under a hidden name, checked for
 * size and renamed over the target. Links are reported but never followed.
 */
final class SmbClientConnector implements Connector {
    private static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;
    private static final int CHUNK = 1024 * 1024;

    private static final int PLAIN_FOLDERS_KEPT = 10_000;
    private static final long PLAIN_FOLDER_NANOS = 10_000_000_000L;

    /** Folders recently seen not to be links, and until when that is trusted. */
    private final Map<String, Long> plainFolders = new ConcurrentHashMap<>();
    private final SmbTarget target;
    private final AccessRole access;
    private final SmbLinks links;
    private final ConnectorContext context;

    SmbClientConnector(SmbTarget target, AccessRole access, SmbLinks links, ConnectorContext context) {
        this.target = target;
        this.access = access;
        this.links = links;
        this.context = context;
    }

    private String remote(String relative) { return SmbPaths.remote(target.folder(), relative); }

    // ---- Requests

    private static File openFile(Link link, String remote, Set<AccessMask> access, SMB2CreateDisposition disposition)
            throws IOException {
        return SmbLinks.finish(() -> link.share().openFile(remote, access, null, SMB2ShareAccess.ALL, disposition, null));
    }

    private Optional<ScannedFileInfo> status(String relative) throws IOException {
        return information(relative).map(found -> info(relative, found.attributes, found.reparseTag, found.size,
                found.modified, found.accessed));
    }

    private record Information(long attributes, long reparseTag, long size, FileTime created, FileTime modified,
                               FileTime accessed) {}

    private Optional<Information> information(String relative) throws IOException {
        String remote = remote(relative);
        try {
            return Optional.of(links.call("stat", link -> SmbLinks.finish(() -> {
                FileAllInformation all;
                // The entry itself, should it be a link.
                try (var entry = link.share().open(remote, EnumSet.of(AccessMask.FILE_READ_ATTRIBUTES), null,
                        SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN,
                        EnumSet.of(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT))) {
                    all = entry.getFileInformation(FileAllInformation.class);
                }
                var basic = all.getBasicInformation();
                boolean reparse = (basic.getFileAttributes() & SmbPaths.REPARSE_POINT) != 0;
                return new Information(basic.getFileAttributes(),
                        reparse && !remote.isEmpty() ? reparseTag(link, remote) : 0,
                        all.getStandardInformation().getEndOfFile(), basic.getCreationTime(), basic.getLastWriteTime(),
                        basic.getLastAccessTime());
            })));
        } catch (StorageException failure) {
            // A path below a file does not exist either.
            if (SmbErrors.isMissing(failure) || SmbErrors.isNotADirectory(failure)) return Optional.empty();
            throw failure;
        }
    }

    /**
     * Checks a path given by the host. Windows resolves junctions within a path itself, which could lead out of the
     * connection's folder, so the folders above the entry are checked for links. Results are kept briefly.
     */
    private String checked(String path) throws IOException {
        String safe = SmbPaths.safe(path);
        for (int slash = safe.indexOf('/'); slash >= 0; slash = safe.indexOf('/', slash + 1)) {
            String folder = safe.substring(0, slash);
            Long until = plainFolders.get(folder);
            if (until != null && System.nanoTime() - until < 0) continue;
            Optional<ScannedFileInfo> found = status(folder);
            if (found.isEmpty()) break;
            if (found.get().type() == EntryType.SYMLINK) {
                throw new StorageException(Reason.UNSUPPORTED, "The path goes through a link, which is not followed");
            }
            if (found.get().type() == EntryType.DIRECTORY) {
                if (plainFolders.size() >= PLAIN_FOLDERS_KEPT) plainFolders.clear();
                plainFolders.put(folder, System.nanoTime() + PLAIN_FOLDER_NANOS);
            }
        }
        return safe;
    }

    /** Listings carry the reparse tag in the field for extended attributes ([MS-FSCC] 2.4.17). */
    private static long reparseTag(Link link, String remote) {
        String name = remote.substring(remote.lastIndexOf('\\') + 1);
        // The pattern may also match the short name of another file.
        return link.share().list(SmbPaths.parent(remote), name).stream()
                .filter(entry -> entry.getFileName().equalsIgnoreCase(name))
                .findFirst().map(FileIdBothDirectoryInformation::getEaSize)
                // Samba leaves links it does not follow out of listings.
                .orElse(SmbPaths.TAG_SYMLINK);
    }

    private static ScannedFileInfo info(String relative, long attributes, long reparseTag, long size,
                                        FileTime modified, FileTime accessed) {
        EntryType type = SmbPaths.type(attributes, reparseTag);
        boolean file = type == EntryType.FILE;
        return new ScannedFileInfo(relative, file ? size : 0, instant(modified), null, null, type, null,
                file ? instant(accessed) : null);
    }

    /** {@code null} for times the server does not keep, which it reports as zero. */
    static Instant instant(FileTime time) {
        if (time == null || time.getWindowsTimeStamp() <= 0) return null;
        // FileTime.toInstant drops everything below a millisecond.
        return Instant.EPOCH.plus((time.getWindowsTimeStamp() - FileTime.WINDOWS_TO_UNIX_EPOCH) / 10, ChronoUnit.MICROS);
    }

    /** Passes a folder's entries to {@code visitor} until it returns false. A missing folder has none. */
    private void list(String relative, Predicate<ScannedFileInfo> visitor) throws IOException {
        record Listing(Link link, Directory folder, Iterator<FileIdBothDirectoryInformation> entries) {}
        Listing listing;
        try {
            listing = links.call("list", link -> {
                Directory folder = SmbLinks.finish(() -> link.share().openDirectory(remote(relative),
                        EnumSet.of(AccessMask.FILE_LIST_DIRECTORY, AccessMask.FILE_READ_ATTRIBUTES), null,
                        SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null));
                try {
                    return new Listing(link, folder, folder.iterator());
                } catch (RuntimeException failure) {
                    closeAfter(failure, folder);
                    throw failure;
                }
            });
        } catch (StorageException failure) {
            if (SmbErrors.isMissing(failure)) return;
            if (failure.reason() == Reason.ACCESS_DENIED && !relative.isEmpty()) {
                throw new StorageException(Reason.ACCESS_DENIED,
                        "The SMB server denied access to the folder '" + relative + "'", failure.providerStatus(), null);
            }
            throw failure;
        }
        try {
            while (true) {
                FileIdBothDirectoryInformation entry;
                // Only the library's own failures are translated, not those of the visitor.
                try {
                    if (!listing.entries.hasNext()) return;
                    entry = listing.entries.next();
                } catch (RuntimeException failure) {
                    throw links.failed(listing.link, "list", failure);
                }
                String name = entry.getFileName();
                if (name.equals(".") || name.equals("..")) continue;
                if (name.isEmpty() || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) {
                    context.logger().log(System.Logger.Level.WARNING, "Skipped an SMB entry with an invalid name");
                    continue;
                }
                var info = info(SmbPaths.join(relative, name), entry.getFileAttributes(), entry.getEaSize(),
                        entry.getEndOfFile(), entry.getLastWriteTime(), entry.getLastAccessTime());
                if (!visitor.test(info)) return;
            }
        } finally {
            closeQuietly(listing.folder);
        }
    }

    private static void closeAfter(Exception failure, Closeable handle) {
        try {
            SmbLinks.uninterrupted(handle::close);
        } catch (Exception cleanup) {
            failure.addSuppressed(cleanup);
        }
    }

    /** For handles whose work is done: the server closes them with the connection at the latest. */
    private void closeQuietly(Closeable handle) {
        try {
            SmbLinks.uninterrupted(handle::close);
        } catch (Exception failure) {
            context.logger().log(System.Logger.Level.DEBUG, "Closing an SMB handle failed: {0}",
                    failure.getClass().getSimpleName());
        }
    }

    // ---- Connector

    @Override
    public StorageLocation location() { return target.location(); }

    @Override
    public void checkConnectivity() throws IOException { information(""); }

    @Override
    public void testAccess() throws IOException {
        Optional<ScannedFileInfo> folder = status("");
        if (folder.isPresent() && folder.get().type() != EntryType.DIRECTORY) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "The location is a file or a link, not a folder");
        }
        if (access.reads()) {
            if (folder.isEmpty() && !access.writes()) throw new StorageException(Reason.NOT_FOUND, "The folder does not exist");
            var sample = new String[1];
            list("", entry -> {
                if (entry.type() == EntryType.FILE && entry.sizeBytes() > 0
                        && !SmbPaths.isStaging(entry.path())) {
                    sample[0] = entry.path();
                }
                return sample[0] == null;
            });
            if (sample[0] != null) {
                try (InputStream in = open(sample[0], -1)) {
                    in.read();
                } catch (StorageException failure) {
                    // Another program may have just deleted it.
                    if (!SmbErrors.isMissing(failure)) throw failure;
                }
            }
        }
        if (access.writes()) {
            String probe = SmbPaths.stagingName();
            write(probe, new ByteArrayInputStream(new byte[]{42}), 1, WriteOptions.DEFAULT);
            try {
                if (status(probe).map(ScannedFileInfo::sizeBytes).orElse(-1L) != 1) {
                    throw new StorageException(Reason.OTHER, "The SMB server did not keep the access probe");
                }
            } finally {
                delete(probe);
            }
        }
    }

    @Override
    public Optional<StorageCapacity> capacity() throws IOException {
        return Optional.of(links.call("capacity", link -> {
            var share = link.share().getShareInformation();
            long total = Math.max(0, share.getTotalSpace());
            return new StorageCapacity(total, Math.max(0, total - Math.max(0, share.getFreeSpace())),
                    Math.max(0, share.getCallerFreeSpace()));
        }));
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException { return status(checked(path)); }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        String start = checked(subPath);
        if (SmbPaths.isStaging(start)) return;
        Optional<ScannedFileInfo> first = status(start);
        if (first.isEmpty()) return;
        if (!start.isEmpty()) visitor.accept(first.get());
        if (first.get().type() != EntryType.DIRECTORY) return;
        var folders = new ArrayDeque<String>();
        folders.add(start);
        while (!folders.isEmpty()) {
            String folder = folders.poll();
            list(folder, entry -> {
                if (!SmbPaths.isStaging(entry.path()) && !isSystemFolder(entry)) {
                    visitor.accept(entry);
                    if (entry.type() == EntryType.DIRECTORY) folders.add(entry.path());
                }
                return true;
            });
        }
    }

    /** At the root of a Windows drive, and readable only by Windows itself, so a scan of such a share would fail. */
    private boolean isSystemFolder(ScannedFileInfo entry) {
        return target.folder().isEmpty() && entry.path().equalsIgnoreCase("System Volume Information");
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        Information found = information(checked(path))
                .orElseThrow(() -> new StorageException(Reason.NOT_FOUND, "File not found"));
        return new FileAttributes(null, instant(found.created), instant(found.accessed), null, null, null, null);
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException { return open(checked(path), size); }

    private InputStream open(String relative, long size) throws IOException {
        return links.call("openRead", link -> {
            File file = openFile(link, remote(relative), EnumSet.of(AccessMask.FILE_READ_DATA, AccessMask.FILE_READ_ATTRIBUTES),
                    SMB2CreateDisposition.FILE_OPEN);
            try {
                if (size >= 0 && file.getLength() != size) {
                    throw new StorageException(Reason.CONFLICT, "The file has changed size since it was scanned");
                }
                return new SmbInputStream(links, link, file);
            } catch (IOException | RuntimeException failure) {
                closeAfter(failure, file);
                throw failure;
            }
        });
    }

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        String relative = checked(path);
        if (relative.isEmpty()) throw new StorageException(Reason.INVALID_CONFIGURATION, "Enter a file path");
        try (var staged = StagedData.stage(data, length, MEMORY_FILE_LIMIT, context.stagingDirectory(), List.of())) {
            Optional<ScannedFileInfo> existing = status(relative);
            if (existing.isPresent() && existing.get().type() != EntryType.FILE) {
                throw new StorageException(Reason.CONFLICT, "A folder or link is in the way");
            }
            String folder = remote(SmbPaths.parent(relative));
            String staging = remote(SmbPaths.join(SmbPaths.parent(relative), SmbPaths.stagingName()));
            try {
                try {
                    upload(staging, staged);
                } catch (StorageException failure) {
                    if (!SmbErrors.isMissingParent(failure)) throw failure;
                    links.call("write", link -> SmbLinks.finish(() -> {
                        createFolders(link, folder);
                        return null;
                    }));
                    upload(staging, staged);
                }
                rename(staging, remote(relative));
            } catch (IOException | RuntimeException failure) {
                try {
                    SmbLinks.uninterrupted(() -> remove(staging));
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
    }

    /** Writes the staging file from the start, so that it can be repeated on a new connection. */
    private void upload(String staging, StagedData staged) throws IOException {
        links.call("write", link -> {
            File file = openFile(link, staging, EnumSet.of(AccessMask.FILE_WRITE_DATA, AccessMask.FILE_WRITE_ATTRIBUTES,
                    AccessMask.FILE_READ_ATTRIBUTES), SMB2CreateDisposition.FILE_OVERWRITE_IF);
            try (InputStream in = staged.open()) {
                byte[] buffer = new byte[(int) Math.min(CHUNK, Math.max(1, staged.length()))];
                long offset = 0;
                for (int count; (count = in.readNBytes(buffer, 0, buffer.length)) > 0; offset += count) {
                    if (file.write(buffer, offset, 0, count) != count) throw wrongSize();
                }
                // Ask for the bytes to be on disk before the old file goes.
                file.flush();
                if (offset != staged.length() || file.getLength() != offset) throw wrongSize();
            } catch (IOException | RuntimeException failure) {
                closeAfter(failure, file);
                throw failure;
            }
            SmbLinks.uninterrupted(file::close);
            return null;
        });
    }

    private static StorageException wrongSize() {
        return new StorageException(Reason.OTHER, "The SMB server stored a different size than was sent");
    }

    /** Creates a folder and those above it, starting at the deepest: the user may not have access to all of them. */
    private static void createFolders(Link link, String remote) {
        if (remote.isEmpty()) return;
        try {
            createFolder(link, remote);
        } catch (SMBApiException failure) {
            if (!SmbErrors.isMissingParent(SmbErrors.of((int) failure.getStatusCode()))) throw failure;
            String parent = SmbPaths.parent(remote);
            if (parent.isEmpty()) throw failure;
            createFolders(link, parent);
            createFolder(link, remote);
        }
    }

    private static void createFolder(Link link, String remote) {
        link.share().openDirectory(remote, EnumSet.of(AccessMask.FILE_READ_ATTRIBUTES), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN_IF, null).close();
    }

    /** Moves the staged file over the target in one step on the server. */
    private void rename(String staging, String destination) throws IOException {
        var sent = new boolean[1];
        links.call("write", link -> SmbLinks.finish(() -> {
            File file;
            try {
                file = openFile(link, staging, EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES),
                        SMB2CreateDisposition.FILE_OPEN);
            } catch (SMBApiException failure) {
                // A repeat after the connection dropped. Only this rename moves the staging file, so it had worked.
                if (sent[0] && SmbErrors.isMissing(SmbErrors.of((int) failure.getStatusCode()))) return null;
                throw failure;
            }
            try (file) {
                sent[0] = true;
                file.rename(destination, true);
            }
            return null;
        }));
    }

    @Override
    public void delete(String path) throws IOException {
        String relative = checked(path);
        Optional<ScannedFileInfo> existing = status(relative);
        if (existing.isEmpty()) return;
        if (existing.get().type() != EntryType.FILE) {
            throw new StorageException(Reason.UNSUPPORTED, "Only files can be deleted");
        }
        remove(remote(relative));
    }

    private void remove(String remote) throws IOException {
        try {
            links.call("delete", link -> SmbLinks.finish(() -> {
                link.share().rm(remote);
                return null;
            }));
        } catch (StorageException failure) {
            if (!SmbErrors.isMissing(failure)) throw failure;
        }
    }

    @Override
    public void close() { links.close(); }
}
