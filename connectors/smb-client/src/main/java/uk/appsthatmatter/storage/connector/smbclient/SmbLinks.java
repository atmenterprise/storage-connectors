package uk.appsthatmatter.storage.connector.smbclient;

import com.hierynomus.mssmb2.messages.SMB2Echo;
import com.hierynomus.protocol.transport.TransportException;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.auth.NtlmAuthenticator;
import com.hierynomus.smbj.connection.Connection;
import com.hierynomus.smbj.event.SMBEventBus;
import com.hierynomus.smbj.paths.PathResolver;
import com.hierynomus.smbj.session.Session;
import com.hierynomus.smbj.share.DiskShare;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The signed-in connection to the share. All threads share one, since SMB carries many requests at once. It is opened
 * on first use and again after it drops, reading the credentials each time.
 */
final class SmbLinks implements AutoCloseable {
    /** How long the server may take to show that it is alive after a request timed out. */
    private static final long ECHO_TIMEOUT_MILLIS = 5_000;

    /** One signed-in connection and its share. */
    record Link(Connection connection, SmbSocket socket, DiskShare share) {
        // Not connection.isConnected(), which waits for a request that is being sent.
        boolean isConnected() { return socket.isOpen(); }
    }

    @FunctionalInterface
    interface Work<T> {
        T run(Link link) throws IOException;
    }

    private final SmbTarget target;
    private final CredentialMaterial.Secrets secrets;
    private final boolean requireEncryption;
    private final ConnectorContext context;
    private final SmbConfig config;
    private final int connectTimeout;
    private final long requestTimeout;
    private Link current;
    /** The attempt to connect that all threads wait for, and its socket. */
    private CompletableFuture<Link> opening;
    private SmbSocket openingSocket;
    private volatile boolean closed;

    SmbLinks(SmbTarget target, CredentialMaterial.Secrets secrets, boolean requireEncryption, ConnectorContext context) {
        this.target = target;
        this.secrets = secrets;
        this.requireEncryption = requireEncryption;
        this.context = context;
        this.connectTimeout = (int) millis("connect-timeout", Duration.ofSeconds(30));
        this.requestTimeout = millis("request-timeout", Duration.ofMinutes(1));
        this.config = SmbConfig.builder()
                .withTimeout(requestTimeout, TimeUnit.MILLISECONDS)
                .withAuthenticators(List.of(new NtlmAuthenticator.Factory()))
                .withSigningRequired(true)
                // Encrypts whenever the server can; servers that cannot are refused only with requireEncryption.
                .withEncryptData(true)
                // Referrals and links could lead to hosts that checkHost has not seen.
                .withDfsEnabled(false)
                // smbj answers listings from a cache when it holds a directory lease.
                .withDirectoryLeasingEnabled(false)
                .build();
    }

    private long millis(String setting, Duration fallback) {
        Duration value = context.settings().duration(setting, fallback);
        if (value.compareTo(Duration.ofMillis(1)) < 0 || value.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("Connector setting " + setting + " must be between 1ms and 24 days");
        }
        return value.toMillis();
    }

    /**
     * Runs {@code work}, and once more on a new connection when the old one turns out to have dropped. Work must
     * therefore be safe to repeat.
     */
    <T> T call(String operation, Work<T> work) throws IOException {
        for (boolean retried = false; ; retried = true) {
            Link link = link();
            try {
                return work.run(link);
            } catch (StorageException failure) {
                throw failure;
            } catch (IOException | RuntimeException failure) {
                boolean dropped = !link.isConnected();
                discardIfLost(link, failure);
                boolean repeat = !retried && !closed && !link.isConnected() && (dropped || !SmbErrors.isTimeout(failure))
                        && !Thread.currentThread().isInterrupted();
                if (!repeat) throw SmbErrors.translate(context.logger(), operation, failure);
            }
        }
    }

    /** Translates a failure of a request on {@code link}, and drops the connection if it can no longer be used. */
    StorageException failed(Link link, String operation, Exception failure) {
        discardIfLost(link, failure);
        return SmbErrors.translate(context.logger(), operation, failure);
    }

    /** Drops the connection after a failure that means it can no longer be used, so that the next request opens another. */
    void discardIfLost(Link link, Exception failure) {
        if (link.isConnected()) {
            if (!SmbErrors.isConnectionLost(failure)) return;
            // One slow request, such as reading an offline file, must not end the transfers of other threads.
            if (SmbErrors.isTimeout(failure) && answers(link)) return;
        }
        synchronized (this) {
            if (current == link) current = null;
        }
        disconnect(link.connection(), link.socket());
    }

