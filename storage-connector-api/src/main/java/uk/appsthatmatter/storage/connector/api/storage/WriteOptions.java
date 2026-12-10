package uk.appsthatmatter.storage.connector.api.storage;

import java.util.Objects;

/**
 * Placement for a written file.
 *
 * @param tier         the provider-neutral tier, mapped by the connector
 * @param storageClass an optional provider-specific class, such as S3 {@code INTELLIGENT_TIERING}. When set it
 *                     takes precedence over {@code tier}; connectors that have no classes ignore it.
 */
public record WriteOptions(StorageTier tier, String storageClass) {
    public static final WriteOptions DEFAULT = new WriteOptions(StorageTier.HOT, null);

    public WriteOptions {
        Objects.requireNonNull(tier, "tier");
        if (storageClass != null && !storageClass.matches("[A-Z][A-Z0-9_]{0,63}")) {
            throw new IllegalArgumentException("Storage classes use upper-case letters, digits and underscores");
        }
    }

    public static WriteOptions tier(StorageTier tier) { return new WriteOptions(tier, null); }

    public static WriteOptions storageClass(StorageTier fallback, String storageClass) {
        return new WriteOptions(fallback, storageClass);
    }
}
