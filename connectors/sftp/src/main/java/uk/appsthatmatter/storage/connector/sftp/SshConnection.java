package uk.appsthatmatter.storage.connector.sftp;

import org.apache.sshd.client.ClientBuilder;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.auth.UserAuthFactory;
import org.apache.sshd.client.auth.keyboard.UserAuthKeyboardInteractiveFactory;
import org.apache.sshd.client.auth.password.UserAuthPasswordFactory;
import org.apache.sshd.client.auth.pubkey.UserAuthPublicKeyFactory;
import org.apache.sshd.client.config.hosts.HostConfigEntryResolver;
import org.apache.sshd.client.future.ConnectFuture;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.NamedResource;
import org.apache.sshd.common.SshConstants;
import org.apache.sshd.common.SshException;
import org.apache.sshd.common.config.keys.FilePasswordProvider;
import org.apache.sshd.common.future.CancelOption;
import org.apache.sshd.common.io.nio2.Nio2ServiceFactoryFactory;
import org.apache.sshd.common.keyprovider.KeyIdentityProvider;
import org.apache.sshd.common.util.security.SecurityUtils;
import org.apache.sshd.core.CoreModuleProperties;
import org.apache.sshd.sftp.SftpModuleProperties;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.SftpVersionSelector;
import org.apache.sshd.sftp.client.impl.DefaultSftpClientFactory;
import org.apache.sshd.sftp.common.SftpConstants;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One SSH session with one SFTP channel, which all threads share: SFTP requests carry ids, so they can overlap. It
 * connects on first use and again whenever the session has been lost, reading the credentials anew for each login.
 */
final class SshConnection implements AutoCloseable {
    private static final Duration KEEP_ALIVE = Duration.ofSeconds(30);
    private static final int MISSED_KEEP_ALIVES = 4;

    private final Endpoint endpoint;
    private final HostKeys hostKeys;
    private final CredentialMaterial.Secrets credentials;
    private final System.Logger log;
    private final Duration connectTimeout;
    private final Duration requestTimeout;

    private final ReentrantLock lock = new ReentrantLock();
    private volatile SshClient ssh;
    private volatile ConnectFuture connecting;
    private volatile SftpClient current;
    private volatile boolean closed;
    /** The fingerprint of the key refused by the login in progress. */
    private volatile String refusedKey;
    /** How many attempts to connect have failed, and how the last one did. */
    private volatile int failures;
    private StorageException lastFailure;

    SshConnection(Endpoint endpoint, HostKeys hostKeys, CredentialMaterial.Secrets credentials, ConnectorContext context) {
        this.endpoint = endpoint;
        this.hostKeys = hostKeys;
        this.credentials = credentials;
        this.log = context.logger();
        this.connectTimeout = context.settings().duration("connect-timeout", Duration.ofSeconds(30));
        this.requestTimeout = context.settings().duration("request-timeout", Duration.ofMinutes(10));
    }

    @FunctionalInterface
    interface Request<T> {
        T send(SftpClient sftp) throws IOException;
    }

    /** Sends a request that only reads, repeating it once when the session turns out to have been dropped. */
    <T> T read(String operation, Request<T> request) throws IOException {
        SftpClient sftp = client();
        try {
            return request.send(sftp);
        } catch (IOException | RuntimeException failure) {
            StorageException translated = failed(operation, sftp, failure);
            if (closed || isUsable(sftp) || translated.reason() != Reason.COMMUNICATION
                    || Thread.currentThread().isInterrupted()) {
                throw translated;
            }
        }
        return change(operation, request);
    }

    /** Sends a request once, because repeating it could apply it twice. */
    <T> T change(String operation, Request<T> request) throws IOException {
        SftpClient sftp = client();
        try {
            return request.send(sftp);
        } catch (IOException | RuntimeException failure) {
            throw failed(operation, sftp, failure);
        }
    }

    /** Translates a failure and drops the session unless the server answered, so that the next request reconnects. */
    StorageException failed(String operation, SftpClient sftp, Exception failure) {
        StorageException translated = SftpErrors.translate(log, operation, failure);
        if (translated.reason() == Reason.COMMUNICATION && !Thread.currentThread().isInterrupted()) drop(sftp);
        return translated;
    }

