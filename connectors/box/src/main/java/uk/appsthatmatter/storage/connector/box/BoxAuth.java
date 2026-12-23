package uk.appsthatmatter.storage.connector.box;

import com.fasterxml.jackson.databind.JsonNode;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.rest.CachedToken;
import uk.appsthatmatter.storage.connector.rest.Json;
import uk.appsthatmatter.storage.connector.rest.RestClient;
import uk.appsthatmatter.storage.connector.rest.UrlPaths;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;

/** Box credentials: an access token the host renews, or tokens from the client credentials grant. */
final class BoxAuth {
    static final String ENTERPRISE = "enterprise";
    static final String USER = "user";

    private BoxAuth() {}

    static RestClient.Auth of(CredentialMaterial material, URI api, ConnectorContext context) throws StorageException {
        return switch (material) {
            case CredentialMaterial.Secrets secrets when BoxConnectorProvider.ACCESS_TOKEN.equals(secrets.kind()) ->
                    CachedToken.bearer(() -> secrets.require("accessToken"));
            case CredentialMaterial.Secrets secrets when BoxConnectorProvider.CLIENT_CREDENTIALS.equals(secrets.kind()) ->
                    clientCredentials(secrets, api, context);
            default -> throw new StorageException(Reason.INVALID_CONFIGURATION,
                    "Box needs client credentials or an access token");
        };
    }

    private static RestClient.Auth clientCredentials(CredentialMaterial.Secrets secrets, URI api, ConnectorContext context) {
        var tokens = new RestClient("Box", RestClient.NO_AUTH, context, body -> Json.text(body, "error"));
        URI endpoint = URI.create(api + "/oauth2/token");
        return new CachedToken() {
            @Override
            protected Token fetch() throws IOException {
                // One snapshot, so a rotation cannot pair an old client ID with a new secret.
                var values = secrets.current();
                String subjectType = values.get("subjectType");
                String form = "grant_type=client_credentials"
                        + "&client_id=" + UrlPaths.encode(required(values.get("clientId"), "client ID"))
                        + "&client_secret=" + UrlPaths.encode(required(values.get("clientSecret"), "client secret"))
                        + "&box_subject_type=" + UrlPaths.encode(
                                subjectType == null || subjectType.isEmpty() ? ENTERPRISE : subjectType)
                        + "&box_subject_id=" + UrlPaths.encode(required(values.get("subjectId"), "enterprise or user ID"));
                var response = tokens.send("token", RestClient.Call.UNAUTHENTICATED, () -> HttpRequest.newBuilder(endpoint)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form)), HttpResponse.BodyHandlers.ofByteArray());
                int status = response.statusCode();
                if (status == 400 || status == 401 || status == 403) {
                    throw new StorageException(Reason.CREDENTIALS, "Box rejected the client credentials. Check the client ID,"
                            + " secret and subject, and that an administrator has authorized the app");
                }
                tokens.requireSuccess(response);
                JsonNode body = Json.parse(response.body(), "Box");
                String token = Json.text(body, "access_token");
                if (token == null) throw new StorageException(Reason.CREDENTIALS, "Box did not issue a token");
                return new Token(token, Instant.now().plusSeconds(body.path("expires_in").asLong(3600)));
            }
        };
    }

    private static String required(String value, String what) throws StorageException {
        if (value == null || value.isEmpty()) {
            throw new StorageException(Reason.CREDENTIALS, "The Box credentials are missing the " + what);
        }
        return value;
    }
}
