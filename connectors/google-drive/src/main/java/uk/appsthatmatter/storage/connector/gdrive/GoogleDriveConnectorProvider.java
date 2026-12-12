package uk.appsthatmatter.storage.connector.gdrive;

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
import uk.appsthatmatter.storage.connector.rest.HttpUrls;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * Google Drive, through the Drive API v3: a folder of a My Drive ({@code my-drive} preset) or a shared drive
 * ({@code shared-drive} preset). {@link ConnectionConfig#location()} is the folder ID, or {@code root} for the whole
 * My Drive, or the shared drive's ID. {@link ConnectionConfig#endpoint()} is only for private endpoints and tests.
 *
 * <p>Settings: {@code chunk-size} (default 8 MiB, a multiple of 256 KiB) sets the resumable upload chunk;
 * {@code folder-cache-ttl} (default 60s) how long folder IDs are remembered; {@code max-retries},
 * {@code connect-timeout} and {@code request-timeout} tune requests.
 */
public class GoogleDriveConnectorProvider implements ConnectorProvider {
    public static final String ID = "google-drive";
    public static final String VERSION = ConnectorVersion.of(GoogleDriveConnectorProvider.class);
    public static final String MY_DRIVE = "my-drive";
    public static final String SHARED_DRIVE = "shared-drive";
    public static final String SERVICE_ACCOUNT = "service-account";
    public static final String OAUTH_CLIENT = "oauth-client";
    public static final String ACCESS_TOKEN = "access-token";
    public static final String ADC = "gcp-adc";
    public static final String DEFAULT_ENDPOINT = "https://www.googleapis.com";

    static final ConfigSchema OPTIONS = ConfigSchema.of(
            ConfigField.string("prefix", "Folder").withFormat("relative-path").withMaxLength(1024)
                    .withDescription("Optional folder path, below the location, that the connection is limited to."),
            ConfigField.string("subject", "Impersonated user").withPattern("[^\\s@]+@[^\\s@]+").withMaxLength(320)
                    .withDescription("Service accounts with domain-wide delegation only: the Workspace user to act as."),
            ConfigField.bool("trash", "Move deleted files to the trash").withDefault(true)
                    .withDescription("When off, deleted files are removed permanently."));

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "Google Drive", "hard-drive",
            List.of(Preset.of(MY_DRIVE, "My Drive", "hard-drive"), Preset.of(SHARED_DRIVE, "Shared drive", "users")),
            new ConnectorCapabilities(StorageKind.REMOTE_FS, true, true, StubStrategy.NONE, false, false, false),
            OPTIONS,
            List.of(new CredentialKind(SERVICE_ACCOUNT, "Service account key", ConfigSchema.of(
                            ConfigField.string("json", "Service account key (JSON)").asRequired().asSecret()
                                    .withFormat("multiline").withMaxLength(16384)
                                    .withDescription("A key file of type service_account. Other credential types are refused."))),
                    new CredentialKind(OAUTH_CLIENT, "OAuth client and refresh token", ConfigSchema.of(
                            ConfigField.string("clientId", "Client ID").asRequired().withMaxLength(256),
                            ConfigField.string("clientSecret", "Client secret").asRequired().asSecret().withMaxLength(256),
                            ConfigField.string("refreshToken", "Refresh token").asRequired().asSecret().withMaxLength(2048))),
                    new CredentialKind(ACCESS_TOKEN, "Access token", ConfigSchema.of(
                            ConfigField.string("accessToken", "Access token").asRequired().asSecret().withMaxLength(4096)
                                    .withDescription("An OAuth access token with the drive scope that the host renews.")))),
            List.of(ADC));

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        boolean shared = SHARED_DRIVE.equals(config.preset());
        if (!config.location().matches("[A-Za-z0-9_-]{10,200}") && !(config.location().equals("root") && !shared)) {
            problems.add(shared ? "Enter the shared drive's ID" : "Enter a folder ID, or root for the whole My Drive");
        }
        if (config.string("subject") != null && !(credentials instanceof CredentialMaterial.Secrets secrets
                && SERVICE_ACCOUNT.equals(secrets.kind()))) {
            problems.add("Only service accounts can impersonate a user");
        }
        if (config.endpoint() != null) {
            String problem = HttpUrls.problem(config.endpoint(), true, "the endpoint");
            if (problem != null) problems.add(problem);
        }
        return problems;
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        URI endpoint = HttpUrls.base(config.endpoint() == null ? DEFAULT_ENDPOINT : config.endpoint());
        context.checkHost(endpoint.getHost());
        return new DriveConnector(config, endpoint, DriveAuth.of(credentials, config.string("subject")), context);
    }
}
