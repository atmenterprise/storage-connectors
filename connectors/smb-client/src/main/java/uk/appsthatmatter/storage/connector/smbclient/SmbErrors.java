package uk.appsthatmatter.storage.connector.smbclient;

import com.hierynomus.mserref.NtStatus;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.protocol.transport.TransportException;
import com.hierynomus.smbj.session.SMB2GuestSigningRequiredException;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialUnavailableException;

import java.util.concurrent.TimeoutException;

/**
 * Translates smbj failures. The original exceptions are not attached, because hosts cannot load their classes and
 * their messages name servers, users and paths.
 */
final class SmbErrors {
    static final String COMMUNICATION_FAILURE = "The connection to the SMB server failed";

    // NTSTATUS values ([MS-ERREF] 2.3.1), including some that smbj's NtStatus does not have.
    private static final int STOPPED_ON_SYMLINK = 0x8000002D;
    private static final int NO_SUCH_FILE = 0xC000000F;
    private static final int NAME_NOT_FOUND = 0xC0000034;
    private static final int PATH_NOT_FOUND = 0xC000003A;
    private static final int DELETE_PENDING = 0xC0000056;
    private static final int FILE_DELETED = 0xC0000123;
    private static final int NOT_A_DIRECTORY = 0xC0000103;
    private static final int NETWORK_NAME_DELETED = 0xC00000C9;
    private static final int USER_SESSION_DELETED = 0xC0000203;
    private static final int NETWORK_SESSION_EXPIRED = 0xC000035C;

    private SmbErrors() {}

    /** Whether the server said that nothing exists at the path, or that it is being deleted. */
    static boolean isMissing(StorageException failure) {
        return switch (failure.providerStatus()) {
            case NO_SUCH_FILE, NAME_NOT_FOUND, PATH_NOT_FOUND, DELETE_PENDING, FILE_DELETED -> true;
            default -> false;
        };
    }

    static boolean isMissingParent(StorageException failure) { return failure.providerStatus() == PATH_NOT_FOUND; }

    static boolean isNotADirectory(StorageException failure) { return failure.providerStatus() == NOT_A_DIRECTORY; }

    /**
     * Whether the connection is of no more use: the server ended the session, or requests no longer get through. smbj
     * may still call such a connection connected for a moment.
     */
    static boolean isConnectionLost(Throwable failure) {
        var answer = find(failure, SMBApiException.class);
        if (answer == null) {
            // An interrupted thread also fails with a transport exception, but others may go on using the connection.
            return find(failure, TransportException.class) != null && find(failure, InterruptedException.class) == null;
        }
        return switch ((int) answer.getStatusCode()) {
            case NETWORK_NAME_DELETED, USER_SESSION_DELETED, NETWORK_SESSION_EXPIRED -> true;
            default -> false;
        };
    }

    static boolean isTimeout(Throwable failure) { return find(failure, TimeoutException.class) != null; }

    static StorageException translate(System.Logger log, String operation, Throwable failure) {
        var known = find(failure, StorageException.class);
        if (known != null) return known;
        var credentials = find(failure, CredentialUnavailableException.class);
        if (credentials != null) return new StorageException(Reason.CREDENTIALS, credentials.getMessage(), credentials);
        if (find(failure, SMB2GuestSigningRequiredException.class) != null) return guest();
        var answer = find(failure, SMBApiException.class);
        if (answer != null) return of((int) answer.getStatusCode());
        log.log(System.Logger.Level.WARNING, "{0} operation={1} cause={2}", COMMUNICATION_FAILURE, operation,
                describe(failure));
        return new StorageException(Reason.COMMUNICATION, COMMUNICATION_FAILURE);
    }

    static StorageException guest() {
        return new StorageException(Reason.CREDENTIALS,
                "The SMB server did not recognise the user and offered guest access, which is not used");
    }

