package uk.appsthatmatter.storage.connector.azure;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/**
 * Runs the TCK against a real account with a hierarchical namespace; Azurite has no DFS endpoint. Set
 * {@code ADLS_TEST_ENDPOINT}, {@code ADLS_TEST_FILESYSTEM}, {@code ADLS_TEST_ACCOUNT} and {@code ADLS_TEST_KEY}.
 */
@EnabledIfEnvironmentVariable(named = "ADLS_TEST_ENDPOINT", matches = "https://.+")
class DataLakeConformanceTest extends ConnectorConformanceTest {
    @Override
    protected ConnectorProvider provider() { return new AzureBlobConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", AzureBlobConnectorProvider.ADLS_GEN2, System.getenv("ADLS_TEST_FILESYSTEM"),
                System.getenv("ADLS_TEST_ENDPOINT"), Map.of("prefix", "conformance"), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(AzureBlobConnectorProvider.SHARED_KEY, Map.of(
                "accountName", System.getenv("ADLS_TEST_ACCOUNT"), "accountKey", System.getenv("ADLS_TEST_KEY")));
    }
}
