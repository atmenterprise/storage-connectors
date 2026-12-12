package uk.appsthatmatter.storage.connector.hdfs;

import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.rest.RestClient;
import uk.appsthatmatter.storage.connector.rest.UrlPaths;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * How requests to the NameNode or gateway authenticate: by header (Kerberos, basic) and by query parameter (simple
 * authentication's {@code user.name}, delegation tokens). The NameNode puts what the DataNodes need into its
 * redirects, so DataNode requests carry neither.
 */
final class HdfsAuth implements AutoCloseable {
    @FunctionalInterface
    interface Query {
        /** Parameters to append, each starting with {@code &}; empty for none. */
        String parameters() throws IOException;
    }

    final RestClient.Auth headers;
    final Query query;
    private final AutoCloseable resources;

    private HdfsAuth(RestClient.Auth headers, Query query, AutoCloseable resources) {
        this.headers = headers;
        this.query = query;
        this.resources = resources;
    }

    static HdfsAuth of(CredentialMaterial material, URI endpoint, ConnectorContext context) throws IOException {
        return switch (material) {
            case CredentialMaterial.Secrets secrets when HdfsConnectorProvider.SIMPLE.equals(secrets.kind()) ->
                    new HdfsAuth(RestClient.NO_AUTH, () -> "&user.name=" + UrlPaths.encode(secrets.require("userName")), null);
            case CredentialMaterial.Secrets secrets when HdfsConnectorProvider.DELEGATION_TOKEN.equals(secrets.kind()) ->
                    new HdfsAuth(RestClient.NO_AUTH, () -> "&delegation=" + UrlPaths.encode(secrets.require("token")), null);
            case CredentialMaterial.Secrets secrets when HdfsConnectorProvider.BASIC.equals(secrets.kind()) ->
                    new HdfsAuth(request -> request.setHeader("Authorization", "Basic " + Base64.getEncoder().encodeToString(
                            (secrets.require("username") + ":" + secrets.require("password")).getBytes(StandardCharsets.UTF_8))),
                            () -> "", null);
            case CredentialMaterial.Secrets secrets when HdfsConnectorProvider.KERBEROS_KEYTAB.equals(secrets.kind()) -> {
                byte[] keytab;
                try {
                    keytab = Base64.getMimeDecoder().decode(secrets.require("keytab"));
                } catch (IllegalArgumentException invalid) {
                    throw new StorageException(Reason.CREDENTIALS, "The keytab must be base64-encoded");
                }
                var spnego = Spnego.withKeytab(secrets.require("principal"), keytab, endpoint.getHost(), context);
                yield new HdfsAuth(spnego, () -> "", spnego);
            }
            case CredentialMaterial.Identity identity when HdfsConnectorProvider.TICKET_CACHE.equals(identity.mode()) -> {
                var spnego = Spnego.withTicketCache(endpoint.getHost(), context);
                yield new HdfsAuth(spnego, () -> "", spnego);
            }
            default -> throw new StorageException(Reason.INVALID_CONFIGURATION,
                    "HDFS needs a user name, a Kerberos keytab or ticket cache, a delegation token or a password");
        };
    }

    @Override
    public void close() throws Exception {
        if (resources != null) resources.close();
    }
}
