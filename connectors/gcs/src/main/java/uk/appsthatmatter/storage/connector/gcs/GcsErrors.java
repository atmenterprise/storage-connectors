package uk.appsthatmatter.storage.connector.gcs;

import com.google.cloud.BaseServiceException;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialUnavailableException;

import java.io.IOException;

/** Translates SDK failures into {@link StorageException}s with messages that are safe to show. */
final class GcsErrors {
    static final String COMMUNICATION_FAILURE = "Could not communicate with Google Cloud Storage";

    private GcsErrors() {}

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

    static StorageException translate(System.Logger log, String operation, Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof StorageException storage) return storage;
            if (cause instanceof CredentialUnavailableException credentials) {
                return new StorageException(Reason.CREDENTIALS, credentials.getMessage(), credentials);
            }
            // Token refresh failures surface from google-auth-library as GoogleAuthException subclasses.
            if (cause.getClass().getName().startsWith("com.google.auth.")) {
                return new StorageException(Reason.CREDENTIALS, "Google credentials were rejected or could not be refreshed");
            }
            if (cause.getCause() == cause) break;
        }
        if (failure instanceof BaseServiceException service && service.getCode() > 0) {
            int code = service.getCode();
            Reason reason = switch (code) {
                case 404 -> Reason.NOT_FOUND;
                case 401 -> Reason.CREDENTIALS;
                case 403 -> Reason.ACCESS_DENIED;
                case 409, 412 -> Reason.CONFLICT;
                default -> Reason.OTHER;
            };
            String detail = service.getReason() == null ? "" : " (" + service.getReason() + ")";
            return new StorageException(reason, "GCS request failed with HTTP " + code + detail, code, null);
        }
        if (failure instanceof IllegalArgumentException invalid && invalid.getMessage() != null
                && invalid.getMessage().toLowerCase(java.util.Locale.ROOT).contains("crc32c")) {
            return new StorageException(Reason.OTHER, "GCS reported a CRC32C mismatch for the upload");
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
