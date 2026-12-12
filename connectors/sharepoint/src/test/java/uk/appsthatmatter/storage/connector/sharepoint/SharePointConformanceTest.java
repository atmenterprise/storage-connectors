package uk.appsthatmatter.storage.connector.sharepoint;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/** Runs the TCK against {@link FakeGraph}, so every build checks the connector's use of Microsoft Graph. */
class SharePointConformanceTest extends ConnectorConformanceTest {
    private static FakeGraph graph;

    @BeforeAll
    static void start() { graph = new FakeGraph(); }

    @AfterAll
    static void stop() { graph.close(); }

    @Override
    protected ConnectorProvider provider() { return new SharePointConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", SharePointConnectorProvider.SHAREPOINT,
                "https://contoso.sharepoint.com/sites/Finance", graph.url(),
                Map.of("library", "Documents", "prefix", "conformance"), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(SharePointConnectorProvider.ACCESS_TOKEN, Map.of("accessToken", FakeGraph.TOKEN));
    }
}
