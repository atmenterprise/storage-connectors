package uk.appsthatmatter.storage.connector.dropbox;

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
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.rest.Json;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DropboxConnectorProviderTest {
    private static final CredentialMaterial TOKEN = token(FakeDropbox.ACCESS_TOKEN);
    private static final CredentialMaterial TEAM_TOKEN = token(FakeDropbox.TEAM_TOKEN);

    private final DropboxConnectorProvider provider = new DropboxConnectorProvider();
    private final FakeDropbox dropbox = new FakeDropbox();

    @AfterEach
    void stop() { dropbox.close(); }

    private static CredentialMaterial token(String value) {
        return CredentialMaterial.secrets(DropboxConnectorProvider.ACCESS_TOKEN, Map.of("token", value));
    }

    private static ConnectionConfig config(String preset, String location, String endpoint, Map<String, Object> options) {
        return new ConnectionConfig("test", preset, location, endpoint, options, AccessRole.READ_WRITE);
    }

    private Connector open(String preset, String location, Map<String, Object> options, CredentialMaterial credentials)
            throws IOException {
        return Connectors.open(provider, config(preset, location, dropbox.url(), options), credentials,
                ConnectorContext.standalone("dropbox"));
    }

    private Connector personal(String location) throws IOException { return open("personal", location, Map.of(), TOKEN); }

    private static void write(Connector connector, String path, byte[] bytes) throws IOException {
        connector.write(path, new ByteArrayInputStream(bytes), bytes.length, StorageTier.HOT);
    }

    private static byte[] read(Connector connector, String path) throws IOException {
        try (var in = connector.openRead(path, -1)) {
            return in.readAllBytes();
        }
    }

    private static byte[] random(int size) {
        byte[] bytes = new byte[size];
        new Random(size).nextBytes(bytes);
        return bytes;
    }

    private static void assertFails(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, Reason reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(StorageException.class,
                failure -> assertThat(failure.reason()).as(failure.getMessage()).isEqualTo(reason))
                .hasMessageNotContaining("private details");
    }

    private long calls(String route) { return dropbox.calls.stream().filter(("/2/files/" + route)::equals).count(); }

    // ---- Provider

    @Test
    void describesItsPresets() {
        assertThat(provider.descriptor().presets()).containsExactly(Preset.of("personal", "Dropbox", "cloud"),
                Preset.of("business", "Dropbox for teams", "users"));
        assertThat(provider.descriptor().version()).matches("\\d+\\.\\d+\\.\\d+.*");
    }

    @Test
    void validatesFoldersEndpointsAndTeamOptions() {
        assertThat(provider.validate(config("personal", "/Archive", null, Map.of()), TOKEN)).isEmpty();
        assertThat(provider.validate(config(null, "/", null, Map.of()), TOKEN)).isEmpty();
        assertThat(provider.validate(config("personal", "Archive", null, Map.of()), TOKEN)).singleElement().asString()
                .contains("starts with /");
        assertThat(provider.validate(config("personal", "/a/../b", null, Map.of()), TOKEN)).isNotEmpty();
        assertThat(provider.validate(config("personal", "/a", "http://proxy.example.com", Map.of()), TOKEN))
                .containsExactly("Enter the Dropbox endpoint as an https URL");
        assertThat(provider.validate(config("personal", "/a", "http://127.0.0.1:8080", Map.of()), TOKEN)).isEmpty();

        Map<String, Object> member = Map.of("teamMemberId", FakeDropbox.MEMBER);
        assertThat(provider.validate(config("business", "/a", null, member), TEAM_TOKEN)).isEmpty();
        assertThat(provider.validate(config("business", "/a", null, Map.of("namespaceId", "300")), TOKEN)).isEmpty();
        assertThat(provider.validate(config("personal", "/a", null, member), TOKEN)).singleElement().asString()
                .contains("teams preset");
        assertThat(provider.validate(config(null, "/a", null, member), TOKEN)).singleElement().asString()
                .contains("teams preset");
        assertThat(provider.validate(config("personal", "/a", null, Map.of("asAdmin", false)), TOKEN)).isEmpty();
        assertThat(provider.validate(config("business", "/a", null, Map.of("asAdmin", true)), TOKEN)).singleElement()
                .asString().contains("team member ID");
        assertThat(provider.validate(config("business", "/a", null, Map.of("teamMemberId", "x\r\nHost: y")), TOKEN)).isNotEmpty();
    }

    @Test
    void checksBothHostsAndMakesNoCallsWhenOpened() throws IOException {
        var hosts = new ArrayList<String>();
        var context = new ConnectorContext() {
            @Override
            public System.Logger logger() { return System.getLogger("test"); }

            @Override
            public ConnectorMetrics metrics() { return ConnectorMetrics.NOOP; }

            @Override
            public ConnectorSettings settings() { return ConnectorSettings.EMPTY; }

            @Override
            public void checkHost(String host) { hosts.add(host); }

            @Override
            public Path stagingDirectory() { return null; }
        };
        Connectors.open(provider, config("personal", "/a", null, Map.of()), TOKEN, context).close();
        assertThat(hosts).containsExactly("api.dropboxapi.com", "content.dropboxapi.com");
        Connectors.open(provider, config("business", "/a", dropbox.url(), Map.of()), TOKEN, context).close();
        assertThat(dropbox.calls).isEmpty();
    }

    @Test
    void refusesChunkSizesThatDropboxDoesNotTake() {
        for (String size : List.of("1000", "5000000", "159383552")) {
            var context = ConnectorContext.standalone("dropbox", ConnectorSettings.of(Map.of("chunk-size", size)));
            assertFails(() -> Connectors.open(provider, config("personal", "/a", null, Map.of()), TOKEN, context),
                    Reason.INVALID_CONFIGURATION);
        }
    }

    // ---- Credentials

    @Test
    void refreshesTokensWithAndWithoutAnAppSecret() throws IOException {
        var pkce = CredentialMaterial.secrets(DropboxConnectorProvider.REFRESH_TOKEN,
                Map.of("appKey", FakeDropbox.APP_KEY, "refreshToken", FakeDropbox.PKCE_REFRESH_TOKEN));
        try (var connector = open("personal", "/a", Map.of(), pkce)) {
            write(connector, "x.txt", new byte[]{1});
            assertThat(connector.stat("x.txt")).isPresent();
            assertThat(dropbox.tokensIssued()).as("the token is reused").isEqualTo(1);
            dropbox.expiredToken = "refreshed-1";
            assertThat(connector.stat("x.txt")).isPresent();
            assertThat(dropbox.tokensIssued()).isEqualTo(2);
        }
        var wrong = CredentialMaterial.secrets(DropboxConnectorProvider.REFRESH_TOKEN,
                Map.of("appKey", FakeDropbox.APP_KEY, "appSecret", "no", "refreshToken", FakeDropbox.REFRESH_TOKEN));
        try (var connector = open("personal", "/a", Map.of(), wrong)) {
            assertFails(connector::checkConnectivity, Reason.CREDENTIALS);
        }
    }

    @Test
    void readsRotatedAccessTokens() throws IOException {
        var secrets = new HashMap<>(Map.of("token", "old"));
        var rotating = CredentialMaterial.secrets(DropboxConnectorProvider.ACCESS_TOKEN, () -> secrets);
        try (var connector = open("personal", "/", Map.of(), rotating)) {
            assertFails(connector::checkConnectivity, Reason.CREDENTIALS);
            secrets.put("token", FakeDropbox.ACCESS_TOKEN);
            connector.checkConnectivity();
        }
    }

    @Test
    void namesTheMissingPermission() throws IOException {
        dropbox.missingScope = "files.metadata.read";
        try (var connector = personal("/a")) {
            assertThatThrownBy(connector::checkConnectivity).hasMessageContaining("files.metadata.read")
                    .isInstanceOfSatisfying(StorageException.class, failure -> assertThat(failure.reason()).isEqualTo(Reason.ACCESS_DENIED));
        }
    }

    // ---- Paths

    @Test
    void keepsNonAsciiNamesAndTheirCase() throws IOException {
        try (var connector = personal("/Büro")) {
            String path = "Größe/日本 \"x\" 😀\u007f.txt";
            write(connector, path, new byte[]{1, 2});
            assertThat(read(connector, path)).containsExactly(1, 2);
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path).containsExactly("Größe", path);
        }
    }

    @Test
    void treatsPathsThatDifferInCaseAsOneFile() throws IOException {
        try (var connector = personal("/Archive")) {
            write(connector, "Reports/Q3.txt", new byte[]{1});
            write(connector, "reports/q3.TXT", new byte[]{2});
            assertThat(read(connector, "Reports/Q3.txt")).containsExactly(2);
            assertThat(connector.listFiles("")).filteredOn(info -> info.type() == EntryType.FILE).hasSize(1);
            assertThat(connector.location().path()).isEqualTo("/archive");
        }
    }

    @Test
    void worksAtTheRootOfTheAccount() throws IOException {
        try (var connector = personal("/")) {
            connector.checkConnectivity();
            for (String name : List.of("a", "b", "c", "d", "e")) write(connector, name + ".txt", new byte[]{1});
            connector.testAccess();
            assertThat(connector.listFiles("")).as("all pages, without the staging folder").hasSize(5);
            assertThat(connector.stat("")).hasValueSatisfying(info -> assertThat(info.type()).isEqualTo(EntryType.DIRECTORY));
        }
    }

    @Test
    void skipsCloudDocumentsAndReportsLinks() throws IOException {
        dropbox.put(FakeDropbox.HOME, "/a/notes.gdoc", new byte[0], Json.object().put("is_downloadable", false));
        var link = Json.object();
        link.putObject("symlink_info").put("target", "/elsewhere");
        dropbox.put(FakeDropbox.HOME, "/a/link", new byte[0], link);
        try (var connector = personal("/a")) {
            assertThat(connector.listFiles("")).singleElement().satisfies(info -> {
                assertThat(info.type()).isEqualTo(EntryType.SYMLINK);
                assertThat(info.linkTarget()).isEqualTo("/elsewhere");
            });
            assertThat(connector.stat("notes.gdoc")).isEmpty();
            assertFails(() -> connector.delete("notes.gdoc"), Reason.UNSUPPORTED);
            assertFails(() -> connector.delete("link"), Reason.UNSUPPORTED);
            assertFails(() -> connector.openRead("notes.gdoc", -1), Reason.UNSUPPORTED);
            assertFails(() -> connector.openRead("link", -1), Reason.UNSUPPORTED);
        }
    }

    @Test
    void reportsEntriesThatChangeDuringAScanOnce() throws IOException {
        dropbox.repeatEntries = true;
        try (var connector = personal("/a")) {
            for (String name : List.of("one/1.txt", "one/2.txt", "one/3.txt", "two/4.txt")) write(connector, name, new byte[]{1});
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path)
                    .containsExactlyInAnyOrder("one", "one/1.txt", "one/2.txt", "one/3.txt", "two", "two/4.txt");
        }
    }

    @Test
    void scansPastFoldersWithoutAccess() throws IOException {
        var closed = Json.object();
        closed.putObject("sharing_info").put("no_access", true);
        dropbox.put(FakeDropbox.HOME, "/a/open/x.txt", new byte[]{1}, Json.object());
        dropbox.namespaces.get(FakeDropbox.HOME).put("/a/closed", new FakeDropbox.Node("closed", null, null, null, closed));
        try (var connector = personal("/a")) {
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path)
                    .containsExactlyInAnyOrder("closed", "open", "open/x.txt");
        }
    }

    // ---- Failures

    @Test
    void tellsConflictsFromMissingFiles() throws IOException {
        try (var connector = personal("/a")) {
            write(connector, "folder/file.txt", new byte[]{1});
            assertFails(() -> write(connector, "folder", new byte[]{1}), Reason.CONFLICT);
            assertFails(() -> write(connector, "folder/file.txt/below.txt", new byte[]{1}), Reason.CONFLICT);
            assertFails(() -> write(connector, "trailing ", new byte[]{1}), Reason.INVALID_CONFIGURATION);
            assertFails(() -> connector.openRead("missing.txt", -1), Reason.NOT_FOUND);
            assertFails(() -> connector.delete("folder"), Reason.UNSUPPORTED);
            connector.delete("missing.txt");
            assertThat(connector.listFiles("missing")).isEmpty();
            assertThat(read(connector, "folder/file.txt")).containsExactly(1);
        }
    }

    @Test
    void retriesThrottledAndBusyRequests() throws IOException {
        try (var connector = personal("/a")) {
            dropbox.rateLimits.set(2);
            dropbox.busyWrites.set(2);
            write(connector, "x.txt", new byte[]{1});
            assertThat(read(connector, "x.txt")).containsExactly(1);
            assertThat(calls("upload")).isEqualTo(5);
        }
    }

    // ---- Uploads

    @Test
    void continuesWhenTheAnswersToChunksAreLost() throws IOException {
        byte[] data = random(DropboxConnector.DEFAULT_CHUNK_SIZE * 2 + 5);
        try (var connector = personal("/a")) {
            dropbox.lostAppends.set(2);
            write(connector, "big.bin", data);
            assertThat(read(connector, "big.bin")).isEqualTo(data);
            assertThat(calls("upload_session/append_v2")).as("three chunks and two repeats").isEqualTo(5);
        }
    }

    @Test
    void recognisesACommitWhoseAnswerWasLost() throws IOException {
        byte[] data = random(DropboxConnector.DEFAULT_CHUNK_SIZE + 1);
        try (var connector = personal("/a")) {
            dropbox.lostFinishes.set(1);
            write(connector, "big.bin", data);
            assertThat(read(connector, "big.bin")).isEqualTo(data);
        }
    }

    @Test
    void failedSessionsKeepThePreviousFile() throws IOException {
        byte[] data = random(DropboxConnector.DEFAULT_CHUNK_SIZE + 1);
        try (var connector = personal("/a")) {
            write(connector, "old.bin", new byte[]{1});
            dropbox.failedAppends.set(2);
            assertFails(() -> write(connector, "old.bin", data), Reason.OTHER);
            assertFails(() -> write(connector, "new.bin", data), Reason.OTHER);
            assertThat(read(connector, "old.bin")).containsExactly(1);
            assertThat(connector.stat("new.bin")).isEmpty();
        }
    }

    @Test
    void removesFilesThatWereStoredWrongly() throws IOException {
        try (var connector = personal("/a")) {
            dropbox.corruptedUploads.set(1);
            assertFails(() -> write(connector, "x.txt", new byte[]{1, 2}), Reason.OTHER);
            assertThat(connector.stat("x.txt")).isEmpty();

            write(connector, "x.txt", new byte[]{7});
            dropbox.corruptedUploads.set(1);
            assertFails(() -> write(connector, "x.txt", new byte[]{1, 2}), Reason.OTHER);
            assertThat(read(connector, "x.txt")).as("the previous file is back").containsExactly(7);
        }
    }

    // ---- Teams

    @Test
    void reachesTheTeamSpaceTeamFoldersAndTheHomeFolder() throws IOException {
        Map<String, Object> member = Map.of("teamMemberId", FakeDropbox.MEMBER);
        Map<String, Object> folder = Map.of("teamMemberId", FakeDropbox.MEMBER, "asAdmin", true, "namespaceId", FakeDropbox.TEAM_FOLDER);
        try (var space = open("business", "/", member, TEAM_TOKEN); var team = open("business", "/", folder, TEAM_TOKEN);
             var home = personal("/")) {
            write(space, "space.txt", new byte[]{1});
            write(team, "team.txt", new byte[]{1});
            write(home, "home.txt", new byte[]{1});
            assertThat(space.listFiles("")).extracting(ScannedFileInfo::path).containsExactly("space.txt");
            assertThat(team.listFiles("")).extracting(ScannedFileInfo::path).containsExactly("team.txt");
            assertThat(home.listFiles("")).extracting(ScannedFileInfo::path).containsExactly("home.txt");
            assertThat(space.location().namespace()).isEqualTo("dropbox:200");
            assertThat(team.location().namespace()).isEqualTo("dropbox:300");
            assertThat(home.location().namespace()).isEqualTo("dropbox:100");
        }
    }

    @Test
    void followsAccountsToANewTeamSpace() throws IOException {
        try (var connector = open("business", "/", Map.of(), TOKEN)) {
            write(connector, "a.txt", new byte[]{1});
            dropbox.rootNamespace = "201";
            write(connector, "b.txt", new byte[]{1});
            assertThat(dropbox.namespaces.get("201")).containsOnlyKeys("/b.txt");
            assertThat(connector.location().namespace()).isEqualTo("dropbox:201");
        }
    }

    @Test
    void reportsNamespacesAndMembersWithoutAccess() throws IOException {
        try (var connector = open("business", "/", Map.of("namespaceId", "999"), TOKEN)) {
            assertFails(connector::checkConnectivity, Reason.ACCESS_DENIED);
        }
        try (var connector = open("business", "/", Map.of("teamMemberId", "dbmid:other"), TEAM_TOKEN)) {
            assertFails(connector::checkConnectivity, Reason.CREDENTIALS);
        }
    }

    @Test
    void escapesHeadersAsDropboxDocuments() {
        assertThat(DropboxApi.headerSafe(Json.object().put("field", "some_üñîcødé_and_\u007f")))
                .isEqualTo("{\"field\":\"some_\\u00fc\\u00f1\\u00eec\\u00f8d\\u00e9_and_\\u007f\"}");
    }
}
