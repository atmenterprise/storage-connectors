package uk.appsthatmatter.storage.connector.smbclient;

import com.hierynomus.msdtyp.FileTime;
import com.hierynomus.mssmb2.SMB2MessageCommandCode;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.protocol.transport.TransportException;
import com.hierynomus.smbj.common.SMBRuntimeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorMetrics;
import uk.appsthatmatter.storage.connector.api.ConnectorSettings;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.credential.CredentialUnavailableException;
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What can be checked without an SMB server; {@link SmbClientServerTest} and the TCK need one. */
class SmbClientConnectorProviderTest {
    private final SmbClientConnectorProvider provider = new SmbClientConnectorProvider();
    private final CredentialMaterial user = CredentialMaterial.secrets(SmbClientConnectorProvider.PASSWORD,
            Map.of("username", "alice", "password", "p"));
    private final System.Logger log = System.getLogger("test");

    private static ConnectionConfig config(String endpoint, String location) {
        return new ConnectionConfig("test", null, location, endpoint, Map.of(), AccessRole.READ_WRITE);
    }

    @Test
    void describesASourceAndTargetWithoutStubs() {
        var descriptor = provider.descriptor();
        assertThat(descriptor.id()).isEqualTo("smb-client");
        assertThat(descriptor.presets()).singleElement().satisfies(preset -> assertThat(preset.id()).isEqualTo("smb-client"));
        assertThat(descriptor.capabilities().kind()).isEqualTo(StorageKind.REMOTE_FS);
        assertThat(descriptor.capabilities().archiveSource()).isTrue();
        assertThat(descriptor.capabilities().archiveTarget()).isTrue();
        assertThat(descriptor.capabilities().stub()).isEqualTo(StubStrategy.NONE);
        assertThat(descriptor.credentialKind("password").fields().field("password").secret()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"smb://files.example.com, archive", "smb://FILE_SERVER:1445/, archive/team-a", "smb://10.0.0.5, /archive/",
            "smb://[fe80::1]:445, D$/x y"})
    void acceptsServersAndShares(String endpoint, String location) {
        assertThat(provider.validate(config(endpoint, location), user)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"files.example.com", "https://files", "smb://", "smb://user@files", "smb://files/share", "smb://files:x"})
    void refusesInvalidServers(String endpoint) {
        assertThat(provider.validate(config(endpoint, "archive"), user))
                .containsExactly("Enter the SMB server, such as smb://files.example.com or smb://files.example.com:445");
    }

    @Test
    void refusesInvalidPortsSharesAndFolders() {
        assertThat(provider.validate(config(null, "archive"), user)).hasSize(1);
        assertThat(provider.validate(config("smb://files:0", ""), user)).containsExactly("Enter a port from 1 to 65535",
                "Enter the share name and an optional folder, such as archive/team-a");
        assertThat(provider.validate(config("smb://files:70000", "archive"), user)).containsExactly("Enter a port from 1 to 65535");
        for (String share : List.of("a:b", "a\\b", "a*", "..", " ", "x".repeat(81))) {
            assertThat(provider.validate(config("smb://files", share), user)).as(share).hasSize(1);
        }
        assertThat(provider.validate(config("smb://files", "archive/../x"), user)).singleElement().asString().contains("..");
        assertThat(provider.validate(config("smb://files", "archive/a?"), user)).singleElement().asString().contains("cannot contain");
        assertThat(provider.validate(config("smb://files", "archive"), CredentialMaterial.none()))
                .containsExactly("This connector requires credentials");
    }

    @Test
    void checksTheHostAndConnectsOnlyWhenUsed() throws IOException {
        var hosts = new ArrayList<String>();
        var context = new ConnectorContext() {
            @Override public System.Logger logger() { return log; }
            @Override public ConnectorMetrics metrics() { return ConnectorMetrics.NOOP; }
            @Override public ConnectorSettings settings() { return ConnectorSettings.EMPTY; }
            @Override public Path stagingDirectory() { return null; }
            @Override public void checkHost(String host) throws IOException {
                hosts.add(host);
                if (host.equals("blocked")) throw new IOException("not allowed");
            }
        };
        try (var connector = Connectors.open(provider, config("smb://Files.invalid", "Archive/Team"), user, context)) {
            assertThat(hosts).containsExactly("Files.invalid");
            assertThat(connector.location().namespace()).isEqualTo("smb:files.invalid:445/archive");
            assertThat(connector.location().path()).isEqualTo("team");
        }
        assertThatThrownBy(() -> Connectors.open(provider, config("smb://blocked", "archive"), user, context))
                .hasMessage("not allowed");
    }

    @Test
    void reportsUnreachableServers() throws IOException {
        int port;
        try (var unused = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = unused.getLocalPort();
        }
        try (var connector = Connectors.open(provider, config("smb://127.0.0.1:" + port, "archive"), user,
                ConnectorContext.standalone("smb-client"))) {
            assertThatThrownBy(connector::checkConnectivity).isInstanceOfSatisfying(StorageException.class, failure -> {
                assertThat(failure.reason()).isEqualTo(Reason.COMMUNICATION);
                assertThat(failure.getCause()).isNull();
            });
        }
    }

