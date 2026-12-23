package uk.appsthatmatter.storage.connector.dropbox;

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
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;
import uk.appsthatmatter.storage.connector.rest.HttpUrls;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * Dropbox through its API v2: one account's own files ({@code personal} preset), or what a member of a Dropbox team
 * can reach, including team folders and the team space ({@code business}). {@link ConnectionConfig#location()} is a
 * folder such as {@code /Archive}, or {@code /} for everything. {@link ConnectionConfig#endpoint()} is normally left
 * empty; when set, it replaces both the API and the content host.
 *
 * <p>Settings: {@code chunk-size} sets the size of upload requests in bytes; {@code max-retries},
 * {@code connect-timeout} and {@code request-timeout} tune requests.
 */
public class DropboxConnectorProvider implements ConnectorProvider {
    public static final String ID = "dropbox";
    public static final String VERSION = ConnectorVersion.of(DropboxConnectorProvider.class);
    public static final String PERSONAL = "personal";
    public static final String BUSINESS = "business";
    public static final String REFRESH_TOKEN = "refresh-token";
    public static final String ACCESS_TOKEN = "access-token";

    static final String MEMBER = "teamMemberId";
    static final String AS_ADMIN = "asAdmin";
    static final String NAMESPACE = "namespaceId";

    private static final URI API = URI.create("https://api.dropboxapi.com");
    private static final URI CONTENT = URI.create("https://content.dropboxapi.com");

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "Dropbox", "cloud",
            List.of(Preset.of(PERSONAL, "Dropbox", "cloud"), Preset.of(BUSINESS, "Dropbox for teams", "users")),
            new ConnectorCapabilities(StorageKind.REMOTE_FS, true, true, StubStrategy.NONE, false, false, false),
            ConfigSchema.of(
                    ConfigField.string(MEMBER, "Team member ID").withPattern("dbmid:[A-Za-z0-9_-]{1,128}")
                            .withDescription("Only for a team-linked app: the member to act as, such as dbmid:AAH..."),
                    ConfigField.bool(AS_ADMIN, "Act as a team administrator").withDefault(false)
                            .withDescription("The team member is an administrator, and reaches all team folders."),
                    ConfigField.string(NAMESPACE, "Namespace ID").withPattern("[-_0-9a-zA-Z:]{1,128}")
                            .withDescription("The team or shared folder that paths start from. Empty for the whole team space.")),
            List.of(new CredentialKind(REFRESH_TOKEN, "Refresh token", ConfigSchema.of(
                            ConfigField.string("appKey", "App key").asRequired().withMaxLength(256),
                            ConfigField.string("appSecret", "App secret").asSecret().withMaxLength(1024)
                                    .withDescription("Leave empty for a refresh token obtained with PKCE."),
                            ConfigField.string("refreshToken", "Refresh token").asRequired().asSecret().withMaxLength(4096))),
                    new CredentialKind(ACCESS_TOKEN, "Access token", ConfigSchema.of(
                            ConfigField.string("token", "Access token").asRequired().asSecret().withMaxLength(8192)
                                    .withDescription("Expires after about four hours, so the host must renew it.")))),
            List.of());

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        if (config.endpoint() != null) {
            String problem = HttpUrls.httpsProblem(config.endpoint(), "the Dropbox endpoint");
            if (problem != null) problems.add(problem);
        }
        try {
            if (!config.location().startsWith("/")) throw new IllegalArgumentException();
            StoragePaths.requireSafe(StoragePaths.trimSlashes(config.location()));
        } catch (IllegalArgumentException invalid) {
            problems.add("Enter a Dropbox folder that starts with /, such as /Archive, or / for all files");
        }
        // Options of the wrong type are reported above.
        boolean member = filled(config, MEMBER);
        boolean admin = Boolean.TRUE.equals(config.options().get(AS_ADMIN));
        if (!BUSINESS.equals(config.preset()) && (member || admin || filled(config, NAMESPACE))) {
            problems.add("Use the Dropbox for teams preset to set a team member, administrator access or a namespace");
        } else if (admin && !member) {
            problems.add("Enter the administrator's team member ID to act as a team administrator");
        }
        return problems;
    }

    private static boolean filled(ConnectionConfig config, String option) {
        return config.options().get(option) instanceof String text && !text.isEmpty();
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        URI api = config.endpoint() == null ? API : HttpUrls.base(config.endpoint());
        URI content = config.endpoint() == null ? CONTENT : api;
        context.checkHost(api.getHost());
        context.checkHost(content.getHost());
        return new DropboxConnector(config, new DropboxApi(config, api, content, DropboxAuth.of(credentials, api, context),
                context), context);
    }
}
