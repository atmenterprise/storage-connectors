package uk.appsthatmatter.storage.connector.ftp;

import org.apache.commons.net.ftp.FTPReply;
import org.apache.commons.net.ftp.FTPSClient;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.net.Socket;
import java.util.Collections;

/**
 * An FTPS client that verifies the server on the data connections too, and resumes the control connection's TLS
 * session on them. Commons Net does neither: it checks only the control connection's host name, and Java looks up
 * sessions by host and port, so data connections, which use other ports, never find the control connection's session.
 * Servers such as vsftpd and ProFTPD refuse those by default.
 *
 * <p>Each client needs its own {@link SSLContext}: servers expect the session of this control connection, not that of
 * another connection to the same server.
 */
final class SecureFtpClient extends FTPSClient {
    private static final int TICKET_TIMEOUT_MILLIS = 5_000;

    private final SSLContext tls;
    private final String host;
    private final int controlPort;
    private volatile Socket data;
    private SSLSocket encryptedData;
    private boolean spent;

    SecureFtpClient(boolean implicit, SSLContext tls, String host, int controlPort) {
        super(implicit, tls);
        this.tls = tls;
        this.host = host;
        this.controlPort = controlPort;
        setEndpointCheckingEnabled(true);
    }

    /** Asks for TLS before the user name is sent, and gives up when the server refuses. */
    @Override
    protected void execAUTH() throws IOException {
        if (!FTPReply.isPositiveCompletion(getReplyCode())) throw FtpFailures.refused(getReplyCode(), "open a connection");
        int reply = sendCommand("AUTH", "TLS");
        if (reply != FTPReply.SECURITY_DATA_EXCHANGE_COMPLETE) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "The FTP server does not offer explicit TLS (reply "
                    + reply + "); choose implicit FTPS if it uses that", reply, null);
        }
    }

    /** Encrypts the data connections. */
    void protectData() throws IOException {
        // Commons Net opens a plain socket, which _openDataConnection_ then wraps.
        setSocketFactory(new FtpSocketFactory(controlPort));
        if (!FTPReply.isPositiveCompletion(sendCommand("PBSZ", "0")) || !FTPReply.isPositiveCompletion(sendCommand("PROT", "P"))) {
            throw new StorageException(Reason.INVALID_CONFIGURATION, "The FTP server does not encrypt data connections (reply "
                    + getReplyCode() + ")", getReplyCode(), null);
        }
    }

    @Override
    protected Socket _openDataConnection_(String command, String argument) throws IOException {
        Socket plain = super._openDataConnection_(command, argument);
        if (plain == null) return null;
        data = plain;
        try {
            var socket = (SSLSocket) tls.getSocketFactory().createSocket(plain, host, controlPort, true);
            var parameters = socket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(parameters);
            socket.startHandshake();
            encryptedData = socket;
            return socket;
        } catch (IOException | RuntimeException failure) {
            plain.close();
            throw failure;
        }
    }

    /**
     * Ends the data of an upload. Java resumes a TLS 1.3 session only once: the next data connection needs the ticket
     * that the server sent on this one, and an upload would otherwise never read it.
     */
    void finishUpload() throws IOException {
        if (!"TLSv1.3".equals(encryptedData.getSession().getProtocol())) return;
        int before = sessions();
        encryptedData.shutdownOutput();
        encryptedData.setSoTimeout(TICKET_TIMEOUT_MILLIS);
        try {
            var input = encryptedData.getInputStream();
            byte[] unexpected = new byte[1024];
            while (input.read(unexpected) >= 0) { }
        } catch (IOException none) {
            // The server's reply says whether the upload worked.
        }
        spent = sessions() <= before;
    }

    private int sessions() { return Collections.list(tls.getClientSessionContext().getIds()).size(); }

    /**
     * Whether the last upload used a TLS 1.3 session and the server sent no ticket for another, as ProFTPD does. It
     * would refuse the data connections of this client once the tickets from logging in are used up.
     */
    boolean spent() { return spent; }

    /** Drops both connections at once: closing the TLS data socket first could wait for the server. */
    @Override
    public void disconnect() throws IOException {
        Socket open = data;
        if (open != null) open.close();
        super.disconnect();
    }
}
