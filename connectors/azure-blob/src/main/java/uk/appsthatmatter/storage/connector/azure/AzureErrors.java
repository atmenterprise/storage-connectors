package uk.appsthatmatter.storage.connector.azure;

import com.azure.core.exception.ClientAuthenticationException;
import com.azure.core.exception.HttpResponseException;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialUnavailableException;

import java.io.IOException;

/** Translates SDK failures into {@link StorageException}s with messages that are safe to show. */
final class AzureErrors {
    static final String COMMUNICATION_FAILURE = "Could not communicate with Azure Storage";

    private AzureErrors() {}

    @FunctionalInterface
    interface Call<T> {
        T run() throws IOException;
    }

    static <T> T call(System.Logger log, String operation, Call<T> call) throws IOException {
        try {
            return call.run();
        } catch (StorageException failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw translate(log, operation, failure);
        }
    }

    static int status(Throwable failure) {
        return failure instanceof HttpResponseException http && http.getResponse() != null
                ? http.getResponse().getStatusCode() : -1;
    }

    static String errorCode(Throwable failure) {
        return failure instanceof HttpResponseException http && http.getResponse() != null
                ? http.getResponse().getHeaderValue("x-ms-error-code") : null;
    }

    static StorageException translate(System.Logger log, String operation, Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof StorageException storage) return storage;
            if (cause instanceof CredentialUnavailableException credentials) {
                return new StorageException(Reason.CREDENTIALS, credentials.getMessage(), credentials);
            }
            if (cause instanceof ClientAuthenticationException
                    || cause instanceof com.azure.identity.CredentialUnavailableException) {
                return new StorageException(Reason.CREDENTIALS, "Azure credentials were rejected or are unavailable");
            }
            if (cause.getCause() == cause) break;
        }
        int status = status(failure);
        if (status > 0) {
            String code = errorCode(failure);
            Reason reason = switch (status) {
                case 404 -> Reason.NOT_FOUND;
                case 401 -> Reason.CREDENTIALS;
                case 403 -> "AuthenticationFailed".equals(code) ? Reason.CREDENTIALS : Reason.ACCESS_DENIED;
                case 409 -> "BlobArchived".equals(code) ? Reason.COLD_STORAGE : Reason.CONFLICT;
                case 412 -> Reason.CONFLICT;
                default -> Reason.OTHER;
            };
            return new StorageException(reason, "Azure Storage request failed with HTTP " + status
                    + (code == null ? "" : " (" + code + ")"), status, null);
        }
        log.log(System.Logger.Level.WARNING, "{0} operation={1} cause={2}", COMMUNICATION_FAILURE, operation,
                describe(failure));
        return new StorageException(Reason.COMMUNICATION, COMMUNICATION_FAILURE);
    }

    static String describe(Throwable failure) {
        var chain = new StringBuilder();
        for (Throwable cause = failure; cause != null && chain.length() < 1024; cause = cause.getCause()) {
            if (!chain.isEmpty()) chain.append(" <- ");
            chain.append(cause.getClass().getSimpleName());
            if (cause.getMessage() != null) chain.append(": ").append(cause.getMessage().lines().findFirst().orElse(""));
            if (cause.getCause() == cause) break;
        }
        return chain.toString();
    }
}
