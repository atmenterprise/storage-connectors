package uk.appsthatmatter.storage.connector.gdrive;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.auth.oauth2.UserCredentials;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.rest.CachedToken;
import uk.appsthatmatter.storage.connector.rest.RestClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Google OAuth credentials for the Drive API. */
final class DriveAuth {
    static final List<String> SCOPES = List.of("https://www.googleapis.com/auth/drive");

    private DriveAuth() {}

    static RestClient.Auth of(CredentialMaterial material, String subject) throws StorageException {
        return switch (material) {
            case CredentialMaterial.Secrets secrets when GoogleDriveConnectorProvider.ACCESS_TOKEN.equals(secrets.kind()) ->
                    CachedToken.bearer(() -> secrets.require("accessToken"));
            case CredentialMaterial.Secrets secrets when GoogleDriveConnectorProvider.SERVICE_ACCOUNT.equals(secrets.kind()) -> {
                ServiceAccountCredentials account;
                try {
                    // Only "service_account" keys: GoogleCredentials.fromStream would also accept external account
                    // configurations, which can make the host read local files or call URLs.
                    account = ServiceAccountCredentials.fromStream(new ByteArrayInputStream(
                            secrets.require("json").getBytes(StandardCharsets.UTF_8)));
                } catch (IOException | RuntimeException invalid) {
                    throw new StorageException(Reason.CREDENTIALS, "The Google Drive credential must be a service account key in JSON");
                }
                GoogleCredentials scoped = account.createScoped(SCOPES);
                yield google(subject == null ? scoped : ((ServiceAccountCredentials) scoped).createDelegated(subject));
            }
            case CredentialMaterial.Secrets secrets when GoogleDriveConnectorProvider.OAUTH_CLIENT.equals(secrets.kind()) ->
                    google(UserCredentials.newBuilder().setClientId(secrets.require("clientId"))
                            .setClientSecret(secrets.require("clientSecret"))
                            .setRefreshToken(secrets.require("refreshToken")).build());
            case CredentialMaterial.Identity identity when GoogleDriveConnectorProvider.ADC.equals(identity.mode()) -> {
                try {
                    yield google(GoogleCredentials.getApplicationDefault().createScoped(SCOPES));
                } catch (IOException unavailable) {
                    throw new StorageException(Reason.CREDENTIALS, "Google application default credentials are not available");
                }
            }
            default -> throw new StorageException(Reason.INVALID_CONFIGURATION,
                    "Google Drive needs a service account key, an OAuth client, an access token or application default credentials");
        };
    }

    private static RestClient.Auth google(GoogleCredentials credentials) {
        return new CachedToken() {
            @Override
            protected Token fetch() throws StorageException {
                try {
                    credentials.refresh();
                    var token = credentials.getAccessToken();
                    return new Token(token.getTokenValue(),
                            token.getExpirationTime() == null ? null : token.getExpirationTime().toInstant());
                } catch (IOException | RuntimeException failure) {
                    throw new StorageException(Reason.CREDENTIALS, "Google rejected the credentials or could not refresh them");
                }
            }
        };
    }
}
