package uk.appsthatmatter.storage.connector.sftp;

import org.apache.sshd.common.SshException;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyEncryptionContext;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter;
import org.bouncycastle.openssl.jcajce.JcaMiscPEMGenerator;
import org.bouncycastle.openssl.jcajce.JcaPKCS8Generator;
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8EncryptorBuilder;
import org.bouncycastle.util.io.pem.PemObjectGenerator;
import org.bouncycastle.util.io.pem.PemWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.Security;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The descriptor, validation, host keys and logins. */
class SftpConnectorProviderTest {
    private static final KeyPair HOST_KEY = TestSftpServer.ed25519();
    private static final KeyPair OTHER_KEY = TestSftpServer.ed25519();
    private static final CredentialMaterial PASSWORD =
            CredentialMaterial.secrets(SftpConnectorProvider.PASSWORD, Map.of("username", "u", "password", "p"));
    private final SftpConnectorProvider provider = new SftpConnectorProvider();
    @TempDir
    Path root;

    private static ConnectionConfig config(String location, String endpoint, String hostKey) {
        return new ConnectionConfig("test", null, location, endpoint,
                hostKey == null ? Map.of() : Map.of(SftpConnectorProvider.HOST_KEY, hostKey), AccessRole.READ_WRITE);
    }

    private Connector open(TestSftpServer server, String hostKey, CredentialMaterial credentials) throws IOException {
        return Connectors.open(provider, server.config(root, hostKey, AccessRole.READ_WRITE), credentials,
                ConnectorContext.standalone("sftp"));
    }

    private static StorageException failure(Connector connector) {
        var thrown = new AtomicReference<StorageException>();
        assertThatThrownBy(connector::checkConnectivity).isInstanceOfSatisfying(StorageException.class, thrown::set);
        return thrown.get();
    }

    @Test
    void describesASourceAndTargetWithLinkStubs() {
        var descriptor = provider.descriptor();
        assertThat(descriptor.presets()).singleElement().satisfies(preset -> {
            assertThat(preset.id()).isEqualTo("sftp");
            assertThat(preset.icon()).isEqualTo("key");
        });
        assertThat(descriptor.capabilities().kind()).isEqualTo(StorageKind.REMOTE_FS);
        assertThat(descriptor.capabilities().stub()).isEqualTo(StubStrategy.SYMLINK);
        assertThat(descriptor.credentialKind(SftpConnectorProvider.PASSWORD).fields().field("password").secret()).isTrue();
        var key = descriptor.credentialKind(SftpConnectorProvider.PRIVATE_KEY).fields();
        assertThat(key.field("privateKey").secret()).isTrue();
        assertThat(key.field("passphrase").secret()).isTrue();
    }

    @Test
    void validatesServersAndPaths() {
        String key = TestSftpServer.line(HOST_KEY);
        for (String good : List.of("sftp://host", "sftp://host:2222", "SFTP://host/", "sftp://[::1]:22", "sftp://192.0.2.1")) {
            assertThat(provider.validate(config("/archive", good, key), PASSWORD)).as(good).isEmpty();
        }
        for (String bad : List.of("host", "ssh://host", "sftp://user@host", "sftp://host/path", "sftp://host?x", "sftp://",
                "sftp://host:70000", "sftp://a b")) {
            assertThat(provider.validate(config("/archive", bad, key), PASSWORD)).as(bad).singleElement().asString()
                    .startsWith("Enter the server as sftp://host");
        }
        assertThat(provider.validate(config("/archive", null, key), PASSWORD)).hasSize(1);
        assertThat(provider.validate(config("/", "sftp://host", key), PASSWORD)).isEmpty();
        for (String bad : List.of("archive", "/a/../b", "")) {
            assertThat(provider.validate(config(bad, "sftp://host", key), PASSWORD))
                    .containsExactly("Enter an absolute path on the server, such as /archive/team-a");
        }
    }

    @Test
    void demandsAPinnedHostKey() {
        for (String missing : new String[]{null, "", " \n"}) {
            assertThat(provider.validate(config("/archive", "sftp://host", missing), PASSWORD)).singleElement().asString()
                    .startsWith("Enter the server's host key");
            assertThatThrownBy(() -> provider.open(config("/archive", "sftp://host", missing), PASSWORD,
                    ConnectorContext.standalone("sftp"))).isInstanceOf(StorageException.class);
        }
        String key = TestSftpServer.line(HOST_KEY);
        String[] words = key.split(" ");
        for (String good : List.of(key, key + " comment", "host.example,192.0.2.1 " + key, "[host]:2222 " + key,
                "# host:22 SSH-2.0-OpenSSH\n\n" + key + "\n" + TestSftpServer.line(OTHER_KEY),
                TestSftpServer.line(TestSftpServer.key("RSA", 2048)), TestSftpServer.line(TestSftpServer.key("EC", 384)))) {
            assertThat(provider.validate(config("/archive", "sftp://host", good), PASSWORD)).as(good).isEmpty();
        }
        for (String bad : List.of("SHA256:abc", words[1], words[0], "# comment", key.substring(0, key.length() - 8),
                "ssh-rsa " + words[1], "ssh-dss AAAA", "@revoked * " + key, key + "\nnonsense", words[0] + " !!!")) {
            assertThat(provider.validate(config("/archive", "sftp://host", bad), PASSWORD)).as(bad).singleElement().asString()
                    .startsWith("Enter each host key on its own line");
        }
    }

