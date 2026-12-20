package uk.appsthatmatter.storage.connector.s3;

import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;

/**
 * Maps storage classes to {@link StorageTier} and back. Reading recognises the classes of Amazon S3 and of the
 * S3-compatible stores the presets cover; writing depends on the store's {@link S3Dialect}.
 */
final class StorageClasses {
    private StorageClasses() {}

    static StorageTier tier(String storageClass) {
        if (storageClass == null) return StorageTier.HOT;
        return switch (storageClass) {
            case "STANDARD", "REDUCED_REDUNDANCY", "EXPRESS_ONEZONE", "OUTPOSTS",
                 "MULTI_REGIONAL", "REGIONAL", "DURABLE_REDUCED_AVAILABILITY", "MAZ_STANDARD", "Standard" ->
                    StorageTier.HOT;
            case "STANDARD_IA", "ONEZONE_IA", "INTELLIGENT_TIERING", "NEARLINE", "MAZ_STANDARD_IA", "IA" ->
                    StorageTier.COOL;
            case "GLACIER_IR", "SNOW", "COLDLINE" -> StorageTier.COLD;
            case "GLACIER", "DEEP_ARCHIVE", "ARCHIVE", "Archive", "ColdArchive", "DeepColdArchive" ->
                    StorageTier.ARCHIVE;
            default -> null;
        };
    }

    /** The class to write: an explicit class wins, then the tier's class in Amazon S3. */
    static String storageClass(WriteOptions options) {
        return storageClass(S3Dialect.AWS, options);
    }

    /**
     * The class to write: an explicit class wins, otherwise the tier's class in {@code dialect}. {@code null} leaves
     * the class to the bucket's default.
     */
    static String storageClass(S3Dialect dialect, WriteOptions options) {
        if (options.storageClass() != null) return options.storageClass();
        return dialect.storageClass(options.tier());
    }
}
