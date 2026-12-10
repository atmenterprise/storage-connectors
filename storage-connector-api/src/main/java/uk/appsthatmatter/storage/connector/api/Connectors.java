package uk.appsthatmatter.storage.connector.api;

import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;

/**
 * Discovery for applications that put connectors on their own class path, outside a host with isolated
 * class loaders.
 */
public final class Connectors {
    private Connectors() {}

    /** Every provider visible to {@code loader} whose API version this API supports, keyed by connector id. */
    public static Map<String, ConnectorProvider> discover(ClassLoader loader) {
        var providers = new LinkedHashMap<String, ConnectorProvider>();
        for (ConnectorProvider provider : ServiceLoader.load(ConnectorProvider.class, loader)) {
            ConnectorDescriptor descriptor = provider.descriptor();
            if (!ConnectorApi.supports(descriptor.apiVersion())) continue;
            var previous = providers.putIfAbsent(descriptor.id(), provider);
            if (previous != null && previous.getClass() != provider.getClass()) {
                throw new IllegalStateException("Two providers declare connector " + descriptor.id());
            }
        }
        return providers;
    }

    public static Optional<ConnectorProvider> find(String id) {
        return Optional.ofNullable(discover(Thread.currentThread().getContextClassLoader()).get(id));
    }

    /**
     * Validates, applies preset defaults and opens a connection with the provider {@code id} found on the class
     * path.
     */
    public static Connector open(String id, ConnectionConfig config, CredentialMaterial credentials,
                                 ConnectorContext context) throws IOException {
        ConnectorProvider provider = find(id).orElseThrow(() -> new StorageException(
                StorageException.Reason.INVALID_CONFIGURATION, "No connector '" + id + "' is installed"));
        return open(provider, config, credentials, context);
    }

    public static Connector open(ConnectorProvider provider, ConnectionConfig config, CredentialMaterial credentials,
                                 ConnectorContext context) throws IOException {
        var problems = provider.validate(config, credentials);
        if (!problems.isEmpty()) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION, String.join("; ", problems));
        }
        return provider.open(withPresetDefaults(provider.descriptor(), config), credentials, context);
    }

    /** {@code config} with its preset id made explicit and its preset and schema defaults applied. */
    public static ConnectionConfig withPresetDefaults(ConnectorDescriptor descriptor, ConnectionConfig config) {
        Preset preset = descriptor.preset(config.preset());
        if (preset == null) throw new IllegalArgumentException("Unknown preset '" + config.preset() + "'");
        var merged = new LinkedHashMap<String, Object>(preset.defaults());
        merged.putAll(config.options());
        return new ConnectionConfig(config.connectionId(), preset.id(), config.location(), config.endpoint(),
                descriptor.options().withDefaults(merged), config.access());
    }
}
