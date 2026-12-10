package uk.appsthatmatter.storage.connector.s3;

import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;

import java.util.Set;

/** Maps S3 storage classes to {@link StorageTier} and back. */
final class StorageClasses {
    /** Classes whose objects must be restored before they can be read. */
    static final Set<String> RESTORE_REQUIRED = Set.of("GLACIER", "DEEP_ARCHIVE");

    private StorageClasses() {}

    static StorageTier tier(String storageClass) {
        if (storageClass == null) return StorageTier.HOT;
        return switch (storageClass) {
            case "STANDARD", "REDUCED_REDUNDANCY", "EXPRESS_ONEZONE", "OUTPOSTS" -> StorageTier.HOT;
            case "STANDARD_IA", "ONEZONE_IA", "INTELLIGENT_TIERING" -> StorageTier.COOL;
            case "GLACIER_IR", "SNOW" -> StorageTier.COLD;
            case "GLACIER", "DEEP_ARCHIVE" -> StorageTier.ARCHIVE;
            default -> null;
        };
    }

    /** The class to write: an explicit class wins, otherwise the tier's usual class. */
    static String storageClass(WriteOptions options) {
        if (options.storageClass() != null) return options.storageClass();
        return switch (options.tier()) {
            case HOT -> "STANDARD";
            case COOL -> "STANDARD_IA";
            case COLD -> "GLACIER_IR";
            case ARCHIVE -> "GLACIER";
        };
    }
}