    private static boolean isUsable(SftpClient sftp) {
        return sftp != null && sftp.isOpen() && !sftp.isClosing() && sftp.getSession().isOpen();
    }

    private SftpClient client() throws IOException {
        SftpClient sftp = current;
        if (!closed && isUsable(sftp)) return sftp;
        int seen = failures;
        lock.lock();
        try {
            if (closed) throw closed();
            if (isUsable(current)) return current;
            // An attempt failed while this thread waited for it. Trying again in turn would add up the timeouts.
            if (failures != seen) {
                throw new StorageException(lastFailure.reason(), lastFailure.getMessage(), lastFailure);
            }
            if (current != null) drop(current);
            current = SshRuntime.call(this::connect);
            return current;
        } catch (GeneralSecurityException | IOException | RuntimeException failure) {
            if (closed) throw closed();
            StorageException translated = SftpErrors.translate(log, "connect", failure);
            // An interrupt concerns this thread only.
            if (!Thread.currentThread().isInterrupted()) {
                lastFailure = translated;
                failures++;
            }
            throw translated;
        } finally {
            lock.unlock();
        }
    }

    private static StorageException closed() {
        return new StorageException(Reason.OTHER, "The SFTP connection is closed");
    }

    private void drop(SftpClient sftp) {
        lock.lock();
        try {
            if (current == sftp) current = null;
        } finally {
            lock.unlock();
        }
        sftp.getSession().close(true);
    }

    private SftpClient connect() throws IOException, GeneralSecurityException {
        Map<String, String> secrets = credentials.current();
        String username = required(secrets, "username");
        if (ssh == null) ssh = start();
        refusedKey = null;
        ConnectFuture attempt = ssh.connect(username, endpoint.host(), endpoint.port());
        connecting = attempt;
        if (closed) attempt.cancel();
        ClientSession session = attempt.verify(connectTimeout, CancelOption.CANCEL_ON_TIMEOUT,
                CancelOption.CANCEL_ON_INTERRUPT).getSession();
        try {
            logIn(session, secrets);
            // Version 3 is the version OpenSSH speaks and other servers are tested with.
            return DefaultSftpClientFactory.INSTANCE.createSftpClient(session,
                    SftpVersionSelector.fixedVersionSelector(SftpConstants.SFTP_V3));
        } catch (IOException | GeneralSecurityException | RuntimeException failure) {
            session.close(true);
            throw failure;
        }
    }

    private SshClient start() {
        var client = ClientBuilder.builder()
                .serverKeyVerifier((session, address, key) -> verify(key))
                // Nothing comes from the host user's ~/.ssh: no configuration, default keys or known hosts.
                .hostConfigEntryResolver(HostConfigEntryResolver.EMPTY)
                .signatureFactories(hostKeys.algorithms())
                // Servers cannot open channels back to the client.
                .channelFactories(List.of())
                .build();
        client.setKeyIdentityProvider(KeyIdentityProvider.EMPTY_KEYS_PROVIDER);
        // Sessions take these over as they are created, so setting them on a session would be too late.
        client.setUserAuthFactories(loginMethods());
        client.setIoServiceFactoryFactory(new Nio2ServiceFactoryFactory());
        client.setNioWorkers(2);
        CoreModuleProperties.IO_CONNECT_TIMEOUT.set(client, connectTimeout);
        CoreModuleProperties.AUTH_TIMEOUT.set(client, connectTimeout);
        CoreModuleProperties.PASSWORD_PROMPTS.set(client, 1);
        CoreModuleProperties.HEARTBEAT_INTERVAL.set(client, KEEP_ALIVE);
        CoreModuleProperties.HEARTBEAT_NO_REPLY_MAX.set(client, MISSED_KEEP_ALIVES);
        // The library waits this long for the reply to a request.
        CoreModuleProperties.IDLE_TIMEOUT.set(client, requestTimeout);
        SftpModuleProperties.SFTP_CHANNEL_OPEN_TIMEOUT.set(client, connectTimeout);
        client.start();
        return client;
    }

