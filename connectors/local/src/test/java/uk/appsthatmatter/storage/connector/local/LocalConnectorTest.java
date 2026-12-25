package uk.appsthatmatter.storage.connector.local;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class LocalConnectorTest {
    @TempDir Path root;

    private Connector connector() throws IOException {
        return Connectors.open(new LocalConnectorProvider(), ConnectionConfig.of(root.toString(), AccessRole.READ_WRITE),
                CredentialMaterial.none(), ConnectorContext.standalone("local"));
    }

    @Test
    void scansBrokenAndDirectoryLinksWithoutFollowingThem() throws IOException {
        Files.createDirectories(root.resolve("actual"));
        Files.writeString(root.resolve("actual/file"), "data");
        Files.createSymbolicLink(root.resolve("shortcut"), Path.of("actual"));
        Files.createSymbolicLink(root.resolve("broken"), Path.of("missing"));
        var connector = connector();

        assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path)
                .containsExactlyInAnyOrder("actual", "actual/file", "shortcut", "broken");
        assertThat(connector.listFiles("broken")).singleElement()
                .satisfies(link -> {
                    assertThat(link.type()).isEqualTo(EntryType.SYMLINK);
                    assertThat(link.linkTarget()).isEqualTo(root.toRealPath().resolve("missing").toString());
                });
        assertThatThrownBy(() -> connector.openRead("shortcut/file", -1)).isInstanceOf(IOException.class);
    }

    @Test
    void reportsAccessTimesOfFilesWithoutReadingThem() throws IOException {
        Path file = Files.writeString(Files.createDirectory(root.resolve("docs")).resolve("report"), "data");
        Files.createSymbolicLink(root.resolve("link"), file);
        Instant accessed = Instant.parse("2024-03-01T10:15:30Z");
        Files.getFileAttributeView(file, BasicFileAttributeView.class)
                .setTimes(FileTime.from(Instant.parse("2023-01-01T00:00:00Z")), FileTime.from(accessed), null);
        var connector = connector();

        for (int scan = 0; scan < 2; scan++) {
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path, ScannedFileInfo::lastAccessedAt)
                    .containsExactlyInAnyOrder(tuple("docs", null), tuple("docs/report", accessed), tuple("link", null));
        }
        assertThat(connector.stat("docs/report")).hasValueSatisfying(info -> assertThat(info.lastAccessedAt()).isEqualTo(accessed));
    }

    @Test
    void recognizesAndRestoresPhysicalFallbackStub() throws IOException {
        Path marker = root.resolve("file.koonj.symlink");
        Files.writeString(marker, "KOONJ-SYMLINK\ns3://archive/file");
        var connector = connector();
        assertThat(connector.readStub("file")).contains("s3://archive/file");
        assertThat(connector.listFiles("")).singleElement()
                .satisfies(link -> {
                    assertThat(link.path()).isEqualTo("file");
                    assertThat(link.linkTarget()).isEqualTo("s3://archive/file");
                });

        assertThatThrownBy(() -> connector.restore("file", new ByteArrayInputStream(new byte[]{1}), 1,
                () -> { throw new IOException("commit failed"); })).hasMessage("commit failed");
        assertThat(marker).exists();
        assertThat(root.resolve("file")).doesNotExist();

        connector.write("file", new ByteArrayInputStream(new byte[]{1}), 1, StorageTier.HOT);
        assertThat(marker).doesNotExist();
        assertThat(Files.readAllBytes(root.resolve("file"))).containsExactly(1);
    }

    @Test
    void archiveStubsUseTheKoonjReferenceAsLinkTarget() throws IOException {
        Files.writeString(root.resolve("data.bin"), "payload");
        String reference = "koonj-ref://0f8fad5b-d9cb-469f-a165-70867728950e";
        connector().writeStub("data.bin", reference, () -> { });
        assertThat(Files.isSymbolicLink(root.resolve("data.bin"))).isTrue();
        assertThat(connector().readStub("data.bin")).contains(reference);
    }

    @Test
    void deletesEmptyDirectoriesButNeverLinksOrTheRoot() throws IOException {
        Path empty = Files.createDirectory(root.resolve("empty"));
        Path link = Files.createSymbolicLink(root.resolve("link"), empty);
        assertThat(connector().deleteEmptyDirectory("link")).isFalse();
        assertThat(connector().deleteEmptyDirectory("empty")).isTrue();
        assertThat(empty).doesNotExist();
        assertThat(Files.isSymbolicLink(link)).isTrue();
        Files.delete(link);
        assertThat(connector().deleteEmptyDirectory("")).isFalse();
        assertThat(root).exists();
    }

    @Test
    void rejectsRelativeRootsCredentialsAndMissingDirectories() throws IOException {
        var provider = new LocalConnectorProvider();
        assertThat(provider.validate(ConnectionConfig.of("relative/path", AccessRole.READ), CredentialMaterial.none()))
                .contains("Mounted storage requires an absolute root path");
        assertThat(provider.validate(ConnectionConfig.of(root.toString(), AccessRole.READ),
                CredentialMaterial.secrets("access-keys", Map.of())))
                .contains("Credential kind 'access-keys' is not supported");
        var missing = provider.open(ConnectionConfig.of(root.resolve("gone").toString(), AccessRole.READ),
                CredentialMaterial.none(), ConnectorContext.standalone("local"));
        assertThatThrownBy(missing::checkConnectivity).isInstanceOfSatisfying(StorageException.class,
                failure -> assertThat(failure.reason()).isEqualTo(StorageException.Reason.NOT_FOUND));
    }

    @Test
    void reportsTheRealRootAsAMountedLocation() throws IOException {
        var location = connector().location();
        assertThat(location.mounted()).isTrue();
        assertThat(location.namespace()).isEqualTo("mount");
        assertThat(location.path()).isEqualTo(root.toRealPath().toString().replace('\\', '/'));
        assertThat(connector().capacity()).isPresent();
    }

    @Test
    void nfsPresetRefusesARootThatIsNotAnNfsMount() throws IOException {
        var provider = new LocalConnectorProvider();
        var config = new ConnectionConfig(null, "nfs", root.toString(), null, Map.of(), AccessRole.READ_WRITE);
        assertThat(Connectors.withPresetDefaults(provider.descriptor(), config).options())
                .containsEntry(LocalConnectorProvider.VERIFY_NFS_MOUNT, true);
        try (var connector = Connectors.open(provider, config, CredentialMaterial.none(), ConnectorContext.standalone("local"))) {
            // The temporary directory is on a local filesystem, as an unmounted NFS share's mount point would be.
            assertThatThrownBy(connector::checkConnectivity).isInstanceOfSatisfying(StorageException.class, failure -> {
                assertThat(failure.reason()).isEqualTo(StorageException.Reason.INVALID_CONFIGURATION);
                assertThat(failure).hasMessageStartingWith("Expected a nfs mount at the storage root");
            });
            assertThatThrownBy(() -> connector.listFiles("")).isInstanceOf(StorageException.class);
        }
    }

    @Test
    void nfsCheckAcceptsNfsVersionsAndRechecksOnHealthChecks() throws IOException {
        var types = new java.util.ArrayDeque<>(java.util.List.of("nfs4", "nfs", "apfs"));
        var connector = new LocalConnector(root, AccessRole.READ_WRITE, ConnectorContext.standalone("local"), "nfs",
                path -> types.removeFirst());
        connector.write("a.txt", new ByteArrayInputStream(new byte[]{1}), 1, StorageTier.HOT);
        connector.listFiles("");
        connector.checkConnectivity();
        assertThatThrownBy(connector::testAccess).hasMessageContaining("found apfs");
    }

    @Test
    void plainLocalConnectionsDoNotCheckTheFilesystem() throws IOException {
        var connector = new LocalConnector(root, AccessRole.READ_WRITE, ConnectorContext.standalone("local"), null,
                path -> { throw new AssertionError("not checked"); });
        connector.checkConnectivity();
    }

    private ConnectionConfig config(String preset, Map<String, Object> options) {
        return new ConnectionConfig(null, preset, root.toString(), null, options, AccessRole.READ_WRITE);
    }

    @Test
    void appendsMountPresetsAndKeepsTheDefault() {
        var descriptor = new LocalConnectorProvider().descriptor();
        assertThat(descriptor.presets()).extracting(Preset::id).containsExactly("local", "nas", "nfs", "efs", "fsx-lustre",
                "fsx-ontap", "lustre", "spectrum-scale", "beegfs", "cephfs", "glusterfs");
        assertThat(descriptor.preset(null).id()).isEqualTo("local");
        assertThat(descriptor.options().field(LocalConnectorProvider.FILESYSTEM).allowedValues())
                .containsExactlyInAnyOrderElementsOf(LocalConnectorProvider.FILESYSTEM_TYPES.keySet());
    }

    @ParameterizedTest
    @CsvSource({"efs, nfs", "fsx-lustre, lustre", "fsx-ontap, nfs", "lustre, lustre", "spectrum-scale, gpfs",
            "beegfs, beegfs", "cephfs, ceph", "glusterfs, glusterfs"})
    void mountPresetsRefuseAnOrdinaryDirectory(String preset, String filesystem) throws IOException {
        var provider = new LocalConnectorProvider();
        try (var connector = Connectors.open(provider, config(preset, Map.of()), CredentialMaterial.none(),
                ConnectorContext.standalone("local"))) {
            assertThatThrownBy(connector::checkConnectivity).isInstanceOfSatisfying(StorageException.class, failure -> {
                assertThat(failure.reason()).isEqualTo(StorageException.Reason.INVALID_CONFIGURATION);
                assertThat(failure).hasMessageStartingWith("Expected a " + filesystem + " mount at the storage root but found ");
            });
            assertThatThrownBy(() -> connector.write("a.txt", new ByteArrayInputStream(new byte[]{1}), 1, StorageTier.HOT))
                    .isInstanceOf(StorageException.class);
        }
        assertThat(root).isEmptyDirectory();
    }

    @Test
    void looksThroughAutomountTriggers() {
        String mounts = """
                overlay / overlay rw 0 0
                systemd-1 /mnt/my\\040data autofs rw,direct 0 0
                fs:/x /mnt/my\\040data lustre rw 0 0
                systemd-1 /mnt/idle autofs rw,direct 0 0
                tmpfs /mnt/my tmpfs rw 0 0
                """;
        assertThat(LocalConnector.topmostType(Path.of("/mnt/my data/team"), mounts, "autofs")).isEqualTo("lustre");
        assertThat(LocalConnector.topmostType(Path.of("/mnt/idle"), mounts, "autofs")).isEqualTo("autofs");
    }

    @Test
    void keepsTheCheckWhenTheHostDropsABlankFilesystem() throws IOException {
        var provider = new LocalConnectorProvider();
        var config = Connectors.withPresetDefaults(provider.descriptor(), config("lustre", Map.of("filesystem", "")));
        assertThat(config.options()).doesNotContainKey("filesystem");
        try (var connector = provider.open(config, CredentialMaterial.none(), ConnectorContext.standalone("local"))) {
            assertThatThrownBy(connector::testAccess).hasMessageStartingWith("Expected a lustre mount");
        }
    }

    @ParameterizedTest
    @CsvSource({"lustre, lustre", "gpfs, gpfs", "beegfs, beegfs", "ceph, ceph", "ceph, fuse.ceph", "ceph, fuse.ceph-fuse",
            "glusterfs, fuse.glusterfs", "glusterfs, GlusterFS"})
    void filesystemChecksAcceptTheTypesOfKernelAndFuseClients(String filesystem, String type) throws IOException {
        onFilesystem(filesystem, type).testAccess();
    }

    @ParameterizedTest
    @CsvSource(value = {"lustre, lustre_tgt", "ceph, fuse", "ceph, fuse.glusterfs", "glusterfs, fuse", "gpfs, ext4", "gpfs, null"},
            nullValues = "null")
    void filesystemChecksRefuseOtherTypes(String filesystem, String type) {
        assertThatThrownBy(() -> onFilesystem(filesystem, type).listFiles(""))
                .hasMessage("Expected a " + filesystem + " mount at the storage root but found " + type);
    }

    private LocalConnector onFilesystem(String filesystem, String type) {
        return LocalConnector.onFilesystem(root, AccessRole.READ_WRITE, ConnectorContext.standalone("local"), filesystem,
                LocalConnectorProvider.FILESYSTEM_TYPES.get(filesystem), path -> type);
    }

    @Test
    void rejectsFilesystemsThatWouldTurnTheCheckOffOrCannotMatch() {
        var provider = new LocalConnectorProvider();
        assertThat(provider.validate(config("lustre", Map.of("filesystem", "beegfs")), CredentialMaterial.none())).isEmpty();
        assertThat(provider.validate(config("lustre", Map.of("filesystem", "")), CredentialMaterial.none()))
                .containsExactly("Choose a filesystem to check for, or leave the setting out");
        assertThat(provider.validate(config("local", Map.of("filesystem", "")), CredentialMaterial.none())).isEmpty();
        for (Object invalid : new Object[]{" ", "ext4", 1}) {
            assertThat(provider.validate(config("lustre", Map.of("filesystem", invalid)), CredentialMaterial.none())).hasSize(1);
        }
        String both = "Check for either an NFS mount or another filesystem, not both";
        assertThat(provider.validate(config("nfs", Map.of("filesystem", "lustre")), CredentialMaterial.none())).containsExactly(both);
        assertThat(provider.validate(config("lustre", Map.of("verifyNfsMount", true)), CredentialMaterial.none())).containsExactly(both);
        assertThatThrownBy(() -> provider.open(config("local", Map.of("filesystem", "ext4")), CredentialMaterial.none(),
                ConnectorContext.standalone("local"))).isInstanceOf(StorageException.class);
    }
}
