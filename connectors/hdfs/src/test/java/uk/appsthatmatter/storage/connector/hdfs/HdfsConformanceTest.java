package uk.appsthatmatter.storage.connector.hdfs;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/** Runs the TCK against {@link FakeWebHdfs}, a NameNode and DataNode pair. */
class HdfsConformanceTest extends ConnectorConformanceTest {
    private static FakeWebHdfs hdfs;

    @BeforeAll
    static void start() { hdfs = new FakeWebHdfs(); }

    @AfterAll
    static void stop() { hdfs.close(); }

    @Override
    protected ConnectorProvider provider() { return new HdfsConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", HdfsConnectorProvider.WEBHDFS, "/data/tck", hdfs.url(), Map.of(), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(HdfsConnectorProvider.SIMPLE, Map.of("userName", FakeWebHdfs.USER));
    }
}
