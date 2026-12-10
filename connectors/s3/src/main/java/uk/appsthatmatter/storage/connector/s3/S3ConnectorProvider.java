package uk.appsthatmatter.storage.connector.s3;

import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.ConfigField;
import uk.appsthatmatter.storage.connector.api.config.ConfigSchema;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorCapabilities;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.descriptor.CredentialKind;
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;
import uk.appsthatmatter.storage.connector.api.util.ConnectorVersion;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Amazon S3 and S3-compatible stores. {@link ConnectionConfig#location()} is the bucket and
 * {@link ConnectionConfig#endpoint()} the service URL, which only the {@code aws} preset may leave out.
 *
 * <p>Settings: {@code max-connections} (default 64) and {@code connection-acquire-timeout} (default 10m) size the
 * pooled connections that multipart uploads share.
 */
public class S3ConnectorProvider implements ConnectorProvider {
    public static final String ID = "s3";
    public static final String VERSION = ConnectorVersion.of(S3ConnectorProvider.class);
    public static final String ACCESS_KEYS = "access-keys";
    public static final String DEFAULT_CHAIN = "aws-default-chain";
    public static final String AWS_PRESET = "aws";

    static final ConfigSchema OPTIONS = ConfigSchema.of(
            ConfigField.string("region", "Region").withDefault("us-east-1")
                    .withPattern("[a-z0-9]+(?:-[a-z0-9]+)*").withMaxLength(32)
                    .withDescription("The bucket's region. S3-compatible stores usually accept us-east-1."),
            ConfigField.string("prefix", "Object prefix").withFormat("relative-path").withMaxLength(1024)
                    .withDescription("Optional folder inside the bucket that the connection is limited to."),
            ConfigField.bool("pathStyle", "Path-style access").withDefault(true)
                    .withDescription("Address the bucket in the URL path rather than the host name."));

    static final ConfigSchema ACCESS_KEY_FIELDS = ConfigSchema.of(
            ConfigField.string("accessKeyId", "Access key ID").asRequired().withMaxLength(128),
            ConfigField.string("secretAccessKey", "Secret access key").asRequired().asSecret().withMaxLength(256),
            ConfigField.string("sessionToken", "Session token").asSecret().withMaxLength(8192)
                    .withDescription("Only for temporary credentials."));

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "S3 object storage", "cloud",
            List.of(new Preset(AWS_PRESET, "Amazon S3", "cloud", Map.of("pathStyle", false)),
                    Preset.of("minio", "MinIO", "server"),
                    Preset.of("rustfs", "RustFS", "server"),
                    Preset.of("scality", "Scality", "server"),
                    Preset.of("custom", "Other S3-compatible", "cloud-cog")),
            new ConnectorCapabilities(StorageKind.OBJECT, false, true, StubStrategy.NONE, true, false, false),
            OPTIONS,
            List.of(new CredentialKind(ACCESS_KEYS, "Access keys", ACCESS_KEY_FIELDS)),
            List.of(DEFAULT_CHAIN));

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        if (!config.location().matches("[A-Za-z0-9][A-Za-z0-9._-]{1,254}")) problems.add("Enter a valid bucket name");
        if (config.endpoint() == null) {
            if (config.preset() != null && !AWS_PRESET.equals(config.preset())) {
                problems.add("S3-compatible storage requires an endpoint URL");
            }
        } else {
            try {
                var uri = URI.create(config.endpoint());
                if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())) || uri.getHost() == null
                        || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                    problems.add("Enter an http or https endpoint URL without credentials, query or fragment");
                }
            } catch (IllegalArgumentException invalid) {
                problems.add("Enter a valid endpoint URL");
            }
        }
        return problems;
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        if (config.endpoint() != null) context.checkHost(URI.create(config.endpoint()).getHost());
        return new S3Connector(config, credentials, context);
    }
}
