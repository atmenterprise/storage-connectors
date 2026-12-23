package uk.appsthatmatter.storage.connector.ftp;

import org.apache.commons.net.ftp.FTPConnectionClosedException;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialUnavailableException;

import javax.net.ssl.SSLException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.cert.CertificateException;

/**
 * Turns replies and library exceptions into {@link StorageException}s. Neither the server's text nor Commons Net's
 * exceptions, which quote it, are passed on; only the reply code is.
 */
final class FtpFailures {
    private FtpFailures() {}

    /** A failure for a negative reply to {@code action}, such as "store the file". */
    static StorageException refused(int code, String action) {
        String prefix = "The FTP server refused to " + action + " (reply " + code + ")";
        return switch (code) {
            case 331, 332, 530 -> failure(Reason.CREDENTIALS, prefix + "; check the user name and password", code);
            case 421, 425, 426 -> failure(Reason.COMMUNICATION, prefix + "; the connection failed or the server is busy", code);
            case 450 -> failure(Reason.CONFLICT, prefix + "; the file is in use or unavailable", code);
            case 452, 552 -> failure(Reason.OTHER, prefix + "; the server is out of space or over its quota", code);
            case 500, 501, 502, 503, 504 -> failure(Reason.UNSUPPORTED, prefix + "; it does not support the command", code);
            case 521, 522 -> failure(Reason.COMMUNICATION, prefix + "; it did not accept the encrypted data connection", code);
            case 532, 550, 553 -> failure(Reason.ACCESS_DENIED, prefix + "; check the permissions and the name", code);
            default -> failure(Reason.OTHER, prefix, code);
        };
    }

    private static StorageException failure(Reason reason, String message, int code) {
        return new StorageException(reason, message, code, null);
    }

    static StorageException translate(Exception failure) {
        return switch (failure) {
            case StorageException known -> known;
            case CredentialUnavailableException unavailable ->
                    new StorageException(Reason.CREDENTIALS, unavailable.getMessage(), unavailable);
            case SSLException tls when causedByCertificate(tls) -> new StorageException(Reason.INVALID_CONFIGURATION,
                    "The FTP server's certificate is not trusted or does not match its host name; check the host name "
                            + "or enter the certificate authority that issued it", tls);
            case SSLException tls -> new StorageException(Reason.COMMUNICATION,
                    "The encrypted connection to the FTP server failed", tls);
            case UnknownHostException unknown ->
                    new StorageException(Reason.COMMUNICATION, "The FTP server's host name was not found", unknown);
            case SocketTimeoutException timeout ->
                    new StorageException(Reason.COMMUNICATION, "The FTP server did not answer in time", timeout);
            case FTPConnectionClosedException closed -> new StorageException(Reason.COMMUNICATION,
                    "The FTP server closed the connection; it may allow fewer connections than are in use");
            case java.net.SocketException socket ->
                    new StorageException(Reason.COMMUNICATION, "The connection to the FTP server failed", socket);
            // Includes replies Commons Net cannot parse, which it reports with their text.
            default -> new StorageException(Reason.COMMUNICATION, "The FTP server closed the connection or sent an unexpected reply");
        };
    }

    private static boolean causedByCertificate(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof CertificateException) return true;
        }
        return false;
    }
}
