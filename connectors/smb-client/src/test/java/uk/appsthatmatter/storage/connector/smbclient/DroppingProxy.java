package uk.appsthatmatter.storage.connector.smbclient;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Forwards connections to the test server, records what clients send, and cuts connections on request. */
final class DroppingProxy implements AutoCloseable {
    private final URI target;
    private final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private final AtomicInteger connections = new AtomicInteger();
    private final AtomicInteger drops = new AtomicInteger();
    private final AtomicLong dropAfter = new AtomicLong(Long.MAX_VALUE);
    private volatile boolean stalled;
    private volatile boolean blocked;
    private volatile long delayOnce;
    private volatile long latency;
    private final ByteArrayOutputStream sent = new ByteArrayOutputStream();

    DroppingProxy(String endpoint) throws IOException {
        this.target = URI.create(endpoint);
        Thread.ofVirtual().start(() -> {
            while (!server.isClosed()) {
                try {
                    Socket client = server.accept();
                    Socket upstream = new Socket(target.getHost(), target.getPort() < 0 ? 445 : target.getPort());
                    sockets.addAll(List.of(client, upstream));
                    connections.incrementAndGet();
                    Thread.ofVirtual().start(() -> copy(client, upstream, true));
                    Thread.ofVirtual().start(() -> copy(upstream, client, false));
                } catch (IOException closed) {
                    // The next loop ends when the proxy is closed.
                }
            }
        });
    }

    String endpoint() { return "smb://127.0.0.1:" + server.getLocalPort(); }

    int connections() { return connections.get(); }

    int drops() { return drops.get(); }

    boolean sawText(String text) {
        synchronized (sent) {
            return sent.toString(StandardCharsets.ISO_8859_1).contains(text);
        }
    }

    /** Cuts the connection once, after clients have sent this many more bytes. */
    void dropAfterBytes(long bytes) { dropAfter.set(bytes); }

    /** Keeps connections open but passes on no more answers. */
    void stall() { stalled = true; }

    /** Takes no more data from clients, so that they block while sending. */
    void block() { blocked = true; }

    /** Holds the next answer back for this long, as a slow server would. */
    void delayOnce(long millis) { delayOnce = millis; }

    /** Holds every answer back for this long, as a distant server would. */
    void latency(long millis) { latency = millis; }

    void dropConnections() {
        for (Socket socket : sockets) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // Closed already.
            }
        }
        sockets.clear();
        drops.incrementAndGet();
    }

    private void copy(Socket from, Socket to, boolean fromClient) {
        byte[] buffer = new byte[65536];
        try (from; to) {
            for (int count; (count = from.getInputStream().read(buffer)) > 0; ) {
                if (fromClient) {
                    synchronized (sent) {
                        sent.write(buffer, 0, count);
                    }
                    if (dropAfter.get() != Long.MAX_VALUE && dropAfter.addAndGet(-count) <= 0) {
                        dropAfter.set(Long.MAX_VALUE);
                        dropConnections();
                        return;
                    }
                }
                if (!fromClient && stalled) continue;
                while (fromClient && blocked && !server.isClosed()) sleep(50);
                if (!fromClient && delayOnce > 0) {
                    long millis = delayOnce;
                    delayOnce = 0;
                    sleep(millis);
                }
                if (!fromClient && latency > 0) sleep(latency);
                to.getOutputStream().write(buffer, 0, count);
            }
        } catch (IOException closed) {
            // Either side ended the connection.
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
        dropConnections();
    }
}
