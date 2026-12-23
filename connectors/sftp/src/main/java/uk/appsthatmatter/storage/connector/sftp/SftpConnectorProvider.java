package uk.appsthatmatter.storage.connector.sftp;

import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.StorageException;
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

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * A directory on an SFTP server. {@link ConnectionConfig#endpoint()} is the server, such as
 * {@code sftp://files.example.com:22}, and {@link ConnectionConfig#location()} an absolute path on it, such as
 * {@code /archive/team-a}.
 *
 * <p>The server's host key must be pinned with the {@code hostKey} option. A server that presents any other key is
 * refused before credentials are sent; there is no trust on first use. Settings: {@code connect-timeout} and
 * {@code request-timeout}.
 */
public class SftpConnectorProvider implements ConnectorProvider {
    public static final String ID = "sftp";
    public static final String VERSION = ConnectorVersion.of(SftpConnectorProvider.class);
    public static final String HOST_KEY = "hostKey";
    public static final String PASSWORD = "password";
    public static final String PRIVATE_KEY = "private-key";

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "SFTP", "key",
            List.of(Preset.of(ID, "SFTP server", "key")),
            new ConnectorCapabilities(StorageKind.REMOTE_FS, true, true, StubStrategy.SYMLINK, false, false, false),
            // Not marked required in the schema, which would reject the preset, whose defaults cannot hold a key.
            // validate() demands it.
            ConfigSchema.of(ConfigField.string(HOST_KEY, "Server host key").withFormat("multiline").withMaxLength(16384)
                    .withDescription("Required. The server's public host key, such as 'ssh-ed25519 AAAA...', as ssh-keyscan "
                            + "prints it. Compare it with the key the server's administrator gives you. One key per line; "
                            + "a server with any other key is refused.")),
            List.of(new CredentialKind(PASSWORD, "User name and password", ConfigSchema.of(
                            ConfigField.string("username", "User name").asRequired().withMaxLength(256),
                            ConfigField.string("password", "Password").asRequired().asSecret().withMaxLength(1024))),
                    new CredentialKind(PRIVATE_KEY, "User name and private key", ConfigSchema.of(
                            ConfigField.string("username", "User name").asRequired().withMaxLength(256),
                            ConfigField.string("privateKey", "Private key").asRequired().asSecret().withFormat("multiline")
                                    .withMaxLength(65536).withDescription(
                                            "The private key file, in OpenSSH or PEM format. OpenSSH format suits every key type."),
                            ConfigField.string("passphrase", "Key passphrase").asSecret().withMaxLength(1024)
                                    .withDescription("Only for an encrypted private key.")))),
            List.of());

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        String endpoint = Endpoint.problem(config.endpoint());
        if (endpoint != null) problems.add(endpoint);
        try {
            if (!config.location().startsWith("/")) throw new IllegalArgumentException();
            StoragePaths.requireSafe(StoragePaths.trimSlashes(config.location()));
        } catch (IllegalArgumentException invalid) {
            problems.add("Enter an absolute path on the server, such as /archive/team-a");
        }
        if (config.options().get(HOST_KEY) == null || config.options().get(HOST_KEY) instanceof String) {
            String hostKey = HostKeys.problem(config.string(HOST_KEY));
            if (hostKey != null) problems.add(hostKey);
        }
        return problems;
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context)
            throws IOException {
        if (!(credentials instanceof CredentialMaterial.Secrets secrets)) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION, "SFTP requires credentials");
        }
        // Checked again for hosts that skip validate(): there is never a connection without a pinned key.
        String problem = Endpoint.problem(config.endpoint());
        if (problem == null) problem = HostKeys.problem(config.string(HOST_KEY));
        if (problem != null) throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION, problem);
        Endpoint endpoint = Endpoint.parse(config.endpoint());
        context.checkHost(endpoint.host());
        return new SftpConnector(config, endpoint,
                new SshConnection(endpoint, HostKeys.parse(config.string(HOST_KEY)), secrets, context), context);
    }
}
