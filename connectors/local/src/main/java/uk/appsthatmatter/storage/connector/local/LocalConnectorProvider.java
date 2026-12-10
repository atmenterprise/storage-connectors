package uk.appsthatmatter.storage.connector.local;

import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.ConfigField;
import uk.appsthatmatter.storage.connector.api.config.ConfigSchema;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorCapabilities;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;
import uk.appsthatmatter.storage.connector.api.util.ConnectorVersion;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Directories on the host: local disks, NAS and NFS mounts. {@link ConnectionConfig#location()} is the absolute root
 * path. The connector uses the host's own filesystem identity, so it accepts no credentials.
 */
public class LocalConnectorProvider implements ConnectorProvider {
    public static final String ID = "local";
    public static final String VERSION = ConnectorVersion.of(LocalConnectorProvider.class);
    public static final String HOST_IDENTITY = "host";
    public static final String VERIFY_NFS_MOUNT = "verifyNfsMount";

    public static final ConnectorCapabilities CAPABILITIES = new ConnectorCapabilities(StorageKind.MOUNTED,
            true, false, StubStrategy.SYMLINK, false, true, false);

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "Local filesystem", "hard-drive",
            List.of(Preset.of("local", "Local directory", "hard-drive"),
                    Preset.of("nas", "NAS mount", "server"),
                    new Preset("nfs", "NFS mount", "server", Map.of(VERIFY_NFS_MOUNT, true))),
            CAPABILITIES,
            ConfigSchema.of(ConfigField.bool(VERIFY_NFS_MOUNT, "Check that the root is an NFS mount").withDefault(false)
                    .withDescription("Refuse to use the root unless it is on an NFS filesystem, so a missing mount is "
                            + "not mistaken for an empty directory.")),
            List.of(), List.of(HOST_IDENTITY));

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        try {
            if (!Path.of(config.location()).isAbsolute()) problems.add("Mounted storage requires an absolute root path");
        } catch (InvalidPathException invalid) {
            problems.add("Mounted storage requires an absolute root path");
        }
        return problems;
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        requireHostIdentity(credentials);
        return new LocalConnector(Path.of(config.location()), config.access(), context,
                config.bool(VERIFY_NFS_MOUNT, false) ? "nfs" : null);
    }

    static void requireHostIdentity(CredentialMaterial credentials) throws StorageException {
        boolean host = credentials instanceof CredentialMaterial.None
                || credentials instanceof CredentialMaterial.Identity identity && HOST_IDENTITY.equals(identity.mode());
        if (!host) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                    "Mounted storage requires the host filesystem identity");
        }
    }
}
