package uk.appsthatmatter.storage.connector.hdfs;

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
 * Apache Hadoop HDFS through its REST API: WebHDFS on the NameNode ({@code webhdfs} preset, such as
 * {@code http://namenode:9870}), an HttpFS gateway ({@code httpfs}, such as {@code http://gateway:14000}) or Apache
 * Knox ({@code knox}, such as {@code https://knox:8443/gateway/default}). HPE Ezmeral Data Fabric, formerly MapR, is
 * reached through its HttpFS service ({@code ezmeral}). {@link ConnectionConfig#endpoint()} is that URL and
 * {@link ConnectionConfig#location()} an absolute HDFS path, such as {@code /archive/team-a}.
 *
 * <p>Kerberos uses SPNEGO with the host JVM's Kerberos configuration ({@code /etc/krb5.conf} or
 * {@code java.security.krb5.conf}). Settings: {@code max-retries}, {@code connect-timeout} and
 * {@code request-timeout} tune requests.
 */
public class HdfsConnectorProvider implements ConnectorProvider {
    public static final String ID = "hdfs";
    public static final String VERSION = ConnectorVersion.of(HdfsConnectorProvider.class);
    public static final String WEBHDFS = "webhdfs";
    public static final String HTTPFS = "httpfs";
    public static final String KNOX = "knox";
    public static final String EZMERAL = "ezmeral";
    public static final String SIMPLE = "simple";
    public static final String KERBEROS_KEYTAB = "kerberos-keytab";
    public static final String DELEGATION_TOKEN = "delegation-token";
    public static final String BASIC = "basic";
    public static final String TICKET_CACHE = "kerberos-ticket-cache";

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor(ID, VERSION, ConnectorApi.VERSION,
            "HDFS", "server",
            List.of(Preset.of(WEBHDFS, "WebHDFS (NameNode)", "server"), Preset.of(HTTPFS, "HttpFS gateway", "network"),
                    Preset.of(KNOX, "Apache Knox", "shield"),
                    Preset.of(EZMERAL, "HPE Ezmeral Data Fabric (HttpFS)", "server")),
            new ConnectorCapabilities(StorageKind.REMOTE_FS, true, true, StubStrategy.NONE, false, false, false),
            ConfigSchema.EMPTY,
            List.of(new CredentialKind(SIMPLE, "User name (simple authentication)", ConfigSchema.of(
                            ConfigField.string("userName", "User name").asRequired().withPattern("[A-Za-z0-9._@-]{1,256}")
                                    .withDescription("Clusters without Kerberos trust this name as given."))),
                    new CredentialKind(KERBEROS_KEYTAB, "Kerberos keytab", ConfigSchema.of(
                            ConfigField.string("principal", "Principal").asRequired().withMaxLength(512)
                                    .withPattern("[^\\s@]+(?:@[^\\s@]+)?"),
                            ConfigField.string("keytab", "Keytab (base64)").asRequired().asSecret().withFormat("multiline")
                                    .withMaxLength(65536).withDescription("The keytab file, base64-encoded."))),
                    new CredentialKind(DELEGATION_TOKEN, "Delegation token", ConfigSchema.of(
                            ConfigField.string("token", "Delegation token").asRequired().asSecret().withMaxLength(8192)
                                    .withDescription("An HDFS delegation token in URL-safe string form, renewed by the host."))),
                    new CredentialKind(BASIC, "User name and password (Knox, Ezmeral)", ConfigSchema.of(
                            ConfigField.string("username", "User name").asRequired().withMaxLength(256),
                            ConfigField.string("password", "Password").asRequired().asSecret().withMaxLength(1024)))),
            List.of(TICKET_CACHE));

    @Override
    public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public List<String> validate(ConnectionConfig config, CredentialMaterial credentials) {
        var problems = new ArrayList<>(ConnectorProvider.super.validate(config, credentials));
        if (config.endpoint() == null) {
            problems.add("Enter the WebHDFS, HttpFS or Knox URL, such as http://namenode:9870");
        } else {
            String problem = HttpUrls.problem(config.endpoint(), true, "the WebHDFS URL");
            if (problem != null) problems.add(problem);
            if (problem == null && credentials instanceof CredentialMaterial.Secrets secrets && BASIC.equals(secrets.kind())
                    && URI.create(config.endpoint()).getScheme().equalsIgnoreCase("http")
                    && !HttpUrls.isLoopback(URI.create(config.endpoint()).getHost())) {
                problems.add("Passwords are only sent over https");
            }
        }
        try {
            if (!config.location().startsWith("/")) throw new IllegalArgumentException();
            StoragePaths.requireSafe(StoragePaths.trimSlashes(config.location()));
        } catch (IllegalArgumentException invalid) {
            problems.add("Enter an absolute HDFS path, such as /archive/team-a");
        }
        return problems;
    }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) throws IOException {
        URI endpoint = HttpUrls.base(config.endpoint());
        context.checkHost(endpoint.getHost());
        return new WebHdfsConnector(config, endpoint, HdfsAuth.of(credentials, endpoint, context), context);
    }
}