    private boolean usesPassword() { return SftpConnectorProvider.PASSWORD.equals(credentials.kind()); }

    private List<UserAuthFactory> loginMethods() {
        // Servers that use PAM often ask for the password in a dialogue instead.
        if (usesPassword()) return List.of(UserAuthPasswordFactory.INSTANCE, UserAuthKeyboardInteractiveFactory.INSTANCE);
        // The client's own signature algorithms are limited to those of the pinned host key.
        return List.of(new UserAuthPublicKeyFactory(ClientBuilder.setUpDefaultSignatureFactories(true)));
    }

    private boolean verify(PublicKey key) {
        if (hostKeys.accepts(key)) return true;
        refusedKey = HostKeys.fingerprint(key);
        return false;
    }

    private void logIn(ClientSession session, Map<String, String> secrets) throws IOException, GeneralSecurityException {
        String password = null;
        var keys = new ArrayList<KeyPair>();
        if (usesPassword()) {
            password = required(secrets, "password");
            session.addPasswordIdentity(password);
        } else {
            keys.addAll(privateKeys(required(secrets, "privateKey"), secrets.get("passphrase")));
            keys.forEach(session::addPublicKeyIdentity);
        }
        try {
            session.auth().verify(connectTimeout);
        } catch (IOException failure) {
            throw refused(failure);
        } finally {
            // The session does not need them again, and hosts may rotate them before the next login.
            if (password != null) session.removePasswordIdentity(password);
            keys.forEach(session::removePublicKeyIdentity);
        }
    }

    private IOException refused(IOException failure) {
        if (refusedKey != null) {
            return new StorageException(Reason.INVALID_CONFIGURATION, "The server's host key " + refusedKey
                    + " is not the pinned key. Find out why before you change the pinned key: the server may be an impostor");
        }
        int code = 0;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SshException ssh && ssh.getDisconnectCode() > 0) code = ssh.getDisconnectCode();
        }
        return switch (code) {
            case SshConstants.SSH2_DISCONNECT_NO_MORE_AUTH_METHODS_AVAILABLE -> new StorageException(Reason.CREDENTIALS,
                    "The SFTP server did not accept the credentials");
            case SshConstants.SSH2_DISCONNECT_KEY_EXCHANGE_FAILED -> new StorageException(Reason.INVALID_CONFIGURATION,
                    "Could not agree on encryption with the server. It may not have a host key of the pinned type ("
                            + hostKeys.types() + ")");
            default -> failure;
        };
    }

    private static List<KeyPair> privateKeys(String text, String passphrase) throws StorageException {
        try {
            Iterable<KeyPair> parsed = SecurityUtils.loadKeyPairIdentities(null, NamedResource.ofName("private key"),
                    new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), FilePasswordProvider.of(passphrase));
            var keys = new ArrayList<KeyPair>();
            if (parsed != null) parsed.forEach(keys::add);
            if (!keys.isEmpty()) return keys;
        } catch (IOException | GeneralSecurityException | RuntimeException unreadable) {
            // Reported below without the cause, whose message may quote the key.
        }
        throw new StorageException(Reason.CREDENTIALS, "Could not read the private key. Use an unmodified key file in "
                + "OpenSSH format, or a PEM key that names its curve, and the right passphrase if it is encrypted");
    }

    private static String required(Map<String, String> secrets, String field) throws StorageException {
        String value = secrets.get(field);
        if (value == null || value.isEmpty()) {
            throw new StorageException(Reason.CREDENTIALS, "Storage credentials are missing '" + field + "'");
        }
        return value;
    }

    @Override
    public void close() {
        closed = true;
        // Ends an attempt to connect that is in progress and holds the lock.
        ConnectFuture attempt = connecting;
        if (attempt != null) attempt.cancel();
        SshClient client = ssh;
        if (client != null) client.close(true);
        lock.lock();
        try {
            current = null;
            if (ssh != null) ssh.stop();
            ssh = null;
        } finally {
            lock.unlock();
        }
    }
}
