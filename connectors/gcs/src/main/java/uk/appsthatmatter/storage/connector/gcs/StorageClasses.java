package uk.appsthatmatter.storage.connector.gcs;

import com.google.cloud.storage.StorageClass;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;

/** Maps GCS storage classes to {@link StorageTier} and back. */
final class StorageClasses {
    private StorageClasses() {}

    static StorageTier tier(StorageClass storageClass) {
        if (storageClass == null) return StorageTier.HOT;
        return switch (storageClass.name()) {
            case "STANDARD", "MULTI_REGIONAL", "REGIONAL", "DURABLE_REDUCED_AVAILABILITY" -> StorageTier.HOT;
            case "NEARLINE" -> StorageTier.COOL;
            case "COLDLINE" -> StorageTier.COLD;
            case "ARCHIVE" -> StorageTier.ARCHIVE;
            default -> null;
        };
    }

    static StorageClass storageClass(WriteOptions options) throws StorageException {
        if (options.storageClass() != null) {
            try {
                return StorageClass.valueOfStrict(options.storageClass());
            } catch (IllegalArgumentException unknown) {
                throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                        "GCS has no storage class " + options.storageClass());
            }
        }
        return switch (options.tier()) {
            case HOT -> StorageClass.STANDARD;
            case COOL -> StorageClass.NEARLINE;
            case COLD -> StorageClass.COLDLINE;
            case ARCHIVE -> StorageClass.ARCHIVE;
        };
    }
}
