package uk.appsthatmatter.storage.connector.databricks;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/**
 * Runs the TCK against a real Unity Catalog volume. Set {@code DATABRICKS_TEST_HOST} (the workspace URL),
 * {@code DATABRICKS_TEST_VOLUME} (such as {@code /Volumes/main/default/tck}) and {@code DATABRICKS_TEST_TOKEN}.
 */
@EnabledIfEnvironmentVariable(named = "DATABRICKS_TEST_VOLUME", matches = "/Volumes/.+")
class DatabricksLiveConformanceTest extends ConnectorConformanceTest {
    @Override
    protected ConnectorProvider provider() { return new DatabricksConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", DatabricksConnectorProvider.VOLUME, System.getenv("DATABRICKS_TEST_VOLUME"),
                System.getenv("DATABRICKS_TEST_HOST"), Map.of(), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(DatabricksConnectorProvider.TOKEN, Map.of("token", System.getenv("DATABRICKS_TEST_TOKEN")));
    }
}
