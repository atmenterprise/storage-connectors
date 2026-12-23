package uk.appsthatmatter.storage.connector.ftp;

import org.apache.ftpserver.ConnectionConfigFactory;
import org.apache.ftpserver.DataConnectionConfigurationFactory;
import org.apache.ftpserver.FtpServer;
import org.apache.ftpserver.FtpServerFactory;
import org.apache.ftpserver.ftplet.DefaultFtpReply;
import org.apache.ftpserver.ftplet.DefaultFtplet;
import org.apache.ftpserver.ftplet.FtpException;
import org.apache.ftpserver.ftplet.FtpReply;
import org.apache.ftpserver.ftplet.FtpRequest;
import org.apache.ftpserver.ftplet.FtpSession;
import org.apache.ftpserver.ftplet.FtpletResult;
import org.apache.ftpserver.listener.ListenerFactory;
import org.apache.ftpserver.ssl.SslConfigurationFactory;
import org.apache.ftpserver.usermanager.impl.BaseUser;
import org.apache.ftpserver.usermanager.impl.WritePermission;

import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Apache FtpServer on a free loopback port over a temporary directory, for one user. {@link #commands} records what it
 * was sent, and {@link #intercept} makes it answer like other servers, or fail.
 */
final class TestFtpServer implements AutoCloseable {
    static final String USER = "alice";
    static final String PASSWORD = "correct horse";
    /** What a server without RFC 3659 listings offers, as vsftpd does. */
    private static final String FEATURES_WITHOUT_MLST = "Extensions supported:\n MDTM\n SIZE\n UTF8\nEnd";

    final Path root;
    final String preset;
    final ConcurrentLinkedQueue<String> commands = new ConcurrentLinkedQueue<>();
    private final Map<String, Function<String, String>> interceptors = new ConcurrentHashMap<>();
    private final FtpServer server;
    private final int port;

    TestFtpServer(String preset, TestCertificate certificate) {
        this.preset = preset;
        try {
            root = Files.createTempDirectory("ftp-test-");
            var data = new DataConnectionConfigurationFactory();
            // An address that is not this server, as behind a badly set up NAT; the client must not go there.
            data.setPassiveExternalAddress("203.0.113.7");
            var listener = new ListenerFactory();
            listener.setServerAddress("127.0.0.1");
            listener.setPort(0);
            if (certificate != null) {
                var tls = new SslConfigurationFactory();
                tls.setKeystoreFile(certificate.keyStore().toFile());
                tls.setKeystoreType("PKCS12");
                tls.setKeystorePassword(TestCertificate.STORE_PASSWORD);
                tls.setKeyPassword(TestCertificate.STORE_PASSWORD);
                tls.setSslProtocol("TLSv1.2", "TLSv1.3");
                // Shared, so that data connections can resume the control connection's session.
                var configuration = tls.createSslConfiguration();
                listener.setSslConfiguration(configuration);
                data.setSslConfiguration(configuration);
                listener.setImplicitSsl(preset.equals(FtpConnectorProvider.FTPS_IMPLICIT));
            }
            listener.setDataConnectionConfiguration(data.createDataConnectionConfiguration());
            var factory = new FtpServerFactory();
            var created = listener.createListener();
            factory.setListeners(new HashMap<>(Map.of("default", created)));
            var limits = new ConnectionConfigFactory();
            limits.setMaxLogins(100);
            limits.setMaxThreads(32);
            limits.setLoginFailureDelay(0);
            factory.setConnectionConfig(limits.createConnectionConfig());
            var user = new BaseUser();
            user.setName(USER);
            user.setPassword(PASSWORD);
            user.setHomeDirectory(root.toString());
            user.setAuthorities(List.of(new WritePermission()));
            factory.getUserManager().save(user);
            factory.setFtplets(new HashMap<>(Map.of("test", new Interceptor())));
            server = factory.createServer();
            server.start();
            port = created.getPort();
        } catch (IOException | FtpException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static TestFtpServer plain() { return new TestFtpServer(FtpConnectorProvider.FTP, null); }

    /** Answers {@code command} with the reply, such as {@code "550 No"}, that {@code reply} returns if not null. */
    TestFtpServer intercept(String command, Function<String, String> reply) {
        interceptors.put(command, reply);
        return this;
    }

    /** Behaves like vsftpd: LIST, SIZE and MDTM only, no EPSV, and renames replace files. */
    TestFtpServer likeVsftpd() {
        intercept("FEAT", argument -> "211-" + FEATURES_WITHOUT_MLST);
        for (String command : List.of("MLSD", "MLST", "EPSV")) intercept(command, argument -> "500 Unknown command.");
        return intercept("RNTO", target -> {
            try {
                Files.deleteIfExists(root.resolve(target.substring(1)));
            } catch (IOException failure) {
                return "550 " + failure.getClass().getSimpleName();
            }
            return null;
        });
    }

    String endpoint() {
        return (preset.equals(FtpConnectorProvider.FTP) ? "ftp" : "ftps") + "://127.0.0.1:" + port;
    }

    ConnectionConfig config(AccessRole access, Map<String, Object> options) {
        return new ConnectionConfig("test", preset, "/data", endpoint(), options, access);
    }

    static CredentialMaterial credentials() {
        return CredentialMaterial.secrets(FtpConnectorProvider.PASSWORD, Map.of("username", USER, "password", PASSWORD));
    }

    long count(String command) {
        return commands.stream().filter(line -> line.equals(command) || line.startsWith(command + " ")).count();
    }

    /** Every file below the root, relative to it. */
    List<String> files() throws IOException {
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).map(path -> root.relativize(path).toString()).collect(Collectors.toList());
        }
    }

    @Override
    public void close() {
        server.stop();
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private final class Interceptor extends DefaultFtplet {
        @Override
        public FtpletResult beforeCommand(FtpSession session, FtpRequest request) throws FtpException, IOException {
            String command = request.getCommand().toUpperCase(Locale.ROOT);
            commands.add(command.equals("PASS") ? "PASS" : request.getRequestLine());
            var interceptor = interceptors.get(command);
            String reply = interceptor == null ? null : interceptor.apply(request.getArgument());
            if (reply == null) return super.beforeCommand(session, request);
            if (reply.isEmpty()) return FtpletResult.DISCONNECT;
            session.write(reply(reply));
            return FtpletResult.SKIP;
        }

        private FtpReply reply(String text) {
            return new DefaultFtpReply(Integer.parseInt(text.substring(0, 3)), text.substring(4));
        }
    }
}
