package uk.appsthatmatter.storage.connector.api;

import java.io.IOException;
import java.util.Objects;

/**
 * A storage failure the host can act on without knowing the provider SDK. Connectors translate SDK exceptions
 * into this type, because hosts load connectors in isolated class loaders and cannot catch SDK types.
 *
 * <p>Messages must be safe to show to users: no credentials, signed URLs or raw provider responses.
 */
public class StorageException extends IOException {
    public enum Reason {
        NOT_FOUND, ACCESS_DENIED, CREDENTIALS, COMMUNICATION, CONFLICT, INVALID_CONFIGURATION, UNSUPPORTED,
        /** The object is in an archive tier and must be restored before it can be read. */
        COLD_STORAGE,
        OTHER
    }

    private final Reason reason;
    private final int providerStatus;

    public StorageException(Reason reason, String message) {
        this(reason, message, -1, null);
    }

    public StorageException(Reason reason, String message, Throwable cause) {
        this(reason, message, -1, cause);
    }

    /**
     * @param providerStatus the provider's status code, for example an HTTP status, or {@code -1}
     */
    public StorageException(Reason reason, String message, int providerStatus, Throwable cause) {
        super(message, cause);
        this.reason = Objects.requireNonNull(reason, "reason");
        this.providerStatus = providerStatus;
    }

    public Reason reason() { return reason; }

    public int providerStatus() { return providerStatus; }
}
