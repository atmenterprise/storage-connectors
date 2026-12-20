package uk.appsthatmatter.storage.connector.api.credential;

import uk.appsthatmatter.storage.connector.api.StorageException;

/**
 * Thrown by a host's {@link CredentialMaterial.SecretSource} when it cannot supply credentials, for example
 * because a secret store is unreachable. Connectors let it propagate, or report it as
 * {@link StorageException.Reason#CREDENTIALS}, without replacing its message.
 */
public class CredentialUnavailableException extends RuntimeException {
    public CredentialUnavailableException(String message) {
        super(message);
    }

    public CredentialUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
