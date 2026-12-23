package uk.appsthatmatter.storage.connector.smbclient;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorSettings;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Behaviour beyond the TCK that needs a real server; see {@link SmbClientConformanceTest} for the variables. */
@EnabledIfEnvironmentVariable(named = "SMB_TEST_ENDPOINT", matches = "smb://.+")
class SmbClientServerTest {
    private final SmbClientConnectorProvider provider = new SmbClientConnectorProvider();
    private final String location = SmbTestServer.SHARE + "/server-test-" + UUID.randomUUID();
    private final List<AutoCloseable> opened = new ArrayList<>();
    private DroppingProxy proxy;
    private Map<String, String> settings = Map.of();

    @BeforeEach
    void startProxy() throws IOException { proxy = new DroppingProxy(SmbTestServer.ENDPOINT); }

    @AfterEach
    void close() throws Exception {
        for (AutoCloseable item : opened) item.close();
        proxy.close();
    }

    private Connector open(String location, CredentialMaterial credentials, Map<String, Object> options) throws IOException {
        var config = new ConnectionConfig("test", null, location, proxy.endpoint(), options, AccessRole.READ_WRITE);
        var context = ConnectorContext.standalone("smb-client", ConnectorSettings.of(settings));
        var connector = Connectors.open(provider, config, credentials, context);
        opened.add(connector);
        return connector;
    }

    private Connector open() throws IOException {
        return open(location, SmbTestServer.credentials(SmbTestServer.PASSWORD), Map.of());
    }

    private static void write(Connector connector, String path, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        connector.write(path, new ByteArrayInputStream(bytes), bytes.length, WriteOptions.DEFAULT);
    }

    private static String read(Connector connector, String path) throws IOException {
        try (var in = connector.openRead(path, -1)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void assertReason(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, Reason reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(StorageException.class,
                failure -> assertThat(failure.reason()).as(failure.getMessage()).isEqualTo(reason));
    }

    @Test
    void reconnectsAfterADroppedConnectionAndReadsTheCredentialsAgain() throws IOException {
        var logins = new AtomicInteger();
        var values = Map.of("username", SmbTestServer.USER, "password", SmbTestServer.PASSWORD);
        var connector = open(location, CredentialMaterial.secrets(SmbClientConnectorProvider.PASSWORD, () -> {
            logins.incrementAndGet();
            return values;
        }), Map.of());
        assertThat(logins).as("opening does not sign in").hasValue(0);
        write(connector, "a.txt", "one");
        assertThat(logins).hasValue(1);

        proxy.dropConnections();
        assertThat(read(connector, "a.txt")).isEqualTo("one");
        proxy.dropConnections();
        write(connector, "a.txt", "two");
        assertThat(read(connector, "a.txt")).isEqualTo("two");
        assertThat(logins).hasValue(3);
    }

    @Test
    void finishesUploadsAcrossADroppedConnection() throws IOException {
        var connector = open();
        byte[] data = new byte[12 * 1024 * 1024];
        new java.util.Random(7).nextBytes(data);
        connector.checkConnectivity();
        proxy.dropAfterBytes(5 * 1024 * 1024);
        connector.write("big.bin", new ByteArrayInputStream(data), data.length, WriteOptions.DEFAULT);
        assertThat(proxy.drops()).isEqualTo(1);
        try (var in = connector.openRead("big.bin", data.length)) {
            assertThat(in.readAllBytes()).isEqualTo(data);
        }
        assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path).containsExactly("big.bin");
    }

    @Test
    void reportsAReadThatTheConnectionCutsShort() throws IOException {
        var connector = open();
        connector.write("big.bin", new ByteArrayInputStream(new byte[12 * 1024 * 1024]), 12 * 1024 * 1024, WriteOptions.DEFAULT);
        try (var in = connector.openRead("big.bin", -1)) {
            in.read();
            proxy.dropConnections();
            assertReason(in::readAllBytes, Reason.COMMUNICATION);
        }
    }

    @Test
    void servesManyThreadsOnOneConnection() throws Exception {
        var connector = open();
        try (var threads = Executors.newFixedThreadPool(8)) {
            var results = new ArrayList<Future<String>>();
            for (int i = 0; i < 40; i++) {
                String text = "content " + i;
                String path = "shared/folder/" + i + ".txt";
                results.add(threads.submit(() -> {
                    write(connector, path, text);
                    return read(connector, path);
                }));
            }
            for (int i = 0; i < 40; i++) assertThat(results.get(i).get()).isEqualTo("content " + i);
        }
        assertThat(proxy.connections()).isEqualTo(1);
        assertThat(connector.listFiles("shared/folder")).hasSize(41);
    }

    @Test
    void encryptsAndReportsCapacity() throws IOException {
        var connector = open(location, SmbTestServer.credentials(SmbTestServer.PASSWORD),
                Map.of(SmbClientConnectorProvider.REQUIRE_ENCRYPTION, true));
        write(connector, "secret.txt", "PLAINTEXT-MARKER");
        assertThat(read(connector, "secret.txt")).isEqualTo("PLAINTEXT-MARKER");
        assertThat(proxy.sawText("PLAINTEXT-MARKER")).as("content on the wire").isFalse();
        assertThat(connector.capacity()).hasValueSatisfying(capacity -> assertThat(capacity.totalBytes()).isPositive());
    }

    @Test
    void replacesOnlyFilesAndHidesStaging() throws IOException {
        var connector = open();
        write(connector, "dir/inner.txt", "x");
        assertReason(() -> write(connector, "dir", "x"), Reason.CONFLICT);
        assertReason(() -> write(connector, "dir/inner.txt/below.txt", "x"), Reason.CONFLICT);
        assertReason(() -> connector.delete("dir"), Reason.UNSUPPORTED);
        assertReason(() -> connector.openRead("dir", -1), Reason.CONFLICT);
        assertReason(() -> connector.openRead("missing.txt", -1), Reason.NOT_FOUND);
        connector.delete("missing/missing.txt");
        assertThat(connector.stat("dir/inner.txt/below.txt")).isEmpty();

        write(connector, ".koonj-transfer/" + UUID.randomUUID(), "x");
        write(connector, "dir/.koonj-transfer-left-over.koonj.tmp", "x");
        connector.testAccess();
        assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path)
                .containsExactlyInAnyOrder("dir", "dir/inner.txt");
        assertThat(connector.attributes("dir/inner.txt").createdAt()).isNotNull();
    }

