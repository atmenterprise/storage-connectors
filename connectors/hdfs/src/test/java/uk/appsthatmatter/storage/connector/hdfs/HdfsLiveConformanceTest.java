package uk.appsthatmatter.storage.connector.hdfs;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/**
 * Runs the TCK against a real cluster with simple authentication. Set {@code HDFS_TEST_ENDPOINT} (such as
 * {@code http://namenode:9870}), {@code HDFS_TEST_PATH} (an empty, writable directory) and {@code HDFS_TEST_USER}.
 */
@EnabledIfEnvironmentVariable(named = "HDFS_TEST_ENDPOINT", matches = "https?://.+")
class HdfsLiveConformanceTest extends ConnectorConformanceTest {
    @Override
    protected ConnectorProvider provider() { return new HdfsConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", HdfsConnectorProvider.WEBHDFS, System.getenv("HDFS_TEST_PATH"),
                System.getenv("HDFS_TEST_ENDPOINT"), Map.of(), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(HdfsConnectorProvider.SIMPLE, Map.of("userName", System.getenv("HDFS_TEST_USER")));
    }
}
