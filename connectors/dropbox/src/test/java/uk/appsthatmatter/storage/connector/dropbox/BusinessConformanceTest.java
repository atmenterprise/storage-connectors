package uk.appsthatmatter.storage.connector.dropbox;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/** Runs the TCK for the {@code business} preset against {@link FakeDropbox}, with a team token that acts as a member. */
class BusinessConformanceTest extends ConnectorConformanceTest {
    private static FakeDropbox dropbox;

    @BeforeAll
    static void start() { dropbox = new FakeDropbox(); }

    @AfterAll
    static void stop() { dropbox.close(); }

    @Override
    protected ConnectorProvider provider() { return new DropboxConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", DropboxConnectorProvider.BUSINESS, "/Archive/Conformance", dropbox.url(),
                Map.of(DropboxConnectorProvider.MEMBER, FakeDropbox.MEMBER), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(DropboxConnectorProvider.ACCESS_TOKEN, Map.of("token", FakeDropbox.TEAM_TOKEN));
    }
}
