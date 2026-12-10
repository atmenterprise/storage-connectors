package uk.appsthatmatter.storage.connector.api.fixture;

import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.config.ConfigField;
import uk.appsthatmatter.storage.connector.api.config.ConfigSchema;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorCapabilities;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.descriptor.CredentialKind;
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;

import java.util.List;
import java.util.Map;

/** An S3-like descriptor shared by the API tests. */
public final class SampleConnector {
    public static final ConfigSchema OPTIONS = ConfigSchema.of(
            ConfigField.string("region", "Region").asRequired().withPattern("[a-z0-9-]+"),
            ConfigField.bool("pathStyle", "Path-style access").withDefault(false),
            ConfigField.integer("port", "Port").withRange(1L, 65535L),
            ConfigField.string("prefix", "Prefix").withFormat("relative-path"),
            ConfigField.string("mode", "Mode").withAllowedValues("a", "b"));

    private SampleConnector() {}

    public static ConnectorDescriptor descriptor() {
        return new ConnectorDescriptor("s3", "1.0.0", ConnectorApi.VERSION, "S3", "cloud",
                List.of(new Preset("aws", "AWS", "cloud", Map.of("region", "us-east-1")),
                        new Preset("minio", "MinIO", "server", Map.of("region", "us-east-1", "pathStyle", true))),
                new ConnectorCapabilities(StorageKind.OBJECT, false, true, StubStrategy.NONE, true, false, false),
                OPTIONS,
                List.of(new CredentialKind("access-keys", "Access keys", ConfigSchema.of(
                        ConfigField.string("accessKeyId", "Access key ID").asRequired(),
                        ConfigField.string("secretAccessKey", "Secret access key").asRequired().asSecret()))),
                List.of("aws-default-chain"));
    }
}
