package uk.appsthatmatter.storage.connector.api.util;

import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Collection;
import java.util.List;

/**
 * Exactly {@code length} bytes of a source, held in memory when small and in a private temporary file otherwise,
 * with checksums computed on the way. Staging lets a connector reject sources that are shorter or longer than
 * expected before anything is uploaded, send checksums ahead of the data, and retry uploads without rereading the
 * source. Closing it removes the temporary file.
 */
public final class StagedData implements AutoCloseable {
    private final long length;
    private final byte[] bytes;
    private final Path directory;
    private final Path file;
    private final Checksums.Tracking tracking;

    private StagedData(long length, byte[] bytes, Path directory, Path file, Checksums.Tracking tracking) {
        this.length = length;
        this.bytes = bytes;
        this.directory = directory;
        this.file = file;
        this.tracking = tracking;
    }

    /**
     * @param memoryLimit    sources up to this size stay in memory
     * @param stagingParent  where to create the private staging directory, or {@code null} for the JVM default
     * @param algorithms     {@link ProviderChecksum} algorithms to compute
     */
    public static StagedData stage(InputStream source, long length, int memoryLimit, Path stagingParent,
                                   Collection<String> algorithms) throws IOException {
        if (length < 0) throw new IllegalArgumentException("length must not be negative");
        var tracking = Checksums.track(source, algorithms);
        if (length <= memoryLimit) {
            byte[] bytes = tracking.readNBytes((int) length);
            if (bytes.length != length) throw shortSource();
            requireEnd(tracking);
            return new StagedData(length, bytes, null, null, tracking);
        }
        Path directory = createPrivateDirectory(stagingParent);
        Path file = directory.resolve("data");
        try {
            try (OutputStream out = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                byte[] buffer = new byte[1024 * 1024];
                for (long remaining = length; remaining > 0; ) {
                    int count = tracking.readNBytes(buffer, 0, (int) Math.min(remaining, buffer.length));
                    if (count == 0) throw shortSource();
                    out.write(buffer, 0, count);
                    remaining -= count;
                }
            }
            requireEnd(tracking);
            return new StagedData(length, null, directory, file, tracking);
        } catch (IOException | RuntimeException failure) {
            delete(file, directory);
            throw failure;
        }
    }

    public long length() { return length; }

    public boolean inMemory() { return bytes != null; }

    /** The data, when {@link #inMemory()}. The array is not copied; do not change it. */
    public byte[] bytes() {
        if (bytes == null) throw new IllegalStateException("The data is staged in a file");
        return bytes;
    }

    /** The staged file, when not {@link #inMemory()}. */
    public Path file() {
        if (file == null) throw new IllegalStateException("The data is held in memory");
        return file;
    }

    /** A fresh stream over the data; may be called again to retry. */
    public InputStream open() throws IOException {
        return bytes != null ? new ByteArrayInputStream(bytes) : Files.newInputStream(file);
    }

    public List<ProviderChecksum> checksums() { return tracking.checksums(); }

    public byte[] digest(String algorithm) { return tracking.digest(algorithm); }

    @Override
    public void close() {
        if (file != null) delete(file, directory);
    }

    private static StorageException shortSource() {
        return new StorageException(StorageException.Reason.CONFLICT, "Source ended before its cataloged length");
    }

    private static void requireEnd(InputStream source) throws IOException {
        if (source.read() != -1) {
            throw new StorageException(StorageException.Reason.CONFLICT, "Source grew during transfer");
        }
    }

    private static Path createPrivateDirectory(Path parent) throws IOException {
        var owner = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
        try {
            return parent == null ? Files.createTempDirectory("connector-staging-", owner)
                    : Files.createTempDirectory(parent, "connector-staging-", owner);
        } catch (UnsupportedOperationException failure) {
            throw new IOException("Transfer staging requires a temporary filesystem with POSIX permissions", failure);
        }
    }

    private static void delete(Path file, Path directory) {
        try {
            Files.deleteIfExists(file);
            Files.deleteIfExists(directory);
        } catch (IOException failure) {
            System.getLogger(StagedData.class.getName()).log(System.Logger.Level.WARNING,
                    "Could not remove transfer staging", failure);
        }
    }
}
