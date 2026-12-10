package uk.appsthatmatter.storage.connector.azure;

import com.azure.storage.blob.BlobServiceClientBuilder;
import com.azure.storage.common.StorageSharedKeyCredential;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.Map;

/**
 * Runs the TCK against the Blob endpoint, such as Azurite. Set {@code AZURE_TEST_ENDPOINT} (the account URL),
 * {@code AZURE_TEST_CONTAINER} (created if missing), {@code AZURE_TEST_ACCOUNT} and {@code AZURE_TEST_KEY}.
 */
@EnabledIfEnvironmentVariable(named = "AZURE_TEST_ENDPOINT", matches = "https?://.+")
class AzureBlobConformanceTest extends ConnectorConformanceTest {
    @BeforeAll
    static void createContainer() {
        new BlobServiceClientBuilder().endpoint(System.getenv("AZURE_TEST_ENDPOINT"))
                .credential(new StorageSharedKeyCredential(System.getenv("AZURE_TEST_ACCOUNT"), System.getenv("AZURE_TEST_KEY")))
                .buildClient().createBlobContainerIfNotExists(System.getenv("AZURE_TEST_CONTAINER"));
    }

    @Override
    protected ConnectorProvider provider() { return new AzureBlobConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return new ConnectionConfig("tck", AzureBlobConnectorProvider.BLOB, System.getenv("AZURE_TEST_CONTAINER"),
                System.getenv("AZURE_TEST_ENDPOINT"), Map.of("prefix", "conformance"), access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(AzureBlobConnectorProvider.SHARED_KEY, Map.of(
                "accountName", System.getenv("AZURE_TEST_ACCOUNT"), "accountKey", System.getenv("AZURE_TEST_KEY")));
    }
}
