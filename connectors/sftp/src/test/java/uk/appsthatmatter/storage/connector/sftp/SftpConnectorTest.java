package uk.appsthatmatter.storage.connector.sftp;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/** How the connector uses a server: replacing files, stubs, links, lost sessions and concurrency. */
class SftpConnectorTest {
    private static final KeyPair HOST_KEY = TestSftpServer.ed25519();
    @TempDir
    Path directory;
    private Path root;
    private TestSftpServer server;
    private Connector connector;
    private final String reference = "koonj-ref://" + UUID.randomUUID();

    @BeforeEach
    void start() throws IOException {
        root = Files.createDirectory(directory.toRealPath().resolve("root"));
        server = new TestSftpServer(HOST_KEY);
        connector = open();
    }

    @AfterEach
    void stop() throws IOException {
        connector.close();
        server.close();
    }

    private Connector open() throws IOException {
        return Connectors.open(new SftpConnectorProvider(),
                server.config(root, TestSftpServer.line(HOST_KEY), AccessRole.READ_WRITE), server.credentials(),
                ConnectorContext.standalone("sftp"));
    }

    private static InputStream bytes(String text) { return new ByteArrayInputStream(text.getBytes()); }

    private void write(String path, String text) throws IOException {
        connector.write(path, bytes(text), text.length(), WriteOptions.DEFAULT);
    }

    private String read(String path) throws IOException {
        try (var in = connector.openRead(path, -1)) {
            return new String(in.readAllBytes());
        }
    }