    @Test
    void checksTheHostButDoesNotConnectWhenOpened() throws IOException {
        var checked = new ArrayList<String>();
        var context = new ConnectorContext() {
            private final ConnectorContext standalone = ConnectorContext.standalone("sftp");
            @Override public System.Logger logger() { return standalone.logger(); }
            @Override public ConnectorMetrics metrics() { return standalone.metrics(); }
            @Override public ConnectorSettings settings() { return standalone.settings(); }
            @Override public Path stagingDirectory() { return null; }
            @Override public void checkHost(String host) throws IOException {
                checked.add(host);
                if (host.equals("blocked")) throw new IOException("blocked");
            }
        };
        String key = TestSftpServer.line(HOST_KEY);
        provider.open(config("/a", "sftp://Files.Example:2222", key), PASSWORD, context).close();
        assertThat(checked).containsExactly("files.example");
        assertThatThrownBy(() -> provider.open(config("/a", "sftp://blocked", key), PASSWORD, context)).hasMessage("blocked");
    }

    // ---- Host keys

    @Test
    void refusesAServerWithAnotherKeyBeforeSendingThePassword() throws IOException {
        try (var server = new TestSftpServer(OTHER_KEY);
             var connector = open(server, TestSftpServer.line(HOST_KEY), server.credentials())) {
            StorageException refused = failure(connector);
            assertThat(refused.reason()).isEqualTo(Reason.INVALID_CONFIGURATION);
            assertThat(refused).hasMessageContaining(HostKeys.fingerprint(OTHER_KEY.getPublic())).hasMessageContaining("not the pinned key");
            assertThat(failure(connector).reason()).as("still refused").isEqualTo(Reason.INVALID_CONFIGURATION);
            assertThat(server.logins).as("passwords sent").hasValue(0);
        }
    }

    @Test
    void asksAServerWithSeveralKeysForThePinnedOne() throws IOException {
        KeyPair rsa = TestSftpServer.key("RSA", 2048);
        KeyPair ec = TestSftpServer.key("EC", 256);
        try (var server = new TestSftpServer(ec, HOST_KEY, rsa)) {
            for (KeyPair pinned : List.of(rsa, HOST_KEY, ec)) {
                try (var connector = open(server, TestSftpServer.line(pinned), server.credentials())) {
                    connector.checkConnectivity();
                }
            }
            // Any of several pinned keys will do, which allows for a planned change.
            try (var connector = open(server, TestSftpServer.line(OTHER_KEY) + "\n" + TestSftpServer.line(rsa), server.credentials())) {
                assertThat(failure(connector).reason()).as("the server prefers its other Ed25519 key")
                        .isEqualTo(Reason.INVALID_CONFIGURATION);
            }
        }
    }

    @Test
    void acceptsAnyOfSeveralPinnedKeys() throws IOException {
        try (var server = new TestSftpServer(HOST_KEY);
             var connector = open(server, TestSftpServer.line(OTHER_KEY) + "\n" + TestSftpServer.line(HOST_KEY), server.credentials())) {
            connector.checkConnectivity();
        }
    }

    @Test
    void explainsWhenTheServerHasNoKeyOfThePinnedType() throws IOException {
        try (var server = new TestSftpServer(TestSftpServer.key("RSA", 2048));
             var connector = open(server, TestSftpServer.line(HOST_KEY), server.credentials())) {
            StorageException refused = failure(connector);
            assertThat(refused.reason()).isEqualTo(Reason.INVALID_CONFIGURATION);
            assertThat(refused).hasMessageContaining("ssh-ed25519");
            assertThat(server.logins).hasValue(0);
        }
    }

    // ---- Logins

