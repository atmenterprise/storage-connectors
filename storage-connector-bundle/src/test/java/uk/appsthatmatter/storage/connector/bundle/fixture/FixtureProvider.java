package uk.appsthatmatter.storage.connector.bundle.fixture;

import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.ConfigSchema;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorCapabilities;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;

import java.util.List;

public class FixtureProvider implements ConnectorProvider {
    public static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor("fixture", "1.2.3", ConnectorApi.VERSION,
            "Fixture", "box", List.of(Preset.of("default", "Default", "box")),
            new ConnectorCapabilities(StorageKind.OBJECT, false, true, StubStrategy.NONE, false, false, false),
            ConfigSchema.EMPTY, List.of(), List.of("host"));

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) {
        throw new UnsupportedOperationException();
    }
}
