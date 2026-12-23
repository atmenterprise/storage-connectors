package uk.appsthatmatter.storage.connector.dropbox;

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

/** Dropbox credentials: a refresh token of the user's app, or an access token that the host obtains and renews. */
final class DropboxAuth {
    private DropboxAuth() {}

    static RestClient.Auth of(CredentialMaterial material, URI api, ConnectorContext context) throws StorageException {
        return switch (material) {
            case CredentialMaterial.Secrets secrets when DropboxConnectorProvider.ACCESS_TOKEN.equals(secrets.kind()) ->
                    CachedToken.bearer(() -> secrets.require("token"));
            case CredentialMaterial.Secrets secrets when DropboxConnectorProvider.REFRESH_TOKEN.equals(secrets.kind()) ->
                    refreshing(secrets, api, context);
            default -> throw new StorageException(Reason.INVALID_CONFIGURATION,
                    "Dropbox needs a refresh token with its app key, or an access token");
        };
    }

    /** The form fields of a token request, from the current secrets. Apps that use PKCE have no secret to send. */
    private static String form(CredentialMaterial.Secrets secrets) {
        String form = "grant_type=refresh_token&refresh_token=" + UrlPaths.encode(secrets.require("refreshToken"))
                + "&client_id=" + UrlPaths.encode(secrets.require("appKey"));
        String appSecret = secrets.current().get("appSecret");
        return appSecret == null || appSecret.isEmpty() ? form : form + "&client_secret=" + UrlPaths.encode(appSecret);
    }

    private static RestClient.Auth refreshing(CredentialMaterial.Secrets secrets, URI api, ConnectorContext context) {
        var tokens = new RestClient("Dropbox", RestClient.NO_AUTH, context, body -> Json.text(body, "error"));
        URI endpoint = URI.create(api + "/oauth2/token");
        return new CachedToken() {
            @Override
            protected Token fetch() throws IOException {
                var response = tokens.send("token", RestClient.Call.UNAUTHENTICATED, () -> HttpRequest.newBuilder(endpoint)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form(secrets))), HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() == 400 || response.statusCode() == 401) {
                    throw new StorageException(Reason.CREDENTIALS,
                            "Dropbox rejected the refresh token, app key or app secret", response.statusCode(), null);
                }
                tokens.requireSuccess(response);
                JsonNode body = Json.parse(response.body(), "Dropbox");
                String token = Json.text(body, "access_token");
                if (token == null) throw new StorageException(Reason.CREDENTIALS, "Dropbox did not issue a token");
                return new Token(token, Instant.now().plusSeconds(body.path("expires_in").asLong(14400)));
            }
        };
    }
}