    @ParameterizedTest
    @CsvSource({"0xC0000034, NOT_FOUND", "0xC000003A, NOT_FOUND", "0xC0000022, ACCESS_DENIED", "0xC000006D, CREDENTIALS",
            "0xC0000234, CREDENTIALS", "0xC00000CC, INVALID_CONFIGURATION", "0xC0000043, CONFLICT", "0xC00000BA, CONFLICT",
            "0x8000002D, UNSUPPORTED", "0xC0000257, UNSUPPORTED", "0xC000035C, COMMUNICATION", "0xC000007F, OTHER",
            "0xC0001234, OTHER"})
    void mapsStatusCodes(String status, Reason reason) {
        long code = Long.decode(status);
        var failure = SmbErrors.translate(log, "test", new SMBRuntimeException(
                new SMBApiException(code, SMB2MessageCommandCode.SMB2_CREATE, "\\\\files\\private\\name", null)));
        assertThat(failure.reason()).isEqualTo(reason);
        assertThat(failure.providerStatus()).isEqualTo((int) code);
        assertThat(failure.getCause()).isNull();
        assertThat(failure.getMessage()).doesNotContain("private");
    }

    @Test
    void treatsOnlyMissingPathCodesAsMissing() {
        for (int status : new int[]{0xC0000034, 0xC000003A, 0xC000000F, 0xC0000056}) {
            assertThat(SmbErrors.isMissing(SmbErrors.of(status))).isTrue();
        }
        for (int status : new int[]{0xC0000022, 0xC00000CC, 0xC00000C9, 0xC0000033}) {
            assertThat(SmbErrors.isMissing(SmbErrors.of(status))).isFalse();
        }
    }

    @Test
    void reconnectsOnlyWhenTheConnectionIsLost() {
        assertThat(SmbErrors.isConnectionLost(answer(0xC000035CL))).as("session expired").isTrue();
        assertThat(SmbErrors.isConnectionLost(answer(0xC0000022L))).as("access denied").isFalse();
        assertThat(SmbErrors.isConnectionLost(new SMBRuntimeException(new TransportException("reset")))).isTrue();
        assertThat(SmbErrors.isConnectionLost(new SMBRuntimeException(new TransportException(new InterruptedException()))))
                .as("others may still use it").isFalse();
    }

    private static SMBApiException answer(long status) {
        return new SMBApiException(status, SMB2MessageCommandCode.SMB2_CREATE, "test", null);
    }

    @Test
    void translatesOtherFailures() {
        var unavailable = SmbErrors.translate(log, "test", new CredentialUnavailableException("The vault is sealed"));
        assertThat(unavailable.reason()).isEqualTo(Reason.CREDENTIALS);
        assertThat(unavailable).hasMessage("The vault is sealed");
        var dropped = SmbErrors.translate(log, "test", new SMBRuntimeException(new TransportException("Cannot write to \\\\files")));
        assertThat(dropped.reason()).isEqualTo(Reason.COMMUNICATION);
        assertThat(dropped).hasMessage(SmbErrors.COMMUNICATION_FAILURE);
    }

    @Test
    void translatesPathsAndRefusesNamesWindowsForbids() throws StorageException {
        assertThat(SmbPaths.remote("team/a", "b/c.txt")).isEqualTo("team\\a\\b\\c.txt");
        assertThat(SmbPaths.remote("", "")).isEmpty();
        assertThat(SmbPaths.safe("a b/ünï.txt/")).isEqualTo("a b/ünï.txt");
        for (String name : List.of("a:b", "a*", "a?", "a<b", "a>b", "a|b", "a\"b", "tab\tname", "dot.", "space ", "dir./file")) {
            assertThatThrownBy(() -> SmbPaths.safe(name)).as(name).isInstanceOf(StorageException.class);
        }
        assertThatThrownBy(() -> SmbPaths.safe("a\\b")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SmbPaths.safe("../a")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void recognisesStagingNamesInAnyCase() {
        assertThat(SmbPaths.isStaging("a/" + SmbPaths.stagingName())).isTrue();
        assertThat(SmbPaths.isStaging(".Koonj-Transfer")).isTrue();
        assertThat(SmbPaths.isStaging(".koonj-transfer/x")).isTrue();
        assertThat(SmbPaths.isStaging("a/.koonj-transfer-notes.txt")).isFalse();
    }

    @Test
    void reportsLinksButKeepsOtherReparsePointsAsFiles() {
        assertThat(SmbPaths.type(0x20, 0)).isEqualTo(EntryType.FILE);
        assertThat(SmbPaths.type(0x10, 0xA0000003L)).as("not a reparse point").isEqualTo(EntryType.DIRECTORY);
        assertThat(SmbPaths.type(0x410, 0xA0000003L)).as("junction").isEqualTo(EntryType.SYMLINK);
        assertThat(SmbPaths.type(0x420, 0xFFFFFFFFA000000CL)).as("symbolic link").isEqualTo(EntryType.SYMLINK);
        assertThat(SmbPaths.type(0x410, 0x8000000AL)).as("DFS link").isEqualTo(EntryType.SYMLINK);
        assertThat(SmbPaths.type(0x420, 0x80000013L)).as("deduplicated").isEqualTo(EntryType.FILE);
        assertThat(SmbPaths.type(0x410, 0x9000001AL)).as("cloud folder").isEqualTo(EntryType.DIRECTORY);
    }

    @Test
    void leavesOutTimesTheServerDoesNotKeep() {
        assertThat(SmbClientConnector.instant(new FileTime(0))).isNull();
        var time = Instant.parse("2026-01-02T03:04:05.678901Z");
        long ticks = time.getEpochSecond() * 10_000_000 + time.getNano() / 100 + FileTime.WINDOWS_TO_UNIX_EPOCH;
        assertThat(SmbClientConnector.instant(new FileTime(ticks))).isEqualTo(time);
    }
}
