package uk.appsthatmatter.storage.connector.gcs;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/**
 * Runs the TCK against a disposable GCS-compatible service such as fake-gcs-server. Set {@code GCS_TEST_ENDPOINT}
 * and {@code GCS_TEST_BUCKET} (an existing, empty bucket). Requests are anonymous.
 */
@EnabledIfEnvironmentVariable(named = "GCS_TEST_ENDPOINT", matches = "https?://.+")
class GcsConformanceTest extends ConnectorConformanceTest {
    @Override
    protected ConnectorProvider provider() { return new GcsConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", null, System.getenv("GCS_TEST_BUCKET"), System.getenv("GCS_TEST_ENDPOINT"),
                Map.of("prefix", "conformance"), access);
    }

    @Override
    protected CredentialMaterial credentials() { return CredentialMaterial.identity(GcsConnectorProvider.ANONYMOUS); }
}