    @Test
    void reportsRejectedAndUnavailableCredentials() throws IOException {
        try (var server = new TestSftpServer(HOST_KEY)) {
            var wrong = CredentialMaterial.secrets(SftpConnectorProvider.PASSWORD,
                    Map.of("username", TestSftpServer.USER, "password", "hunter2"));
            try (var connector = open(server, TestSftpServer.line(HOST_KEY), wrong)) {
                StorageException refused = failure(connector);
                assertThat(refused.reason()).isEqualTo(Reason.CREDENTIALS);
                assertThat(refused).hasMessage("The SFTP server did not accept the credentials");
            }
            var missing = CredentialMaterial.secrets(SftpConnectorProvider.PASSWORD, Map.of("username", "u"));
            try (var connector = open(server, TestSftpServer.line(HOST_KEY), missing)) {
                assertThat(failure(connector).reason()).isEqualTo(Reason.CREDENTIALS);
            }
            var unavailable = CredentialMaterial.secrets(SftpConnectorProvider.PASSWORD,
                    (CredentialMaterial.SecretSource) () -> { throw new CredentialUnavailableException("Vault is sealed"); });
            try (var connector = open(server, TestSftpServer.line(HOST_KEY), unavailable)) {
                StorageException refused = failure(connector);
                assertThat(refused.reason()).isEqualTo(Reason.CREDENTIALS);
                assertThat(refused).hasMessage("Vault is sealed");
            }
        }
    }

    @Test
    void readsRotatedSecretsAtTheNextLogin() throws IOException {
        try (var server = new TestSftpServer(HOST_KEY)) {
            var rotating = CredentialMaterial.secrets(SftpConnectorProvider.PASSWORD,
                    (CredentialMaterial.SecretSource) () -> Map.of("username", TestSftpServer.USER, "password", server.password));
            try (var connector = open(server, TestSftpServer.line(HOST_KEY), rotating)) {
                connector.checkConnectivity();
                server.password = "rotated";
                server.dropSessions();
                connector.checkConnectivity();
            }
        }
    }

    @Test
    void answersServersThatAskForThePasswordInteractively() throws IOException {
        try (var server = new TestSftpServer(HOST_KEY)) {
            server.askForPasswordsInteractively();
            try (var connector = open(server, TestSftpServer.line(HOST_KEY), server.credentials())) {
                connector.checkConnectivity();
            }
        }
    }

    private static String pem(PemObjectGenerator generator) throws IOException {
        var text = new StringWriter();
        try (var writer = new PemWriter(text)) {
            writer.writeObject(generator);
        }
        return text.toString();
    }

    private static String openSsh(KeyPair key, String passphrase) throws Exception {
        var out = new ByteArrayOutputStream();
        OpenSSHKeyEncryptionContext encryption = null;
        if (passphrase != null) {
            encryption = new OpenSSHKeyEncryptionContext();
            encryption.setCipherType("256");
            encryption.setPassword(passphrase);
        }
        OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(key, "test", encryption, out);
        return out.toString();
    }

    private static CredentialMaterial privateKey(String text, String passphrase) {
        var values = new HashMap<>(Map.of("username", TestSftpServer.USER, "privateKey", text));
        if (passphrase != null) values.put("passphrase", passphrase);
        return CredentialMaterial.secrets(SftpConnectorProvider.PRIVATE_KEY, values);
    }

    @Test
    void logsInWithPrivateKeysInTheCommonFormats() throws Exception {
        KeyPair ed25519 = TestSftpServer.ed25519();
        KeyPair rsa = TestSftpServer.key("RSA", 2048);
        KeyPair ec = TestSftpServer.key("EC", 256);
        var encryptor = new JceOpenSSLPKCS8EncryptorBuilder(JcaPKCS8Generator.AES_256_CBC)
                .setProvider(new org.bouncycastle.jce.provider.BouncyCastleProvider())
                .setPassword("secret".toCharArray()).build();
        record Case(KeyPair key, String text, String passphrase) { }
        try (var server = new TestSftpServer(HOST_KEY)) {
            for (Case item : List.of(
                    new Case(ed25519, openSsh(ed25519, null), null),
                    new Case(ed25519, openSsh(ed25519, "secret"), "secret"),
                    new Case(rsa, openSsh(rsa, null), null),
                    new Case(ec, openSsh(ec, null), null),
                    new Case(rsa, pem(new JcaMiscPEMGenerator(rsa.getPrivate())), null),
                    new Case(ed25519, pem(new JcaPKCS8Generator(ed25519.getPrivate(), null)), null),
                    new Case(rsa, pem(new JcaPKCS8Generator(rsa.getPrivate(), encryptor)), "secret"))) {
                server.userKey = item.key().getPublic();
                try (var connector = open(server, TestSftpServer.line(HOST_KEY), privateKey(item.text(), item.passphrase()))) {
                    assertThatCode(connector::checkConnectivity)
                            .as("%s, %s", item.key().getPublic().getAlgorithm(), item.text().lines().findFirst().orElseThrow())
                            .doesNotThrowAnyException();
                }
            }
            assertThat(server.logins).as("passwords sent").hasValue(0);

            for (var bad : List.of(privateKey(openSsh(ed25519, "secret"), "wrong"), privateKey(openSsh(ed25519, "secret"), null),
                    privateKey("not a key", null))) {
                try (var connector = open(server, TestSftpServer.line(HOST_KEY), bad)) {
                    StorageException refused = failure(connector);
                    assertThat(refused.reason()).isEqualTo(Reason.CREDENTIALS);
                    assertThat(refused).hasMessageStartingWith("Could not read the private key").hasNoCause();
                }
            }
            server.userKey = rsa.getPublic();
            try (var connector = open(server, TestSftpServer.line(HOST_KEY), privateKey(openSsh(ed25519, null), null))) {
                assertThat(failure(connector)).hasMessage("The SFTP server did not accept the credentials");
            }
        }
    }

