package uk.appsthatmatter.storage.connector.azure;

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
 * Azure Blob Storage ({@code blob} preset) and ADLS Gen2 ({@code adls-gen2} preset, for accounts with a
 * hierarchical namespace). {@link ConnectionConfig#endpoint()} is the account URL, either
 * {@code https://<account>.blob.core.windows.net} or {@code https://<account>.dfs.core.windows.net}, and
 * {@link ConnectionConfig#location()} is the container (the file system, for ADLS Gen2).
 *
 * <p>Settings: {@code block-size} (default 8 MiB), {@code max-concurrency} (default 8) and
 * {@code max-single-upload-size} (default 32 MiB) tune parallel block uploads.
 */
public class AzureBlobConnectorProvider implements ConnectorProvider {
    public static final String ID = "azure-blob";
    public static final String VERSION = ConnectorVersion.of(AzureBlobConnectorProvider.class);
    public static final String BLOB = "blob";
    public static final String ADLS_GEN2 = "adls-gen2";
    public static final String SHARED_KEY = "shared-key";
    public static final String SAS = "sas";
    public static final String CLIENT_SECRET = "client-secret";
    public static final String DEFAULT_CREDENTIAL = "azure-default-credential";

    static final ConfigSchema OPTIONS = ConfigSchema.of(
            ConfigField.string("prefix", "Path prefix").withFormat("relative-path").withMaxLength(1024)
                    .withDescription("Optional folder inside the container that the connection is limited to."));

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "Azure Blob Storage", "cloud",
            List.of(Preset.of(BLOB, "Azure Blob Storage", "cloud"),
                    Preset.of(ADLS_GEN2, "Azure Data Lake Storage Gen2", "folder-tree")),
            new ConnectorCapabilities(StorageKind.OBJECT, false, true, StubStrategy.NONE, true, false, false),
            OPTIONS,
            List.of(new CredentialKind(SHARED_KEY, "Account key", ConfigSchema.of(
                            ConfigField.string("accountName", "Storage account name").asRequired()
                                    .withPattern("[a-z0-9]{3,24}"),
                            ConfigField.string("accountKey", "Account key").asRequired().asSecret().withMaxLength(256))),
                    new CredentialKind(SAS, "Shared access signature", ConfigSchema.of(
                            ConfigField.string("sasToken", "SAS token").asRequired().asSecret().withMaxLength(4096)
                                    .withDescription("Scope it to the container, with read, add, create, write, "
                                            + "delete and list permissions."))),
                    new CredentialKind(CLIENT_SECRET, "Service principal (client secret)", ConfigSchema.of(
                            ConfigField.string("tenantId", "Tenant ID").asRequired().withPattern("[0-9a-fA-F-]{36}|[A-Za-z0-9.-]+"),
                            ConfigField.string("clientId", "Client ID").asRequired().withPattern("[0-9a-fA-F-]{36}"),
                            ConfigField.string("clientSecret", "Client secret").asRequired().asSecret().withMaxLength(1024)))),
            List.of(DEFAULT_CREDENTIAL));

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        if (!config.location().matches("[a-z0-9](?:[a-z0-9]|-(?=[a-z0-9])){2,62}")) {
            problems.add("Enter a valid container name: 3-63 lower-case letters, digits and single hyphens");
        }
        if (config.endpoint() == null) {
            problems.add("Enter the storage account URL, such as https://<account>.blob.core.windows.net");
        } else {
            try {
                var uri = URI.create(config.endpoint());
                if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                        || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null) {
                    problems.add("Enter the account URL without credentials or a SAS query; put the SAS token in the credentials");
                }
            } catch (IllegalArgumentException invalid) {
                problems.add("Enter a valid account URL");
            }
        }
        return problems;
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        var endpoints = AzureEndpoints.of(config.endpoint());
        context.checkHost(URI.create(endpoints.blob()).getHost());
        context.checkHost(URI.create(endpoints.dfs()).getHost());
        var credential = AzureCredential.of(credentials);
        return ADLS_GEN2.equals(config.preset())
                ? new DataLakeConnector(config, endpoints, credential, context)
                : new BlobConnector(config, endpoints, credential, context);
    }
}
