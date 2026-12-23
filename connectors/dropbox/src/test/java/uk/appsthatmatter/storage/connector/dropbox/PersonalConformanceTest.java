package uk.appsthatmatter.storage.connector.dropbox;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/** Runs the TCK for the {@code personal} preset against {@link FakeDropbox}, with a refresh token. */
class PersonalConformanceTest extends ConnectorConformanceTest {
    private static FakeDropbox dropbox;

    @BeforeAll
    static void start() { dropbox = new FakeDropbox(); }

    @AfterAll
    static void stop() { dropbox.close(); }

    @Override
    protected ConnectorProvider provider() { return new DropboxConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", DropboxConnectorProvider.PERSONAL, "/Archive/Conformance", dropbox.url(),
                Map.of(), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(DropboxConnectorProvider.REFRESH_TOKEN, Map.of("appKey", FakeDropbox.APP_KEY,
                "appSecret", FakeDropbox.APP_SECRET, "refreshToken", FakeDropbox.REFRESH_TOKEN));
    }
}
