package uk.appsthatmatter.storage.connector.ftp;

import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.Connector;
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
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FtpConnectorProviderTest {
    private final FtpConnectorProvider provider = new FtpConnectorProvider();

    private static ConnectionConfig config(String preset, String location, String endpoint, Map<String, Object> options) {
        return new ConnectionConfig("test", preset, location, endpoint, options, AccessRole.READ_WRITE);
    }

    private java.util.List<String> problems(String preset, String location, String endpoint) {
        return provider.validate(config(preset, location, endpoint, Map.of()), TestFtpServer.credentials());
    }

    static void assertReason(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, Reason reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(StorageException.class,
                failure -> assertThat(failure.reason()).as(failure.getMessage()).isEqualTo(reason));
    }

    @Test
    void describesAnArchiveSourceAndTargetWithoutStubs() {
        var descriptor = provider.descriptor();
        assertThat(descriptor.id()).isEqualTo("ftp");
        assertThat(descriptor.presets()).extracting(Preset::id).containsExactly("ftps", "ftps-implicit", "ftp");
        assertThat(descriptor.presets()).extracting(Preset::icon).containsOnly("network");
        assertThat(descriptor.capabilities().kind()).isEqualTo(StorageKind.REMOTE_FS);
        assertThat(descriptor.capabilities().archiveSource()).isTrue();
        assertThat(descriptor.capabilities().archiveTarget()).isTrue();
        assertThat(descriptor.capabilities().stub()).isEqualTo(StubStrategy.NONE);
    }

    @Test
    void acceptsServerUrlsThatMatchThePreset() {
        assertThat(problems(null, "/", "ftps://files.example.com")).isEmpty();
        assertThat(problems("ftps", "/archive/team a", "ftps://files.example.com:2121/")).isEmpty();
        assertThat(problems("ftps-implicit", "/archive", "FTPS://[::1]:990")).isEmpty();
        assertThat(problems("ftp", "/archive", "ftp://files.example.com")).isEmpty();
        for (String wrong : new String[]{null, "files.example.com", "ftp://files.example.com", "ftps://u:p@host",
                "ftps://host/path", "ftps://host?x", "ftps://host:0", "ftps://host:70000", "ftps:// host"}) {
            assertThat(problems("ftps", "/archive", wrong)).as(String.valueOf(wrong)).hasSize(1);
        }
    }

    @Test
    void saysThatPlainFtpIsNotEncrypted() {
        assertThat(problems("ftp", "/archive", null)).singleElement().asString()
                .contains("ftp://host", "sends passwords and data unencrypted");
        assertThat(problems("ftps", "/archive", "ftp://host")).singleElement().asString()
                .contains("ftps://host", "sends passwords and data unencrypted");
        var withCertificate = config("ftp", "/archive", "ftp://host",
                Map.of("caCertificate", TestCertificate.create("dns:host").pem()));
        assertThat(provider.validate(withCertificate, TestFtpServer.credentials())).singleElement().asString()
                .contains("sends passwords and data unencrypted");
    }

    @Test
    void rejectsLocationsThatAreNotAbsoluteOrInjectCommands() {
        for (String wrong : new String[]{"", "archive", "/a/../b", "/a//b", "/a\r\nDELE b", "/a\nb", "/a\0b"}) {
            assertThat(problems("ftps", wrong, "ftps://host"))
                    .containsExactly("Enter an absolute path on the FTP server, such as /archive/team-a");
        }
    }

    @Test
    void rejectsTextThatIsNotACertificate() {
        for (String wrong : new String[]{"nonsense", "-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----"}) {
            assertThat(provider.validate(config("ftps", "/a", "ftps://host", Map.of("caCertificate", wrong)),
                    TestFtpServer.credentials())).singleElement().asString().contains("-----BEGIN CERTIFICATE-----");
        }
    }

    @Test
    void checksTheHostBeforeConnectingAndLocatesTheServer() throws IOException {
        var checked = new AtomicReference<String>();
        var context = new ConnectorContext() {
            @Override public System.Logger logger() { return System.getLogger("ftp"); }
            @Override public ConnectorMetrics metrics() { return ConnectorMetrics.NOOP; }
            @Override public ConnectorSettings settings() { return ConnectorSettings.EMPTY; }
            @Override public Path stagingDirectory() { return null; }
            @Override public void checkHost(String host) throws IOException {
                checked.set(host);
                if (host.equals("denied.example")) throw new IOException("not allowed");
            }
        };
        // Opening makes no network calls, so hosts that do not exist are fine.
        try (Connector connector = Connectors.open(provider, config("ftps", "/archive/", "ftps://Files.Example", Map.of()),
                TestFtpServer.credentials(), context)) {
            assertThat(checked).hasValue("files.example");
            assertThat(connector.location().namespace()).isEqualTo("ftp:files.example:21");
            assertThat(connector.location().path()).isEqualTo("/archive");
        }
        try (Connector connector = Connectors.open(provider, config("ftps-implicit", "/", "ftps://[::1]", Map.of()),
                TestFtpServer.credentials(), context)) {
            assertThat(connector.location().namespace()).isEqualTo("ftp:[::1]:990");
        }
        assertThatThrownBy(() -> Connectors.open(provider, config("ftp", "/", "ftp://denied.example", Map.of()),
                TestFtpServer.credentials(), context)).hasMessage("not allowed");
    }

    @Test
    void readsCredentialsAtEachLoginAndReportsProblemsWithThem() throws IOException {
        try (var server = TestFtpServer.plain()) {
            var values = new AtomicReference<>(Map.of("username", TestFtpServer.USER, "password", "wrong"));
            var credentials = CredentialMaterial.secrets(FtpConnectorProvider.PASSWORD, () -> {
                if (values.get() == null) throw new CredentialUnavailableException("The vault is sealed");
                return values.get();
            });
            try (var connector = Connectors.open(provider, server.config(AccessRole.READ, Map.of()), credentials,
                    ConnectorContext.standalone("ftp"))) {
                assertThatThrownBy(connector::checkConnectivity).isInstanceOfSatisfying(StorageException.class, failure -> {
                    assertThat(failure.reason()).isEqualTo(Reason.CREDENTIALS);
                    assertThat(failure.providerStatus()).isEqualTo(530);
                    assertThat(failure.getMessage()).doesNotContain("wrong");
                });
                values.set(null);
                assertThatThrownBy(connector::checkConnectivity).hasMessage("The vault is sealed");
                assertReason(connector::checkConnectivity, Reason.CREDENTIALS);
                values.set(Map.of("username", TestFtpServer.USER, "password", "x\r\nDELE y"));
                assertReason(connector::checkConnectivity, Reason.CREDENTIALS);
                values.set(Map.of("username", TestFtpServer.USER, "password", TestFtpServer.PASSWORD));
                connector.checkConnectivity();
            }
            assertThat(server.count("DELE")).isZero();
        }
    }
}
