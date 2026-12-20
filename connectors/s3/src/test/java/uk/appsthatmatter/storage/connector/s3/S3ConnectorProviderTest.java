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
                .containsExactly("aws", "minio", "rustfs", "scality", "gcs", "cloudflare-r2", "backblaze-b2", "wasabi",
                        "digitalocean-spaces", "oracle", "ibm-cos", "ceph", "storagegrid", "dell-ecs", "hitachi-hcp",
                        "cloudian", "huawei-obs", "alibaba-oss", "tencent-cos", "custom");
        assertThat(provider.descriptor().presets()).allSatisfy(preset -> assertThat(S3Dialect.knows(preset.id()))
                .as(preset.id()).isTrue());
        var aws = Connectors.withPresetDefaults(provider.descriptor(), ConnectionConfig.of("bucket", AccessRole.READ));
        assertThat(aws.options()).containsEntry("pathStyle", false).containsEntry("region", "us-east-1");
        var minio = Connectors.withPresetDefaults(provider.descriptor(),
                new ConnectionConfig(null, "minio", "bucket", "https://minio", Map.of(), AccessRole.READ));
        assertThat(minio.options()).containsEntry("pathStyle", true);
        var r2 = Connectors.withPresetDefaults(provider.descriptor(),
                new ConnectionConfig(null, "cloudflare-r2", "bucket", "https://acct.r2.cloudflarestorage.com", Map.of(),
                        AccessRole.READ));
        assertThat(r2.options()).containsEntry("region", "auto").containsEntry("pathStyle", true);
        var oss = Connectors.withPresetDefaults(provider.descriptor(),
                new ConnectionConfig(null, "alibaba-oss", "bucket", "https://oss-cn-hangzhou.aliyuncs.com", Map.of(),
                        AccessRole.READ));
        assertThat(oss.options()).containsEntry("pathStyle", false);
    }

    @Test
    void dialectsChooseClassesPerStore() {
        var cool = WriteOptions.tier(StorageTier.COOL);
        var archive = WriteOptions.tier(StorageTier.ARCHIVE);
        assertThat(StorageClasses.storageClass(S3Dialect.of("minio"), archive)).isEqualTo("GLACIER");
        assertThat(StorageClasses.storageClass(S3Dialect.of(null), cool)).isEqualTo("STANDARD_IA");
        assertThat(StorageClasses.storageClass(S3Dialect.of("gcs"), cool)).isEqualTo("NEARLINE");
        assertThat(StorageClasses.storageClass(S3Dialect.of("gcs"), archive)).isEqualTo("ARCHIVE");
        assertThat(StorageClasses.storageClass(S3Dialect.of("cloudflare-r2"), archive)).isEqualTo("STANDARD_IA");
        assertThat(StorageClasses.storageClass(S3Dialect.of("huawei-obs"), WriteOptions.tier(StorageTier.COLD)))
                .isEqualTo("STANDARD_IA");
        assertThat(StorageClasses.storageClass(S3Dialect.of("wasabi"), archive)).isNull();
        assertThat(StorageClasses.storageClass(S3Dialect.of("wasabi"), WriteOptions.storageClass(StorageTier.HOT,
                "COLD"))).isEqualTo("COLD");

        assertThat(S3Dialect.of("gcs").requiresRestore("ARCHIVE")).isFalse();
        assertThat(S3Dialect.of("tencent-cos").requiresRestore("ARCHIVE")).isTrue();
        assertThat(S3Dialect.of("ibm-cos").requiresRestore("GLACIER")).isTrue();
        assertThat(S3Dialect.of("ibm-cos").restoreTier()).isNotNull();
        assertThat(S3Dialect.of("alibaba-oss").restoreTier()).isNull();
        assertThat(S3Dialect.of("aws").restoreTime("DEEP_ARCHIVE")).hasHours(12);
        assertThat(S3Dialect.of("aws").restoreTime("GLACIER")).hasHours(5);
    }

    @Test
    void googleCloudStorageDefaultsItsEndpoint() throws IOException {
        var gcs = new ConnectionConfig(null, "gcs", "bucket", null, Map.of(), AccessRole.READ);
        assertThat(provider.validate(gcs, keys)).isEmpty();
        try (var connector = Connectors.open(provider, gcs, keys, ConnectorContext.standalone("s3"))) {
            assertThat(connector.location().namespace()).isEqualTo("s3:https://storage.googleapis.com/bucket");
        }
        assertThat(provider.validate(new ConnectionConfig(null, "wasabi", "bucket", null, Map.of(), AccessRole.READ),
                keys)).containsExactly("S3-compatible storage requires an endpoint URL");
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
        assertThat(StorageClasses.tier("NEARLINE")).isEqualTo(StorageTier.COOL);
        assertThat(StorageClasses.tier("COLDLINE")).isEqualTo(StorageTier.COLD);
        assertThat(StorageClasses.tier("ARCHIVE")).isEqualTo(StorageTier.ARCHIVE);
        assertThat(StorageClasses.tier("ColdArchive")).isEqualTo(StorageTier.ARCHIVE);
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
