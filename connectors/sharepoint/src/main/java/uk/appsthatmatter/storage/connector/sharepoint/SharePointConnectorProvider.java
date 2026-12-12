package uk.appsthatmatter.storage.connector.sharepoint;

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
 * SharePoint Online document libraries ({@code sharepoint} preset) and OneDrive for Business ({@code onedrive}
 * preset), through Microsoft Graph.
 *
 * <p>{@link ConnectionConfig#location()} is the site URL, such as {@code https://contoso.sharepoint.com/sites/Finance},
 * for SharePoint, and the user's principal name or object id for OneDrive. {@link ConnectionConfig#endpoint()} is
 * the Graph URL, empty for the global cloud; set it for national clouds such as {@code https://graph.microsoft.us}.
 *
 * <p>Settings: {@code chunk-size} (default 10 MiB, a multiple of 320 KiB) sets the upload session chunk;
 * {@code max-retries}, {@code connect-timeout} and {@code request-timeout} tune requests.
 */
public class SharePointConnectorProvider implements ConnectorProvider {
    public static final String ID = "sharepoint";
    public static final String VERSION = ConnectorVersion.of(SharePointConnectorProvider.class);
    public static final String SHAREPOINT = "sharepoint";
    public static final String ONEDRIVE = "onedrive";
    public static final String CLIENT_SECRET = "client-secret";
    public static final String CLIENT_CERTIFICATE = "client-certificate";
    public static final String ACCESS_TOKEN = "access-token";
    public static final String DEFAULT_CREDENTIAL = "azure-default-credential";
    public static final String GLOBAL_GRAPH = "https://graph.microsoft.com";

    static final ConfigSchema OPTIONS = ConfigSchema.of(
            ConfigField.string("library", "Document library").withMaxLength(255)
                    .withDescription("SharePoint only. The library's name, such as Documents. Empty for the site's "
                            + "default library."),
            ConfigField.string("prefix", "Folder").withFormat("relative-path").withMaxLength(1024)
                    .withDescription("Optional folder inside the library or OneDrive that the connection is limited to."));

    private static final ConfigField TENANT = ConfigField.string("tenantId", "Tenant ID").asRequired()
            .withPattern("[0-9a-fA-F-]{36}|[A-Za-z0-9.-]+");
    private static final ConfigField CLIENT = ConfigField.string("clientId", "Application (client) ID").asRequired()
            .withPattern("[0-9a-fA-F-]{36}");

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "SharePoint and OneDrive", "folder-open",
            List.of(Preset.of(SHAREPOINT, "SharePoint Online", "library"),
                    Preset.of(ONEDRIVE, "OneDrive for Business", "cloud")),
            new ConnectorCapabilities(StorageKind.REMOTE_FS, true, true, StubStrategy.NONE, false, true, false),
            OPTIONS,
            List.of(new CredentialKind(CLIENT_SECRET, "App registration (client secret)", ConfigSchema.of(TENANT, CLIENT,
                            ConfigField.string("clientSecret", "Client secret").asRequired().asSecret().withMaxLength(1024))),
                    new CredentialKind(CLIENT_CERTIFICATE, "App registration (certificate)", ConfigSchema.of(TENANT, CLIENT,
                            ConfigField.string("certificatePem", "Certificate and private key (PEM)").asRequired()
                                    .asSecret().withFormat("multiline").withMaxLength(16384)
                                    .withDescription("The certificate and its unencrypted PKCS#8 private key, both in PEM."))),
                    new CredentialKind(ACCESS_TOKEN, "Access token", ConfigSchema.of(
                            ConfigField.string("accessToken", "Access token").asRequired().asSecret().withMaxLength(16384)
                                    .withDescription("A Microsoft Graph access token that the host renews.")))),
            List.of(DEFAULT_CREDENTIAL));

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        if (ONEDRIVE.equals(config.preset())) {
            if (!config.location().matches("[^\\s/@]+@[^\\s/@]+|[0-9a-fA-F-]{36}")) {
                problems.add("Enter the user's principal name, such as user@contoso.com, or object id");
            }
            if (config.string("library") != null) problems.add("Document libraries apply only to SharePoint sites");
        } else {
            String problem = HttpUrls.problem(config.location(), false, "the site URL");
            if (problem != null) problems.add(problem);
        }
        if (config.endpoint() != null) {
            String problem = HttpUrls.problem(config.endpoint(), true, "the Microsoft Graph URL");
            if (problem != null) problems.add(problem);
        }
        return problems;
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        URI graph = HttpUrls.base(config.endpoint() == null ? GLOBAL_GRAPH : config.endpoint());
        context.checkHost(graph.getHost());
        return new GraphConnector(config, graph, GraphAuth.of(credentials, graph), context);
    }
}
