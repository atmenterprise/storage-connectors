package uk.appsthatmatter.storage.connector.databricks;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/** Runs the TCK for the {@code volume} preset against {@link FakeDatabricks}. */
class VolumeConformanceTest extends ConnectorConformanceTest {
    private static FakeDatabricks workspace;

    @BeforeAll
    static void start() { workspace = new FakeDatabricks(); }

    @AfterAll
    static void stop() { workspace.close(); }

    @Override
    protected ConnectorProvider provider() { return new DatabricksConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", DatabricksConnectorProvider.VOLUME, "/Volumes/main/tck/files/conformance",
                workspace.url(), Map.of(), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(DatabricksConnectorProvider.TOKEN, Map.of("token", FakeDatabricks.PAT));
    }
}
