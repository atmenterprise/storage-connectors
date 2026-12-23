package uk.appsthatmatter.storage.connector.sftp;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.io.IOException;
import java.nio.file.Path;
import java.security.KeyPair;

/** Runs the TCK against a server without {@code posix-rename} and {@code hardlink}, whose rename refuses to replace. */
class SftpBasicServerConformanceTest extends ConnectorConformanceTest {
    private static final KeyPair HOST_KEY = TestSftpServer.key("RSA", 2048);
    private static TestSftpServer server;
    @TempDir
    Path root;

    @BeforeAll
    static void start() throws IOException { server = new TestSftpServer(HOST_KEY).withoutExtensions(); }

    @AfterAll
    static void stop() throws IOException { server.close(); }

    @Override
    protected ConnectorProvider provider() { return new SftpConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) throws IOException {
        return server.config(root, TestSftpServer.line(HOST_KEY), access);
    }

    @Override
    protected CredentialMaterial credentials() { return server.credentials(); }
}
