package uk.appsthatmatter.storage.connector.gcs;

import com.google.cloud.storage.StorageClass;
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

class GcsConnectorProviderTest {
    private final GcsConnectorProvider provider = new GcsConnectorProvider();
    private final CredentialMaterial anonymous = CredentialMaterial.identity(GcsConnectorProvider.ANONYMOUS);

    @Test
    void describesAnArchiveTargetWithoutRestoreTiers() {
        var capabilities = provider.descriptor().capabilities();
        assertThat(capabilities.archiveTarget()).isTrue();
        assertThat(capabilities.coldTiers()).as("Archive-class objects are readable immediately").isFalse();
    }

    @Test
    void validatesBucketsEndpointsAndCredentials() {
        assertThat(provider.validate(ConnectionConfig.of("my-bucket", AccessRole.READ), anonymous)).isEmpty();
        assertThat(provider.validate(ConnectionConfig.of("My_Bucket", AccessRole.READ), anonymous))
                .containsExactly("Enter a valid bucket name");
        assertThat(provider.validate(new ConnectionConfig(null, null, "bucket", "ftp://x", Map.of(), AccessRole.READ),
                anonymous)).containsExactly("Enter an http or https endpoint URL without credentials or query");
        assertThat(provider.validate(ConnectionConfig.of("bucket", AccessRole.READ), CredentialMaterial.none()))
                .containsExactly("This connector requires credentials");
    }

    @Test
    void refusesCredentialTypesOtherThanServiceAccounts() {
        // External account configurations can point the host at local files or URLs; they must never be loaded.
        String external = """
                {"type": "external_account", "audience": "x", "subject_token_type": "x",
                 "token_url": "https://sts.googleapis.com/v1/token",
                 "credential_source": {"file": "/etc/passwd"}}""";
        var credentials = CredentialMaterial.secrets(GcsConnectorProvider.SERVICE_ACCOUNT, Map.of("json", external));
        assertThatThrownBy(() -> Connectors.open(provider, ConnectionConfig.of("bucket", AccessRole.READ), credentials,
                ConnectorContext.standalone("gcs")))
                .isInstanceOfSatisfying(StorageException.class, failure -> {
                    assertThat(failure.reason()).isEqualTo(StorageException.Reason.CREDENTIALS);
                    assertThat(failure).hasMessage("The GCS credential must be a service account key in JSON");
                });
    }

    @Test
    void mapsStorageClassesToTiers() throws StorageException {
        assertThat(StorageClasses.tier(StorageClass.NEARLINE)).isEqualTo(StorageTier.COOL);
        assertThat(StorageClasses.tier(StorageClass.COLDLINE)).isEqualTo(StorageTier.COLD);
        assertThat(StorageClasses.tier(StorageClass.ARCHIVE)).isEqualTo(StorageTier.ARCHIVE);
        assertThat(StorageClasses.tier(StorageClass.REGIONAL)).isEqualTo(StorageTier.HOT);
        assertThat(StorageClasses.storageClass(WriteOptions.tier(StorageTier.COLD))).isEqualTo(StorageClass.COLDLINE);
        assertThat(StorageClasses.storageClass(WriteOptions.storageClass(StorageTier.HOT, "ARCHIVE")))
                .isEqualTo(StorageClass.ARCHIVE);
        assertThatThrownBy(() -> StorageClasses.storageClass(WriteOptions.storageClass(StorageTier.HOT, "GLACIER")))
                .hasMessage("GCS has no storage class GLACIER");
    }

    @Test
    void rejectsChunkSizesThatAreNotMultiplesOf256KiB() {
        assertThatThrownBy(() -> Connectors.open(provider, ConnectionConfig.of("bucket", AccessRole.READ), anonymous,
                ConnectorContext.standalone("gcs", ConnectorSettings.of(Map.of("chunk-size", "1000000")))))
                .hasMessageContaining("256 KiB");
    }

    @Test
    void reportsACanonicalLocation() throws IOException {
        try (var connector = Connectors.open(provider, new ConnectionConfig(null, null, "archive", null,
                Map.of("prefix", "/team/"), AccessRole.READ), anonymous, ConnectorContext.standalone("gcs"))) {
            assertThat(connector.location().namespace()).isEqualTo("gcs:google/archive");
            assertThat(connector.location().path()).isEqualTo("team");
        }
    }

    @Test
    void translatesServiceErrorsWithoutLeakingDetails() {
        var log = System.getLogger("test");
        var denied = new com.google.cloud.storage.StorageException(403, "caller x@y.iam lacks storage.objects.get");
        assertThat(GcsErrors.translate(log, "test", denied)).satisfies(failure -> {
            assertThat(failure.reason()).isEqualTo(StorageException.Reason.ACCESS_DENIED);
            assertThat(failure.getMessage()).startsWith("GCS request failed with HTTP 403").doesNotContain("iam");
        });
        assertThat(GcsErrors.translate(log, "test", new IOException("reset")).reason())
                .isEqualTo(StorageException.Reason.COMMUNICATION);
    }
}
