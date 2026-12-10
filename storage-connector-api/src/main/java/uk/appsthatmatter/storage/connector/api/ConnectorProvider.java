package uk.appsthatmatter.storage.connector.api;

import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;

import java.io.IOException;
import java.util.List;

/**
 * Entry point of a connector, discovered with {@link java.util.ServiceLoader} through
 * {@code META-INF/services/uk.appsthatmatter.storage.connector.api.ConnectorProvider}. Implementations need a public
 * no-argument constructor and must be cheap to create: hosts call {@link #descriptor()} without opening anything.
 */
public interface ConnectorProvider {
    ConnectorDescriptor descriptor();

    /**
     * Checks a connection before saving or opening it. The default checks the descriptor's schema; connectors add
     * their own rules, such as the format of {@link ConnectionConfig#location()}.
     */
    default List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        return descriptor().validate(config, credentials);
    }

    /**
     * Opens a connector. {@code config} has preset defaults applied and has passed {@link #validate}. Opening
     * should not do network calls; the first operation may.
     */
    Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException;
}
