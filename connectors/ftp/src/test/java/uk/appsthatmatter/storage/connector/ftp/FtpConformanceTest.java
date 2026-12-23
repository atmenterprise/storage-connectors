package uk.appsthatmatter.storage.connector.ftp;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/** Runs the TCK over plain FTP. */
class FtpConformanceTest extends ConnectorConformanceTest {
    private static TestFtpServer server;

    @BeforeAll
    static void start() { server = TestFtpServer.plain(); }

    @AfterAll
    static void stop() { server.close(); }

    @Override
    protected ConnectorProvider provider() { return new FtpConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) { return server.config(access, Map.of()); }

    @Override
    protected CredentialMaterial credentials() { return TestFtpServer.credentials(); }
}
