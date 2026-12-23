package uk.appsthatmatter.storage.connector.box;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/** Runs the TCK against {@link FakeBox}, so every build checks the connector's use of the Box API. */
class BoxConformanceTest extends ConnectorConformanceTest {
    private static FakeBox box;
    private static String folder;

    @BeforeAll
    static void start() {
        box = new FakeBox();
        folder = box.folder("0", "Archive").id;
    }

    @AfterAll
    static void stop() { box.close(); }

    @Override
    protected ConnectorProvider provider() { return new BoxConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", BoxConnectorProvider.BOX, folder, box.url(), Map.of("prefix", "conformance"), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(BoxConnectorProvider.ACCESS_TOKEN, Map.of("accessToken", FakeBox.ACCESS_TOKEN));
    }
}
