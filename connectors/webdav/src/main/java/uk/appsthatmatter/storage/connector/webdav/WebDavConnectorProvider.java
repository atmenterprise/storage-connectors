package uk.appsthatmatter.storage.connector.webdav;

import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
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
 * WebDAV servers (RFC 4918), such as Apache {@code mod_dav} ({@code webdav} preset), Nextcloud ({@code nextcloud}) and
 * ownCloud ({@code owncloud}). {@link ConnectionConfig#endpoint()} is the WebDAV URL, such as
 * {@code https://cloud.example.com/remote.php/dav/files/alice}, and {@link ConnectionConfig#location()} a folder below
 * it, such as {@code /archive}, or {@code /} for all of it. The presets use the same protocol and differ only in name.
 *
 * <p>Passwords are only sent over {@code https}, or to this machine. Settings: {@code max-retries},
 * {@code connect-timeout} and {@code request-timeout} tune requests.
 */
public class WebDavConnectorProvider implements ConnectorProvider {
    public static final String ID = "webdav";
    public static final String VERSION = ConnectorVersion.of(WebDavConnectorProvider.class);
    public static final String WEBDAV = "webdav";
    public static final String NEXTCLOUD = "nextcloud";
    public static final String OWNCLOUD = "owncloud";
    public static final String BASIC = "basic";

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "WebDAV", "network",
            List.of(Preset.of(WEBDAV, "WebDAV", "network"), Preset.of(NEXTCLOUD, "Nextcloud", "cloud"),
                    Preset.of(OWNCLOUD, "ownCloud", "cloud")),
            new ConnectorCapabilities(StorageKind.REMOTE_FS, true, true, StubStrategy.NONE, false, false, false),
            ConfigSchema.EMPTY,
            List.of(new CredentialKind(BASIC, "User name and password", ConfigSchema.of(
                    ConfigField.string("username", "User name").asRequired().withMaxLength(256).withPattern("[^:]+")
                            .withDescription("User names cannot contain a colon."),
                    ConfigField.string("password", "Password").asRequired().asSecret().withMaxLength(1024)
                            .withDescription("For Nextcloud and ownCloud, an app password.")))),
            List.of());

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        if (config.endpoint() == null) {
            problems.add("Enter the WebDAV URL, such as " + (NEXTCLOUD.equals(config.preset()) || OWNCLOUD.equals(config.preset())
                    ? "https://cloud.example.com/remote.php/dav/files/<user name>" : "https://files.example.com/dav"));
        } else {
            String problem = HttpUrls.httpsProblem(config.endpoint(), "the WebDAV URL");
            if (problem == null && !isSafe(URI.create(config.endpoint()).getPath())) {
                problem = "Enter the WebDAV URL without . or .. segments";
            }
            if (problem != null) problems.add(problem);
        }
        if (!config.location().startsWith("/") || !isSafe(config.location())) {
            problems.add("Enter a folder below the WebDAV URL, such as /archive, or / for all of it");
        }
        return problems;
    }

    private static boolean isSafe(String path) {
        try {
            StoragePaths.requireSafe(StoragePaths.trimSlashes(path));
            return true;
        } catch (IllegalArgumentException unsafe) {
            return false;
        }
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        if (!(credentials instanceof CredentialMaterial.Secrets secrets) || !BASIC.equals(secrets.kind())) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "WebDAV needs a user name and password");
        }
        URI endpoint = HttpUrls.base(config.endpoint());
        context.checkHost(endpoint.getHost());
        return new WebDavConnector(config, endpoint, secrets, context);
    }
}
