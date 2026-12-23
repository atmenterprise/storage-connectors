package uk.appsthatmatter.storage.connector.hdfs;

import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class HdfsConnectorProviderTest {
    private final HdfsConnectorProvider provider = new HdfsConnectorProvider();
    private final CredentialMaterial user = CredentialMaterial.secrets(HdfsConnectorProvider.SIMPLE, Map.of("userName", FakeWebHdfs.USER));

    private static ConnectionConfig config(String location, String endpoint) {
        return new ConnectionConfig("test", null, location, endpoint, Map.of(), AccessRole.READ_WRITE);
    }

    private Connector open(FakeWebHdfs hdfs) throws IOException {
        return Connectors.open(provider, config("/data/tck", hdfs.url()), user, ConnectorContext.standalone("hdfs"));
    }

    private static ByteArrayInputStream bytes(String text) { return new ByteArrayInputStream(text.getBytes()); }

    @Test
    void validatesEndpointsPathsAndPasswordsOverHttp() {
        assertThat(provider.validate(config("/archive", "http://namenode:9870"), user)).isEmpty();
        assertThat(provider.validate(config("archive", "http://namenode:9870"), user))
                .containsExactly("Enter an absolute HDFS path, such as /archive/team-a");
        assertThat(provider.validate(config("/a/../b", "http://namenode:9870"), user)).hasSize(1);
        assertThat(provider.validate(config("/archive", null), user)).hasSize(1);
        var basic = CredentialMaterial.secrets(HdfsConnectorProvider.BASIC, Map.of("username", "u", "password", "p"));
        assertThat(provider.validate(config("/archive", "http://knox:8443/gateway/default"), basic))
                .containsExactly("Passwords are only sent over https");
        assertThat(provider.validate(config("/archive", "https://knox:8443/gateway/default"), basic)).isEmpty();
    }

    @Test
    void fallsBackWhenServersLackBatchListingAndRenameOptions() throws IOException {
        try (var hdfs = new FakeWebHdfs(); var connector = open(hdfs)) {
            hdfs.httpFsLike = true;
            for (int i = 0; i < 5; i++) connector.write("d/f" + i, bytes("v1"), 2, StorageTier.HOT);
            connector.write("d/f0", bytes("v2!"), 3, StorageTier.HOT);
            try (var in = connector.openRead("d/f0", 3)) {
                assertThat(in.readAllBytes()).isEqualTo("v2!".getBytes());
            }
            assertThat(connector.listFiles("d")).hasSize(6);
            assertThat(hdfs.nodes.keySet()).noneMatch(path -> path.contains(".koonj-transfer/") && !path.endsWith(".koonj-transfer"));
        }
    }

    @Test
    void ezmeralPresetWorksThroughHttpFs() throws IOException {
        assertThat(provider.descriptor().presets()).extracting(Preset::id)
                .containsExactly("webhdfs", "httpfs", "knox", "ezmeral");
        assertThat(provider.descriptor().preset(null).id()).isEqualTo("webhdfs");
        try (var hdfs = new FakeWebHdfs()) {
            hdfs.httpFsLike = true;
            var config = new ConnectionConfig("test", "ezmeral", "/data/tck", hdfs.url(), Map.of(), AccessRole.READ_WRITE);
            try (var connector = Connectors.open(provider, config, user, ConnectorContext.standalone("hdfs"))) {
                connector.testAccess();
                connector.write("d/f", bytes("v1"), 2, StorageTier.HOT);
                connector.write("d/f", bytes("v2!"), 3, StorageTier.HOT);
                assertThat(connector.stat("d/f")).hasValueSatisfying(info -> assertThat(info.sizeBytes()).isEqualTo(3));
                connector.delete("d/f");
                assertThat(connector.listFiles("d")).extracting(ScannedFileInfo::path).containsExactly("d");
            }
        }
    }

    @Test
    void pagesThroughLargeDirectoriesAndHidesStaging() throws IOException {
        try (var hdfs = new FakeWebHdfs(); var connector = open(hdfs)) {
            for (int i = 0; i < 7; i++) connector.write("many/f" + i, bytes("x"), 1, StorageTier.HOT);
            connector.testAccess();
            assertThat(connector.listFiles("").stream().map(ScannedFileInfo::path))
                    .contains("many", "many/f0", "many/f6").hasSize(8).noneMatch(path -> path.contains("koonj"));
            assertThat(connector.attributes("many/f0").owner()).isEqualTo("alice");
        }
    }

    @Test
    void reportsAccessTimesOfFilesOnlyWhereTheClusterRecordsThem() throws IOException {
        try (var hdfs = new FakeWebHdfs(); var connector = open(hdfs)) {
            connector.write("d/report", bytes("x"), 1, StorageTier.HOT);
            var accessed = connector.attributes("d/report").lastAccessedAt();
            assertThat(connector.listFiles("d")).extracting(ScannedFileInfo::path, ScannedFileInfo::lastAccessedAt)
                    .containsExactlyInAnyOrder(tuple("d", null), tuple("d/report", accessed));
            hdfs.accessTimes = false;
            assertThat(connector.stat("d/report")).hasValueSatisfying(info -> assertThat(info.lastAccessedAt()).isNull());
        }
    }

    @Test
    void refusesToReplaceDirectoriesOrDeleteThem() throws IOException {
        try (var hdfs = new FakeWebHdfs(); var connector = open(hdfs)) {
            connector.write("dir/inner.txt", bytes("x"), 1, StorageTier.HOT);
            assertThatThrownBy(() -> connector.write("dir", bytes("x"), 1, StorageTier.HOT))
                    .isInstanceOfSatisfying(StorageException.class, failure ->
                            assertThat(failure.reason()).isEqualTo(StorageException.Reason.CONFLICT));
            assertThatThrownBy(() -> connector.delete("dir")).isInstanceOf(StorageException.class);
        }
    }

    @Test
    void reportsRejectedUsersAsCredentialFailures() throws IOException {
        try (var hdfs = new FakeWebHdfs(); var connector = Connectors.open(provider, config("/data/tck", hdfs.url()),
                CredentialMaterial.secrets(HdfsConnectorProvider.SIMPLE, Map.of("userName", "mallory")),
                ConnectorContext.standalone("hdfs"))) {
            assertThatThrownBy(connector::checkConnectivity).isInstanceOfSatisfying(StorageException.class, failure -> {
                assertThat(failure.reason()).isEqualTo(StorageException.Reason.CREDENTIALS);
                assertThat(failure).hasMessage("HDFS request failed with HTTP 401 (SecurityException)");
            });
        }
    }

    @Test
    void keepsKeytabsInAPrivateFileUntilClosed() throws IOException {
        var keytab = CredentialMaterial.secrets(HdfsConnectorProvider.KERBEROS_KEYTAB, Map.of("principal", "svc@EXAMPLE.COM",
                "keytab", java.util.Base64.getEncoder().encodeToString(new byte[]{5, 2, 0, 0})));
        Path staging = Files.createTempDirectory("hdfs-test");
        var context = new ConnectorContext.Standalone(System.getLogger("hdfs"),
                uk.appsthatmatter.storage.connector.api.ConnectorMetrics.NOOP,
                uk.appsthatmatter.storage.connector.api.ConnectorSettings.EMPTY, staging);
        var connector = Connectors.open(provider, config("/data", "http://127.0.0.1:1"), keytab, context);
        try (var files = Files.walk(staging)) {
            var file = files.filter(path -> path.getFileName().toString().equals("connector.keytab")).findFirst().orElseThrow();
            assertThat(Files.getPosixFilePermissions(file))
                    .containsExactlyInAnyOrder(java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                            java.nio.file.attribute.PosixFilePermission.OWNER_WRITE);
        }
        // There is no KDC, so authenticating fails cleanly as a credentials problem.
        assertThatThrownBy(connector::checkConnectivity).isInstanceOfSatisfying(StorageException.class, failure ->
                assertThat(failure.reason()).isEqualTo(StorageException.Reason.CREDENTIALS));
        connector.close();
        try (var files = Files.list(staging)) {
            assertThat(files).isEmpty();
        }
    }
}
