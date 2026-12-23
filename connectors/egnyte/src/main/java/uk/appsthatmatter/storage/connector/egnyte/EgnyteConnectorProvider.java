package uk.appsthatmatter.storage.connector.egnyte;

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
 * One folder of an Egnyte domain, through the Egnyte Public API. {@link ConnectionConfig#endpoint()} is the domain's
 * URL, such as {@code https://acme.egnyte.com}, and {@link ConnectionConfig#location()} an absolute folder path inside
 * {@code /Shared} or {@code /Private}, such as {@code /Shared/Archive}.
 *
 * <p>Settings: {@code chunk-size} is the size in bytes above which files are uploaded in chunks of that size (default
 * 104857600, at least 10485760); {@code max-retries}, {@code connect-timeout} and {@code request-timeout} tune
 * requests.
 */
public class EgnyteConnectorProvider implements ConnectorProvider {
    public static final String ID = "egnyte";
    public static final String VERSION = ConnectorVersion.of(EgnyteConnectorProvider.class);
    public static final String EGNYTE = "egnyte";
    public static final String ACCESS_TOKEN = "access-token";

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "Egnyte", "cloud",
            List.of(Preset.of(EGNYTE, "Egnyte", "cloud")),
            new ConnectorCapabilities(StorageKind.REMOTE_FS, true, true, StubStrategy.NONE, false, false, false),
            ConfigSchema.EMPTY,
            List.of(new CredentialKind(ACCESS_TOKEN, "Access token", ConfigSchema.of(
                    ConfigField.string("token", "Access token").asRequired().asSecret().withMaxLength(4096)
                            .withDescription("An OAuth access token of a user who can use the folder.")))),
            List.of());

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        if (config.endpoint() == null) {
            problems.add("Enter your Egnyte domain's URL, such as https://acme.egnyte.com");
        } else {
            String problem = HttpUrls.httpsProblem(config.endpoint(), "the Egnyte URL");
            if (problem != null) {
                problems.add(problem);
            } else if (!StoragePaths.trimSlashes(URI.create(config.endpoint()).getRawPath()).isEmpty()) {
                problems.add("Enter the Egnyte URL without a path, such as https://acme.egnyte.com");
            }
        }
        String location = config.location();
        // Egnyte does not accept files directly in /, /Shared or /Private.
        if (!isSafe(StoragePaths.trimSlashes(location)) || !location.matches("(?i)/(?:Shared|Private)/[^/]+(?s:/.*)?")) {
            problems.add("Enter a folder path inside /Shared or /Private, such as /Shared/Archive");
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
        if (!(credentials instanceof CredentialMaterial.Secrets secrets) || !ACCESS_TOKEN.equals(secrets.kind())) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "Egnyte needs an access token");
        }
        URI domain = HttpUrls.base(config.endpoint());
        context.checkHost(domain.getHost());
        return new EgnyteConnector(config, domain, new EgnyteClient(secrets, context), context);
    }
}
