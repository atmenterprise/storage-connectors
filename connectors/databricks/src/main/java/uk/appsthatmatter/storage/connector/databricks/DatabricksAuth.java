package uk.appsthatmatter.storage.connector.databricks;

import com.fasterxml.jackson.databind.JsonNode;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.rest.CachedToken;
import uk.appsthatmatter.storage.connector.rest.Json;
import uk.appsthatmatter.storage.connector.rest.RestClient;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

/** Databricks credentials: a personal access token, or OAuth machine-to-machine tokens for a service principal. */
final class DatabricksAuth {
    private DatabricksAuth() {}

    static RestClient.Auth of(CredentialMaterial material, URI workspace, ConnectorContext context) throws StorageException {
        return switch (material) {
            case CredentialMaterial.Secrets secrets when DatabricksConnectorProvider.TOKEN.equals(secrets.kind()) ->
                    CachedToken.bearer(() -> secrets.require("token"));
            case CredentialMaterial.Secrets secrets when DatabricksConnectorProvider.OAUTH_M2M.equals(secrets.kind()) ->
                    servicePrincipal(secrets, workspace, context);
            default -> throw new StorageException(Reason.INVALID_CONFIGURATION,
                    "Databricks needs a personal access token or a service principal's OAuth secret");
        };
    }

    private static RestClient.Auth servicePrincipal(CredentialMaterial.Secrets secrets, URI workspace, ConnectorContext context) {
        var tokens = new RestClient("Databricks", RestClient.NO_AUTH, context, body -> Json.text(body, "error"));
        URI endpoint = URI.create(workspace + "/oidc/v1/token");
        return new CachedToken() {
            @Override
            protected Token fetch() throws IOException {
                String basic = Base64.getEncoder().encodeToString((secrets.require("clientId") + ":"
                        + secrets.require("clientSecret")).getBytes(StandardCharsets.UTF_8));
                var response = tokens.send("token", RestClient.Call.UNAUTHENTICATED, () -> HttpRequest.newBuilder(endpoint)
                        .header("Authorization", "Basic " + basic)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials&scope=all-apis")),
                        HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() == 400 || response.statusCode() == 401) {
                    throw new StorageException(Reason.CREDENTIALS, "Databricks rejected the service principal's credentials");
                }
                tokens.requireSuccess(response);
                JsonNode body = Json.parse(response.body(), "Databricks");
                String token = Json.text(body, "access_token");
                if (token == null) throw new StorageException(Reason.CREDENTIALS, "Databricks did not issue a token");
                return new Token(token, Instant.now().plusSeconds(body.path("expires_in").asLong(3600)));
            }
        };
    }
}
