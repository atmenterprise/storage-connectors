package uk.appsthatmatter.storage.connector.sftp;

import org.apache.sshd.common.SshException;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialUnavailableException;

import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;

/**
 * Translates MINA SSHD exceptions. They are never attached as causes, because hosts cannot load their classes and
 * their messages hold paths and server text; the log gets a short description of connection failures instead.
 */
final class SftpErrors {
    static final String COMMUNICATION_FAILURE = "Could not communicate with the SFTP server";

    private SftpErrors() {}

    static StorageException translate(System.Logger log, String operation, Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof StorageException storage) return storage;
            if (cause instanceof CredentialUnavailableException credentials) {
                return new StorageException(Reason.CREDENTIALS, credentials.getMessage(), credentials);
            }
            if (cause instanceof SftpException sftp) return status(sftp.getStatus());
            // A socket timeout is an InterruptedIOException too, but nothing interrupted the thread.
            if (cause instanceof InterruptedException
                    || cause instanceof InterruptedIOException && !(cause instanceof SocketTimeoutException)) {
                Thread.currentThread().interrupt();
                return new StorageException(Reason.COMMUNICATION, "The SFTP request was interrupted");
            }
        }
        log.log(System.Logger.Level.WARNING, "{0} operation={1} cause={2}", COMMUNICATION_FAILURE, operation,
                describe(failure));
        return new StorageException(Reason.COMMUNICATION, COMMUNICATION_FAILURE);
    }

    private static StorageException status(int status) {
        return switch (status) {
            case SftpConstants.SSH_FX_NO_SUCH_FILE, SftpConstants.SSH_FX_NO_SUCH_PATH ->
                    failure(Reason.NOT_FOUND, "File not found", status);
            case SftpConstants.SSH_FX_PERMISSION_DENIED, SftpConstants.SSH_FX_WRITE_PROTECT ->
                    failure(Reason.ACCESS_DENIED, "The SFTP server denied access", status);
            case SftpConstants.SSH_FX_OP_UNSUPPORTED ->
                    failure(Reason.UNSUPPORTED, "The SFTP server does not support this operation", status);
            case SftpConstants.SSH_FX_NO_CONNECTION, SftpConstants.SSH_FX_CONNECTION_LOST ->
                    failure(Reason.COMMUNICATION, COMMUNICATION_FAILURE, status);
            case SftpConstants.SSH_FX_FILE_ALREADY_EXISTS, SftpConstants.SSH_FX_LOCK_CONFLICT,
                 SftpConstants.SSH_FX_NOT_A_DIRECTORY, SftpConstants.SSH_FX_FILE_IS_A_DIRECTORY ->
                    failure(Reason.CONFLICT, "Something else is in the way on the SFTP server", status);
            case SftpConstants.SSH_FX_NO_SPACE_ON_FILESYSTEM, SftpConstants.SSH_FX_QUOTA_EXCEEDED ->
                    failure(Reason.OTHER, "The SFTP server is out of space", status);
            default -> failure(Reason.OTHER, "The SFTP request failed (" + SftpConstants.getStatusName(status) + ")", status);
        };
    }

    private static StorageException failure(Reason reason, String message, int status) {
        return new StorageException(reason, message, status, null);
    }

    static String describe(Throwable failure) {
        var chain = new StringBuilder();
        for (Throwable cause = failure; cause != null && chain.length() < 1024; cause = cause.getCause()) {
            if (!chain.isEmpty()) chain.append(" <- ");
            chain.append(cause.getClass().getSimpleName());
            // Not the message, which may hold text from the server.
            if (cause instanceof SshException ssh && ssh.getDisconnectCode() > 0) {
                chain.append('(').append(ssh.getDisconnectCode()).append(')');
            }
        }
        return chain.toString();
    }
}