    private static boolean answers(Link link) {
        try {
            var session = link.share().getTreeConnect().getSession();
            var echo = new SMB2Echo(link.connection().getNegotiatedProtocol().getDialect());
            echo.getHeader().setSessionId(session.getSessionId());
            session.send(echo).get(ECHO_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return true;
        } catch (IOException | RuntimeException | ExecutionException | TimeoutException silent) {
            return false;
        }
    }

    /** The current connection, or a new one. Threads that need one at the same time share the attempt and its outcome. */
    private Link link() throws StorageException {
        while (true) {
            CompletableFuture<Link> attempt;
            SmbSocket socket = null;
            synchronized (this) {
                if (closed) throw closedFailure();
                if (current != null && current.isConnected()) return current;
                if (opening == null) {
                    opening = new CompletableFuture<>();
                    openingSocket = socket = new SmbSocket(connectTimeout, requestTimeout);
                }
                attempt = opening;
            }
            if (socket != null) return open(attempt, socket);
            try {
                Link link = attempt.get();
                if (link != null) return link;
            } catch (ExecutionException failed) {
                var known = SmbErrors.find(failed, StorageException.class);
                if (known == null) throw SmbErrors.translate(context.logger(), "connect", failed);
                throw new StorageException(known.reason(), known.getMessage(), known.providerStatus(), null);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new StorageException(Reason.COMMUNICATION, "Interrupted while connecting to the SMB server");
            }
        }
    }

    private Link open(CompletableFuture<Link> attempt, SmbSocket socket) throws StorageException {
        Link link = null;
        StorageException failure = null;
        try {
            link = open(socket);
        } catch (StorageException refused) {
            failure = refused;
        } finally {
            synchronized (this) {
                opening = null;
                openingSocket = null;
                if (closed && link != null) {
                    disconnect(link.connection(), socket);
                    failure = closedFailure();
                    link = null;
                }
                current = link;
            }
            // Threads that were not interrupted themselves try again.
            if (link == null && failure != null && !Thread.currentThread().isInterrupted()) {
                attempt.completeExceptionally(failure);
            } else {
                attempt.complete(link);
            }
        }
        if (failure != null) throw failure;
        return link;
    }

    private static StorageException closedFailure() {
        return new StorageException(Reason.OTHER, "The connection is closed");
    }

    private Link open(SmbSocket socket) throws StorageException {
        var configured = SmbConfig.builder(config).withSocketFactory(socket).build();
        var bus = new SMBEventBus();
        var client = new SMBClient(configured, bus);
        // Not client.connect, which leaks the socket when the server refuses the negotiation.
        var connection = new Connection(configured, client, bus, client.getServerList());
        // Fails the requests that still wait for an answer, whoever closed the socket.
        socket.whenClosed(() -> connection.handleError(new TransportException("The connection was closed")));
        try {
            connection.connect(target.host(), target.port());
            if (requireEncryption && !connection.getConnectionContext().clientPrefersEncryption()) throw noEncryption();
            Session session = signIn(connection);
            if (session.isGuest() || session.isAnonymous()) throw SmbErrors.guest();
            if (requireEncryption && !session.shouldEncryptData()) throw noEncryption();
            if (!(session.connectShare(target.share()) instanceof DiskShare share)) {
                throw new StorageException(Reason.INVALID_CONFIGURATION, "The share is not a file share");
            }
            // The share smbj returns follows symbolic links, even to other servers. This one reports them.
            return new Link(connection, socket,
                    new DiskShare(share.getSmbPath(), share.getTreeConnect(), PathResolver.LOCAL));
        } catch (IOException | RuntimeException failure) {
            disconnect(connection, socket);
            throw SmbErrors.translate(context.logger(), "connect", failure);
        }
    }

    @FunctionalInterface
    interface Cleanup {
        void run() throws IOException;
    }

    @FunctionalInterface
    interface Request<T> {
        T run() throws IOException;
    }

    /** Runs a cleanup to its end, as {@link #finish} does. */
    static void uninterrupted(Cleanup cleanup) throws IOException {
        finish(() -> {
            cleanup.run();
            return null;
        });
    }

    /**
     * Runs short requests to their end even if this thread is or gets interrupted, which it still is afterwards. smbj
     * sends nothing for an interrupted thread and stops waiting for answers. A handle that the server has just opened
     * would then stay open as long as the connection, and keep its file from being deleted.
     */
    static <T> T finish(Request<T> request) throws IOException {
        var result = new CompletableFuture<T>();
        // Nobody else knows this thread, so nobody can interrupt it. Joining it ignores interrupts.
        Thread.ofVirtual().name("smb-client request").start(() -> {
            try {
                result.complete(request.run());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        try {
            return result.join();
        } catch (CompletionException failed) {
            switch (failed.getCause()) {
                case IOException failure -> throw failure;
                case RuntimeException failure -> throw failure;
                case Error failure -> throw failure;
                case null, default -> throw failed;
            }
        }
    }

    private Session signIn(Connection connection) {
        // One reading, so a rotation cannot mix the old user with the new password.
        var values = secrets.current();
        var login = new CredentialMaterial.Secrets(secrets.kind(), () -> values);
        String domain = values.get("domain");
        char[] password = login.require("password").toCharArray();
        var identity = new AuthenticationContext(login.require("username"), password, domain == null ? "" : domain);
        try {
            return connection.authenticate(identity);
        } finally {
            // The session keeps the context, but needs the password no more.
            Arrays.fill(password, '\0');
            Arrays.fill(identity.getPassword(), '\0');
        }
    }

    private static StorageException noEncryption() {
        return new StorageException(Reason.INVALID_CONFIGURATION,
                "The SMB server does not support SMB 3 encryption, which this connection requires");
    }

    private void disconnect(Connection connection, SmbSocket socket) {
        // First, since this also ends a request that is stuck while sending.
        socket.close();
        try {
            connection.close(true);
        } catch (IOException | RuntimeException failure) {
            // Expected for a connection that never got as far as negotiating.
            context.logger().log(System.Logger.Level.DEBUG, "Closing an SMB connection failed: {0}",
                    failure.getClass().getSimpleName());
        }
    }

    @Override
    public void close() {
        closed = true;
        synchronized (this) {
            if (openingSocket != null) openingSocket.close();
            if (current != null) disconnect(current.connection(), current.socket());
            current = null;
        }
    }
}
