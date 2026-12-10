package uk.appsthatmatter.storage.connector.s3;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.s3.model.S3Exception;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.credential.CredentialUnavailableException;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class S3ConnectorProviderTest {
    private final S3ConnectorProvider provider = new S3ConnectorProvider();
    private final CredentialMaterial keys = CredentialMaterial.secrets(S3ConnectorProvider.ACCESS_KEYS,
            Map.of("accessKeyId", "a", "secretAccessKey", "b"));

    @Test
    void presetsCoverTheFormerProviderTypes() {
        assertThat(provider.descriptor().presets()).extracting(p -> p.id())
                .containsExactly("aws", "minio", "rustfs", "scality", "custom");
        var aws = Connectors.withPresetDefaults(provider.descriptor(), ConnectionConfig.of("bucket", AccessRole.READ));
        assertThat(aws.options()).containsEntry("pathStyle", false).containsEntry("region", "us-east-1");
        var minio = Connectors.withPresetDefaults(provider.descriptor(),
                new ConnectionConfig(null, "minio", "bucket", "https://minio", Map.of(), AccessRole.READ));
        assertThat(minio.options()).containsEntry("pathStyle", true);
    }

    @Test
    void validatesEndpointsBucketsAndPrefixes() {
        assertThat(provider.validate(new ConnectionConfig(null, "minio", "bucket", null, Map.of(), AccessRole.READ), keys))
                .containsExactly("S3-compatible storage requires an endpoint URL");
        assertThat(provider.validate(new ConnectionConfig(null, "custom", "bucket", "https://user:pw@host", Map.of(),
                AccessRole.READ), keys)).containsExactly("Enter an http or https endpoint URL without credentials, query or fragment");
        assertThat(provider.validate(new ConnectionConfig(null, "aws", "b", null, Map.of("prefix", "../x"),
                AccessRole.READ), keys)).contains("Enter a valid bucket name",
                "'Object prefix' must be a relative path without traversal segments");
        assertThat(provider.validate(ConnectionConfig.of("bucket", AccessRole.READ), CredentialMaterial.none()))
                .containsExactly("This connector requires credentials");
        assertThat(provider.validate(ConnectionConfig.of("bucket", AccessRole.READ),
                CredentialMaterial.identity(S3ConnectorProvider.DEFAULT_CHAIN))).isEmpty();
    }

    @Test
    void mapsStorageClassesToTiers() {
        assertThat(StorageClasses.tier(null)).isEqualTo(StorageTier.HOT);
        assertThat(StorageClasses.tier("STANDARD_IA")).isEqualTo(StorageTier.COOL);
        assertThat(StorageClasses.tier("INTELLIGENT_TIERING")).isEqualTo(StorageTier.COOL);
        assertThat(StorageClasses.tier("GLACIER_IR")).isEqualTo(StorageTier.COLD);
        assertThat(StorageClasses.tier("DEEP_ARCHIVE")).isEqualTo(StorageTier.ARCHIVE);
        assertThat(StorageClasses.tier("VENDOR_SPECIFIC")).isNull();
        assertThat(StorageClasses.storageClass(WriteOptions.tier(StorageTier.ARCHIVE))).isEqualTo("GLACIER");
        assertThat(StorageClasses.storageClass(WriteOptions.storageClass(StorageTier.HOT, "DEEP_ARCHIVE")))
                .isEqualTo("DEEP_ARCHIVE");
    }

    @Test
    void translatesSdkFailuresWithoutLeakingDetails() {
        var log = System.getLogger("test");
        var denied = S3Exception.builder().statusCode(403).message("secret request id 123")
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("AccessDenied").build()).build();
        assertThat(S3Errors.translate(log, "test", denied)).isInstanceOfSatisfying(StorageException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(StorageException.Reason.ACCESS_DENIED);
            assertThat(failure.providerStatus()).isEqualTo(403);
            assertThat(failure).hasMessage("S3 request failed with HTTP 403 (AccessDenied)").hasNoCause();
        });
        var cold = S3Exception.builder().statusCode(403)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("InvalidObjectState").build()).build();
        assertThat(((StorageException) S3Errors.translate(log, "test", cold)).reason())
                .isEqualTo(StorageException.Reason.COLD_STORAGE);
        var credentials = new RuntimeException(new CredentialUnavailableException("Secrets Manager is unreachable"));
        assertThat(S3Errors.translate(log, "test", credentials)).isInstanceOfSatisfying(StorageException.class,
                failure -> {
                    assertThat(failure.reason()).isEqualTo(StorageException.Reason.CREDENTIALS);
                    assertThat(failure).hasMessage("Secrets Manager is unreachable");
                });
    }

    @Test
    void reportsACanonicalLocation() throws IOException {
        try (var connector = Connectors.open(provider, new ConnectionConfig(null, "minio", "archive",
                "HTTPS://MinIO.example:443/", Map.of("prefix", "team/"), AccessRole.READ), keys,
                ConnectorContext.standalone("s3"))) {
            assertThat(connector.location().namespace()).isEqualTo("s3:https://minio.example/archive");
            assertThat(connector.location().path()).isEqualTo("team");
            assertThat(connector.location().mounted()).isFalse();
        }
        try (var connector = Connectors.open(provider, new ConnectionConfig(null, "aws", "archive", null,
                Map.of("region", "cn-north-1"), AccessRole.READ), keys, ConnectorContext.standalone("s3"))) {
            assertThat(connector.location().namespace()).isEqualTo("s3:aws-cn/archive");
        }
        assertThatThrownBy(() -> Connectors.open(provider, ConnectionConfig.of("archive", AccessRole.READ),
                CredentialMaterial.none(), ConnectorContext.standalone("s3"))).isInstanceOf(StorageException.class);
    }
}
