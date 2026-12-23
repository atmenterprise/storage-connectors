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
import java.util.Set;

/**
 * Directories on the host: local disks, NAS and NFS mounts, and parallel file systems such as Lustre.
 * {@link ConnectionConfig#location()} is the absolute root path. The connector uses the host's own filesystem
 * identity, so it accepts no credentials.
 */
public class LocalConnectorProvider implements ConnectorProvider {
    public static final String ID = "local";
    public static final String VERSION = ConnectorVersion.of(LocalConnectorProvider.class);
    public static final String HOST_IDENTITY = "host";
    public static final String VERIFY_NFS_MOUNT = "verifyNfsMount";
    public static final String FILESYSTEM = "filesystem";

    /** The mount types each {@link #FILESYSTEM} value accepts, from kernel and FUSE clients. */
    static final Map<String, Set<String>> FILESYSTEM_TYPES = Map.of(
            "lustre", Set.of("lustre"),
            "gpfs", Set.of("gpfs"),
            "beegfs", Set.of("beegfs"),
            "ceph", Set.of("ceph", "fuse.ceph", "fuse.ceph-fuse"),
            "glusterfs", Set.of("glusterfs", "fuse.glusterfs"));

    public static final ConnectorCapabilities CAPABILITIES = new ConnectorCapabilities(StorageKind.MOUNTED,
            true, false, StubStrategy.SYMLINK, false, true, false);

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "Local filesystem", "hard-drive",
            List.of(Preset.of("local", "Local directory", "hard-drive"),
                    Preset.of("nas", "NAS mount", "server"),
                    new Preset("nfs", "NFS mount", "server", Map.of(VERIFY_NFS_MOUNT, true)),
                    new Preset("efs", "Amazon EFS", "cloud", Map.of(VERIFY_NFS_MOUNT, true)),
                    new Preset("fsx-lustre", "Amazon FSx for Lustre", "cloud", Map.of(FILESYSTEM, "lustre")),
                    new Preset("fsx-ontap", "Amazon FSx for NetApp ONTAP (NFS)", "cloud", Map.of(VERIFY_NFS_MOUNT, true)),
                    new Preset("lustre", "Lustre", "server", Map.of(FILESYSTEM, "lustre")),
                    new Preset("spectrum-scale", "IBM Storage Scale (GPFS)", "server", Map.of(FILESYSTEM, "gpfs")),
                    new Preset("beegfs", "BeeGFS", "server", Map.of(FILESYSTEM, "beegfs")),
                    new Preset("cephfs", "CephFS", "server", Map.of(FILESYSTEM, "ceph")),
                    new Preset("glusterfs", "GlusterFS", "server", Map.of(FILESYSTEM, "glusterfs"))),
            CAPABILITIES,
            ConfigSchema.of(ConfigField.bool(VERIFY_NFS_MOUNT, "Check that the root is an NFS mount").withDefault(false)
                    .withDescription("Refuse to use the root unless it is on an NFS filesystem, so a missing mount is "
                            + "not mistaken for an empty directory."),
                    ConfigField.string(FILESYSTEM, "Check the mounted filesystem")
                            .withAllowedValues("lustre", "gpfs", "beegfs", "ceph", "glusterfs")
                            .withDescription("Refuse to use the root unless it is on this filesystem, so a missing mount "
                                    + "is not mistaken for an empty directory.")),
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
        // The schema drops empty text, which would turn off the check that a preset asks for. Without such a check,
        // empty text only means that a form left the setting out.
        if ("".equals(config.options().get(FILESYSTEM)) && option(config, FILESYSTEM) != null) {
            problems.add("Choose a filesystem to check for, or leave the setting out");
        }
        if (Boolean.TRUE.equals(option(config, VERIFY_NFS_MOUNT)) && option(config, FILESYSTEM) != null) {
            problems.add("Check for either an NFS mount or another filesystem, not both");
        }
        return problems;
    }

    /** An option or, where it is missing or blank, the preset's default, even if the host has not applied it. */
    private static Object option(ConnectionConfig config, String name) {
        Object value = config.options().get(name);
        if (value != null && !"".equals(value)) return value;
        Preset preset = DESCRIPTOR.preset(config.preset());
        return preset == null ? null : preset.defaults().get(name);
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        requireHostIdentity(credentials);
        Path root = Path.of(config.location());
        if (option(config, FILESYSTEM) instanceof String filesystem) {
            Set<String> types = FILESYSTEM_TYPES.get(filesystem);
            if (types == null) {
                throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                        "The filesystem to check for is not supported");
            }
            return LocalConnector.onFilesystem(root, config.access(), context, filesystem, types);
        }
        return new LocalConnector(root, config.access(), context,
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
