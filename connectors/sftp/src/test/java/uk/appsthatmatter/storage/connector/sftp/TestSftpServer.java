package uk.appsthatmatter.storage.connector.sftp;

import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.common.session.helpers.AbstractSession;
import org.apache.sshd.common.util.security.SecurityUtils;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.auth.UserAuthFactory;
import org.apache.sshd.server.auth.keyboard.DefaultKeyboardInteractiveAuthenticator;
import org.apache.sshd.server.auth.keyboard.UserAuthKeyboardInteractiveFactory;
import org.apache.sshd.sftp.SftpModuleProperties;
import org.apache.sshd.sftp.server.SftpFileSystemAccessor;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.apache.sshd.sftp.server.SftpSubsystemProxy;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** MINA SSHD's own SFTP server on a loopback port, with switches for the ways real servers differ. */
final class TestSftpServer implements AutoCloseable {
    static final String USER = "alice";

    @FunctionalInterface
    interface Hook {
        void before(Path from, Path to) throws IOException;
    }

    final AtomicInteger logins = new AtomicInteger();
    volatile String password = "correct horse";
    volatile PublicKey userKey;
    volatile Hook onRename = (from, to) -> { };
    volatile Hook onLink = (from, to) -> { };
    /** What to answer instead of a link's target, or {@code null} for the real one. */
    volatile String linkTarget;
    /** Describes what links lead to in listings, although not when asked about one path. */
    volatile boolean listingsFollowLinks;
    private final SshServer server = SshServer.setUpDefaultServer();

    TestSftpServer(KeyPair... hostKeys) throws IOException {
        server.setHost("127.0.0.1");
        server.setKeyPairProvider(KeyPairProvider.wrap(hostKeys));
        server.setPasswordAuthenticator((user, given, session) -> {
            logins.incrementAndGet();
            return USER.equals(user) && password.equals(given);
        });
        server.setPublickeyAuthenticator((user, key, session) -> USER.equals(user) && KeyUtils.compareKeys(key, userKey));
        server.setSubsystemFactories(List.of(new SftpSubsystemFactory.Builder().withFileSystemAccessor(new Accessor()).build()));
        server.start();
    }

    private final class Accessor implements SftpFileSystemAccessor {
        @Override
        public void renameFile(SftpSubsystemProxy subsystem, Path from, Path to, Collection<CopyOption> options)
                throws IOException {
            onRename.before(from, to);
            SftpFileSystemAccessor.super.renameFile(subsystem, from, to, options);
        }

        @Override
        public void createLink(SftpSubsystemProxy subsystem, Path link, Path existing, boolean symbolic) throws IOException {
            onLink.before(existing, link);
            SftpFileSystemAccessor.super.createLink(subsystem, link, existing, symbolic);
        }

        @Override
        public Map<String, ?> readFileAttributes(SftpSubsystemProxy subsystem, Path file, String view, LinkOption... options)
                throws IOException {
            boolean follow = listingsFollowLinks && StackWalker.getInstance()
                    .walk(frames -> frames.anyMatch(frame -> frame.getMethodName().equals("doReadDir")));
            return SftpFileSystemAccessor.super.readFileAttributes(subsystem, file, view,
                    follow ? new LinkOption[0] : options);
        }

        @Override
        public String resolveLinkTarget(SftpSubsystemProxy subsystem, Path link) throws IOException {
            return linkTarget != null ? linkTarget : SftpFileSystemAccessor.super.resolveLinkTarget(subsystem, link);
        }
    }

    /** Offers only these OpenSSH extensions, so not {@code posix-rename} or {@code hardlink} unless named. */
    TestSftpServer withExtensions(String names) {
        SftpModuleProperties.OPENSSH_EXTENSIONS.set(server, names);
        return this;
    }

    TestSftpServer withoutExtensions() { return withExtensions("fsync@openssh.com=1"); }

    void askForPasswordsInteractively() {
        server.setKeyboardInteractiveAuthenticator(DefaultKeyboardInteractiveAuthenticator.INSTANCE);
        server.setUserAuthFactories(List.<UserAuthFactory>of(UserAuthKeyboardInteractiveFactory.INSTANCE));
    }

    void dropSessions() throws IOException {
        for (AbstractSession session : server.getActiveSessions()) session.close(true).await(5_000);
    }

    int sessions() { return server.getActiveSessions().size(); }

    String url() { return "sftp://127.0.0.1:" + server.getPort(); }

    ConnectionConfig config(Path root, String hostKey, AccessRole access) throws IOException {
        return new ConnectionConfig("test", null, root.toRealPath().toString(), url(),
                Map.of(SftpConnectorProvider.HOST_KEY, hostKey), access);
    }

    CredentialMaterial credentials() {
        return CredentialMaterial.secrets(SftpConnectorProvider.PASSWORD, Map.of("username", USER, "password", password));
    }

    static KeyPair key(String algorithm, int size) {
        try {
            return SshRuntime.call(() -> {
                var generator = SecurityUtils.getKeyPairGenerator(algorithm);
                if (size > 0) generator.initialize(size);
                return generator.generateKeyPair();
            });
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static KeyPair ed25519() { return key(SecurityUtils.ED25519, 0); }

    static String line(KeyPair key) { return PublicKeyEntry.toString(key.getPublic()); }

    /** Every name below {@code root}, to show that nothing hidden is left behind. */
    static List<String> names(Path root) throws IOException {
        try (var files = Files.walk(root)) {
            return files.filter(path -> !path.equals(root)).map(path -> root.relativize(path).toString()).sorted().toList();
        }
    }

    @Override
    public void close() throws IOException { server.stop(true); }
}
