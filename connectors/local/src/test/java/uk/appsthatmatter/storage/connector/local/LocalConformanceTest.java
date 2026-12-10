package uk.appsthatmatter.storage.connector.local;

import org.junit.jupiter.api.io.TempDir;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.nio.file.Path;

class LocalConformanceTest extends ConnectorConformanceTest {
    @TempDir Path root;

    @Override
    protected ConnectorProvider provider() { return new LocalConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) { return ConnectionConfig.of(root.toString(), access); }

    @Override
    protected CredentialMaterial credentials() { return CredentialMaterial.identity(LocalConnectorProvider.HOST_IDENTITY); }
}
