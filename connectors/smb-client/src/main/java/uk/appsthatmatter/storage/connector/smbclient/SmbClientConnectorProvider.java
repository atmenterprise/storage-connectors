package uk.appsthatmatter.storage.connector.smbclient;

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

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * SMB 2 and 3 shares, spoken to directly rather than through a mount: use the {@code smb} connector for shares the
 * host has mounted. {@link ConnectionConfig#endpoint()} is the server, such as {@code smb://files.example.com}, and
 * {@link ConnectionConfig#location()} the share and an optional folder in it, such as {@code archive/team-a}.
 *
 * <p>Messages are always signed or encrypted. Encryption is used whenever the server supports it; the
 * {@code requireEncryption} option refuses servers that do not. Settings: {@code connect-timeout} and
 * {@code request-timeout}.
 */
public class SmbClientConnectorProvider implements ConnectorProvider {
    public static final String ID = "smb-client";
    public static final String VERSION = ConnectorVersion.of(SmbClientConnectorProvider.class);
    /** The credential kind: a user name and password, with an optional domain. */
    public static final String PASSWORD = "password";
    public static final String REQUIRE_ENCRYPTION = "requireEncryption";

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "SMB share (direct)", "network", List.of(Preset.of(ID, "SMB share (direct)", "network")),
            new ConnectorCapabilities(StorageKind.REMOTE_FS, true, true, StubStrategy.NONE, false, true, false),
            ConfigSchema.of(ConfigField.bool(REQUIRE_ENCRYPTION, "Require encryption").withDefault(false)
                    .withDescription("Refuse servers without SMB 3 encryption. It is used when available either way.")),
            List.of(new CredentialKind(PASSWORD, "User name and password", ConfigSchema.of(
                    ConfigField.string("username", "User name").asRequired().withMaxLength(256)
                            .withPattern("[^\\\\/\\p{Cntrl}]+")
                            .withDescription("Without the domain, or as user@domain."),
                    ConfigField.string("password", "Password").asRequired().asSecret().withMaxLength(1024),
                    ConfigField.string("domain", "Domain").withMaxLength(256).withPattern("[^\\\\/\\p{Cntrl}]+")
                            .withDescription("The Windows domain. Leave empty for accounts on the server itself.")))),
            List.of());

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        try {
            SmbTarget.of(config.endpoint(), config.location());
        } catch (SmbTarget.InvalidTargetException invalid) {
            problems.addAll(invalid.problems);
        }
        return problems;
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        if (!(credentials instanceof CredentialMaterial.Secrets secrets) || !PASSWORD.equals(secrets.kind())) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION, "Enter a user name and password");
        }
        SmbTarget target;
        try {
            target = SmbTarget.of(config.endpoint(), config.location());
        } catch (SmbTarget.InvalidTargetException invalid) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION, String.join("; ", invalid.problems));
        }
        context.checkHost(target.host());
        var links = new SmbLinks(target, secrets, config.bool(REQUIRE_ENCRYPTION, false), context);
        return new SmbClientConnector(target, config.access(), links, context);
    }
}
