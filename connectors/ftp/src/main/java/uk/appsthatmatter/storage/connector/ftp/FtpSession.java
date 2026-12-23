package uk.appsthatmatter.storage.connector.ftp;

import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPClientConfig;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.commons.net.ftp.FTPReply;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.util.StagedData;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * One logged-in connection, for one thread at a time. Paths are absolute. Every failure is a
 * {@link StorageException}; after one that leaves the protocol in an unknown state the session is {@link #broken()}.
 */
final class FtpSession {
    private static final int PROBE_TIMEOUT_MILLIS = 10_000;
    private static final int BUFFER = 128 * 1024;
    private static final Set<String> NEEDED_FACTS = Set.of("type", "size", "modify");

    private final FTPClient client;
    private final int timeoutMillis;
    private boolean machineListings;
    private boolean unixListings;
    private boolean sizes = true;
    private boolean times = true;
    private volatile boolean broken;

    private FtpSession(FTPClient client, int timeoutMillis) {
        this.client = client;
        this.timeoutMillis = timeoutMillis;
    }

    @FunctionalInterface
    private interface Operation<T> {
        T run() throws IOException;
    }

    private <T> T call(Operation<T> operation) throws StorageException {
        try {
            return operation.run();
        } catch (StorageException refused) {
            // The server's reply was read, so the connection can still be used, unless refused() decided otherwise.
            throw refused;
        } catch (IOException | RuntimeException failure) {
            broken = true;
            throw FtpFailures.translate(failure);
        }
    }

    // ---- Connecting

    static FtpSession open(FtpEndpoint endpoint, CredentialMaterial credentials) throws StorageException {
        FTPClient client = null;
        try {
            client = endpoint.security() == FtpEndpoint.Security.NONE ? new FTPClient()
                    : new SecureFtpClient(endpoint.security() == FtpEndpoint.Security.IMPLICIT,
                            TlsTrust.context(endpoint.authorities()), endpoint.host(), endpoint.port());
            int timeout = Math.toIntExact(endpoint.requestTimeout().toMillis());
            client.setConnectTimeout(Math.toIntExact(endpoint.connectTimeout().toMillis()));
            client.setDefaultTimeout(timeout);
            client.setDataTimeout(endpoint.requestTimeout());
            client.setControlEncoding(StandardCharsets.UTF_8);
            // Data connections always go to the control connection's host, whatever address PASV replies name.
            client.setIpAddressFromPasvResponse(false);
            client.setRemoteVerificationEnabled(true);
            client.setUseEPSVwithIPv4(true);
            client.setSocketFactory(new FtpSocketFactory());
            client.connect(endpoint.host(), endpoint.port());
            var session = new FtpSession(client, timeout);
            session.require(client.getReplyCode(), "open a connection");
            // Replaces the active mode that connecting resets the client to.
            client.enterLocalPassiveMode();
            session.logIn(credentials);
            session.prepare();
            return session;
        } catch (IOException | RuntimeException failure) {
            if (client != null) disconnect(client);
            throw FtpFailures.translate(failure);
        }
    }

    private void logIn(CredentialMaterial credentials) throws IOException {
        String user = "anonymous";
        String password = "anonymous";
        if (credentials instanceof CredentialMaterial.Secrets secrets) {
            Map<String, String> values = secrets.current();
            user = values.get("username");
            password = values.get("password");
            if (user == null || user.isEmpty() || password == null || password.isEmpty()) {
                throw new StorageException(Reason.CREDENTIALS, "Enter the FTP user name and password");
            }
            if (breaksLine(user) || breaksLine(password)) {
                throw new StorageException(Reason.CREDENTIALS, "The FTP user name and password cannot contain line breaks");
            }
        }
        if (!client.login(user, password)) throw refused(client.getReplyCode(), "log in");
    }

    private void prepare() throws IOException {
        if (client instanceof SecureFtpClient secure) secure.protectData();
        if (client.hasFeature("UTF8")) client.sendCommand("OPTS", "UTF8 ON"); // Some servers need it; others refuse it.
        machineListings = enableFacts();
        if (!client.setFileType(FTP.BINARY_FILE_TYPE)) throw refused(client.getReplyCode(), "use binary transfers");
        var config = new FTPClientConfig(FTPClientConfig.SYST_UNIX);
        if (!machineListings) {
            boolean windows = FTPReply.isPositiveCompletion(client.syst())
                    && client.getReplyString().toUpperCase(Locale.ROOT).contains("WINDOWS");
            // This key accepts both the Windows format and the Unix one that IIS can be set to.
            if (windows) config = new FTPClientConfig("WINDOWS_NT");
            unixListings = !windows;
        }
        config.setServerTimeZoneId("UTC");
        config.setUnparseableEntries(true); // Reported instead of left out; see FtpEntry.
        client.configure(config);
    }

    /** Whether MLSD and MLST can be used, after asking for the facts needed where they are off. */
    private boolean enableFacts() throws IOException {
        String[] offered = client.featureValues("MLST");
        if (offered == null) return false;
        var facts = new TreeSet<String>();
        var enabled = new TreeSet<String>();
        for (String value : offered) {
            for (String fact : value.toLowerCase(Locale.ROOT).split(";")) {
                String name = fact.strip().replace("*", "");
                facts.add(name);
                if (fact.contains("*")) enabled.add(name);
            }
        }
        if (!facts.containsAll(NEEDED_FACTS)) return false;
        return enabled.containsAll(NEEDED_FACTS)
                || FTPReply.isPositiveCompletion(client.sendCommand("OPTS", "MLST type;size;modify;"));
    }

    static boolean breaksLine(String text) {
        return text.indexOf('\r') >= 0 || text.indexOf('\n') >= 0 || text.indexOf('\0') >= 0;
    }

    // ---- State

    boolean broken() { return broken; }

    /** Whether the connection still works, but servers that require TLS session reuse would refuse its next transfer. */
    boolean spent() { return client instanceof SecureFtpClient secure && secure.spent(); }

    /** Whether an idle connection still answers. */
    boolean alive() {
        try {
            client.setSoTimeout(PROBE_TIMEOUT_MILLIS);
            boolean answered = FTPReply.isPositiveCompletion(client.noop());
            client.setSoTimeout(timeoutMillis);
            return answered;
        } catch (IOException | RuntimeException closed) {
            return false;
        }
    }

    void ping() throws StorageException {
        call(() -> {
            require(client.noop(), "answer");
            return null;
        });
    }

    /** Drops the connection without waiting for the server. */
    void discard() {
        broken = true;
        disconnect(client);
    }

    private static void disconnect(FTPClient client) {
        try {
            client.disconnect();
        } catch (IOException | RuntimeException ignored) {
            // The connection is being thrown away.
        }
    }

    private void require(int code, String action) throws StorageException {
        if (!FTPReply.isPositiveCompletion(code)) throw refused(code, action);
    }

    /**
     * A failure for the server's negative reply. After a refused data connection this session is not used again: the
     * server may want a TLS session that this one can no longer resume, and would refuse every other transfer too.
     */
    private StorageException refused(int code, String action) {
        if (code == 421 || code == 425 || code == 521 || code == 522) broken = true;
        return FtpFailures.refused(code, action);
    }

    private static boolean unsupported(int code) { return code == 500 || code == 502 || code == 504; }

    /**
     * Servers report missing files with 550, or 501 as Apache FtpServer does; few use 553. The same codes can mean that
     * access is denied; see {@link #requireMissing}.
     */
    private static boolean mayBeMissing(int code) { return code == 550 || code == 501 || code == 553; }

    // ---- Files

    /** The entry at {@code path}, or empty when the server reports none. Links may be followed; see {@link #link}. */
    Optional<FtpEntry> stat(String path) throws StorageException {
        return call(() -> {
            if (!machineListings) return statWithoutFacts(path);
            int code = client.sendCommand("MLST", path);
            if (mayBeMissing(code)) return Optional.empty();
            require(code, "describe the file");
            String[] lines = client.getReplyStrings();
            if (lines.length < 2) throw new StorageException(Reason.COMMUNICATION, "The FTP server did not describe the file");
            FtpEntry entry = FtpEntry.parseFacts(lines[1]);
            return Optional.of(entry.type() == EntryType.FILE && entry.modified() == null
                    ? entry.withModified(modified(path)) : entry);
        });
    }

    private Optional<FtpEntry> statWithoutFacts(String path) throws IOException {
        if (path.equals("/")) return Optional.of(FtpEntry.directory(path));
        Long size = size(path);
        if (size == null && client.changeWorkingDirectory(path)) {
            return Optional.of(FtpEntry.directory(path));
        }
        Instant modified = size == null ? null : modified(path);
        if (modified != null) return Optional.of(FtpEntry.file(path, size, modified, null));
        // Servers read LIST arguments as patterns, so names that look like one are found in their parent's listing.
        boolean pattern = path.chars().anyMatch(c -> "*?[]{}~ ".indexOf(c) >= 0);
        Optional<FtpEntry> line = pattern ? findInParent(path) : listFile(path);
        // Without a size it is missing, a link to nothing, or on a server without SIZE.
        if (size == null) return line.isEmpty() ? line : Optional.of(timed(line.get(), path));
        return Optional.of(FtpEntry.file(path, size, line.map(FtpEntry::modified).orElse(null), null));
    }

    /**
     * The symbolic link at {@code path}, from its parent's listing: servers follow links when asked about one path,
     * including ProFTPD with MLST. Empty when it is not a link or the parent cannot be listed.
     */
    Optional<FtpEntry> link(String path) throws StorageException {
        if (path.equals("/")) return Optional.empty();
        return members(parent(path), false).orElse(List.of()).stream()
                .filter(entry -> entry.type() == EntryType.SYMLINK && entry.name().equals(name(path))).findFirst();
    }

    /** The line for one file, from a LIST of its path. */
    private Optional<FtpEntry> listFile(String path) throws IOException {
        FTPFile[] files = client.listFiles(path);
        boolean one = FTPReply.isPositiveCompletion(client.getReplyCode()) && files.length == 1 && files[0].isValid();
        return one ? Optional.of(FtpEntry.of(files[0])) : Optional.empty();
    }

    /** The line for {@code path} in its parent's LIST output, or empty when that cannot be listed. */
    private Optional<FtpEntry> findInParent(String path) throws IOException {
        if (!client.changeWorkingDirectory(parent(path))) return Optional.empty();
        try {
            return lines().stream().filter(entry -> entry.name().equals(name(path))).findFirst();
        } catch (StorageException refused) {
            if (broken) throw refused;
            return Optional.empty();
        }
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash == 0 ? "/" : path.substring(0, slash);
    }

    private static String name(String path) { return path.substring(path.lastIndexOf('/') + 1); }

    /** The size of the file, or {@code null} when it is not a file or the server does not support SIZE. */
    private Long size(String path) throws IOException {
        if (!sizes) return null;
        int code = client.size(path);
        if (unsupported(code)) sizes = false;
        if (code != FTPReply.FILE_STATUS) return null;
        return Long.valueOf(client.getReplyString().substring(4).strip());
    }

    /** The modification time from MDTM, in UTC, or {@code null} when the server does not give one. */
    private Instant modified(String path) throws IOException {
        if (!times) return null;
        int code = client.mdtm(path);
        if (unsupported(code)) times = false;
        return code == FTPReply.FILE_STATUS ? FtpEntry.time(client.getReplyString().substring(4)) : null;
    }

    /** {@code entry} with the exact time from MDTM, when it is a file and the server gives one. */
    private FtpEntry timed(FtpEntry entry, String path) throws IOException {
        if (entry.type() != EntryType.FILE) return entry;
        Instant modified = modified(path);
        return modified == null ? entry : entry.withModified(modified);
    }

    /** The members of a directory, or empty when it does not exist. */
    List<FtpEntry> list(String path) throws StorageException {
        Optional<List<FtpEntry>> members = members(path, true);
        if (members.isPresent()) return members.get();
        int code = client.getReplyCode();
        if (!mayBeMissing(code) || stat(path).isPresent()) throw refused(code, "list a directory");
        requireMissing(path);
        return List.of();
    }

    /**
     * Fails when {@code path}, which the server says it cannot find, is in its parent's listing after all: the login has
     * no access to it, or its name is not UTF-8. Otherwise a scan would leave files out, and a deletion seem to work.
     */
    void requireMissing(String path) throws StorageException {
        if (path.equals("/")) return;
        Optional<List<FtpEntry>> siblings = members(parent(path), false);
        if (siblings.isEmpty()) {
            int code = client.getReplyCode();
            // Without a parent there is nothing in it.
            if (mayBeMissing(code) && stat(parent(path)).isEmpty()) return;
            throw refused(code, "list a directory");
        }
        if (siblings.get().stream().anyMatch(entry -> entry.name().equals(name(path)))) {
            throw new StorageException(Reason.ACCESS_DENIED, "The FTP server lists a file or directory but does not give "
                    + "access to it; check the permissions, and that its name is UTF-8");
        }
    }

    /** The members of a directory, with exact times if {@code timed}, or empty when the server refuses to list it. */
    private Optional<List<FtpEntry>> members(String path, boolean timed) throws StorageException {
        return call(() -> {
            var entries = new ArrayList<FtpEntry>();
            if (machineListings) {
                var lines = client.initiateMListParsing(path).getFileList(file -> true);
                if (!FTPReply.isPositiveCompletion(client.getReplyCode())) return Optional.empty();
                for (FTPFile line : lines) {
                    FtpEntry entry = FtpEntry.parseFacts(line.getRawListing());
                    if (!entry.self()) entries.add(entry);
                }
                return Optional.of(entries);
            }
            // Without an argument, names with spaces or pattern characters cannot be misread.
            if (!client.changeWorkingDirectory(path)) return Optional.empty();
            String prefix = path.equals("/") ? "/" : path + "/";
            for (FtpEntry entry : lines()) entries.add(timed ? timed(entry, prefix + entry.name()) : entry);
            return Optional.of(entries);
        });
    }

    /** The working directory's members from LIST. */
    private List<FtpEntry> lines() throws IOException {
        // Unix servers leave names with a leading dot out unless asked. A server that takes -a for a name lists nothing.
        client.setListHiddenFiles(unixListings);
        FTPFile[] files;
        try {
            files = client.listFiles();
        } finally {
            client.setListHiddenFiles(false);
        }
        if (unixListings && (files.length == 0 || !FTPReply.isPositiveCompletion(client.getReplyCode()))) files = client.listFiles();
        require(client.getReplyCode(), "list a directory");
        var entries = new ArrayList<FtpEntry>();
        for (FTPFile file : files) {
            FtpEntry entry = FtpEntry.of(file);
            if (!entry.self()) entries.add(entry);
        }
        return entries;
    }

    /**
     * Starts a download. The session is busy until {@link #finishTransfer}, after closing the stream, or
     * {@link #discard}.
     */
    InputStream read(String path) throws StorageException {
        InputStream data = call(() -> client.retrieveFileStream(path));
        if (data != null) return data;
        int code = client.getReplyCode();
        if (mayBeMissing(code)) {
            Optional<FtpEntry> entry = stat(path);
            if (entry.isEmpty()) throw new StorageException(Reason.NOT_FOUND, "File not found", code, null);
            if (entry.get().type() == EntryType.DIRECTORY) {
                throw new StorageException(Reason.UNSUPPORTED, "The path is a directory, not a file", code, null);
            }
        }
        throw refused(code, "read the file");
    }

    /** Reads the reply that follows the data of a transfer. */
    void finishTransfer(String action) throws StorageException {
        call(() -> {
            if (!client.completePendingCommand()) throw refused(client.getReplyCode(), action);
            return null;
        });
    }

    void write(String path, StagedData staged) throws StorageException {
        call(() -> {
            OutputStream data = client.storeFileStream(path);
            if (data == null) throw refused(client.getReplyCode(), "store the file");
            try (InputStream source = staged.open(); data) {
                byte[] buffer = new byte[BUFFER];
                for (int count; (count = source.read(buffer)) >= 0; ) data.write(buffer, 0, count);
                data.flush();
                if (client instanceof SecureFtpClient secure) secure.finishUpload();
            } catch (IOException failure) {
                throw explain(failure);
            }
            return null;
        });
        finishTransfer("store the file");
        Long stored = call(() -> size(path));
        if (stored == null) stored = stat(path).filter(entry -> entry.type() == EntryType.FILE).map(FtpEntry::size).orElse(-1L);
        if (stored != staged.length()) throw new StorageException(Reason.OTHER, "The FTP server stored a different size than was sent");
    }

    /** A server that stops an upload, for example because its disk is full, closes the data first and then says why. */
    private IOException explain(IOException failure) {
        try {
            client.setSoTimeout(PROBE_TIMEOUT_MILLIS);
            int code = client.getReply();
            client.setSoTimeout(timeoutMillis);
            if (FTPReply.isNegativeTransient(code) || FTPReply.isNegativePermanent(code)) {
                return refused(code, "store the file");
            }
        } catch (IOException | RuntimeException silent) {
            failure.addSuppressed(silent);
        }
        return failure;
    }

    /** Creates {@code path} and its missing parents. */
    void makeDirectories(String path) throws StorageException {
        call(() -> {
            makeDirectory(path);
            return null;
        });
    }

    private void makeDirectory(String path) throws IOException {
        if (path.isEmpty() || path.equals("/") || client.changeWorkingDirectory(path)) return;
        makeDirectory(path.substring(0, path.lastIndexOf('/')));
        int code = client.mkd(path);
        // Another upload may have created it meanwhile.
        if (!FTPReply.isPositiveCompletion(code) && !client.changeWorkingDirectory(path)) {
            throw refused(code, "create a directory");
        }
    }

    /** Whether the server renamed the file; it may refuse when {@code to} exists. */
    boolean rename(String from, String to) throws StorageException {
        return call(() -> client.rename(from, to));
    }

    StorageException refusal(String action) { return refused(client.getReplyCode(), action); }

    void delete(String path) throws StorageException {
        if (call(() -> client.deleteFile(path))) return;
        StorageException refusal = refusal("delete the file");
        if (stat(path).isPresent()) throw refusal;
    }
}
