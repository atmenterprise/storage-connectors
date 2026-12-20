package uk.appsthatmatter.storage.connector.api.descriptor;

import uk.appsthatmatter.storage.connector.api.Connector;

import java.util.Objects;

/**
 * What a connector can do. Hosts use these flags, not the connector's identity, to decide which transfers are
 * possible.
 *
 * @param archiveSource   files can be archived from this storage, and recalled back to it
 * @param archiveTarget   files can be archived to this storage, and recalled from it
 * @param stub            how archived files are replaced at the source
 * @param coldTiers       the storage has tiers that need {@link Connector#requestColdRestore} before reading
 * @param capacity        {@link Connector#capacity()} reports real values
 * @param resumableWrites interrupted writes can continue instead of starting again
 */
public record ConnectorCapabilities(StorageKind kind, boolean archiveSource, boolean archiveTarget,
                                    StubStrategy stub, boolean coldTiers, boolean capacity,
                                    boolean resumableWrites) {
    public ConnectorCapabilities {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(stub, "stub");
        if (!archiveSource && !archiveTarget) {
            throw new IllegalArgumentException("A connector must be an archive source, an archive target, or both");
        }
    }
}
