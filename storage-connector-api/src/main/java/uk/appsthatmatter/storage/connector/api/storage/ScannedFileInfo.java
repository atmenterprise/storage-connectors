package uk.appsthatmatter.storage.connector.api.storage;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * One entry found by a scan.
 *
 * @param path           path relative to the connection root, using {@code /} separators
 * @param sizeBytes      size in bytes; zero for directories and links
 * @param lastModifiedAt last modification time, truncated to microseconds so it round-trips through databases
 * @param storageClass   the provider's own storage class, or {@code null}
 * @param tier           the nearest {@link StorageTier}, or {@code null} when the storage has no tiers
 * @param type           file, directory or link
 * @param linkTarget     for links and stubs, the target or archive reference; otherwise {@code null}
 * @param lastAccessedAt when the file was last read, truncated to microseconds, or {@code null} when the storage does
 *                       not report it with a listing. Only files have one. Reading a file can change it, so do not
 *                       use it, or {@code equals}, to decide whether a file changed. Since API 1.2.
 */
public record ScannedFileInfo(String path, long sizeBytes, Instant lastModifiedAt, String storageClass,
                              StorageTier tier, EntryType type, String linkTarget, Instant lastAccessedAt) {
    public ScannedFileInfo {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(type, "type");
        if (lastModifiedAt != null) lastModifiedAt = lastModifiedAt.truncatedTo(ChronoUnit.MICROS);
        if (lastAccessedAt != null) lastAccessedAt = lastAccessedAt.truncatedTo(ChronoUnit.MICROS);
    }

    /** An entry without an access time. Connectors built against API 1.1 and earlier call this constructor. */
    public ScannedFileInfo(String path, long sizeBytes, Instant lastModifiedAt, String storageClass,
                           StorageTier tier, EntryType type, String linkTarget) {
        this(path, sizeBytes, lastModifiedAt, storageClass, tier, type, linkTarget, null);
    }

    public static ScannedFileInfo file(String path, long sizeBytes, Instant lastModifiedAt) {
        return new ScannedFileInfo(path, sizeBytes, lastModifiedAt, null, null, EntryType.FILE, null);
    }
}