    @Test
    void keepsNamesAndEmptyFiles() throws IOException {
        var connector = open();
        for (String name : List.of("space and ünïcödé 日本.txt", "UPPER.txt", "100%.txt", "a&b;c=[d].txt")) {
            write(connector, name, "");
            assertThat(connector.stat(name)).hasValueSatisfying(info -> assertThat(info.sizeBytes()).isZero());
            assertThat(read(connector, name)).isEmpty();
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path).contains(name);
        }
        assertReason(() -> write(connector, "file.txt:stream", "x"), Reason.UNSUPPORTED);
    }

    @Test
    void explainsRefusedLoginsAndMissingShares() throws IOException {
        var wrong = open(location, SmbTestServer.credentials("wrong"), Map.of());
        assertReason(wrong::checkConnectivity, Reason.CREDENTIALS);
        var share = open("no-such-share", SmbTestServer.credentials(SmbTestServer.PASSWORD), Map.of());
        assertReason(share::checkConnectivity, Reason.INVALID_CONFIGURATION);
        assertThat(open().listFiles("")).as("a missing folder").isEmpty();
    }

    @Test
    void closingReleasesThreadsThatWaitForTheServer() throws Exception {
        var connector = open();
        connector.checkConnectivity();
        proxy.stall();
        try (var threads = Executors.newSingleThreadExecutor()) {
            var waiting = threads.submit(() -> connector.stat("a.txt"));
            Thread.sleep(500);
            assertThat(waiting.isDone()).isFalse();
            connector.close();
            assertThatThrownBy(() -> waiting.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(StorageException.class);
        }
    }

    @Test
    void keepsTheConnectionWhenOneRequestIsSlow() throws IOException {
        settings = Map.of("request-timeout", "1s");
        var connector = open();
        connector.checkConnectivity();
        proxy.delayOnce(2000);
        assertReason(() -> connector.stat("a.txt"), Reason.COMMUNICATION);
        assertThat(connector.stat("a.txt")).isEmpty();
        assertThat(proxy.connections()).isEqualTo(1);
    }

    @Test
    void endsAnUploadThatTheServerStopsTaking() throws Exception {
        settings = Map.of("request-timeout", "2s");
        var connector = open();
        connector.checkConnectivity();
        proxy.block();
        try (var threads = Executors.newSingleThreadExecutor()) {
            var upload = threads.submit(() -> {
                connector.write("big.bin", new ByteArrayInputStream(new byte[32 << 20]), 32 << 20, WriteOptions.DEFAULT);
                return null;
            });
            assertThatThrownBy(() -> upload.get(40, TimeUnit.SECONDS)).hasCauseInstanceOf(StorageException.class);
        }
        connector.close();
    }

    @Test
    void removesTheStagingFileOfACancelledUpload() throws Exception {
        var connector = open();
        write(connector, "keep.txt", "x");
        for (int delay : new int[]{100, 250, 400}) {
            var thread = Thread.ofPlatform().start(() -> {
                try {
                    connector.write("big.bin", new ByteArrayInputStream(new byte[96 << 20]), 96 << 20, WriteOptions.DEFAULT);
                } catch (IOException cancelled) {
                    // Expected.
                }
            });
            Thread.sleep(delay);
            thread.interrupt();
            thread.join();
        }
        assertThat(SmbTestServer.names(location)).allMatch(name -> List.of("keep.txt", "big.bin").contains(name));
        assertThat(read(connector, "keep.txt")).isEqualTo("x");
    }

    /** Interrupts a small upload while it waits for each of the server's answers in turn. */
    @Test
    void removesTheStagingFileWhicheverAnswerACancelledUploadWaitsFor() throws Exception {
        var connector = open();
        write(connector, "keep.txt", "x");
        proxy.latency(60);
        for (int delay = 30; delay <= 750; delay += 60) {
            var thread = Thread.ofPlatform().start(() -> {
                try {
                    write(connector, "small.bin", "small");
                } catch (IOException cancelled) {
                    // Expected.
                }
            });
            Thread.sleep(delay);
            thread.interrupt();
            thread.join();
            assertThat(SmbTestServer.names(location)).as("interrupted after %d ms", delay)
                    .allMatch(name -> List.of("keep.txt", "small.bin").contains(name));
        }
    }

    @Test
    void refusesToReadFilesThatChangedSize() throws IOException {
        var connector = open();
        write(connector, "a.txt", "four");
        assertReason(() -> connector.openRead("a.txt", 5), Reason.CONFLICT);
    }

    @Test
    void refusesUseAfterClosing() throws IOException {
        var connector = open();
        connector.checkConnectivity();
        connector.close();
        assertThatThrownBy(connector::checkConnectivity).hasMessage("The connection is closed");
    }
}