    private static void assertFails(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(StorageException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            // Hosts cannot load the library's classes.
            for (Throwable cause = failure.getCause(); cause != null; cause = cause.getCause()) {
                assertThat(cause.getClass().getName()).doesNotStartWith("org.");
            }
        });
    }

    // ---- Replacing files

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void putsTheOldFileBackWhenAReplacementFails(boolean extensions) throws IOException {
        if (!extensions) server.withoutExtensions();
        write("a.txt", "old");
        server.onRename = (from, to) -> {
            // Only the step that puts the new file in place.
            if (to.endsWith("a.txt") && Files.readString(from).equals("new")) throw new IOException("no");
        };
        assertFails(Reason.OTHER, () -> write("a.txt", "new"));
        assertThat(read("a.txt")).isEqualTo("old");
        assertThat(TestSftpServer.names(root)).containsExactly("a.txt");
    }

    @ParameterizedTest
    @ValueSource(strings = {"posix-rename@openssh.com=1,hardlink@openssh.com=1", "posix-rename@openssh.com=1", "fsync@openssh.com=1"})
    void rollsBackStubsAndRestoresAndLeavesNothingBehind(String extensions) throws IOException {
        server.withExtensions(extensions);
        write("d/a.txt", "original");
        assertThatThrownBy(() -> connector.writeStub("d/a.txt", reference, () -> {
            assertThat(connector.readStub("d/a.txt")).contains(reference);
            throw new IOException("commit failed");
        })).hasMessage("commit failed");
        assertThat(read("d/a.txt")).isEqualTo("original");
        assertThat(TestSftpServer.names(root)).containsExactly("d", "d/a.txt");

        connector.writeStub("d/a.txt", reference, () -> { });
        assertThat(TestSftpServer.names(root)).containsExactly("d", "d/a.txt");

        assertThatThrownBy(() -> connector.restore("d/a.txt", bytes("recalled"), 8, () -> { throw new IllegalStateException("no"); }))
                .isInstanceOf(IllegalStateException.class).hasMessage("no");
        assertThat(connector.readStub("d/a.txt")).contains(reference);
        connector.restore("d/a.txt", bytes("recalled"), 8, () -> { });
        assertThat(read("d/a.txt")).isEqualTo("recalled");
        assertThat(TestSftpServer.names(root)).containsExactly("d", "d/a.txt");

        assertThatThrownBy(() -> connector.restore("new.txt", bytes("x"), 1, () -> { throw new IOException("no"); }))
                .hasMessage("no");
        assertThat(connector.stat("new.txt")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rollsBackOnANewSessionWhenTheOldOneIsLostDuringTheCommit(boolean extensions) throws IOException {
        if (!extensions) server.withoutExtensions();
        write("a.txt", "original");
        assertThatThrownBy(() -> connector.writeStub("a.txt", reference, () -> {
            server.dropSessions();
            throw new IOException("commit failed");
        })).hasMessage("commit failed");
        assertThat(read("a.txt")).isEqualTo("original");
        assertThat(TestSftpServer.names(root)).containsExactly("a.txt");
    }

    @Test
    void rollsBackOnAnInterruptedThread() throws IOException {
        write("a.txt", "original");
        assertThatThrownBy(() -> connector.writeStub("a.txt", reference, () -> {
            Thread.currentThread().interrupt();
            throw new IOException("commit failed");
        })).hasMessage("commit failed");
        assertThat(Thread.interrupted()).as("still interrupted").isTrue();
        assertThat(read("a.txt")).isEqualTo("original");
    }

    @Test
    void keepsFilesPrivateAndThePermissionsOfReplacedOnes() throws IOException {
        write("a.txt", "old");
        assertThat(permissions("a.txt")).isEqualTo("rw-------");
        Files.setPosixFilePermissions(root.resolve("a.txt"), PosixFilePermissions.fromString("rw-r-----"));
        write("a.txt", "new");
        assertThat(permissions("a.txt")).isEqualTo("rw-r-----");
        connector.writeStub("a.txt", reference, () -> { });
        connector.restore("a.txt", bytes("back"), 4, () -> { });
        assertThat(permissions("a.txt")).isEqualTo("rw-------");
    }

    private String permissions(String path) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(root.resolve(path)));
    }

    @Test
    void removesTheOldFileOnAnInterruptedThreadAfterTheCommit() throws IOException {
        write("a.txt", "original");
        connector.writeStub("a.txt", reference, () -> {
            server.dropSessions();
            Thread.currentThread().interrupt();
        });
        assertThat(Thread.interrupted()).as("still interrupted").isTrue();
        assertThat(connector.readStub("a.txt")).contains(reference);
        assertThat(TestSftpServer.names(root)).containsExactly("a.txt");
    }

    @Test
    void deletesEmptyDirectories() throws IOException {
        Files.createDirectories(root.resolve("a/b"));
        assertThat(connector.deleteEmptyDirectory("a")).isFalse();
        assertThat(connector.deleteEmptyDirectory("a/b")).isTrue();
        assertThat(connector.deleteEmptyDirectory("a")).isTrue();
        assertThat(root.resolve("a")).doesNotExist();
    }

    @Test
    void replacesAFileThatAppearsWhileWriting() throws IOException {
        var appeared = new AtomicBoolean();
        server.onRename = (from, to) -> {
            if (to.endsWith("new.txt") && appeared.compareAndSet(false, true)) Files.writeString(to, "other");
        };
        write("new.txt", "mine");
        assertThat(read("new.txt")).isEqualTo("mine");
        assertThat(TestSftpServer.names(root)).containsExactly("new.txt");
    }

    @Test
    void refusesReferencesItWouldNotReadBack() throws IOException {
        write("a.txt", "original");
        for (String bad : new String[]{"s3://bucket/key", "koonj-ref://a/b", "koonj-ref://", "../elsewhere"}) {
            assertFails(Reason.INVALID_CONFIGURATION, () -> connector.writeStub("a.txt", bad, () -> { }));
        }
        assertThat(read("a.txt")).isEqualTo("original");
    }

    @Test
    void refusesToReplaceOrDeleteDirectories() throws IOException {
        write("dir/inner.txt", "x");
        assertFails(Reason.CONFLICT, () -> write("dir", "x"));
        assertFails(Reason.CONFLICT, () -> write("dir/inner.txt/below", "x"));
        assertFails(Reason.UNSUPPORTED, () -> connector.delete("dir"));
        connector.delete("dir/missing.txt");
        connector.delete("missing/missing.txt");
        assertThat(TestSftpServer.names(root)).containsExactly("dir", "dir/inner.txt");
    }

    // ---- Links

    @Test
    void reportsServersThatRefuseLinksAsUnsupportedAndKeepsTheFile() throws IOException {
        write("a.txt", "original");
        server.onLink = (from, to) -> { throw new AccessDeniedException("links"); };
        assertFails(Reason.UNSUPPORTED, () -> connector.writeStub("a.txt", reference, () -> { }));
        server.onLink = (from, to) -> { throw new UnsupportedOperationException("links"); };
        assertFails(Reason.UNSUPPORTED, () -> connector.writeStub("a.txt", reference, () -> { }));
        assertThat(read("a.txt")).isEqualTo("original");
        assertThat(TestSftpServer.names(root)).containsExactly("a.txt");
    }

    @Test
    void refusesServersThatChangeLinkTargets() throws IOException {
        write("a.txt", "original");
        server.linkTarget = "/somewhere/else";
        assertFails(Reason.UNSUPPORTED, () -> connector.writeStub("a.txt", reference, () -> { }));
        assertThat(read("a.txt")).isEqualTo("original");
        assertThat(TestSftpServer.names(root)).containsExactly("a.txt");
    }

    @Test
    void readsReferencesWhoseSlashesTheServerCollapsed() throws IOException {
        write("a.txt", "original");
        connector.writeStub("a.txt", reference, () -> { });
        for (String target : new String[]{reference, reference.replace("//", "/")}) {
            server.linkTarget = target;
            assertThat(connector.readStub("a.txt")).contains(reference);
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path, ScannedFileInfo::type, ScannedFileInfo::linkTarget)
                    .containsExactly(tuple("a.txt", EntryType.SYMLINK, reference));
        }
    }

    @Test
    void neverFollowsLinksOutOfTheRoot() throws IOException {
        Path outside = Files.createDirectory(root.resolveSibling("outside"));
        Files.writeString(outside.resolve("secret.txt"), "secret");
        Files.createSymbolicLink(root.resolve("out"), outside);
        Files.createSymbolicLink(root.resolve("loop"), root);
        Files.createSymbolicLink(root.resolve("file"), Path.of("../outside/secret.txt"));

        assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path, ScannedFileInfo::type, ScannedFileInfo::linkTarget)
                .containsExactlyInAnyOrder(tuple("out", EntryType.SYMLINK, outside.toString()),
                        tuple("loop", EntryType.SYMLINK, root.toString()),
                        tuple("file", EntryType.SYMLINK, outside + "/secret.txt"));
        assertFails(Reason.UNSUPPORTED, () -> connector.openRead("out/secret.txt", -1));
        assertFails(Reason.UNSUPPORTED, () -> connector.openRead("file", -1));
        assertFails(Reason.UNSUPPORTED, () -> connector.listFiles("out/deeper"));
        assertFails(Reason.UNSUPPORTED, () -> write("out/new.txt", "x"));
        assertFails(Reason.UNSUPPORTED, () -> write("out/new/new.txt", "x"));
        assertFails(Reason.UNSUPPORTED, () -> connector.delete("out/secret.txt"));
        assertFails(Reason.UNSUPPORTED, () -> connector.delete("file"));
        assertThat(connector.readStub("file")).isEmpty();
        assertThat(TestSftpServer.names(outside)).containsExactly("secret.txt");
    }

    @Test
    void noticesListingsThatFollowLinks() throws IOException {
        Path outside = Files.createDirectory(root.resolveSibling("outside"));
        Files.writeString(outside.resolve("secret.txt"), "secret");
        Files.createSymbolicLink(root.resolve("out"), outside);
        Files.createDirectory(root.resolve("sub"));
        Files.createSymbolicLink(root.resolve("sub/file"), outside.resolve("secret.txt"));
        server.listingsFollowLinks = true;
        assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path, ScannedFileInfo::type)
                .containsExactlyInAnyOrder(tuple("out", EntryType.SYMLINK), tuple("sub", EntryType.DIRECTORY),
                        tuple("sub/file", EntryType.SYMLINK));
        connector.testAccess();
    }

    @Test
    void asksTheServerForItsLocation() throws IOException {
        assertThat(connector.location())
                .isEqualTo(new StorageLocation("sftp:" + server.url().substring("sftp://".length()), root.toString(), false));
    }

    // ---- Scans and reads

    @Test
    void hidesStagingNamesFromScans() throws IOException {
        write("a/b.txt", "x");
        String staging = ".koonj-transfer-" + UUID.randomUUID() + ".koonj.tmp";
        Files.writeString(root.resolve(staging), "x");
        Files.writeString(root.resolve("a").resolve(staging), "x");
        Files.createDirectory(root.resolve(".koonj-transfer"));
        Files.writeString(root.resolve(".koonj-transfer/x"), "x");
        assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path).containsExactlyInAnyOrder("a", "a/b.txt");
        assertThat(connector.listFiles("a/" + staging)).isEmpty();
    }

    @Test
    void listsLargeDirectoriesAndUnusualNames() throws IOException {
        for (int i = 0; i < 1500; i++) Files.writeString(root.resolve("file-" + i), "x");
        Files.writeString(root.resolve("spaces and ünïcode 文件"), "x");
        assertThat(connector.listFiles("")).hasSize(1501).extracting(ScannedFileInfo::path).contains("spaces and ünïcode 文件");
        assertThat(read("spaces and ünïcode 文件")).isEqualTo("x");
    }

    @Test
    void doesNotMistakeAMissingRootForAnEmptyOne() throws IOException {
        Files.delete(root);
        assertFails(Reason.NOT_FOUND, connector::checkConnectivity);
        assertFails(Reason.NOT_FOUND, () -> connector.listFiles(""));
        assertFails(Reason.NOT_FOUND, () -> connector.stat("a.txt"));
        assertFails(Reason.NOT_FOUND, () -> write("a/b.txt", "x"));
        assertThat(root).doesNotExist();
        Files.writeString(root, "a file");
        assertFails(Reason.INVALID_CONFIGURATION, connector::testAccess);
    }

    @Test
    void refusesFilesWithAnotherSizeThanExpected() throws IOException {
        write("a.txt", "12345");
        assertFails(Reason.CONFLICT, () -> connector.openRead("a.txt", 4));
        assertFails(Reason.NOT_FOUND, () -> connector.openRead("b.txt", 4));
        try (var in = connector.openRead("a.txt", 5)) {
            assertThat(in.readNBytes(2)).isEqualTo("12".getBytes());
        }
        assertThat(connector.attributes("a.txt").owner()).matches("\\d+");
    }

    @Test
    void reportsDeniedAccess() throws IOException {
        write("d/a.txt", "x");
        server.onRename = (from, to) -> { throw new AccessDeniedException("renames"); };
        assertFails(Reason.ACCESS_DENIED, () -> write("d/b.txt", "x"));
        assertThat(TestSftpServer.names(root)).containsExactly("d", "d/a.txt");
    }

    // ---- Sessions

    @Test
    void connectsOnFirstUseAndReconnectsAfterADroppedSession() throws IOException {
        assertThat(server.logins).hasValue(0);
        write("a.txt", "one");
        read("a.txt");
        assertThat(server.logins).as("one session for all requests").hasValue(1);
        server.dropSessions();
        assertThat(read("a.txt")).isEqualTo("one");
        server.dropSessions();
        write("a.txt", "two");
        assertThat(read("a.txt")).isEqualTo("two");
        assertThat(server.logins).hasValue(3);
    }

    @Test
    void failsReadsThatLoseTheirSessionInsteadOfEndingThem() throws IOException {
        byte[] large = new byte[20 * 1024 * 1024];
        connector.write("large", new ByteArrayInputStream(large), large.length, WriteOptions.DEFAULT);
        try (var in = connector.openRead("large", -1)) {
            in.readNBytes(1000);
            server.dropSessions();
            assertFails(Reason.COMMUNICATION, in::readAllBytes);
        }
        assertThat(connector.stat("large")).isPresent();
    }

    @Test
    void servesManyThreadsOnOneSession() throws Exception {
        try (var executor = Executors.newFixedThreadPool(8)) {
            var tasks = IntStream.range(0, 40).<Callable<Void>>mapToObj(i -> () -> {
                String text = "content " + i;
                write("shared/d" + i % 5 + "/f" + i, text);
                assertThat(read("shared/d" + i % 5 + "/f" + i)).isEqualTo(text);
                return null;
            }).toList();
            for (var result : executor.invokeAll(tasks)) result.get();
        }
        assertThat(connector.listFiles("shared").stream().filter(info -> info.type() == EntryType.FILE)).hasSize(40);
        assertThat(server.logins).hasValue(1);
    }

    @Test
    void closesItsSession() throws Exception {
        connector.checkConnectivity();
        assertThat(server.sessions()).isEqualTo(1);
        connector.close();
        for (int i = 0; i < 100 && server.sessions() > 0; i++) Thread.sleep(50);
        assertThat(server.sessions()).isZero();
        assertThatThrownBy(connector::checkConnectivity).hasMessage("The SFTP connection is closed");
    }
}
