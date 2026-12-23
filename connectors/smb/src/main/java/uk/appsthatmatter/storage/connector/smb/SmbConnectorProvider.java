package uk.appsthatmatter.storage.connector.smb;

import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.ConfigSchema;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.api.util.ConnectorVersion;
import uk.appsthatmatter.storage.connector.local.LocalConnector;
import uk.appsthatmatter.storage.connector.local.LocalConnectorProvider;

import java.io.File;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * SMB shares. On Linux and macOS the share must be mounted on the host and {@link ConnectionConfig#location()}
 * is its absolute mount path. On Windows it may also be a UNC path ({@code \\server\share}, {@code //server/share}
 * or {@code smb://server/share}). Files are then handled exactly like the {@code local} connector.
 */
public class SmbConnectorProvider implements ConnectorProvider {
    public static final String ID = "smb";
    public static final String VERSION = ConnectorVersion.of(SmbConnectorProvider.class);

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "SMB share", "network",
            List.of(Preset.of("smb", "SMB share", "network"),
                    Preset.of("fsx-windows", "Amazon FSx for Windows File Server", "cloud"),
                    Preset.of("fsx-ontap", "Amazon FSx for NetApp ONTAP (SMB)", "cloud")),
            LocalConnectorProvider.CAPABILITIES, ConfigSchema.EMPTY, List.of(),
            List.of(LocalConnectorProvider.HOST_IDENTITY));

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        if (!networkShare(config.location()) && !absolute(config.location())) {
            problems.add("SMB requires an absolute mount path or a Windows UNC share");
        }
        return problems;
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        if (!(credentials instanceof CredentialMaterial.None)
                && !(credentials instanceof CredentialMaterial.Identity identity
                && LocalConnectorProvider.HOST_IDENTITY.equals(identity.mode()))) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                    "Mounted storage requires the host filesystem identity");
        }
        return new LocalConnector(mountPath(config.location(), File.separatorChar == '\\'), config.access(), context);
    }

    static Path mountPath(String share, boolean windows) throws StorageException {
        if (!networkShare(share)) return Path.of(share);
        if (!windows) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                    "Mount the SMB share on the server and register its absolute mount path");
        }
        return Path.of((share.startsWith("smb://") ? share.substring(4) : share).replace('/', '\\'));
    }

    static boolean networkShare(String share) {
        return share.startsWith("smb://") || share.startsWith("//") || share.startsWith("\\\\");
    }

    private static boolean absolute(String share) {
        try {
            return Path.of(share).isAbsolute();
        } catch (InvalidPathException invalid) {
            return false;
        }
    }
}
