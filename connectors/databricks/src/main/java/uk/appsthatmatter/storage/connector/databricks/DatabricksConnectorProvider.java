package uk.appsthatmatter.storage.connector.databricks;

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
 * Databricks: Unity Catalog volumes ({@code volume} preset, through the Files API) and DBFS ({@code dbfs} preset,
 * through the DBFS API). {@link ConnectionConfig#endpoint()} is the workspace URL, such as
 * {@code https://adb-123.4.azuredatabricks.net}. {@link ConnectionConfig#location()} is an absolute path: a volume
 * such as {@code /Volumes/main/archive/files}, optionally with a folder inside it, or a DBFS folder such as
 * {@code /mnt/archive}.
 *
 * <p>Settings: {@code max-retries}, {@code connect-timeout} and {@code request-timeout} tune requests.
 */
public class DatabricksConnectorProvider implements ConnectorProvider {
    public static final String ID = "databricks";
    public static final String VERSION = ConnectorVersion.of(DatabricksConnectorProvider.class);
    public static final String VOLUME = "volume";
    public static final String DBFS = "dbfs";
    public static final String TOKEN = "personal-access-token";
    public static final String OAUTH_M2M = "oauth-m2m";

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "Databricks", "database",
            List.of(Preset.of(VOLUME, "Unity Catalog volume", "folder-tree"), Preset.of(DBFS, "DBFS", "hard-drive")),
            new ConnectorCapabilities(StorageKind.REMOTE_FS, true, true, StubStrategy.NONE, false, false, false),
            ConfigSchema.EMPTY,
            List.of(new CredentialKind(TOKEN, "Personal access token", ConfigSchema.of(
                            ConfigField.string("token", "Token").asRequired().asSecret().withMaxLength(4096))),
                    new CredentialKind(OAUTH_M2M, "Service principal (OAuth)", ConfigSchema.of(
                            ConfigField.string("clientId", "Client ID").asRequired().withMaxLength(256),
                            ConfigField.string("clientSecret", "OAuth secret").asRequired().asSecret().withMaxLength(1024)))),
            List.of());

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        if (config.endpoint() == null) {
            problems.add("Enter the workspace URL, such as https://adb-123.4.azuredatabricks.net");
        } else {
            String problem = HttpUrls.httpsProblem(config.endpoint(), "the workspace URL");
            if (problem != null) problems.add(problem);
        }
        String location = config.location();
        boolean safe = location.startsWith("/") && isSafe(StoragePaths.trimSlashes(location));
        if (DBFS.equals(config.preset())) {
            if (!safe || location.startsWith("/Volumes/") || location.equals("/Volumes")) {
                problems.add("Enter an absolute DBFS path, such as /mnt/archive");
            }
        } else if (!safe || !location.matches("/Volumes/[^/]+/[^/]+/[^/]+(?:/.*)?")) {
            problems.add("Enter a volume path, such as /Volumes/<catalog>/<schema>/<volume>");
        }
        return problems;
    }

    private static boolean isSafe(String path) {
        try {
            StoragePaths.requireSafe(path);
            return true;
        } catch (IllegalArgumentException unsafe) {
            return false;
        }
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        URI workspace = HttpUrls.base(config.endpoint());
        context.checkHost(workspace.getHost());
        var auth = DatabricksAuth.of(credentials, workspace, context);
        return DBFS.equals(config.preset()) ? new DbfsConnector(config, workspace, auth, context)
                : new VolumeConnector(config, workspace, auth, context);
    }
}
