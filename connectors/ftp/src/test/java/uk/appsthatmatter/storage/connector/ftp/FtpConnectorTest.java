package uk.appsthatmatter.storage.connector.ftp;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorSettings;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static uk.appsthatmatter.storage.connector.ftp.FtpConnectorProviderTest.assertReason;

/** Behaviour of the protocol handling that the TCK does not reach, over plain FTP. */
class FtpConnectorTest {
    private final TestFtpServer server = TestFtpServer.plain();
    private Connector connector;

    @AfterEach
    void close() throws IOException {
        if (connector != null) connector.close();
        server.close();
    }

    private Connector open(Map<String, String> settings) throws IOException {
        connector = Connectors.open(new FtpConnectorProvider(), server.config(AccessRole.READ_WRITE, Map.of()),
                TestFtpServer.credentials(), ConnectorContext.standalone("ftp", ConnectorSettings.of(settings)));
        return connector;
    }

    private Connector open() throws IOException { return open(Map.of()); }

    private void write(String path, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        connector.write(path, new ByteArrayInputStream(bytes), bytes.length, StorageTier.HOT);
    }

    private String read(String path, long size) throws IOException {
        try (InputStream in = connector.openRead(path, size)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void connectsDataToTheServerWhateverAddressPasvNames() throws IOException {
        // The server names 203.0.113.7 in its PASV replies.
        server.intercept("EPSV", argument -> "500 Unknown command.");
        open();
        write("a.txt", "hello");
        assertThat(read("a.txt", 5)).isEqualTo("hello");
        assertThat(server.count("PASV")).isGreaterThan(1);
    }

    @Test
    void usesPassiveBinaryTransfersOnly() throws IOException {
        open();
        write("a.txt", "line\r\nline\n");
        assertThat(read("a.txt", 11)).isEqualTo("line\r\nline\n");
        assertThat(server.count("TYPE I")).isEqualTo(1);
        assertThat(server.count("EPSV")).isGreaterThan(1);
        assertThat(server.count("PASV") + server.count("PORT") + server.count("EPRT")).isZero();
    }

    @Test
    void waitsForAFreeConnectionButNotForever() throws IOException {
        open(Map.of("max-connections", "2", "connection-wait", "200ms"));
        write("a.txt", "a".repeat(100));
        try (InputStream one = connector.openRead("a.txt", -1); InputStream two = connector.openRead("a.txt", -1)) {
            assertThat(one.read()).isEqualTo('a');
            assertThatThrownBy(() -> connector.stat("a.txt")).hasMessageContaining("All 2 connections");
            assertReason(() -> connector.stat("a.txt"), Reason.COMMUNICATION);
            // A completed transfer gives its connection back before the stream is closed.
            assertThat(two.readAllBytes()).hasSize(100);
            assertThat(connector.stat("a.txt")).isPresent();
        }
        assertThat(connector.stat("a.txt")).isPresent();
    }

    @Test
    void reusesConnectionsAndDropsThoseOfAbandonedDownloads() throws IOException {
        open(Map.of("max-connections", "1", "connection-wait", "1s"));
        write("a.txt", "abc");
        for (int i = 0; i < 5; i++) assertThat(read("a.txt", 3)).isEqualTo("abc");
        // Reading only the expected bytes also completes a transfer.
        try (InputStream in = connector.openRead("a.txt", 3)) {
            assertThat(in.readNBytes(3)).hasSize(3);
        }
        connector.stat("a.txt");
        assertThat(server.count("USER")).isEqualTo(1);
        InputStream abandoned = connector.openRead("a.txt", -1);
        assertThat(abandoned.read()).isEqualTo('a');
        abandoned.close();
        abandoned.close();
        assertThatThrownBy(abandoned::read).isInstanceOf(IOException.class);
        assertThat(read("a.txt", 3)).isEqualTo("abc");
        assertThat(server.count("USER")).isEqualTo(2);
    }

    @Test
    void replacesConnectionsTheServerClosedWhileIdle() throws Exception {
        open(Map.of("max-connections", "1"));
        connector.checkConnectivity();
        var probes = new AtomicInteger();
        server.intercept("NOOP", argument -> probes.getAndIncrement() == 0 ? "" : null);
        Thread.sleep(1200);
        assertThat(connector.stat("missing")).isEmpty();
        assertThat(server.count("USER")).isEqualTo(2);
    }

    @Test
    void failsReadsThatTheServerDoesNotConfirmOrWhoseSizeChanged() throws IOException {
        open();
        write("a.txt", "hello");
        assertReason(() -> read("a.txt", 4), Reason.CONFLICT);
        assertReason(() -> read("a.txt", 6), Reason.CONFLICT);
        assertReason(() -> {
            try (InputStream in = connector.openRead("a.txt", 4)) {
                in.readNBytes(4);
            }
        }, Reason.CONFLICT);
        assertReason(() -> connector.openRead("missing.txt", -1), Reason.NOT_FOUND);
        Files.createDirectory(server.root.resolve("data/dir"));
        assertReason(() -> connector.openRead("dir", -1), Reason.UNSUPPORTED);
    }

    @Test
    void refusesPathsThatWouldStartAnotherCommand() throws IOException {
        open();
        write("victim.txt", "x");
        for (String path : List.of("a\r\nDELE victim.txt", "a\nDELE victim.txt", "a\rb", "a\0b")) {
            assertThatThrownBy(() -> connector.stat(path)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> write(path, "x")).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> connector.delete(path)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> connector.openRead(path, -1)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> connector.listFiles(path)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(server.count("DELE")).isZero();
        assertThat(server.files()).containsExactly("data/victim.txt");
    }

    @Test
    void handlesUnicodeAndSpaces() throws IOException {
        // Apache FtpServer leaves hidden files out of MLSD.
        checkNames("d/über-日本語.txt", "d/two  spaces.txt", "d/semi; colon=x.txt");
    }

    @Test
    void handlesUnicodeSpacesAndHiddenFilesWithoutMlsd() throws IOException {
        server.likeVsftpd();
        checkNames("d/über-日本語.txt", "d/two  spaces.txt", "d/semi; colon=x.txt", "d/.hidden");
        assertThat(server.commands).anyMatch(command -> command.equals("LIST -a"));
    }

    private void checkNames(String... names) throws IOException {
        open();
        for (String name : names) {
            write(name, name);
            assertThat(read(name, name.getBytes(StandardCharsets.UTF_8).length)).isEqualTo(name);
            assertThat(connector.stat(name)).as(name).hasValueSatisfying(info -> assertThat(info.type()).isEqualTo(EntryType.FILE));
        }
        assertThat(connector.listFiles("d")).filteredOn(info -> info.type() == EntryType.FILE)
                .extracting(ScannedFileInfo::path).containsExactlyInAnyOrder(names);
        for (String name : names) connector.delete(name);
        assertThat(connector.listFiles("d")).extracting(ScannedFileInfo::path).containsExactly("d");
    }

    @Test
    void reportsExactTimesInUtcWithAndWithoutMlsd() throws IOException {
        open();
        write("a.txt", "a");
        var time = Instant.parse("2020-02-03T04:05:06Z");
        Files.setLastModifiedTime(server.root.resolve("data/a.txt"), FileTime.from(time));
        assertThat(connector.stat("a.txt").orElseThrow().lastModifiedAt()).isEqualTo(time);
        assertThat(connector.listFiles("").getFirst().lastModifiedAt()).isEqualTo(time);
        connector.close();
        server.likeVsftpd();
        open();
        assertThat(connector.stat("a.txt").orElseThrow().lastModifiedAt()).isEqualTo(time);
        assertThat(connector.listFiles("").getFirst().lastModifiedAt()).isEqualTo(time);
        connector.close();
        // Without MDTM either, only the listing's coarse time is left.
        server.intercept("MDTM", argument -> "502 Not implemented.");
        open();
        assertThat(connector.stat("a.txt").orElseThrow().lastModifiedAt()).isNotNull();
    }

    @Test
    void hidesStagingFromScansAndLeavesNoneBehind() throws IOException {
        open();
        write("a.txt", "1");
        write("a.txt", "22");
        connector.testAccess();
        assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path).containsExactly("a.txt");
        assertThat(connector.listFiles(".koonj-transfer")).isEmpty();
        assertThat(server.files()).containsExactly("data/a.txt");
    }

    @Test
    void putsTheOldFileBackWhenItCannotBeReplaced() throws IOException {
        open();
        write("a.txt", "old");
        // Rename the upload over the file (refused by the server itself), move the file aside, then fail.
        var renames = new AtomicInteger();
        server.intercept("RNTO", target -> renames.incrementAndGet() == 3 ? "550 Disk error" : null);
        assertReason(() -> write("a.txt", "newer"), Reason.ACCESS_DENIED);
        assertThat(renames).hasValue(4);
        assertThat(read("a.txt", 3)).isEqualTo("old");
        assertThat(server.files()).containsExactly("data/a.txt");
    }

    @Test
    void putsTheOldFileBackWhenTheConnectionBreaksDuringAReplacement() throws IOException {
        open();
        write("a.txt", "old");
        var renames = new AtomicInteger();
        server.intercept("RNTO", target -> renames.incrementAndGet() == 3 ? "" : null);
        assertReason(() -> write("a.txt", "newer"), Reason.COMMUNICATION);
        assertThat(read("a.txt", 3)).isEqualTo("old");
        assertThat(server.files()).containsExactly("data/a.txt");
    }

    @Test
    void putsTheOldFileBackWhenMovingItAsideLosesTheConnection() throws IOException {
        open();
        write("a.txt", "old");
        var renames = new AtomicInteger();
        var logins = new AtomicInteger();
        server.intercept("RNTO", target -> {
            if (renames.incrementAndGet() != 2) return null;
            try {
                Files.move(server.root.resolve("data/a.txt"), server.root.resolve(target.substring(1)));
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
            return "";
        });
        // The first attempt to find out what happened fails too.
        server.intercept("USER", user -> logins.getAndIncrement() == 0 ? "421 Busy" : null);
        assertReason(() -> write("a.txt", "newer"), Reason.COMMUNICATION);
        assertThat(read("a.txt", 3)).isEqualTo("old");
        assertThat(server.files()).containsExactly("data/a.txt");
    }

    @Test
    void acceptsARenameWhoseReplyWasLost() throws IOException {
        open();
        server.intercept("RNTO", target -> {
            try {
                Files.move(server.root.resolve("data/.koonj-transfer").toFile().listFiles()[0].toPath(),
                        server.root.resolve(target.substring(1)));
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
            return "";
        });
        write("a.txt", "hello");
        assertThat(server.files()).containsExactly("data/a.txt");
    }

    @Test
    void reportsRefusedUploadsWithoutTheServersText() throws IOException {
        open();
        server.intercept("STOR", argument -> "552 /secret/path is over quota");
        assertThatThrownBy(() -> write("a.txt", "x")).hasMessageContaining("out of space").hasMessageContaining("552")
                .hasMessageNotContaining("secret");
        server.intercept("STOR", argument -> null);
        write("a.txt", "x");
    }

    @Test
    void refusesDirectoriesAndLinks() throws IOException {
        open();
        write("dir/inner.txt", "x");
        assertReason(() -> write("dir", "x"), Reason.CONFLICT);
        assertReason(() -> connector.delete("dir"), Reason.UNSUPPORTED);
        connector.delete("dir/missing.txt");
        connector.delete("missing/missing.txt");
        // As ProFTPD describes links; Apache FtpServer follows them.
        server.intercept("MLST", path -> "250-Start\n type=OS.unix=slink:/other place/x;size=3;modify=20260102030405; " + path + "\nEnd");
        assertThat(connector.stat("link")).hasValueSatisfying(info -> {
            assertThat(info.type()).isEqualTo(EntryType.SYMLINK);
            assertThat(info.linkTarget()).isEqualTo("/other place/x");
            assertThat(info.sizeBytes()).isZero();
        });
        assertReason(() -> connector.delete("link"), Reason.UNSUPPORTED);
        assertReason(() -> write("link", "x"), Reason.CONFLICT);
    }

    @Test
    void failsScansOfDirectoriesItMayNotList() throws IOException {
        open();
        write("open/a.txt", "x");
        write("closed/b.txt", "x");
        server.intercept("MLSD", path -> path.endsWith("closed") ? "550 Permission denied" : null);
        assertReason(() -> connector.listFiles(""), Reason.ACCESS_DENIED);
        assertThat(connector.listFiles("open")).hasSize(2);
    }

    @Test
    void doesNotTakeInaccessibleEntriesForMissingOnes() throws IOException {
        open();
        write("closed/a.txt", "x");
        // Servers use the same reply for files that are missing, denied, or named in another encoding.
        for (String command : List.of("MLST", "MLSD")) {
            server.intercept(command, path -> path.contains("closed") ? "550 No" : null);
        }
        assertReason(() -> connector.listFiles("closed"), Reason.ACCESS_DENIED);
        assertReason(() -> connector.listFiles(""), Reason.ACCESS_DENIED);
        assertReason(() -> connector.delete("closed"), Reason.ACCESS_DENIED);
        server.intercept("MLST", path -> "450 Busy");
        assertReason(() -> connector.delete("closed/a.txt"), Reason.CONFLICT);
    }

    @Test
    void logsInAgainAfterARefusedDataConnection() throws IOException {
        open(Map.of("max-connections", "1"));
        write("a.txt", "abc");
        var refusals = new AtomicInteger();
        server.intercept("RETR", path -> refusals.getAndIncrement() == 0 ? "522 Session reuse required" : null);
        assertReason(() -> connector.openRead("a.txt", 3), Reason.COMMUNICATION);
        assertThat(read("a.txt", 3)).isEqualTo("abc");
        assertThat(server.count("USER")).isEqualTo(2);
    }

    @Test
    void testsAccessWithNamesItCannotAskFor() throws IOException {
        open();
        Files.createDirectories(server.root.resolve("data"));
        Files.writeString(server.root.resolve("data/a\\b.txt"), "x");
        connector.testAccess();
    }

    @Test
    void letsVisitorsUseTheConnector() throws IOException {
        open(Map.of("max-connections", "1", "connection-wait", "200ms"));
        write("d/a.txt", "a");
        var seen = new ArrayList<String>();
        connector.visitFiles("", info -> {
            try {
                if (info.type() == EntryType.FILE) seen.add(read(info.path(), info.sizeBytes()));
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
        });
        assertThat(seen).containsExactly("a");
    }

    @Test
    void refusesNewWorkAfterClosingButFinishesTransfers() throws IOException {
        open();
        write("a.txt", "abc");
        try (InputStream in = connector.openRead("a.txt", 3)) {
            connector.close();
            assertThat(in.readAllBytes()).hasSize(3);
        }
        assertThatThrownBy(() -> connector.stat("a.txt")).hasMessageContaining("closed");
    }
}
