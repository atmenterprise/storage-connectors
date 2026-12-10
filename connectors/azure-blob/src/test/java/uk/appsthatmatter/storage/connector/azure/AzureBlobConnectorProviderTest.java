package uk.appsthatmatter.storage.connector.azure;

import com.azure.storage.blob.models.AccessTier;
import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorSettings;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AzureBlobConnectorProviderTest {
    private static final String ACCOUNT = "https://acct.blob.core.windows.net";
    private final AzureBlobConnectorProvider provider = new AzureBlobConnectorProvider();
    private final CredentialMaterial key = CredentialMaterial.secrets(AzureBlobConnectorProvider.SHARED_KEY,
            Map.of("accountName", "acct", "accountKey", "a2V5"));

    private static ConnectionConfig config(String preset, String container, String endpoint) {
        return new ConnectionConfig(null, preset, container, endpoint, Map.of(), AccessRole.READ_WRITE);
    }

    @Test
    void describesBothPresetsAsArchiveTargetsWithRestoreTiers() {
        var descriptor = provider.descriptor();
        assertThat(descriptor.presets()).extracting("id").containsExactly("blob", "adls-gen2");
        assertThat(descriptor.capabilities().coldTiers()).isTrue();
        assertThat(descriptor.identityModes()).containsExactly("azure-default-credential");
    }

    @Test
    void validatesContainersAndAccountUrls() {
        assertThat(provider.validate(config("blob", "archive-01", ACCOUNT), key)).isEmpty();
        assertThat(provider.validate(config("blob", "Bad--Name", ACCOUNT), key)).hasSize(1);
        assertThat(provider.validate(config("blob", "archive", null), key))
                .containsExactly("Enter the storage account URL, such as https://<account>.blob.core.windows.net");
        assertThat(provider.validate(config("blob", "archive", ACCOUNT + "?sv=2024&sig=x"), key)).hasSize(1);
    }

    @Test
    void derivesBlobAndDfsEndpointsFromEither() {
        assertThat(AzureEndpoints.of("https://acct.dfs.core.windows.net/"))
                .isEqualTo(new AzureEndpoints(ACCOUNT, "https://acct.dfs.core.windows.net"));
        assertThat(AzureEndpoints.of("http://127.0.0.1:10000/devstoreaccount1")).isEqualTo(new AzureEndpoints(
                "http://127.0.0.1:10000/devstoreaccount1", "http://127.0.0.1:10000/devstoreaccount1"));
    }

    @Test
    void opensTheClientMatchingThePreset() throws IOException {
        var context = ConnectorContext.standalone("azure-blob");
        try (var blob = Connectors.open(provider, config("blob", "archive", ACCOUNT), key, context);
             var lake = Connectors.open(provider, config("adls-gen2", "archive", ACCOUNT), key, context)) {
            assertThat(blob).isExactlyInstanceOf(BlobConnector.class);
            assertThat(lake).isExactlyInstanceOf(DataLakeConnector.class);
            assertThat(lake.location().namespace()).isEqualTo("azure:https://acct.blob.core.windows.net/archive");
        }
    }

    @Test
    void rejectsUploadSettingsOutOfRange() {
        var context = ConnectorContext.standalone("azure-blob", ConnectorSettings.of(Map.of("max-concurrency", "0")));
        assertThatThrownBy(() -> Connectors.open(provider, config("blob", "archive", ACCOUNT), key, context))
                .hasMessageStartingWith("Azure upload settings are out of range");
    }

    @Test
    void mapsAccessTiers() throws StorageException {
        assertThat(AccessTiers.tier(AccessTier.COLD)).isEqualTo(StorageTier.COLD);
        assertThat(AccessTiers.tier(AccessTier.ARCHIVE)).isEqualTo(StorageTier.ARCHIVE);
        assertThat(AccessTiers.accessTier(WriteOptions.tier(StorageTier.COOL))).isEqualTo(AccessTier.COOL);
        assertThat(AccessTiers.accessTier(WriteOptions.storageClass(StorageTier.HOT, "ARCHIVE")))
                .isEqualTo(AccessTier.ARCHIVE);
        assertThatThrownBy(() -> AccessTiers.accessTier(WriteOptions.storageClass(StorageTier.HOT, "GLACIER")))
                .hasMessage("Azure has no access tier GLACIER");
    }

    @Test
    void refusesUnknownCredentials() {
        assertThatThrownBy(() -> AzureCredential.of(CredentialMaterial.identity("aws-default-chain")))
                .isInstanceOfSatisfying(StorageException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(StorageException.Reason.INVALID_CONFIGURATION));
    }
}
