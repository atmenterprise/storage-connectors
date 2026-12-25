package uk.appsthatmatter.storage.connector.testkit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;
import uk.appsthatmatter.storage.connector.api.util.Checksums;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * The connector technology compatibility kit. Extend it in a connector's tests, point it at a disposable storage
 * location, and every connector is checked against the same contract.
 *
 * <pre>{@code
 * class LocalConformanceTest extends ConnectorConformanceTest {
 *     @TempDir Path root;
 *     protected ConnectorProvider provider() { return new LocalConnectorProvider(); }
 *     protected ConnectionConfig config(AccessRole access) { return ConnectionConfig.of(root.toString(), access); }
 *     protected CredentialMaterial credentials() { return CredentialMaterial.none(); }
 * }
 * }</pre>
 */
public abstract class ConnectorConformanceTest {
    /** Size of the file {@link #transfersLargeFilesIntact()} moves. */
    protected static final int LARGE_FILE_BYTES = 20 * 1024 * 1024;

    private final List<Connector> opened = new ArrayList<>();
    /** A unique folder per test, so tests can share one bucket or directory. */
    protected String folder;

    /** The provider under test. */
    protected abstract ConnectorProvider provider();

    /** A connection to an empty, disposable location that the test may write to. */
    protected abstract ConnectionConfig config(AccessRole access) throws IOException;

    /** Credentials for {@link #config}. */
    protected abstract CredentialMaterial credentials() throws IOException;

    protected ConnectorContext context() {
        return ConnectorContext.standalone(provider().descriptor().id());
    }

    protected Connector open(AccessRole access) throws IOException {
        Connector connector = Connectors.open(provider(), config(access), credentials(), context());
        opened.add(connector);
        return connector;
    }

    @BeforeEach
    void chooseFolder() {
        folder = "tck-" + UUID.randomUUID().toString().substring(0, 8);
    }

    @AfterEach
    void closeConnectors() throws IOException {
        for (Connector connector : opened) connector.close();
        opened.clear();
    }

    private String path(String name) { return folder + "/" + name; }

    private static InputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private static List<ProviderChecksum> checksumsOf(String text) throws IOException {
        var tracking = Checksums.track(bytes(text),
                List.of(ProviderChecksum.MD5, ProviderChecksum.CRC32C, ProviderChecksum.SHA256));
        tracking.transferTo(java.io.OutputStream.nullOutputStream());
        return tracking.checksums();
    }

