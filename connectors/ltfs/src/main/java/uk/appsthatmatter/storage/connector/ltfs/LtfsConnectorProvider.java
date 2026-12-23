package uk.appsthatmatter.storage.connector.ltfs;

import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.ConfigSchema;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorCapabilities;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;
import uk.appsthatmatter.storage.connector.api.util.ConnectorVersion;
import uk.appsthatmatter.storage.connector.local.LocalConnectorProvider;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Tape cartridges mounted on the host with LTFS. {@link ConnectionConfig#location()} is the absolute path of the
 * mounted volume, or of a directory on it. The connector uses the host's own filesystem identity, so it accepts no
 * credentials.
 */
public class LtfsConnectorProvider implements ConnectorProvider {
    public static final String ID = "ltfs";
    public static final String VERSION = ConnectorVersion.of(LtfsConnectorProvider.class);

    private static final ConnectorCapabilities CAPABILITIES = new ConnectorCapabilities(StorageKind.MOUNTED,
            false, true, StubStrategy.NONE, false, true, false);

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "LTFS tape", "package", List.of(Preset.of("ltfs", "LTFS tape", "package")),
            CAPABILITIES, ConfigSchema.EMPTY, List.of(), List.of(LocalConnectorProvider.HOST_IDENTITY));

    private final LtfsConnector.FileStoreName fileStoreName;

    public LtfsConnectorProvider() {
        this(path -> Files.getFileStore(path).name());
    }

    LtfsConnectorProvider(LtfsConnector.FileStoreName fileStoreName) {
        this.fileStoreName = fileStoreName;
    }

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        if (!absolute(config.location())) {
            problems.add("LTFS requires the absolute path where the tape is mounted, such as /ltfs");
        }
        return problems;
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context)
            throws IOException {
        if (!(credentials instanceof CredentialMaterial.None)
                && !(credentials instanceof CredentialMaterial.Identity identity
                && LocalConnectorProvider.HOST_IDENTITY.equals(identity.mode()))) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                    "Mounted storage requires the host filesystem identity");
        }
        return new LtfsConnector(Path.of(config.location()), config.access(), context, fileStoreName);
    }

    private static boolean absolute(String location) {
        try {
            return Path.of(location).isAbsolute();
        } catch (InvalidPathException invalid) {
            return false;
        }
    }
}
