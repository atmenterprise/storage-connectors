package uk.appsthatmatter.storage.connector.box;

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
 * Box: one folder and everything below it, through the Box API. {@link ConnectionConfig#location()} is the folder's
 * ID, the number at the end of its URL, or {@code 0} for everything the account sees. The {@code prefix} option
 * limits the connection to a folder path below it.
 *
 * <p>{@link ConnectionConfig#endpoint()} is normally empty. When set, API, token and upload requests all go to it,
 * instead of to {@code api.box.com} and {@code upload.box.com}.
 *
 * <p>Settings: {@code processing-timeout} (default 10m) limits how long to wait while Box assembles an upload or
 * prepares a download; {@code max-retries}, {@code connect-timeout} and {@code request-timeout} tune requests.
 */
public class BoxConnectorProvider implements ConnectorProvider {
    public static final String ID = "box";
    public static final String VERSION = ConnectorVersion.of(BoxConnectorProvider.class);
    public static final String BOX = "box";
    public static final String CLIENT_CREDENTIALS = "client-credentials";
    public static final String ACCESS_TOKEN = "access-token";
    public static final String DEFAULT_ENDPOINT = "https://api.box.com";
    static final String DEFAULT_UPLOAD_ENDPOINT = "https://upload.box.com";

    static final ConfigSchema OPTIONS = ConfigSchema.of(
            ConfigField.string("prefix", "Folder").withFormat("relative-path").withMaxLength(1024)
                    .withDescription("Optional folder path, below the location, that the connection is limited to."));

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "Box", "cloud", List.of(Preset.of(BOX, "Box", "cloud")),
            new ConnectorCapabilities(StorageKind.REMOTE_FS, true, true, StubStrategy.NONE, false, false, false),
            OPTIONS,
            List.of(new CredentialKind(CLIENT_CREDENTIALS, "Client credentials", ConfigSchema.of(
                            ConfigField.string("clientId", "Client ID").asRequired().withMaxLength(256),
                            ConfigField.string("clientSecret", "Client secret").asRequired().asSecret().withMaxLength(256),
                            ConfigField.string("subjectType", "Act as").withAllowedValues(BoxAuth.ENTERPRISE, BoxAuth.USER)
                                    .withDefault(BoxAuth.ENTERPRISE)
                                    .withDescription("enterprise uses the app's service account; user acts as one user."),
                            ConfigField.string("subjectId", "Enterprise or user ID").asRequired().withPattern("[0-9]+")
                                    .withMaxLength(32))),
                    new CredentialKind(ACCESS_TOKEN, "Access token", ConfigSchema.of(
                            ConfigField.string("accessToken", "Access token").asRequired().asSecret().withMaxLength(4096)
                                    .withDescription("An OAuth access token that the host renews.")))),
            List.of());

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        if (!config.location().matches("[0-9]{1,20}")) {
            problems.add("Enter a folder ID, the number at the end of the folder's URL, or 0 for all files");
        }
        if (config.endpoint() != null) {
            String problem = HttpUrls.httpsProblem(config.endpoint(), "the endpoint");
            if (problem != null) problems.add(problem);
        }
        return problems;
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        URI api = HttpUrls.base(config.endpoint() == null ? DEFAULT_ENDPOINT : config.endpoint());
        URI upload = config.endpoint() == null ? URI.create(DEFAULT_UPLOAD_ENDPOINT) : api;
        context.checkHost(api.getHost());
        if (!HttpUrls.sameOrigin(api, upload)) context.checkHost(upload.getHost());
        return new BoxConnector(config, api, upload, BoxAuth.of(credentials, api, context), context);
    }
}
