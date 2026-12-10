package uk.appsthatmatter.storage.connector.api;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/** Services the host provides to an open connector. */
public interface ConnectorContext {
    System.Logger logger();

    ConnectorMetrics metrics();

    ConnectorSettings settings();

    /**
     * Throws when the host does not allow connections to {@code host}. Connectors call this before connecting to
     * any host taken from configuration, which protects hosts against server-side request forgery.
     */
    void checkHost(String host) throws IOException;

    /** A private directory for staging files, or {@code null} to use the JVM temporary directory. */
    Path stagingDirectory();

    /** A context for use outside a host: system logging, no metrics, no host restrictions. */
    static ConnectorContext standalone(String connectorId, ConnectorSettings settings) {
        return new Standalone(System.getLogger("storage.connector." + connectorId), ConnectorMetrics.NOOP,
                Objects.requireNonNull(settings, "settings"), null);
    }

    static ConnectorContext standalone(String connectorId) {
        return standalone(connectorId, ConnectorSettings.EMPTY);
    }

    record Standalone(System.Logger logger, ConnectorMetrics metrics, ConnectorSettings settings,
                      Path stagingDirectory) implements ConnectorContext {
        @Override
        public void checkHost(String host) { }
    }
}
