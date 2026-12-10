package uk.appsthatmatter.storage.connector.azure;

import com.azure.storage.blob.models.AccessTier;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;

import java.util.Locale;

/** Maps Azure access tiers to {@link StorageTier} and back. */
final class AccessTiers {
    private AccessTiers() {}

    static StorageTier tier(AccessTier accessTier) {
        if (accessTier == null) return null;
        return switch (accessTier.toString().toLowerCase(Locale.ROOT)) {
            case "hot", "premium" -> StorageTier.HOT;
            case "cool" -> StorageTier.COOL;
            case "cold" -> StorageTier.COLD;
            case "archive" -> StorageTier.ARCHIVE;
            default -> null;
        };
    }

    static AccessTier accessTier(WriteOptions options) throws StorageException {
        if (options.storageClass() != null) {
            return switch (options.storageClass()) {
                case "HOT" -> AccessTier.HOT;
                case "COOL" -> AccessTier.COOL;
                case "COLD" -> AccessTier.COLD;
                case "ARCHIVE" -> AccessTier.ARCHIVE;
                default -> throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                        "Azure has no access tier " + options.storageClass());
            };
        }
        return switch (options.tier()) {
            case HOT -> AccessTier.HOT;
            case COOL -> AccessTier.COOL;
            case COLD -> AccessTier.COLD;
            case ARCHIVE -> AccessTier.ARCHIVE;
        };
    }
}
