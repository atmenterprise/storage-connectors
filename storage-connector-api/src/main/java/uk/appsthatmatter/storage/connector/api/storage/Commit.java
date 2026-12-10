package uk.appsthatmatter.storage.connector.api.storage;

import java.io.IOException;

/**
 * The host's own bookkeeping for a stub or restore, run after the connector has staged the change. If it throws,
 * the connector rolls the storage back to its previous state and rethrows.
 */
@FunctionalInterface
public interface Commit {
    Commit NONE = () -> {};

    void run() throws IOException;
}
