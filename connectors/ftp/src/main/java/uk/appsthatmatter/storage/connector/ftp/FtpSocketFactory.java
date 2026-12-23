package uk.appsthatmatter.storage.connector.ftp;

import jdk.net.ExtendedSocketOptions;

import javax.net.SocketFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;

/**
 * Creates unconnected sockets with TCP keep-alives. The control connection is silent during a transfer, and firewalls
 * drop connections that are silent for minutes, long before the operating system's usual first keep-alive.
 */
final class FtpSocketFactory extends SocketFactory {
    private static final int KEEP_ALIVE_IDLE_SECONDS = 60;
    private static final int KEEP_ALIVE_INTERVAL_SECONDS = 30;

    private final int reportedPort;

    FtpSocketFactory() { this(0); }

    /**
     * @param reportedPort the port the sockets claim to be connected to, or 0 for the real one. A TLS socket layered on
     *                     one asks it for the port under which to look up the session to resume.
     */
    FtpSocketFactory(int reportedPort) { this.reportedPort = reportedPort; }

    @Override
    public Socket createSocket() throws IOException {
        var socket = reportedPort == 0 ? new Socket() : new PortSocket(reportedPort);
        try {
            socket.setKeepAlive(true);
            if (socket.supportedOptions().contains(ExtendedSocketOptions.TCP_KEEPIDLE)) {
                socket.setOption(ExtendedSocketOptions.TCP_KEEPIDLE, KEEP_ALIVE_IDLE_SECONDS);
            }
            if (socket.supportedOptions().contains(ExtendedSocketOptions.TCP_KEEPINTERVAL)) {
                socket.setOption(ExtendedSocketOptions.TCP_KEEPINTERVAL, KEEP_ALIVE_INTERVAL_SECONDS);
            }
            return socket;
        } catch (IOException | RuntimeException failure) {
            socket.close();
            throw failure;
        }
    }

    // Commons Net connects the sockets itself.

    @Override
    public Socket createSocket(String host, int port) { throw new UnsupportedOperationException(); }

    @Override
    public Socket createSocket(String host, int port, InetAddress local, int localPort) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Socket createSocket(InetAddress host, int port) { throw new UnsupportedOperationException(); }

    @Override
    public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) {
        throw new UnsupportedOperationException();
    }

    private static final class PortSocket extends Socket {
        private final int port;

        PortSocket(int port) { this.port = port; }

        @Override
        public int getPort() { return port; }
    }
}
