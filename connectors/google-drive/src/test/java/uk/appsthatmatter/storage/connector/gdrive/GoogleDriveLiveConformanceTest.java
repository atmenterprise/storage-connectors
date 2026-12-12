package uk.appsthatmatter.storage.connector.gdrive;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.Map;

/**
 * Runs the TCK against Google Drive. Set {@code GDRIVE_TEST_SHARED_DRIVE} to a shared drive's ID and
 * {@code GDRIVE_TEST_KEY_FILE} to a service account key file; the service account needs the Content manager role on
 * the shared drive.
 */
@EnabledIfEnvironmentVariable(named = "GDRIVE_TEST_SHARED_DRIVE", matches = ".+")
class GoogleDriveLiveConformanceTest extends ConnectorConformanceTest {
    @Override
    protected ConnectorProvider provider() { return new GoogleDriveConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", GoogleDriveConnectorProvider.SHARED_DRIVE, System.getenv("GDRIVE_TEST_SHARED_DRIVE"),
                null, Map.of("prefix", "koonj-conformance", "trash", false), access);
    }

    @Override
    protected CredentialMaterial credentials() throws IOException {
        return CredentialMaterial.secrets(GoogleDriveConnectorProvider.SERVICE_ACCOUNT,
                Map.of("json", Files.readString(Path.of(System.getenv("GDRIVE_TEST_KEY_FILE")))));
    }
}
