package uk.appsthatmatter.storage.connector.box;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/**
 * Runs the TCK against Box. Set {@code BOX_TEST_FOLDER} to the ID of a disposable folder, and either
 * {@code BOX_TEST_TOKEN} to an access token, such as a developer token, or {@code BOX_TEST_CLIENT_ID},
 * {@code BOX_TEST_CLIENT_SECRET} and {@code BOX_TEST_SUBJECT_ID} for the client credentials grant, with
 * {@code BOX_TEST_SUBJECT_TYPE} {@code enterprise} (the default) or {@code user}. The account must be able to edit
 * the folder.
 */
@EnabledIfEnvironmentVariable(named = "BOX_TEST_FOLDER", matches = ".+")
class BoxLiveConformanceTest extends ConnectorConformanceTest {
    @Override
    protected ConnectorProvider provider() { return new BoxConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", BoxConnectorProvider.BOX, System.getenv("BOX_TEST_FOLDER"), null,
                Map.of("prefix", "koonj-conformance"), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        String token = System.getenv("BOX_TEST_TOKEN");
        if (token != null && !token.isBlank()) {
            return CredentialMaterial.secrets(BoxConnectorProvider.ACCESS_TOKEN, Map.of("accessToken", token));
        }
        return CredentialMaterial.secrets(BoxConnectorProvider.CLIENT_CREDENTIALS, Map.of(
                "clientId", System.getenv("BOX_TEST_CLIENT_ID"),
                "clientSecret", System.getenv("BOX_TEST_CLIENT_SECRET"),
                "subjectType", System.getenv().getOrDefault("BOX_TEST_SUBJECT_TYPE", "enterprise"),
                "subjectId", System.getenv("BOX_TEST_SUBJECT_ID")));
    }
}
