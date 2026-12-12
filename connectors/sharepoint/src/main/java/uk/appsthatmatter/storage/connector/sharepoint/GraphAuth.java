package uk.appsthatmatter.storage.connector.sharepoint;

import com.azure.core.credential.TokenCredential;
import com.azure.core.credential.TokenRequestContext;
import com.azure.identity.AzureAuthorityHosts;
import com.azure.identity.ClientCertificateCredentialBuilder;
import com.azure.identity.ClientSecretCredentialBuilder;
import com.azure.identity.DefaultAzureCredentialBuilder;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.rest.CachedToken;
import uk.appsthatmatter.storage.connector.rest.RestClient;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Microsoft Graph credentials: app-only tokens from Microsoft Entra ID, or a token the host supplies. */
final class GraphAuth {
    private GraphAuth() {}

    static RestClient.Auth of(CredentialMaterial material, URI graph) throws StorageException {
        String scope = graph.getScheme() + "://" + graph.getHost() + "/.default";
        String authority = authorityHost(graph.getHost());
        return switch (material) {
            case CredentialMaterial.Secrets secrets when SharePointConnectorProvider.ACCESS_TOKEN.equals(secrets.kind()) ->
                    CachedToken.bearer(() -> secrets.require("accessToken"));
            case CredentialMaterial.Secrets secrets when SharePointConnectorProvider.CLIENT_SECRET.equals(secrets.kind()) ->
                    // The credential reads the secret when it fetches a token; reopen the connector to rotate it.
                    entra(new ClientSecretCredentialBuilder().authorityHost(authority)
                            .tenantId(secrets.require("tenantId")).clientId(secrets.require("clientId"))
                            .clientSecret(secrets.require("clientSecret")).build(), scope);
            case CredentialMaterial.Secrets secrets when SharePointConnectorProvider.CLIENT_CERTIFICATE.equals(secrets.kind()) ->
                    entra(new ClientCertificateCredentialBuilder().authorityHost(authority)
                            .tenantId(secrets.require("tenantId")).clientId(secrets.require("clientId"))
                            .pemCertificate(new ByteArrayInputStream(
                                    secrets.require("certificatePem").getBytes(StandardCharsets.UTF_8))).build(), scope);
            case CredentialMaterial.Identity identity when SharePointConnectorProvider.DEFAULT_CREDENTIAL.equals(identity.mode()) ->
                    entra(new DefaultAzureCredentialBuilder().authorityHost(authority).build(), scope);
            default -> throw new StorageException(Reason.INVALID_CONFIGURATION,
                    "SharePoint needs an app registration, an access token or the default Azure credential");
        };
    }

    /** The Entra ID authority that issues tokens for a Graph national cloud. */
    static String authorityHost(String graphHost) {
        String host = graphHost.toLowerCase(Locale.ROOT);
        if (host.endsWith("graph.microsoft.us")) return AzureAuthorityHosts.AZURE_GOVERNMENT;
        if (host.endsWith("chinacloudapi.cn")) return AzureAuthorityHosts.AZURE_CHINA;
        return AzureAuthorityHosts.AZURE_PUBLIC_CLOUD;
    }

    private static RestClient.Auth entra(TokenCredential credential, String scope) {
        return new CachedToken() {
            @Override
            protected Token fetch() throws StorageException {
                try {
                    var token = credential.getTokenSync(new TokenRequestContext().addScopes(scope));
                    return new Token(token.getToken(), token.getExpiresAt().toInstant());
                } catch (RuntimeException failure) {
                    throw new StorageException(Reason.CREDENTIALS,
                            "Microsoft Entra ID did not issue a token for these credentials");
                }
            }
        };
    }
}
