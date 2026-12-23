package uk.appsthatmatter.storage.connector.box;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorMetrics;
import uk.appsthatmatter.storage.connector.api.ConnectorSettings;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BoxConnectorProviderTest {
    private static final int LARGE = 20 * 1024 * 1024 + 5;

    private final BoxConnectorProvider provider = new BoxConnectorProvider();
    private final CredentialMaterial token = CredentialMaterial.secrets(BoxConnectorProvider.ACCESS_TOKEN,
            Map.of("accessToken", FakeBox.ACCESS_TOKEN));
    private final FakeBox box = new FakeBox();

    @AfterEach
    void stop() { box.close(); }

    private static ConnectionConfig config(String location, String endpoint) {
        return new ConnectionConfig("test", null, location, endpoint, Map.of(), AccessRole.READ_WRITE);
    }

    private static CredentialMaterial client(Map<String, String> changes) {
        var values = new HashMap<>(Map.of("clientId", FakeBox.CLIENT_ID, "clientSecret", FakeBox.CLIENT_SECRET,
                "subjectId", "4242"));
        values.putAll(changes);
        return CredentialMaterial.secrets(BoxConnectorProvider.CLIENT_CREDENTIALS, values);
    }

    /** A context that records the hosts checked, refuses {@code refused}, and does not wait between retries. */
    private static ConnectorContext context(List<String> hosts, String refused, Map<String, String> settings) {
        return new ConnectorContext() {
            @Override public System.Logger logger() { return System.getLogger("test"); }
            @Override public ConnectorMetrics metrics() { return ConnectorMetrics.NOOP; }
            @Override public ConnectorSettings settings() { return ConnectorSettings.of(settings); }
            @Override public Path stagingDirectory() { return null; }
            @Override public void checkHost(String host) throws IOException {
                hosts.add(host);
                if (host.equals(refused)) throw new StorageException(Reason.ACCESS_DENIED, "refused " + host);
            }
        };
    }

    private Connector open() throws IOException { return open(token); }

    private Connector open(CredentialMaterial credentials) throws IOException {
        return Connectors.open(provider, config("0", box.url()), credentials,
                context(new ArrayList<>(), null, Map.of("max-retries", "1")));
    }

    private static ByteArrayInputStream bytes(String text) { return new ByteArrayInputStream(text.getBytes()); }

    private static byte[] large(int seed) {
        byte[] data = new byte[LARGE];
        new java.util.Random(seed).nextBytes(data);
        return data;
    }

    private static void write(Connector connector, String path, String text) throws IOException {
        connector.write(path, bytes(text), text.length(), StorageTier.HOT);
    }

    private static void write(Connector connector, String path, byte[] data) throws IOException {
        connector.write(path, new ByteArrayInputStream(data), data.length, StorageTier.HOT);
    }

    private static String read(Connector connector, String path) throws IOException {
        try (var in = connector.openRead(path, -1)) {
            return new String(in.readAllBytes());
        }
    }

    private static void assertFails(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(StorageException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure.getMessage()).doesNotContain("private details", FakeBox.CLIENT_SECRET, FakeBox.ACCESS_TOKEN);
        });
    }

    // ---- Provider

    @Test
    void describesTheConnector() {
        var descriptor = provider.descriptor();
        assertThat(descriptor.id()).isEqualTo("box");
        assertThat(descriptor.version()).doesNotContain("$");
        assertThat(descriptor.presets()).singleElement().satisfies(preset -> assertThat(preset.id()).isEqualTo("box"));
        assertThat(descriptor.capabilities().kind()).isEqualTo(StorageKind.REMOTE_FS);
        assertThat(descriptor.capabilities().stub()).isEqualTo(StubStrategy.NONE);
        assertThat(descriptor.toJson()).contains("\"cloud\"");
    }

    @Test
    void validatesTheLocationEndpointAndCredentials() {
        assertThat(provider.validate(config("0", null), token)).isEmpty();
        assertThat(provider.validate(config("123456789012", null), client(Map.of()))).isEmpty();
        assertThat(provider.validate(config("123", null), client(Map.of("subjectType", "user")))).isEmpty();
        for (String location : List.of("root", "../1", "1/2", "/Archive")) {
            assertThat(provider.validate(config(location, null), token)).containsExactly(
                    "Enter a folder ID, the number at the end of the folder's URL, or 0 for all files");
        }
        assertThat(provider.validate(config("0", "http://box.example.com"), token))
                .containsExactly("Enter the endpoint as an https URL");
        assertThat(provider.validate(config("0", "http://127.0.0.1:1"), token)).isEmpty();
        assertThat(provider.validate(config("0", null), CredentialMaterial.none())).isNotEmpty();
    }

    @Test
    void openingChecksBothHostsAndNeedsNoNetworkOrSecrets() throws IOException {
        var hosts = new ArrayList<String>();
        var unavailable = CredentialMaterial.secrets(BoxConnectorProvider.CLIENT_CREDENTIALS, () -> {
            throw new IllegalStateException("read too early");
        });
        provider.open(config("7", null), unavailable, context(hosts, null, Map.of())).close();
        assertThat(hosts).containsExactly("api.box.com", "upload.box.com");
        assertThatThrownBy(() -> provider.open(config("7", null), token, context(hosts, "upload.box.com", Map.of())))
                .hasMessage("refused upload.box.com");
    }

    @Test
    void locationsTellAccountsApartOnlyForTheTopFolder() throws IOException {
        assertThat(provider.open(config("7", null), client(Map.of()), ConnectorContext.standalone("box")).location())
                .isEqualTo(provider.open(config("7", null), token, ConnectorContext.standalone("box")).location());
        try (var one = open(); var other = open()) {
            var first = one.location();
            box.userId = "12";
            assertThat(other.location()).isNotEqualTo(first);
        }
    }

    // ---- Credentials

    @Test
    void usesTheClientCredentialsGrantAndReusesItsToken() throws IOException {
        box.validToken = "none";
        try (var connector = open(client(Map.of("subjectType", "user")))) {
            assertThat(box.tokenRequests).isEmpty();
            connector.checkConnectivity();
            write(connector, "a.txt", "a");
        }
        assertThat(box.tokenRequests).singleElement().satisfies(form -> assertThat(form)
                .containsEntry("box_subject_type", "user").containsEntry("box_subject_id", "4242"));
    }

    @Test
    void readsRotatedSecretsWhenATokenIsRejected() throws IOException {
        var values = new HashMap<>(Map.of("clientId", FakeBox.CLIENT_ID, "clientSecret", "old", "subjectId", "1"));
        box.clientSecret = "old";
        try (var connector = open(CredentialMaterial.secrets(BoxConnectorProvider.CLIENT_CREDENTIALS, () -> Map.copyOf(values)))) {
            connector.checkConnectivity();
            box.validToken = "revoked";
            box.clientSecret = "new";
            assertFails(Reason.CREDENTIALS, connector::checkConnectivity);
            values.put("clientSecret", "new");
            connector.checkConnectivity();
        }
        assertThat(box.tokenRequests.getFirst()).containsEntry("box_subject_type", "enterprise");
    }

    @Test
    void reportsRejectedAccessTokens() throws IOException {
        box.validToken = "other";
        try (var connector = open()) {
            assertFails(Reason.CREDENTIALS, connector::checkConnectivity);
        }
    }

    // ---- Paths

    @Test
    void readsMetadataAndReportsWebLinksAsLinks() throws IOException {
        try (var connector = open()) {
            var file = box.file("0", "data.bin", "x");
            var link = box.add("0", "web_link", "intranet", null);
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path, ScannedFileInfo::type, ScannedFileInfo::linkTarget)
                    .containsExactlyInAnyOrder(
                            org.assertj.core.groups.Tuple.tuple("intranet", EntryType.SYMLINK, "box:web_link/" + link.id),
                            org.assertj.core.groups.Tuple.tuple("data.bin", EntryType.FILE, null));
            assertThat(connector.stat("data.bin").orElseThrow().lastModifiedAt())
                    .isEqualTo(java.time.OffsetDateTime.parse(file.modified).toInstant());
            var attributes = connector.attributes("data.bin");
            assertThat(attributes.owner()).isEqualTo("owner@example.com");
            assertThat(attributes.createdBy()).isEqualTo("creator@example.com");
            assertThat(attributes.lastModifiedBy()).isEqualTo("editor@example.com");
            assertThat(attributes.createdAt()).isEqualTo(Instant.parse("2024-05-06T14:08:09Z"));
            assertFails(Reason.UNSUPPORTED, () -> connector.openRead("intranet", -1));
            assertFails(Reason.UNSUPPORTED, () -> connector.delete("intranet"));
            assertFails(Reason.CONFLICT, () -> write(connector, "intranet", "x"));
        }
    }

    @Test
    void deletesOnlyFilesAndIgnoresMissingOnes() throws IOException {
        try (var connector = open()) {
            write(connector, "a/f.txt", "one");
            assertFails(Reason.UNSUPPORTED, () -> connector.delete("a"));
            assertFails(Reason.UNSUPPORTED, () -> connector.delete(""));
            connector.delete("a/f.txt");
            connector.delete("a/f.txt");
            connector.delete("nowhere/f.txt");
            assertThat(connector.listFiles("a")).extracting(ScannedFileInfo::path).containsExactly("a");
            assertThat(connector.listFiles("a/f.txt")).isEmpty();
        }
    }

    @Test
    void refusesNamesBoxConfusesWithAnother() throws IOException {
        try (var connector = open()) {
            write(connector, "Report.txt", "original");
            assertThat(connector.stat("report.txt")).isEmpty();
            assertFails(Reason.CONFLICT, () -> write(connector, "report.txt", "other"));
            assertFails(Reason.CONFLICT, () -> write(connector, "report.txt", large(1)));
            assertThat(read(connector, "Report.txt")).isEqualTo("original");
            write(connector, "Docs/a.txt", "a");
            assertFails(Reason.CONFLICT, () -> write(connector, "docs/b.txt", "b"));
            assertFails(Reason.CONFLICT, () -> write(connector, "Docs", "a folder"));
            assertFails(Reason.CONFLICT, () -> write(connector, "Report.txt/inside.txt", "a file"));
            assertFails(Reason.UNSUPPORTED, () -> write(connector, "trailing ", "x"));
        }
    }

    @Test
    void looksUpFoldersAgainOnceTheyMove() throws IOException {
        try (var connector = open()) {
            write(connector, "a/b/one.txt", "1");
            var a = box.named("a");
            var b = box.named("b");

            // Deleted: a new folder is made, and nothing goes into the one in the trash.
            box.trash(b);
            assertThat(connector.stat("a/b/one.txt")).isEmpty();
            assertThat(connector.listFiles("a/b")).isEmpty();
            write(connector, "a/b/two.txt", "2");
            assertThat(box.named("two.txt").parent).isNotEqualTo(b.id);

            // Renamed, with another folder created in its place.
            a.name = "old";
            var replacement = box.folder("0", "a");
            assertThat(connector.stat("a/b/two.txt")).isEmpty();
            write(connector, "a/three.txt", "3");
            assertThat(box.named("three.txt").parent).isEqualTo(replacement.id);
            assertThat(read(connector, "old/b/two.txt")).isEqualTo("2");

            // Moved elsewhere.
            replacement.parent = a.id;
            assertThat(connector.stat("a/three.txt")).isEmpty();
            assertThat(read(connector, "old/a/three.txt")).isEqualTo("3");
        }
    }

    @Test
    void findsAFileAgainOnceItIsReplacedByAnother() throws IOException {
        try (var connector = open()) {
            write(connector, "f.txt", "first");
            box.trash(box.named("f.txt"));
            box.file("0", "f.txt", "second");
            assertThat(read(connector, "f.txt")).isEqualTo("second");
        }
    }

    @Test
    void knownFilesAreFoundWithoutListing() throws IOException {
        try (var connector = open()) {
            write(connector, "f.txt", "x");
            int listings = box.count("GET /2.0/folders/0/items");
            connector.stat("f.txt");
            read(connector, "f.txt");
            assertThat(box.count("GET /2.0/folders/0/items")).isEqualTo(listings);
        }
    }

    @Test
    void aMissingLocationIsNotAnEmptyFolder() throws IOException {
        try (var connector = Connectors.open(provider, config("999", box.url()), token, ConnectorContext.standalone("box"))) {
            assertFails(Reason.NOT_FOUND, connector::checkConnectivity);
            assertFails(Reason.NOT_FOUND, () -> connector.listFiles(""));
        }
    }

    // ---- Uploads

    @Test
    void replacingAFileAddsAVersion() throws IOException {
        try (var connector = open()) {
            write(connector, "f.bin", "one");
            var file = box.named("f.bin");
            write(connector, "f.bin", "two!");
            byte[] big = large(2);
            write(connector, "f.bin", big);
            assertThat(box.named("f.bin")).isSameAs(file);
            assertThat(file.versions).hasSize(2);
            assertThat(file.content).isEqualTo(big);
        }
    }

    @Test
    void writesEmptyFilesAndUnusualNames() throws IOException {
        try (var connector = open()) {
            String name = "Ünïcode \"quoted\" & 100%.txt";
            write(connector, name, "");
            assertThat(connector.stat(name).orElseThrow().sizeBytes()).isZero();
            assertThat(read(connector, name)).isEmpty();
        }
    }

    @Test
    void replacesAFileThatAppearsAfterTheCheck() throws IOException {
        try (var connector = open()) {
            var file = box.file("0", "f.txt", "theirs");
            box.blindChecks.set(1);
            write(connector, "f.txt", "ours");
            assertThat(new String(file.content)).isEqualTo("ours");
        }
    }

    @Test
    void waitsForBoxToAssembleUploadsAndPrepareDownloads() throws IOException {
        box.commitsPending.set(2);
        box.downloadsPending.set(2);
        try (var connector = open()) {
            byte[] big = large(3);
            write(connector, "big.bin", big);
            try (var in = connector.openRead("big.bin", LARGE)) {
                assertThat(in.readAllBytes()).isEqualTo(big);
            }
        }
        assertThat(box.sessions).isEmpty();
        assertThat(box.count("POST /api/2.0/files/upload_sessions/")).isEqualTo(3);
    }

    @Test
    void givesUpOnUploadsBoxNeverAssembles() throws IOException {
        box.commitsPending.set(1000);
        try (var connector = Connectors.open(provider, config("0", box.url()), token,
                context(new ArrayList<>(), null, Map.of("processing-timeout", "300ms")))) {
            assertFails(Reason.COMMUNICATION, () -> write(connector, "big.bin", large(4)));
            assertThat(connector.stat("big.bin")).isEmpty();
        }
        assertThat(box.sessions).isEmpty();
    }

    @Test
    void failedUploadsLeaveNothingBehind() throws IOException {
        try (var connector = open()) {
            box.failParts.set(1);
            assertFails(Reason.OTHER, () -> write(connector, "big.bin", large(5)));
            box.failUploads.set(2);
            assertFails(Reason.OTHER, () -> write(connector, "small.txt", "x"));
            assertThat(connector.listFiles("")).isEmpty();
            assertThat(box.sessions).isEmpty();
        }
    }

    @Test
    void retriesFailedUploads() throws IOException {
        try (var connector = open()) {
            box.failUploads.set(1);
            write(connector, "small.txt", "x");
            assertThat(read(connector, "small.txt")).isEqualTo("x");
        }
    }

    @Test
    void followsChangesMadeDuringAnUpload() throws IOException {
        try (var connector = open()) {
            // Created by someone else: the upload becomes its next version.
            byte[] big = large(8);
            box.beforeStore = () -> box.file("0", "created.bin", "theirs");
            write(connector, "created.bin", big);
            assertThat(box.named("created.bin").content).isEqualTo(big);
            assertThat(box.named("created.bin").versions).hasSize(1);
            assertThat(box.sessions).isEmpty();

            // Deleted: the upload becomes a new file.
            write(connector, "deleted.txt", "old");
            var deleted = box.named("deleted.txt");
            box.beforeStore = () -> box.trash(deleted);
            write(connector, "deleted.txt", "new");
            assertThat(box.named("deleted.txt")).isNotSameAs(deleted);
            assertThat(read(connector, "deleted.txt")).isEqualTo("new");

            // Moved: the moved file keeps its content, and the write fails.
            write(connector, "moved.txt", "old");
            var moved = box.named("moved.txt");
            String elsewhere = box.folder("0", "elsewhere").id;
            box.beforeStore = () -> moved.parent = elsewhere;
            assertFails(Reason.CONFLICT, () -> write(connector, "moved.txt", "new"));
            assertThat(new String(moved.content)).isEqualTo("old");
        }
    }

    @Test
    void refusesToReadAFileWhoseSizeChanged() throws IOException {
        try (var connector = open()) {
            write(connector, "f.txt", "12345");
            assertFails(Reason.CONFLICT, () -> connector.openRead("f.txt", 4));
        }
    }

    @Test
    void recoversFromLostResponses() throws IOException {
        try (var connector = open()) {
            box.losePartResponses.set(1);
            byte[] big = large(6);
            write(connector, "part.bin", big);
            assertThat(box.named("part.bin").content).isEqualTo(big);

            box.loseUploadResponses.set(1);
            write(connector, "commit.bin", big);
            assertThat(box.named("commit.bin").content).isEqualTo(big);

            box.loseUploadResponses.set(1);
            write(connector, "small.txt", "x");
            assertThat(read(connector, "small.txt")).isEqualTo("x");
        }
    }

    @Test
    void removesOrRevertsContentThatDiffers() throws IOException {
        try (var connector = open()) {
            box.corruptUploads.set(1);
            assertFails(Reason.OTHER, () -> write(connector, "new.txt", "x"));
            assertThat(connector.stat("new.txt")).isEmpty();

            write(connector, "old.txt", "good");
            box.corruptUploads.set(1);
            assertFails(Reason.OTHER, () -> write(connector, "old.txt", "better"));
            assertThat(read(connector, "old.txt")).isEqualTo("good");
        }
    }

    @Test
    void sendsCredentialsOnlyToTrustedUploadHosts() throws IOException {
        box.sessionHost = "https://upload.example.com";
        try (var connector = open()) {
            assertThatThrownBy(() -> write(connector, "big.bin", large(7)))
                    .hasMessage("Box sent an upload address on an unexpected host");
        }
    }

    // ---- Downloads

    @Test
    void checksDownloadHostsAndRefusesOtherSchemes() throws IOException {
        box.file("0", "f.txt", "x");
        var hosts = new ArrayList<String>();
        try (var connector = Connectors.open(provider, config("0", box.url()), token,
                context(hosts, "metadata.internal", Map.of()))) {
            assertThat(read(connector, "f.txt")).isEqualTo("x");
            assertThat(hosts).containsExactly("127.0.0.1", "127.0.0.1");
            box.downloadTarget = "https://metadata.internal/latest";
            assertThatThrownBy(() -> connector.openRead("f.txt", 1)).hasMessage("refused metadata.internal");
            box.downloadTarget = "http://files.example.com/x";
            assertThatThrownBy(() -> connector.openRead("f.txt", 1))
                    .hasMessage("Box sent an address that is not an https URL");
        }
    }

    @Test
    void retriesRateLimits() throws IOException {
        box.throttle.set(2);
        try (var connector = Connectors.open(provider, config("0", box.url()), token, ConnectorContext.standalone("box"))) {
            connector.checkConnectivity();
        }
        assertThat(box.throttle).hasValue(0);
    }
}
