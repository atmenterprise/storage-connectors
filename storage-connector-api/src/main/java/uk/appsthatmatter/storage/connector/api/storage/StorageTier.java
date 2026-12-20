package uk.appsthatmatter.storage.connector.api.storage;

import uk.appsthatmatter.storage.connector.api.Connector;

/**
 * Provider-neutral access tiers. Each connector maps these to its own storage classes, and maps the classes
 * it reads back to the nearest tier.
 */
public enum StorageTier {
    /** Frequent access. */
    HOT,
    /** Infrequent access, readable immediately. */
    COOL,
    /** Rare access, readable immediately at a higher retrieval cost. */
    COLD,
    /** Long-term retention. Reads may need {@link Connector#requestColdRestore(String) a restore} first. */
    ARCHIVE
}
