package uk.appsthatmatter.storage.connector.smbclient;

import javax.net.SocketFactory;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The one socket of a connection, which can be closed at any time. smbj cannot do that itself: it holds a lock while it
 * sends, so a server that stops taking data would block closing too. Sending that takes longer than the request timeout
 * closes the socket, and so does the end of the server's answers: smbj would first try to sign off on the dead connection,
 * and requests sent meanwhile would wait for answers that nobody reads.
 */
final class SmbSocket extends SocketFactory implements AutoCloseable {
    private final int connectTimeout;
    private final long sendTimeoutNanos;
    private final Socket socket = new WatchedSocket();
    private final CountDownLatch closed = new CountDownLatch(1);
    private volatile Runnable whenClosed = () -> { };
    private volatile long sendingSince;
    private volatile boolean sending;

    SmbSocket(int connectTimeout, long sendTimeoutMillis) {
        this.connectTimeout = connectTimeout;
        this.sendTimeoutNanos = sendTimeoutMillis * 1_000_000;
    }

    /** Runs once after a connected socket closes, on another thread. Set it before connecting. */
    void whenClosed(Runnable action) { whenClosed = action; }

    boolean isOpen() { return socket.isConnected() && !socket.isClosed(); }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // There is nothing left to release.
        }
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        socket.connect(new InetSocketAddress(host, port), connectTimeout);
        Thread.ofVirtual().name("smb-client send timeout").start(this::watch);
        return socket;
    }

    private void watch() {
        long pause = Math.clamp(sendTimeoutNanos / 4_000_000, 10, 5_000);
        try {
            while (!closed.await(pause, TimeUnit.MILLISECONDS)) {
                long since = sendingSince;
                if (sending && System.nanoTime() - since > sendTimeoutNanos) close();
            }
        } catch (InterruptedException impossible) {
            close();
        }
        whenClosed.run();
    }

    private final class WatchedSocket extends Socket {
        WatchedSocket() { super(Proxy.NO_PROXY); }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } finally {
                closed.countDown();
            }
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return new FilterInputStream(super.getInputStream()) {
                @Override
                public int read() throws IOException {
                    byte[] single = new byte[1];
                    return read(single, 0, 1) < 0 ? -1 : single[0] & 0xFF;
                }

                @Override
                public int read(byte[] bytes, int offset, int length) throws IOException {
                    int count = -1;
                    try {
                        count = in.read(bytes, offset, length);
                        return count;
                    } finally {
                        if (count < 0) SmbSocket.this.close();
                    }
                }
            };
        }

        @Override
        public OutputStream getOutputStream() throws IOException {
            return new FilterOutputStream(super.getOutputStream()) {
                @Override
                public void write(int value) throws IOException { write(new byte[]{(byte) value}, 0, 1); }

                @Override
                public void write(byte[] bytes, int offset, int length) throws IOException {
                    sendingSince = System.nanoTime();
                    sending = true;
                    try {
                        out.write(bytes, offset, length);
                    } finally {
                        sending = false;
                    }
                }
            };
        }
    }

    // smbj uses only createSocket(host, port).

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Socket createSocket(InetAddress host, int port) { throw new UnsupportedOperationException(); }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) {
        throw new UnsupportedOperationException();
    }
}
