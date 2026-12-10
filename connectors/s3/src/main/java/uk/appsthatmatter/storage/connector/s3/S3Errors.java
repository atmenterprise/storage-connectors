package uk.appsthatmatter.storage.connector.s3;

import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.credential.CredentialUnavailableException;

import java.io.IOException;
import java.util.concurrent.CompletionException;

/**
 * Translates SDK failures into {@link StorageException}s with messages that are safe to show: no request IDs,
 * signed URLs or provider response bodies. The root cause of communication failures is logged, because it is
 * otherwise lost.
 */
final class S3Errors {
    static final String COMMUNICATION_FAILURE = "Could not communicate with the S3 endpoint";

    private S3Errors() {}

    @FunctionalInterface
    interface Call<T> {
        T run() throws IOException;
    }

    static <T> T call(System.Logger log, String operation, Call<T> call) throws IOException {
        try {
            return call.run();
        } catch (StorageException failure) {
            throw failure;
        } catch (CompletionException failure) {
            throw translate(log, operation, failure.getCause() == null ? failure : failure.getCause());
        } catch (SdkException | CredentialUnavailableException failure) {
            throw translate(log, operation, failure);
        }
    }

    static IOException translate(System.Logger log, String operation, Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof CredentialUnavailableException credentials) {
                return new StorageException(Reason.CREDENTIALS, credentials.getMessage(), credentials);
            }
            if (cause instanceof StorageException storage) return storage;
            if (cause.getCause() == cause) break;
        }
        if (failure instanceof S3Exception s3) {
            String code = s3.awsErrorDetails() == null ? null : s3.awsErrorDetails().errorCode();
            Reason reason = switch (s3.statusCode()) {
                case 404 -> Reason.NOT_FOUND;
                case 401 -> Reason.CREDENTIALS;
                case 403 -> "InvalidObjectState".equals(code) ? Reason.COLD_STORAGE : Reason.ACCESS_DENIED;
                case 409 -> Reason.CONFLICT;
                default -> Reason.OTHER;
            };
            if ("InvalidObjectState".equals(code)) reason = Reason.COLD_STORAGE;
            // No cause: SDK exceptions carry request details that do not belong in host logs or responses.
            return new StorageException(reason, "S3 request failed with HTTP " + s3.statusCode()
                    + (code == null ? "" : " (" + code + ")"), s3.statusCode(), null);
        }
        if (failure instanceof SdkClientException || failure instanceof IOException) {
            log.log(System.Logger.Level.WARNING, "{0} operation={1} cause={2}", COMMUNICATION_FAILURE, operation,
                    describe(failure));
            return new StorageException(Reason.COMMUNICATION, COMMUNICATION_FAILURE);
        }
        log.log(System.Logger.Level.WARNING, "S3 {0} failed: {1}", operation, describe(failure));
        return new StorageException(Reason.OTHER, "S3 request failed");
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
