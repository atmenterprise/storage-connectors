package uk.appsthatmatter.storage.connector.ftp;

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

import java.io.IOException;
import java.net.URI;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * FTP servers. The preset decides the protection: {@code ftps} upgrades the connection with {@code AUTH TLS},
 * {@code ftps-implicit} uses TLS from the start, and {@code ftp} encrypts nothing, passwords included.
 * {@link ConnectionConfig#endpoint()} is the server, such as {@code ftps://files.example.com}, and
 * {@link ConnectionConfig#location()} an absolute path as the login sees it, such as {@code /archive/team-a}.
 *
 * <p>Settings: {@code max-connections}, {@code connection-wait}, {@code connect-timeout} and {@code request-timeout}.
 */
public final class FtpConnectorProvider implements ConnectorProvider {
    public static final String ID = "ftp";
    public static final String VERSION = ConnectorVersion.of(FtpConnectorProvider.class);
    public static final String FTPS = "ftps";
    public static final String FTPS_IMPLICIT = "ftps-implicit";
    public static final String FTP = "ftp";
    public static final String PASSWORD = "password";
    public static final String ANONYMOUS = "anonymous";
    public static final String CA_CERTIFICATE = "caCertificate";

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "FTP and FTPS", "network",
            List.of(Preset.of(FTPS, "FTPS (explicit TLS)", "network"),
                    Preset.of(FTPS_IMPLICIT, "FTPS (implicit TLS)", "network"),
                    Preset.of(FTP, "FTP (not encrypted)", "network")),
            new ConnectorCapabilities(StorageKind.REMOTE_FS, true, true, StubStrategy.NONE, false, false, false),
            ConfigSchema.of(ConfigField.string(CA_CERTIFICATE, "Trusted certificate (PEM)").withFormat("multiline")
                    .withMaxLength(65536)
                    .withDescription("FTPS only. The certificate authority that issued the server's certificate, or the "
                            + "certificate itself when it is self-signed. Leave empty for publicly trusted certificates.")),
            List.of(new CredentialKind(PASSWORD, "User name and password", ConfigSchema.of(
                    ConfigField.string("username", "User name").asRequired().withMaxLength(256),
                    ConfigField.string("password", "Password").asRequired().asSecret().withMaxLength(1024)))),
            List.of(ANONYMOUS));

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    private static FtpEndpoint.Security security(String preset) {
        return switch (preset == null ? FTPS : preset) {
            case FTPS_IMPLICIT -> FtpEndpoint.Security.IMPLICIT;
            case FTP -> FtpEndpoint.Security.NONE;
            default -> FtpEndpoint.Security.EXPLICIT;
        };
    }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        var security = security(config.preset());
        boolean encrypted = security != FtpEndpoint.Security.NONE;
        if (config.endpoint() == null || FtpEndpoint.parse(config.endpoint(), security) == null) {
            problems.add(encrypted
                    ? "Enter the FTPS server as ftps://host or ftps://host:port. If it offers no TLS, choose the FTP preset, "
                            + "which sends passwords and data unencrypted"
                    : "Enter the FTP server as ftp://host or ftp://host:port. Plain FTP sends passwords and data "
                            + "unencrypted; choose an FTPS preset if the server offers TLS");
        }
        try {
            if (!config.location().startsWith("/")) throw new IllegalArgumentException();
            FtpConnector.safe(StoragePaths.trimSlashes(config.location()));
        } catch (IllegalArgumentException invalid) {
            problems.add("Enter an absolute path on the FTP server, such as /archive/team-a");
        }
        if (config.options().get(CA_CERTIFICATE) instanceof String pem && !pem.isEmpty()) {
            if (!encrypted) problems.add("Plain FTP sends passwords and data unencrypted and uses no certificate; "
                    + "remove 'Trusted certificate (PEM)' or choose an FTPS preset");
            try {
                TlsTrust.parse(pem);
            } catch (CertificateException invalid) {
                problems.add("Enter 'Trusted certificate (PEM)' as text that starts with -----BEGIN CERTIFICATE-----");
            }
        }
        return problems;
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        var security = security(config.preset());
        URI uri = FtpEndpoint.parse(config.endpoint(), security);
        String host = FtpEndpoint.host(uri);
        context.checkHost(host);
        List<X509Certificate> authorities = List.of();
        if (config.string(CA_CERTIFICATE) != null) {
            try {
                authorities = TlsTrust.parse(config.string(CA_CERTIFICATE));
            } catch (CertificateException invalid) {
                throw new StorageException(Reason.INVALID_CONFIGURATION, "The trusted certificate cannot be read", invalid);
            }
        }
        var settings = context.settings();
        var endpoint = new FtpEndpoint(host, FtpEndpoint.port(uri, security), security, authorities,
                settings.duration("connect-timeout", Duration.ofSeconds(30)),
                settings.duration("request-timeout", Duration.ofMinutes(2)));
        return new FtpConnector(config, endpoint, credentials, context);
    }
}
