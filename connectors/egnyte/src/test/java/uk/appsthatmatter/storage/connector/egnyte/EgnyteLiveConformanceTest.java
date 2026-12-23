package uk.appsthatmatter.storage.connector.egnyte;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.ConnectorSettings;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/**
 * Runs the TCK against a real Egnyte domain. Set {@code EGNYTE_TEST_DOMAIN} (such as {@code https://acme.egnyte.com}),
 * {@code EGNYTE_TEST_PATH} (a disposable folder, such as {@code /Shared/tck}) and {@code EGNYTE_TEST_TOKEN}. A run
 * makes about 100 of the token's daily API calls.
 */
@EnabledIfEnvironmentVariable(named = "EGNYTE_TEST_DOMAIN", matches = "https://.+")
class EgnyteLiveConformanceTest extends ConnectorConformanceTest {
    @Override
    protected ConnectorProvider provider() { return new EgnyteConnectorProvider(); }

    @Override
    protected ConnectorContext context() {
        return ConnectorContext.standalone(EgnyteConnectorProvider.ID,
                ConnectorSettings.of(Map.of("chunk-size", Integer.toString(EgnyteConnector.MIN_CHUNK_SIZE))));
    }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", EgnyteConnectorProvider.EGNYTE, System.getenv("EGNYTE_TEST_PATH"),
                System.getenv("EGNYTE_TEST_DOMAIN"), Map.of(), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(EgnyteConnectorProvider.ACCESS_TOKEN,
                Map.of("token", System.getenv("EGNYTE_TEST_TOKEN")));
    }
}
