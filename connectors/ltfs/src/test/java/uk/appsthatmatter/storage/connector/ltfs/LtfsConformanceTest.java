package uk.appsthatmatter.storage.connector.ltfs;

import org.junit.jupiter.api.io.TempDir;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.nio.file.Path;

/** Runs the TCK on a temporary directory that claims to be an LTFS volume. Real tape is not covered. */
class LtfsConformanceTest extends ConnectorConformanceTest {
    @TempDir Path volume;

    @Override
    protected ConnectorProvider provider() { return new LtfsConnectorProvider(path -> "ltfs:/dev/sg0"); }

    @Override
    protected ConnectionConfig config(AccessRole access) { return ConnectionConfig.of(volume.toString(), access); }

    @Override
    protected CredentialMaterial credentials() { return CredentialMaterial.none(); }
}
