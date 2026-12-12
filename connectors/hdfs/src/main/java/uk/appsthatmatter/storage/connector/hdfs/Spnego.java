package uk.appsthatmatter.storage.connector.hdfs;

import org.ietf.jgss.GSSContext;
import org.ietf.jgss.GSSException;
import org.ietf.jgss.GSSManager;
import org.ietf.jgss.GSSName;
import org.ietf.jgss.Oid;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.rest.RestClient;

import javax.security.auth.Subject;
import javax.security.auth.kerberos.KerberosTicket;
import javax.security.auth.login.AppConfigurationEntry;
import javax.security.auth.login.Configuration;
import javax.security.auth.login.LoginContext;
import javax.security.auth.login.LoginException;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletionException;

/**
 * SPNEGO (HTTP Negotiate) authentication with Kerberos. Each connector logs in with its own JAAS configuration,
 * passed to {@link LoginContext} directly, so no JVM-wide login configuration is read or changed, and connections
 * with different principals can coexist. The realm and KDCs come from the JVM's Kerberos configuration.
 *
 * <p>A keytab is written to a private file, readable only by the host's user, for as long as the connector is
 * open, because the Kerberos login module reads keytabs from files; the connector logs in again from it before
 * the ticket-granting ticket expires.
 */
final class Spnego implements RestClient.Auth, AutoCloseable {
    private static final Oid SPNEGO = oid("1.3.6.1.5.5.2");
    private static final Duration RENEW_BEFORE = Duration.ofMinutes(5);

    private final Map<String, String> options;
    private final String serviceHost;
    private final Path keytabDirectory;
    private Subject subject;
    private Instant expiresAt;

    private Spnego(Map<String, String> options, String serviceHost, Path keytabDirectory) {
        this.options = options;
        this.serviceHost = serviceHost;
        this.keytabDirectory = keytabDirectory;
    }

    static Spnego withKeytab(String principal, byte[] keytab, String serviceHost, ConnectorContext context) throws IOException {
        Path directory;
        try {
            var owner = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
            directory = context.stagingDirectory() == null ? Files.createTempDirectory("hdfs-keytab-", owner)
                    : Files.createTempDirectory(context.stagingDirectory(), "hdfs-keytab-", owner);
        } catch (UnsupportedOperationException failure) {
            throw new IOException("Kerberos keytabs need a temporary filesystem with POSIX permissions", failure);
        }
        Path file = directory.resolve("connector.keytab");
        Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.write(file, keytab, StandardOpenOption.WRITE);
        var options = new HashMap<String, String>();
        options.put("useKeyTab", "true");
        options.put("keyTab", file.toString());
        options.put("principal", principal);
        options.put("storeKey", "true");
        options.put("doNotPrompt", "true");
        options.put("useTicketCache", "false");
        options.put("isInitiator", "true");
        return new Spnego(options, serviceHost, directory);
    }

    static Spnego withTicketCache(String serviceHost, ConnectorContext context) {
        var options = new HashMap<String, String>();
        options.put("useTicketCache", "true");
        options.put("doNotPrompt", "true");
        options.put("isInitiator", "true");
        return new Spnego(options, serviceHost, null);
    }

    private synchronized Subject subject() throws StorageException {
        if (subject != null && (expiresAt == null || Instant.now().isBefore(expiresAt.minus(RENEW_BEFORE)))) return subject;
        var configuration = new Configuration() {
            @Override
            public AppConfigurationEntry[] getAppConfigurationEntry(String name) {
                return new AppConfigurationEntry[]{new AppConfigurationEntry("com.sun.security.auth.module.Krb5LoginModule",
                        AppConfigurationEntry.LoginModuleControlFlag.REQUIRED, options)};
            }
        };
        try {
            var login = new LoginContext("storage-connector-hdfs", new Subject(), null, configuration);
            login.login();
            subject = login.getSubject();
        } catch (LoginException | SecurityException failure) {
            throw new StorageException(Reason.CREDENTIALS, "Kerberos login failed; check the principal, keytab and krb5.conf");
        }
        expiresAt = subject.getPrivateCredentials(KerberosTicket.class).stream()
                .filter(ticket -> ticket.getServer() != null && ticket.getServer().getName().startsWith("krbtgt/"))
                .map(ticket -> ticket.getEndTime().toInstant()).min(Instant::compareTo).orElse(null);
        return subject;
    }

    /** A SPNEGO token for {@code HTTP@<host>}. */
    byte[] token() throws StorageException {
        Subject current = subject();
        try {
            return Subject.callAs(current, () -> {
                GSSManager manager = GSSManager.getInstance();
                GSSName server = manager.createName("HTTP@" + serviceHost, GSSName.NT_HOSTBASED_SERVICE);
                GSSContext context = manager.createContext(server, SPNEGO, null, GSSContext.DEFAULT_LIFETIME);
                try {
                    context.requestMutualAuth(false);
                    context.requestCredDeleg(false);
                    return context.initSecContext(new byte[0], 0, 0);
                } finally {
                    context.dispose();
                }
            });
        } catch (CompletionException failure) {
            throw new StorageException(Reason.CREDENTIALS, "Kerberos could not issue a ticket for HTTP/" + serviceHost);
        }
    }

    @Override
    public void apply(HttpRequest.Builder request) throws IOException {
        request.setHeader("Authorization", "Negotiate " + Base64.getEncoder().encodeToString(token()));
    }

    @Override
    public synchronized void invalidate() {
        subject = null;
    }

    @Override
    public void close() throws IOException {
        if (keytabDirectory != null) {
            Files.deleteIfExists(keytabDirectory.resolve("connector.keytab"));
            Files.deleteIfExists(keytabDirectory);
        }
    }

    private static Oid oid(String value) {
        try {
            return new Oid(value);
        } catch (GSSException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
