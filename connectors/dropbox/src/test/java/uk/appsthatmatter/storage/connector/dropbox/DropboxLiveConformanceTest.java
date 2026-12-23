package uk.appsthatmatter.storage.connector.dropbox;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.HashMap;
import java.util.Map;

/**
 * Runs the TCK against a real Dropbox account. Set {@code DROPBOX_TEST_FOLDER} (an existing, disposable folder such
 * as {@code /tck}), and either {@code DROPBOX_TEST_TOKEN} (an access token) or {@code DROPBOX_TEST_REFRESH_TOKEN} and
 * {@code DROPBOX_TEST_APP_KEY}, with {@code DROPBOX_TEST_APP_SECRET} if the app uses one. {@code DROPBOX_TEST_PRESET}
 * selects {@code business}; then {@code DROPBOX_TEST_TEAM_MEMBER_ID} and {@code DROPBOX_TEST_NAMESPACE_ID} are
 * optional.
 */
@EnabledIfEnvironmentVariable(named = "DROPBOX_TEST_FOLDER", matches = "/.+")
class DropboxLiveConformanceTest extends ConnectorConformanceTest {
    private static void put(Map<String, ? super String> into, String name, String variable) {
        String value = System.getenv(variable);
        if (value != null && !value.isBlank()) into.put(name, value);
    }

    @Override
    protected ConnectorProvider provider() { return new DropboxConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        var options = new HashMap<String, Object>();
        put(options, DropboxConnectorProvider.MEMBER, "DROPBOX_TEST_TEAM_MEMBER_ID");
        put(options, DropboxConnectorProvider.NAMESPACE, "DROPBOX_TEST_NAMESPACE_ID");
        return new ConnectionConfig("tck", System.getenv("DROPBOX_TEST_PRESET"), System.getenv("DROPBOX_TEST_FOLDER"),
                null, options, access);
    }

    @Override
    protected CredentialMaterial credentials() {
        var secrets = new HashMap<String, String>();
        put(secrets, "token", "DROPBOX_TEST_TOKEN");
        if (!secrets.isEmpty()) return CredentialMaterial.secrets(DropboxConnectorProvider.ACCESS_TOKEN, secrets);
        put(secrets, "refreshToken", "DROPBOX_TEST_REFRESH_TOKEN");
        put(secrets, "appKey", "DROPBOX_TEST_APP_KEY");
        put(secrets, "appSecret", "DROPBOX_TEST_APP_SECRET");
        return CredentialMaterial.secrets(DropboxConnectorProvider.REFRESH_TOKEN, secrets);
    }
}
