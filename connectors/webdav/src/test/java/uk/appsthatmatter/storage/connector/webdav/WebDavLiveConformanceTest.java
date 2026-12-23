package uk.appsthatmatter.storage.connector.webdav;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/**
 * Runs the TCK against a real server. Set {@code WEBDAV_TEST_ENDPOINT} (such as
 * {@code https://cloud.example.com/remote.php/dav/files/alice}), {@code WEBDAV_TEST_PATH} (an empty, writable folder,
 * such as {@code /tck}), {@code WEBDAV_TEST_USER} and {@code WEBDAV_TEST_PASSWORD}.
 */
@EnabledIfEnvironmentVariable(named = "WEBDAV_TEST_ENDPOINT", matches = "https?://.+")
class WebDavLiveConformanceTest extends ConnectorConformanceTest {
    @Override
    protected ConnectorProvider provider() { return new WebDavConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", WebDavConnectorProvider.WEBDAV, System.getenv("WEBDAV_TEST_PATH"),
                System.getenv("WEBDAV_TEST_ENDPOINT"), Map.of(), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(WebDavConnectorProvider.BASIC, Map.of(
                "username", System.getenv("WEBDAV_TEST_USER"), "password", System.getenv("WEBDAV_TEST_PASSWORD")));
    }
}
