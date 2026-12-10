package uk.appsthatmatter.storage.connector.s3;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/**
 * Runs the TCK against a disposable S3-compatible service, such as MinIO or LocalStack. Set
 * {@code S3_TEST_ENDPOINT}, {@code S3_TEST_BUCKET} (an existing, empty bucket), {@code S3_TEST_ACCESS_KEY} and
 * {@code S3_TEST_SECRET_KEY}.
 */
@EnabledIfEnvironmentVariable(named = "S3_TEST_ENDPOINT", matches = "https?://.+")
class S3ConformanceTest extends ConnectorConformanceTest {
    @Override
    protected ConnectorProvider provider() { return new S3ConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", "custom", System.getenv("S3_TEST_BUCKET"), System.getenv("S3_TEST_ENDPOINT"),
                Map.of("prefix", "conformance"), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(S3ConnectorProvider.ACCESS_KEYS, Map.of(
                "accessKeyId", System.getenv("S3_TEST_ACCESS_KEY"),
                "secretAccessKey", System.getenv("S3_TEST_SECRET_KEY")));
    }
}
