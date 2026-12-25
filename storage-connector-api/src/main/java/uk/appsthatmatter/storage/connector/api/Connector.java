package uk.appsthatmatter.storage.connector.api;

import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorCapabilities;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;
import uk.appsthatmatter.storage.connector.api.storage.Commit;
import uk.appsthatmatter.storage.connector.api.storage.FileAttributes;
import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageCapacity;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * An open connection to one storage location. Instances are thread-safe and long-lived: hosts cache one per
 * connection and close it when the connection changes or the connector is removed.
 *
 * <p>All paths are relative to the connection root and use {@code /}. Connectors reject paths that could escape
 * the root (see {@link StoragePaths#requireSafe}). Failures are reported as {@link IOException}, preferably
 * {@link StorageException}, never as provider SDK exceptions.
 */
public interface Connector extends AutoCloseable {
    /** The canonical location, so hosts can detect overlapping connections. */
    StorageLocation location() throws IOException;

    /** A cheap check that the storage is reachable, suitable for health checks. */
    void checkConnectivity() throws IOException;

    /**
     * A thorough check of the access the connection's {@link AccessRole} needs: it reads when the role reads, and
     * writes and removes a probe when the role writes.
     */
    void testAccess() throws IOException;

    /** Total, used and available space, when {@link ConnectorCapabilities#capacity()} is set. */
    default Optional<StorageCapacity> capacity() throws IOException {
        return Optional.empty();
    }

    /**
     * Visits {@code subPath} and everything below it, without following links. An empty path visits the whole
     * connection. A path that does not exist visits nothing.
     */
    void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException;

    /**
     * Visits the contents of {@code folder}, given with a trailing {@code /}, or the whole connection when empty.
     * Object stores may include zero-length folder markers.
     */
    default void visitFolder(String folder, Consumer<ScannedFileInfo> visitor) throws IOException {
        visitFiles(folder.isEmpty() ? folder : StoragePaths.trimTrailingSlashes(folder), visitor);
    }

    default List<ScannedFileInfo> listFiles(String subPath) throws IOException {
        var files = new ArrayList<ScannedFileInfo>();
        visitFiles(subPath, files::add);
        return files;
    }

    /** The entry at {@code path}, or empty when there is none. */
    Optional<ScannedFileInfo> stat(String path) throws IOException;

    default FileAttributes attributes(String path) throws IOException {
        return FileAttributes.EMPTY;
    }

    /**
     * Checksums the provider keeps for the file at {@code path}, if any. Hosts compare them with their own
     * checksums (see {@link uk.appsthatmatter.storage.connector.api.util.Checksums#mismatches}). Since API 1.1.
     */
    default List<ProviderChecksum> providerChecksums(String path) throws IOException {
        return List.of();
    }

    /**
     * Opens a file for reading. {@code size} is the size the host expects, or {@code -1} when unknown; connectors
     * may use it to choose a transfer strategy, and fail when the file no longer has that size.
     */
    InputStream openRead(String path, long size) throws IOException;

    /**
     * Writes exactly {@code length} bytes to {@code path}, replacing any existing file. Fails if the stream ends
     * early or has more bytes. A failed write leaves no partial file at {@code path}.
     */
    void write(String path, InputStream data, long length, WriteOptions options) throws IOException;

    default void write(String path, InputStream data, long length, StorageTier tier) throws IOException {
        write(path, data, length, WriteOptions.tier(tier));
    }

    /** Deletes a file. Directories and links are not deleted. */
    void delete(String path) throws IOException;

    /**
     * Deletes the directory at {@code path} if it is empty, and returns whether it did. Files, links, the connection
     * root and directories with any content are left in place. Connectors without real directories, and those built
     * before this method, return {@code false}. Since API 1.3.
     */
    default boolean deleteEmptyDirectory(String path) throws IOException {
        return false;
    }

    /**
     * Replaces the file at {@code path} with a stub pointing at {@code reference}, then runs {@code commit}. If
     * the commit fails, the original file is put back. Only for connectors whose
     * {@link ConnectorCapabilities#stub()} is not {@link StubStrategy#NONE}.
     */
    default void writeStub(String path, String reference, Commit commit) throws IOException {
        throw new StorageException(StorageException.Reason.UNSUPPORTED, "This storage does not support stubs");
    }

    /** The archive reference of the stub at {@code path}, or empty when {@code path} is not a stub. */
    default Optional<String> readStub(String path) throws IOException {
        return Optional.empty();
    }

    /**
     * Writes recalled data to {@code path}, replacing a stub if there is one, then runs {@code commit}. If the
     * commit fails, the previous file or stub is put back.
     */
    default void restore(String path, InputStream data, long length, Commit commit) throws IOException {
        write(path, data, length, WriteOptions.DEFAULT);
        commit.run();
    }

    /**
     * Starts or checks a restore of a file in an archive tier. Returns the estimated time it will be readable, or
     * empty when it can be read now.
     */
    default Optional<Instant> requestColdRestore(String path) throws IOException {
        return Optional.empty();
    }

    @Override
    default void close() throws IOException { }
}
