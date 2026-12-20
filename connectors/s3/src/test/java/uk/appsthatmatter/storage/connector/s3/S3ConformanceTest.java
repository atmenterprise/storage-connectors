package uk.appsthatmatter.storage.connector.s3;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.HashMap;
import java.util.Map;

/**
 * Runs the TCK against a disposable S3-compatible service, such as MinIO or LocalStack. Set
 * {@code S3_TEST_ENDPOINT}, {@code S3_TEST_BUCKET} (an existing, empty bucket), {@code S3_TEST_ACCESS_KEY} and
 * {@code S3_TEST_SECRET_KEY}. To run it against another store, set {@code S3_TEST_PRESET} (for example
 * {@code cloudflare-r2}) and, where the store needs one, {@code S3_TEST_REGION}.
 */
@EnabledIfEnvironmentVariable(named = "S3_TEST_ENDPOINT", matches = "https?://.+")
class S3ConformanceTest extends ConnectorConformanceTest {
    @Override
    protected ConnectorProvider provider() { return new S3ConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        var options = new HashMap<String, Object>(Map.of("prefix", "conformance"));
        String region = System.getenv("S3_TEST_REGION");
        if (region != null && !region.isBlank()) options.put("region", region);
        String preset = System.getenv("S3_TEST_PRESET");
        return new ConnectionConfig("tck", preset == null || preset.isBlank() ? "custom" : preset,
                System.getenv("S3_TEST_BUCKET"), System.getenv("S3_TEST_ENDPOINT"), options, access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(S3ConnectorProvider.ACCESS_KEYS, Map.of(
                "accessKeyId", System.getenv("S3_TEST_ACCESS_KEY"),
                "secretAccessKey", System.getenv("S3_TEST_SECRET_KEY")));
    }
}
