package uk.appsthatmatter.storage.connector.gcs;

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

/**
 * Google Cloud Storage. {@link ConnectionConfig#location()} is the bucket. {@link ConnectionConfig#endpoint()} is
 * only for private endpoints and emulators.
 *
 * <p>Settings: {@code chunk-size} (default 16 MiB, a multiple of 256 KiB) sets the resumable upload chunk.
 */
public class GcsConnectorProvider implements ConnectorProvider {
    public static final String ID = "gcs";
    public static final String VERSION = ConnectorVersion.of(GcsConnectorProvider.class);
    public static final String SERVICE_ACCOUNT = "service-account";
    public static final String ADC = "gcp-adc";
    public static final String ANONYMOUS = "anonymous";

    static final ConfigSchema OPTIONS = ConfigSchema.of(
            ConfigField.string("projectId", "Project ID").withPattern("[a-z][a-z0-9-]{4,28}[a-z0-9]")
                    .withDescription("Optional. The project used for quota and billing of requests."),
            ConfigField.string("prefix", "Object prefix").withFormat("relative-path").withMaxLength(1024)
                    .withDescription("Optional folder inside the bucket that the connection is limited to."));

    static final ConfigSchema SERVICE_ACCOUNT_FIELDS = ConfigSchema.of(
            ConfigField.string("json", "Service account key (JSON)").asRequired().asSecret().withFormat("multiline")
                    .withMaxLength(16384)
                    .withDescription("A key file of type service_account. Other credential types are refused."));

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "Google Cloud Storage", "cloud", List.of(Preset.of("gcs", "Google Cloud Storage", "cloud")),
            // Archive-class objects are readable at once, so GCS has no tiers that need a restore.
            new ConnectorCapabilities(StorageKind.OBJECT, false, true, StubStrategy.NONE, false, false, false),
            OPTIONS,
            List.of(new CredentialKind(SERVICE_ACCOUNT, "Service account key", SERVICE_ACCOUNT_FIELDS)),
            List.of(ADC, ANONYMOUS));

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        // Bucket names: 3-63 characters per dot-separated part, up to 222 in all.
        if (!config.location().matches("[a-z0-9][a-z0-9._-]{1,220}[a-z0-9]")) problems.add("Enter a valid bucket name");
        if (config.endpoint() != null) {
            try {
                var uri = URI.create(config.endpoint());
                if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                        || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null) {
                    problems.add("Enter an http or https endpoint URL without credentials or query");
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
        return new GcsConnector(config, credentials, context);
    }
}
