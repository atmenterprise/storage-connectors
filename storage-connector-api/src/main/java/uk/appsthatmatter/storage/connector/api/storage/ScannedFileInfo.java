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
 */
public record ScannedFileInfo(String path, long sizeBytes, Instant lastModifiedAt, String storageClass,
                              StorageTier tier, EntryType type, String linkTarget) {
    public ScannedFileInfo {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(type, "type");
        if (lastModifiedAt != null) lastModifiedAt = lastModifiedAt.truncatedTo(ChronoUnit.MICROS);
    }

    public static ScannedFileInfo file(String path, long sizeBytes, Instant lastModifiedAt) {
        return new ScannedFileInfo(path, sizeBytes, lastModifiedAt, null, null, EntryType.FILE, null);
    }
}