    @Test
    void reportsUnreachableServersAsCommunicationFailures() throws IOException {
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        try (var connector = Connectors.open(provider, config("/a", "sftp://127.0.0.1:" + port, TestSftpServer.line(HOST_KEY)),
                PASSWORD, ConnectorContext.standalone("sftp"))) {
            assertThat(failure(connector).reason()).isEqualTo(Reason.COMMUNICATION);
        }
    }

    private Connector openSilent(ServerSocket silent, String timeout) throws IOException {
        return Connectors.open(provider,
                config("/a", "sftp://127.0.0.1:" + silent.getLocalPort(), TestSftpServer.line(HOST_KEY)), PASSWORD,
                ConnectorContext.standalone("sftp", ConnectorSettings.of(Map.of("connect-timeout", timeout))));
    }

    @Test
    void threadsWaitingForAConnectionShareItsFailure() throws Exception {
        try (var silent = new ServerSocket(0); var executor = Executors.newFixedThreadPool(8);
             var connector = openSilent(silent, "2s")) {
            long start = System.nanoTime();
            var tasks = Collections.<Callable<Reason>>nCopies(8, () -> failure(connector).reason());
            for (var result : executor.invokeAll(tasks)) assertThat(result.get()).isEqualTo(Reason.COMMUNICATION);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
        }
    }

    @Test
    void closingEndsAnAttemptToConnect() throws Exception {
        try (var silent = new ServerSocket(0); var executor = Executors.newSingleThreadExecutor()) {
            Connector connector = openSilent(silent, "5m");
            var result = executor.submit(() -> failure(connector).getMessage());
            try (var accepted = silent.accept()) {
                assertThat(accepted.isConnected()).isTrue();
                connector.close();
                assertThat(result.get(30, TimeUnit.SECONDS)).isEqualTo("The SFTP connection is closed");
            }
        }
    }

    @Test
    void logsNoTextFromTheServer() {
        assertThat(SftpErrors.describe(new IOException("secret", new SshException(2, "from the server"))))
                .isEqualTo("IOException <- SshException(2)");
    }

    @Test
    void timesOutOnServersThatDoNotAnswer() throws IOException {
        try (var silent = new ServerSocket(0);
             var connector = openSilent(silent, "500ms")) {
            assertThat(failure(connector).reason()).isEqualTo(Reason.COMMUNICATION);
        }
    }

    /** What a host does with a connector: validate, open and use it. Loaded again by the test below. */
    public static final class FirstUse implements Consumer<String[]> {
        @Override
        public void accept(String[] arguments) {
            var provider = new SftpConnectorProvider();
            var config = config(arguments[0], arguments[1], arguments[2]);
            var credentials = CredentialMaterial.secrets(SftpConnectorProvider.PASSWORD,
                    Map.of("username", TestSftpServer.USER, "password", arguments[3]));
            assertThat(provider.validate(config, credentials)).isEmpty();
            try (var connector = Connectors.open(provider, config, credentials, ConnectorContext.standalone("sftp"))) {
                connector.checkConnectivity();
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        private static ConnectionConfig config(String location, String endpoint, String hostKey) {
            return new ConnectionConfig("test", null, location, endpoint,
                    Map.of(SftpConnectorProvider.HOST_KEY, hostKey), AccessRole.READ_WRITE);
        }
    }

    /** A new class loader, as for a bundle, because the library is set up only once and by whatever uses it first. */
    @Test
    void leavesTheJvmsSecurityProvidersAlone() throws Exception {
        var classPath = new ArrayList<URL>();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            classPath.add(Path.of(entry).toUri().toURL());
        }
        try (var server = new TestSftpServer(HOST_KEY);
             var loader = new URLClassLoader(classPath.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            Class<?> type = loader.loadClass(FirstUse.class.getName());
            assertThat(type).isNotSameAs(FirstUse.class);
            @SuppressWarnings("unchecked")
            var firstUse = (Consumer<String[]>) type.getConstructor().newInstance();
            firstUse.accept(new String[]{root.toRealPath().toString(), server.url(), TestSftpServer.line(HOST_KEY),
                    server.password});
        }
        assertThat(Security.getProvider("BC")).isNull();
    }
}