    static StorageException of(int status) {
        return switch (status) {
            case NO_SUCH_FILE, NAME_NOT_FOUND, PATH_NOT_FOUND, DELETE_PENDING, FILE_DELETED,
                    0xC0000225 /* NOT_FOUND */ -> failure(Reason.NOT_FOUND, "File not found", status);
            case 0xC00000CC /* BAD_NETWORK_NAME */, 0xC00000BE /* BAD_NETWORK_PATH */ ->
                    failure(Reason.INVALID_CONFIGURATION, "The SMB server has no share with this name", status);
            case 0xC000006D /* LOGON_FAILURE */, 0xC000006A /* WRONG_PASSWORD */, 0xC0000064 /* NO_SUCH_USER */ ->
                    failure(Reason.CREDENTIALS, "The SMB server refused the user name or password", status);
            case 0xC0000071 /* PASSWORD_EXPIRED */, 0xC0000224 /* PASSWORD_MUST_CHANGE */ ->
                    failure(Reason.CREDENTIALS, "The SMB user's password has expired; change it", status);
            case 0xC0000072 /* ACCOUNT_DISABLED */, 0xC0000234 /* ACCOUNT_LOCKED_OUT */, 0xC0000193 /* ACCOUNT_EXPIRED */,
                    0xC000006E /* ACCOUNT_RESTRICTION */, 0xC000006F /* INVALID_LOGON_HOURS */,
                    0xC0000070 /* INVALID_WORKSTATION */, 0xC000015B /* LOGON_TYPE_NOT_GRANTED */ ->
                    failure(Reason.CREDENTIALS,
                            "The SMB account may not sign in: it is disabled, locked, expired or restricted", status);
            case 0xC0000022 /* ACCESS_DENIED */, 0xC0000061 /* PRIVILEGE_NOT_HELD */, 0xC0000121 /* CANNOT_DELETE */,
                    0xC00000CA /* NETWORK_ACCESS_DENIED */, 0xC00000A2 /* MEDIA_WRITE_PROTECTED */ ->
                    failure(Reason.ACCESS_DENIED, "The SMB server denied access", status);
            case 0xC0000043 /* SHARING_VIOLATION */, 0xC0000054 /* FILE_LOCK_CONFLICT */, 0xC0000055 /* LOCK_NOT_GRANTED */,
                    0xC0000243 /* USER_MAPPED_FILE */ ->
                    failure(Reason.CONFLICT, "The file is in use by another program", status);
            case 0xC0000035 /* OBJECT_NAME_COLLISION */, 0xC00000BA /* FILE_IS_A_DIRECTORY */, NOT_A_DIRECTORY,
                    0xC0000101 /* DIRECTORY_NOT_EMPTY */ ->
                    failure(Reason.CONFLICT, "A file or folder with this name is in the way", status);
            case STOPPED_ON_SYMLINK, 0xC0000279 /* IO_REPARSE_TAG_NOT_HANDLED */ ->
                    failure(Reason.UNSUPPORTED, "The path goes through a link, which is not followed", status);
            case 0xC0000257 /* PATH_NOT_COVERED */, 0xC000026D /* DFS_UNAVAILABLE */ ->
                    failure(Reason.UNSUPPORTED,
                            "The path is on another server through DFS; connect to that server instead", status);
            case 0xC0000033 /* OBJECT_NAME_INVALID */, 0xC0000106 /* NAME_TOO_LONG */ ->
                    failure(Reason.UNSUPPORTED, "The SMB server does not allow this file name", status);
            case 0xC00000BB /* NOT_SUPPORTED */, 0xC0000002 /* NOT_IMPLEMENTED */ ->
                    failure(Reason.UNSUPPORTED, "The SMB server does not support this operation", status);
            case NETWORK_NAME_DELETED, USER_SESSION_DELETED, NETWORK_SESSION_EXPIRED, 0xC00000B5 /* IO_TIMEOUT */,
                    0xC000020C /* CONNECTION_DISCONNECTED */, 0xC000020D /* CONNECTION_RESET */,
                    0xC000023D /* HOST_UNREACHABLE */, 0xC00000D0 /* REQUEST_NOT_ACCEPTED */,
                    0xC0000205 /* INSUFF_SERVER_RESOURCES */, 0xC000026E /* VOLUME_DISMOUNTED */ ->
                    failure(Reason.COMMUNICATION, COMMUNICATION_FAILURE, status);
            case 0xC000005E /* NO_LOGON_SERVERS */ ->
                    failure(Reason.COMMUNICATION, "The SMB server could not reach a domain controller", status);
            case 0xC000007F /* DISK_FULL */, 0xC0000044 /* QUOTA_EXCEEDED */ ->
                    failure(Reason.OTHER, "The SMB share is full or over its quota", status);
            default -> failure(Reason.OTHER, "The SMB request failed", status);
        };
    }

    private static StorageException failure(Reason reason, String message, int status) {
        long code = Integer.toUnsignedLong(status);
        NtStatus known = NtStatus.valueOf(code);
        String name = known == NtStatus.STATUS_OTHER ? String.format("0x%08X", code) : known.name();
        return new StorageException(reason, message + " (" + name + ")", status, null);
    }

    static <T extends Throwable> T find(Throwable failure, Class<T> type) {
        int depth = 0;
        for (Throwable cause = failure; cause != null && depth < 32; cause = cause.getCause(), depth++) {
            if (type.isInstance(cause)) return type.cast(cause);
        }
        return null;
    }

    /** The exception types only, for logs: smbj's messages can hold paths and user names. */
    private static String describe(Throwable failure) {
        var chain = new StringBuilder();
        int depth = 0;
        for (Throwable cause = failure; cause != null && depth < 8; cause = cause.getCause(), depth++) {
            if (!chain.isEmpty()) chain.append(" <- ");
            chain.append(cause.getClass().getSimpleName());
        }
        return chain.toString();
    }
}
