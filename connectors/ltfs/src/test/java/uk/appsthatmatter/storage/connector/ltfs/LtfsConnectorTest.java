package uk.appsthatmatter.storage.connector.ltfs;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.storage.Commit;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LtfsConnectorTest {
    @TempDir Path volume;
    private volatile String storeName = "ltfs:/dev/sg0";
    private LtfsConnector connector;

    @BeforeEach
    void open() {
        connector = new LtfsConnector(volume, AccessRole.READ_WRITE, ConnectorContext.standalone("ltfs"),
                path -> storeName);
    }

    private static InputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private void write(String path, String text) throws IOException {
        connector.write(path, bytes(text), text.length(), WriteOptions.DEFAULT);
    }

    private static Object fileKey(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class).fileKey();
    }

    private List<Path> entries() throws IOException {
        try (var entries = Files.list(volume)) {
            return entries.toList();
        }
    }

    private static void assertReason(Reason reason, Executable operation) {
        assertThat(assertThrows(StorageException.class, operation).reason()).isEqualTo(reason);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"/dev/sda1", "fuse", "sshfs", "tmpfs", ""})
    void refusesEverythingButLtfs(String name) throws IOException {
        Files.writeString(volume.resolve("kept.txt"), "kept");
        storeName = name;
        for (Executable operation : List.<Executable>of(
                connector::location, connector::checkConnectivity, connector::testAccess, connector::capacity,
                () -> connector.listFiles(""), () -> connector.stat("kept.txt"), () -> connector.attributes("kept.txt"),
                () -> connector.openRead("kept.txt", 4), () -> connector.delete("kept.txt"), () -> write("new.txt", "x"),
                () -> connector.restore("new.txt", bytes("x"), 1, Commit.NONE))) {
            assertReason(Reason.INVALID_CONFIGURATION, operation);
        }
        assertThat(entries()).containsExactly(volume.resolve("kept.txt"));
    }

    @Test
    void noticesThatTheTapeWasUnmounted() throws IOException {
        write("a.txt", "a");
        storeName = "/dev/sda1";
        assertReason(Reason.INVALID_CONFIGURATION, () -> write("folder/b.txt", "b"));
        assertReason(Reason.INVALID_CONFIGURATION, connector::checkConnectivity);
        assertThat(entries()).containsExactly(volume.resolve("a.txt"));

        storeName = "ltfs:/dev/sg0";
        write("folder/b.txt", "b");
        assertThat(volume.resolve("folder/b.txt")).hasContent("b");
    }

    @Test
    void aMissingFolderOnAnUnmountedTapeIsNotReportedAsNotFound() {
        var folder = new LtfsConnector(volume.resolve("a/b"), AccessRole.READ_WRITE, ConnectorContext.standalone("ltfs"),
                path -> storeName);
        assertReason(Reason.NOT_FOUND, () -> folder.stat("a.txt"));
        storeName = "/dev/sda1";
        assertReason(Reason.INVALID_CONFIGURATION, () -> folder.stat("a.txt"));
        assertReason(Reason.INVALID_CONFIGURATION, () -> folder.write("a.txt", bytes("a"), 1, WriteOptions.DEFAULT));
        assertThat(volume).isEmptyDirectory();
    }

    @Test
    void renamesTheOldFileAsideInsteadOfCopyingIt() throws IOException {
        write("a.txt", "old");
        Path target = volume.resolve("a.txt");
        Object oldFile = fileKey(target);

        connector.restore("a.txt", bytes("new"), 3, () -> {
            assertThat(target).hasContent("new");
            assertThat(entries()).hasSize(2);
            Path aside = entries().stream().filter(path -> !path.equals(target)).findFirst().orElseThrow();
            assertThat(aside.getFileName().toString()).startsWith(".koonj-transfer-").endsWith(".koonj.tmp");
            assertThat(fileKey(aside)).as("the same file, renamed").isEqualTo(oldFile);
            assertThat(connector.listFiles("")).as("scans skip it").hasSize(1);
        });

        assertThat(entries()).containsExactly(target);
        assertThat(target).hasContent("new");
    }

    @Test
    void replacesWithoutTouchingTheOldFileUntilTheNewOneIsComplete() throws IOException {
        write("a.txt", "old");
        Path target = volume.resolve("a.txt");
        Object oldFile = fileKey(target);
        var checking = new InputStream() {
            private boolean read;

            @Override
            public int read() throws IOException {
                assertThat(fileKey(target)).isEqualTo(oldFile);
                assertThat(target).hasContent("old");
                assertThat(entries()).as("the old file and one staging file").hasSize(2);
                if (read) return -1;
                read = true;
                return 'n';
            }
        };
        connector.write("a.txt", checking, 1, WriteOptions.DEFAULT);
        assertThat(target).hasContent("n");
        assertThat(entries()).containsExactly(target);
    }

    @Test
    void aFailedCommitPutsTheOldFileBack() throws IOException {
        write("a.txt", "old");
        Object oldFile = fileKey(volume.resolve("a.txt"));
        var refused = new AccessDeniedException("host database");
        assertThatThrownBy(() -> connector.restore("a.txt", bytes("new"), 3, () -> { throw refused; }))
                .as("the host's own failure is not translated").isSameAs(refused);
        assertThatThrownBy(() -> connector.restore("a.txt", bytes("new"), 3,
                () -> { throw new IllegalStateException("no"); }))
                .hasMessage("no");

        assertThat(volume.resolve("a.txt")).hasContent("old");
        assertThat(fileKey(volume.resolve("a.txt"))).isEqualTo(oldFile);
        assertThat(entries()).hasSize(1);
    }

    @Test
    void aFailedCommitRemovesANewFile() {
        assertThatThrownBy(() -> connector.restore("a.txt", bytes("new"), 3, () -> { throw new IOException("no"); }))
                .hasMessage("no");
        assertThat(volume).isEmptyDirectory();
    }

    @Test
    void aFailedTransferKeepsTheOldFileAndLeavesNoStaging() throws IOException {
        write("a.txt", "old");
        assertThatThrownBy(() -> connector.write("a.txt", bytes("new"), 9, WriteOptions.DEFAULT))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> connector.restore("a.txt", bytes("new"), 2, Commit.NONE))
                .isInstanceOf(IOException.class);
        assertThat(volume.resolve("a.txt")).hasContent("old");
        assertThat(entries()).hasSize(1);
    }

    @Test
    void sourceFailuresAreNotBlamedOnTheTape() {
        var denied = new AccessDeniedException("source");
        var source = new InputStream() {
            @Override
            public int read() throws IOException { throw denied; }
        };
        assertThatThrownBy(() -> connector.write("a.txt", source, 1, WriteOptions.DEFAULT)).isSameAs(denied);
        assertThat(volume).isEmptyDirectory();
    }

    @Test
    void stopsReadingASourceThatHasGrown() {
        var endless = new InputStream() {
            private int count;

            @Override
            public int read() {
                count++;
                return 'x';
            }
        };
        assertReason(Reason.CONFLICT, () -> connector.write("a.txt", endless, 3, WriteOptions.DEFAULT));
        assertThat(endless.count).isEqualTo(4);
        assertThat(volume).isEmptyDirectory();
    }

    @Test
    void refusesStubMarkersItCouldNotReadBack() {
        assertReason(Reason.UNSUPPORTED, () -> write("a.txt.koonj.symlink", "KOONJ-SYMLINK\ns3://bucket/a"));
        assertThat(volume).isEmptyDirectory();
    }

    @Test
    void aRollbackDoesNotUndoAnotherTransfer() throws Exception {
        var committing = new CountDownLatch(1);
        var fail = new CountDownLatch(1);
        try (var threads = Executors.newFixedThreadPool(2)) {
            var failing = threads.submit(() -> {
                connector.restore("a.txt", bytes("one"), 3, () -> {
                    committing.countDown();
                    try {
                        fail.await();
                    } catch (InterruptedException interrupted) {
                        throw new IOException(interrupted);
                    }
                    throw new IOException("no");
                });
                return null;
            });
            committing.await();
            var succeeding = threads.submit(() -> {
                connector.restore("a.txt", bytes("two"), 3, Commit.NONE);
                return null;
            });
            fail.countDown();
            assertThatThrownBy(failing::get).hasRootCauseMessage("no");
            succeeding.get();
        }
        assertThat(volume.resolve("a.txt")).hasContent("two");
        assertThat(entries()).hasSize(1);
    }

    @Test
    void neverReplacesOrDeletesFolders() throws IOException {
        write("folder/a.txt", "a");
        assertReason(Reason.CONFLICT, () -> write("folder", "x"));
        assertReason(Reason.CONFLICT, () -> connector.restore("folder", bytes("x"), 1, Commit.NONE));
        assertReason(Reason.CONFLICT, () -> write("", "x"));
        assertReason(Reason.CONFLICT, () -> write("folder/a.txt/b.txt", "x"));
        assertReason(Reason.UNSUPPORTED, () -> connector.delete("folder"));
        connector.delete("missing.txt");
        connector.delete("folder/a.txt/b.txt");
        assertThat(volume.resolve("folder/a.txt")).hasContent("a");
        assertThat(entries()).hasSize(1);
    }

    @Test
    void doesNotWriteThroughLinkedFolders(@TempDir Path elsewhere) throws IOException {
        Files.createSymbolicLink(volume.resolve("link"), elsewhere);
        assertThatThrownBy(() -> write("link/a.txt", "a")).isInstanceOf(IOException.class);
        assertThat(elsewhere).isEmptyDirectory();
    }

    @Test
    void refusesStubs() throws IOException {
        write("a.txt", "a");
        assertReason(Reason.UNSUPPORTED, () -> connector.writeStub("a.txt", "koonj-ref://x", Commit.NONE));
        assertThat(volume.resolve("a.txt")).hasContent("a");
        assertThat(connector.readStub("a.txt")).isEmpty();
    }

    @Test
    void reportsMissingFilesAndCapacity() throws IOException {
        assertReason(Reason.NOT_FOUND, () -> connector.attributes("missing.txt"));
        assertReason(Reason.NOT_FOUND, () -> connector.openRead("missing.txt", -1));
        Files.createDirectory(volume.resolve("folder"));
        assertReason(Reason.UNSUPPORTED, () -> connector.openRead("folder", -1));
        assertThat(connector.capacity()).hasValueSatisfying(capacity -> assertThat(capacity.totalBytes()).isPositive());
    }
}
