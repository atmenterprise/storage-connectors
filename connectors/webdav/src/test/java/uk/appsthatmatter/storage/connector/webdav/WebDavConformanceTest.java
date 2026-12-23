package uk.appsthatmatter.storage.connector.webdav;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/** Runs the TCK against {@link FakeWebDav}, in a folder that does not exist at first. */
class WebDavConformanceTest extends ConnectorConformanceTest {
    private static FakeWebDav server;

    @BeforeAll
    static void start() { server = new FakeWebDav(); }

    @AfterAll
    static void stop() { server.close(); }

    @Override
    protected ConnectorProvider provider() { return new WebDavConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", WebDavConnectorProvider.WEBDAV, "/data/tck", server.url(), Map.of(), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(WebDavConnectorProvider.BASIC,
                Map.of("username", FakeWebDav.USER, "password", server.password));
    }
}
