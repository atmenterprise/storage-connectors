package uk.appsthatmatter.storage.connector.gdrive;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/** Runs the TCK against {@link FakeDrive}, so every build checks the connector's use of the Drive API. */
class GoogleDriveConformanceTest extends ConnectorConformanceTest {
    private static FakeDrive drive;

    @BeforeAll
    static void start() { drive = new FakeDrive(); }

    @AfterAll
    static void stop() { drive.close(); }

    @Override
    protected ConnectorProvider provider() { return new GoogleDriveConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", GoogleDriveConnectorProvider.MY_DRIVE, "root", drive.url(),
                Map.of("prefix", "conformance"), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(GoogleDriveConnectorProvider.ACCESS_TOKEN, Map.of("accessToken", FakeDrive.TOKEN));
    }
}
