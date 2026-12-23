package uk.appsthatmatter.storage.connector.egnyte;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.ConnectorSettings;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/** Runs the TCK against {@link FakeEgnyte}, with small chunks so that the large file is uploaded in several. */
class EgnyteConformanceTest extends ConnectorConformanceTest {
    private static FakeEgnyte egnyte;

    @BeforeAll
    static void start() { egnyte = new FakeEgnyte(); }

    @AfterAll
    static void stop() { egnyte.close(); }

    @Override
    protected ConnectorProvider provider() { return new EgnyteConnectorProvider(); }

    @Override
    protected ConnectorContext context() {
        return ConnectorContext.standalone(EgnyteConnectorProvider.ID,
                ConnectorSettings.of(Map.of("chunk-size", Integer.toString(EgnyteConnector.MIN_CHUNK_SIZE))));
    }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", EgnyteConnectorProvider.EGNYTE, "/Shared/tck", egnyte.url(), Map.of(), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(EgnyteConnectorProvider.ACCESS_TOKEN, Map.of("token", FakeEgnyte.TOKEN));
    }
}