    private static String read(Connector connector, String path, long size) throws IOException {
        try (InputStream stream = connector.openRead(path, size)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    protected void descriptorIsValidAndSupported() {
        var descriptor = provider().descriptor();
        assertThat(ConnectorApi.supports(descriptor.apiVersion()))
                .as("built against a supported API version").isTrue();
        assertThat(descriptor.presets()).isNotEmpty();
        assertThat(descriptor.toJson()).startsWith("{").contains("\"id\":\"" + descriptor.id() + "\"");
    }

    @Test
    protected void providerIsRegisteredWithServiceLoader() {
        var classes = ServiceLoader.load(ConnectorProvider.class, provider().getClass().getClassLoader()).stream()
                .map(ServiceLoader.Provider::type).toList();
        assertThat(classes).as("META-INF/services registration").contains(provider().getClass());
    }

    @Test
    protected void configurationPassesValidation() throws IOException {
        assertThat(provider().validate(config(AccessRole.READ_WRITE), credentials())).isEmpty();
    }

    @Test
    protected void reportsALocationAndPassesAccessChecks() throws IOException {
        Connector connector = open(AccessRole.READ_WRITE);
        assertThat(connector.location()).isNotNull();
        connector.checkConnectivity();
        connector.testAccess();
        open(AccessRole.READ).testAccess();
        open(AccessRole.WRITE).testAccess();
    }

    @Test
    protected void writesReadsStatsAndDeletesAFile() throws IOException {
        Connector connector = open(AccessRole.READ_WRITE);
        String file = path("nested/hello.txt");
        connector.write(file, bytes("hello"), 5, StorageTier.HOT);

        assertThat(read(connector, file, 5)).isEqualTo("hello");
        assertThat(read(connector, file, -1)).isEqualTo("hello");
        var stat = connector.stat(file);
        assertThat(stat).hasValueSatisfying(info -> {
            assertThat(info.path()).isEqualTo(file);
            assertThat(info.sizeBytes()).isEqualTo(5);
            assertThat(info.type()).isEqualTo(EntryType.FILE);
            assertThat(info.lastModifiedAt()).isNotNull();
            assertThat(info.lastAccessedAt()).as("access time, null when the storage does not report it")
                    .satisfiesAnyOf(time -> assertThat(time).isNull(), time -> assertThat(time).isAfter(Instant.EPOCH));
        });
        assertThat(connector.attributes(file)).isNotNull();
        assertThat(Checksums.mismatches(checksumsOf("hello"), connector.providerChecksums(file)))
                .as("provider checksums match the written bytes").isEmpty();

        connector.write(file, bytes("replaced"), 8, WriteOptions.DEFAULT);
        assertThat(read(connector, file, 8)).isEqualTo("replaced");

        connector.delete(file);
        assertThat(connector.stat(file)).isEmpty();
    }

    @Test
    protected void deletesOnlyEmptyDirectories() throws IOException {
        Connector connector = open(AccessRole.READ_WRITE);
        String directory = path("emptied");
        String file = directory + "/file.txt";
        connector.write(file, bytes("x"), 1, WriteOptions.DEFAULT);

        assertThat(connector.deleteEmptyDirectory(directory)).as("a directory with content is kept").isFalse();
        assertThat(connector.deleteEmptyDirectory(file)).as("a file is kept").isFalse();
        assertThat(read(connector, file, 1)).isEqualTo("x");
        assertThat(connector.deleteEmptyDirectory(path("missing"))).isFalse();

        connector.delete(file);
        // Connectors may not support this, but must not claim a deletion that did not happen.
        if (connector.deleteEmptyDirectory(directory)) assertThat(connector.stat(directory)).isEmpty();
    }

    /** Larger than the in-memory limits connectors commonly use, so staged and multipart paths are exercised. */
    @Test
    protected void transfersLargeFilesIntact() throws IOException {
        Connector connector = open(AccessRole.READ_WRITE);
        byte[] data = new byte[LARGE_FILE_BYTES];
        new java.util.Random(42).nextBytes(data);
        String file = path("large.bin");
        connector.write(file, new ByteArrayInputStream(data), data.length, StorageTier.HOT);
        assertThat(connector.stat(file)).hasValueSatisfying(info -> assertThat(info.sizeBytes()).isEqualTo(data.length));
        try (InputStream stream = connector.openRead(file, data.length)) {
            assertThat(java.security.MessageDigest.isEqual(digest(stream.readAllBytes()), digest(data)))
                    .as("content round-trips").isTrue();
        }
        connector.delete(file);
    }

    private static byte[] digest(byte[] bytes) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Test
    protected void visitsFilesBelowAPathOnly() throws IOException {
        Connector connector = open(AccessRole.READ_WRITE);
        connector.write(path("a/one.txt"), bytes("1"), 1, StorageTier.HOT);
        connector.write(path("a/b/two.txt"), bytes("22"), 2, StorageTier.HOT);
        connector.write(path("ab/other.txt"), bytes("3"), 1, StorageTier.HOT);

        var entries = connector.listFiles(path("a"));
        assertThat(entries).filteredOn(info -> info.type() != EntryType.FILE)
                .allSatisfy(info -> assertThat(info.lastAccessedAt()).as("only files have an access time").isNull());
        var files = entries.stream()
                .filter(info -> info.type() == EntryType.FILE).map(ScannedFileInfo::path).toList();
        assertThat(files).containsExactlyInAnyOrder(path("a/one.txt"), path("a/b/two.txt"));

        var folderFiles = new ArrayList<String>();
        connector.visitFolder(path("a/"), info -> { if (info.type() == EntryType.FILE) folderFiles.add(info.path()); });
        assertThat(folderFiles).containsExactlyInAnyOrder(path("a/one.txt"), path("a/b/two.txt"));

        assertThat(connector.listFiles(path("missing"))).isEmpty();
        assertThat(connector.stat(path("missing.txt"))).isEmpty();
    }

    @Test
    protected void rejectsWritesWhoseLengthDoesNotMatch() throws IOException {
        Connector connector = open(AccessRole.READ_WRITE);
        String shortFile = path("short.txt");
        assertThatThrownBy(() -> connector.write(shortFile, bytes("abc"), 5, StorageTier.HOT))
                .isInstanceOf(IOException.class);
        assertThat(connector.stat(shortFile)).as("no partial file after a short write").isEmpty();

        String longFile = path("long.txt");
        assertThatThrownBy(() -> connector.write(longFile, bytes("abcdef"), 3, StorageTier.HOT))
                .isInstanceOf(IOException.class);
        assertThat(connector.stat(longFile)).as("no partial file after a long write").isEmpty();
    }

    @Test
    protected void rejectsPathsThatEscapeTheRoot() throws IOException {
        Connector connector = open(AccessRole.READ_WRITE);
        for (String unsafe : List.of("../escape.txt", folder + "/../../escape.txt", folder + "//x", "a\\b")) {
            assertThatThrownBy(() -> connector.write(unsafe, bytes("x"), 1, StorageTier.HOT))
                    .as(unsafe).isInstanceOfAny(IOException.class, IllegalArgumentException.class);
        }
    }

    @Test
    protected void replacesFilesWithStubsAndRestoresThem() throws IOException {
        assumeThat(provider().descriptor().capabilities().stub()).isNotEqualTo(StubStrategy.NONE);
        Connector connector = open(AccessRole.READ_WRITE);
        String file = path("archived.txt");
        String reference = "koonj-ref://" + UUID.randomUUID();
        connector.write(file, bytes("original"), 8, StorageTier.HOT);
        assertThat(connector.readStub(file)).isEmpty();

        assertThatThrownBy(() -> connector.writeStub(file, reference, () -> { throw new IOException("commit failed"); }))
                .hasMessage("commit failed");
        assertThat(connector.readStub(file)).as("a failed commit keeps the original").isEmpty();
        assertThat(read(connector, file, 8)).isEqualTo("original");

        connector.writeStub(file, reference, () -> { });
        assertThat(connector.readStub(file)).contains(reference);
        assertThat(connector.listFiles(file)).singleElement()
                .satisfies(info -> assertThat(info.linkTarget()).isEqualTo(reference));

        assertThatThrownBy(() -> connector.restore(file, bytes("recalled"), 8, () -> { throw new IOException("no"); }))
                .hasMessage("no");
        assertThat(connector.readStub(file)).as("a failed restore keeps the stub").contains(reference);

        connector.restore(file, bytes("recalled"), 8, () -> { });
        assertThat(connector.readStub(file)).isEmpty();
        assertThat(read(connector, file, 8)).isEqualTo("recalled");
    }

    @Test
    protected void connectorsWithoutStubsRefuseThem() throws IOException {
        assumeThat(provider().descriptor().capabilities().stub()).isEqualTo(StubStrategy.NONE);
        Connector connector = open(AccessRole.READ_WRITE);
        String file = path("plain.txt");
        connector.write(file, bytes("x"), 1, StorageTier.HOT);
        assertThatThrownBy(() -> connector.writeStub(file, "koonj-ref://x", () -> { }))
                .isInstanceOf(IOException.class);
        assertThat(read(connector, file, 1)).isEqualTo("x");
    }
}
