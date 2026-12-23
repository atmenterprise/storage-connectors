package uk.appsthatmatter.storage.connector.webdav;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class WebDavConnectorProviderTest {
    private final WebDavConnectorProvider provider = new WebDavConnectorProvider();
    private final FakeWebDav server = new FakeWebDav();
    private final CredentialMaterial user = basic(server.password);

    @AfterEach
    void stop() { server.close(); }

    private static CredentialMaterial basic(String password) {
        return CredentialMaterial.secrets(WebDavConnectorProvider.BASIC,
                Map.of("username", FakeWebDav.USER, "password", password));
    }

    private static ConnectionConfig config(String location, String endpoint) {
        return new ConnectionConfig("test", null, location, endpoint, Map.of(), AccessRole.READ_WRITE);
    }

    private Connector open() throws IOException {
        return Connectors.open(provider, config("/", server.url()), user, ConnectorContext.standalone("webdav",
                ConnectorSettings.of(Map.of("max-retries", "0"))));
    }

    private static ByteArrayInputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private static void fails(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(StorageException.class, failure -> {
            assertThat(failure.reason()).as(failure.getMessage()).isEqualTo(reason);
            assertThat(failure).hasMessageNotContaining("private");
        });
    }

    private static String response(String href, String rest) {
        return "<d:response><d:href>" + href + "</d:href>" + rest + "</d:response>";
    }

    private static String file(String href) {
        return response(href, "<d:propstat><d:prop><d:resourcetype/><d:getcontentlength>1</d:getcontentlength></d:prop>"
                + "<d:status>HTTP/1.1 200 OK</d:status></d:propstat>");
    }

    private static String folder(String href) {
        return response(href, "<d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop>"
                + "<d:status>HTTP/1.1 200 OK</d:status></d:propstat>");
    }

    private void answer(String method, int status, String... responses) {
        server.answers.put(method, Map.entry(status,
                "<d:multistatus xmlns:d=\"DAV:\">" + String.join("", responses) + "</d:multistatus>"));
    }

    private void nothingStaged() {
        assertThat(server.nodes.keySet()).noneMatch(path -> path.contains(".koonj-transfer/"));
    }

    // ---- Descriptor and validation

    @Test
    void describesItsPresets() {
        assertThat(provider.descriptor().presets()).extracting(Preset::id, Preset::icon).containsExactly(
                tuple("webdav", "network"), tuple("nextcloud", "cloud"), tuple("owncloud", "cloud"));
        assertThat(provider.descriptor().version()).isEqualTo(WebDavConnectorProvider.VERSION).doesNotContain("$");
    }

    @Test
    void validatesUrlsFoldersAndCredentials() {
        assertThat(provider.validate(config("/archive", "https://files.example.com/dav/"), user)).isEmpty();
        assertThat(provider.validate(config("/", "http://localhost:8080"), user)).isEmpty();
        assertThat(provider.validate(config("/archive", "http://files.example.com/dav"), user))
                .containsExactly("Enter the WebDAV URL as an https URL");
        assertThat(provider.validate(config("/archive", "https://alice:pw@files.example.com/dav"), user)).hasSize(1);
        assertThat(provider.validate(config("/archive", "https://files.example.com/a/../b"), user))
                .containsExactly("Enter the WebDAV URL without . or .. segments");
        assertThat(provider.validate(config("/archive", null), user)).singleElement().asString().contains("https://");
        assertThat(provider.validate(new ConnectionConfig("test", "nextcloud", "/", null, Map.of(), AccessRole.READ), user))
                .singleElement().asString().contains("/remote.php/dav/files/");
        for (String location : new String[]{"archive", "", "/a/../b"}) {
            assertThat(provider.validate(config(location, "https://files.example.com/dav"), user)).as(location)
                    .containsExactly("Enter a folder below the WebDAV URL, such as /archive, or / for all of it");
        }
        assertThat(provider.validate(config("/", "https://files.example.com/dav"), CredentialMaterial.none())).isNotEmpty();
    }

    @Test
    void checksTheHostAndMakesNoRequestsWhenOpened() throws IOException {
        open().close();
        assertThat(server.requests).isEmpty();
        var refusing = new ConnectorContext() {
            private final ConnectorContext standalone = ConnectorContext.standalone("webdav");

            @Override
            public System.Logger logger() { return standalone.logger(); }

            @Override
            public ConnectorMetrics metrics() { return standalone.metrics(); }

            @Override
            public ConnectorSettings settings() { return standalone.settings(); }

            @Override
            public Path stagingDirectory() { return null; }

            @Override
            public void checkHost(String host) throws IOException { throw new IOException("refused " + host); }
        };
        assertThatThrownBy(() -> Connectors.open(provider, config("/", server.url()), user, refusing))
                .hasMessage("refused 127.0.0.1");
    }

    @Test
    void reportsTheWholePathAsItsLocation() throws IOException {
        try (var connector = Connectors.open(provider, config("/a/b/", server.url()), user, ConnectorContext.standalone("webdav"))) {
            assertThat(connector.location().path()).isEqualTo("/dav files/a/b");
            assertThat(connector.location().namespace()).startsWith("webdav:http://127.0.0.1:");
        }
    }

    // ---- Credentials

    @Test
    void readsThePasswordForEveryRequestAndReportsRejectedOnes() throws IOException {
        var password = new AtomicReference<>(server.password);
        var rotating = CredentialMaterial.secrets(WebDavConnectorProvider.BASIC,
                () -> Map.of("username", FakeWebDav.USER, "password", password.get()));
        try (var connector = Connectors.open(provider, config("/", server.url()), rotating, ConnectorContext.standalone("webdav"))) {
            connector.checkConnectivity();
            server.password = "rotated";
            fails(Reason.CREDENTIALS, connector::checkConnectivity);
            password.set("rotated");
            connector.checkConnectivity();
        }
    }

    // ---- Listings

    @Test
    void handlesNamesThatNeedEncoding() throws IOException {
        try (var connector = open()) {
            String name = "a b/100% & <ü> #1?.txt";
            connector.write(name, bytes("x"), 1, StorageTier.HOT);
            connector.write("a b/%41", bytes("yy"), 2, StorageTier.HOT);
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path, ScannedFileInfo::sizeBytes)
                    .containsExactlyInAnyOrder(tuple("a b", 0L), tuple(name, 1L), tuple("a b/%41", 2L));
            connector.delete(name);
            assertThat(connector.stat(name)).isEmpty();
        }
    }

    @Test
    void readsHrefsThatAreAbsoluteUrls() throws IOException {
        server.folder("/d");
        server.file("/d/f", "x");
        try (var connector = open()) {
            // As sent by a server that does not know the port and scheme of the proxy in front of it.
            server.hrefPrefix = "https://127.0.0.1";
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path).containsExactly("d", "d/f");
            server.hrefPrefix = "http://elsewhere.example.com";
            fails(Reason.OTHER, () -> connector.listFiles(""));
        }
        assertThat(server.requests).noneMatch(request -> request.contains("infinity"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/etc/passwd", "/dav%20files/../secret", "/dav%20files/%2e%2e", "/dav%20files/a%2Fb", "/",
            "relative", "//elsewhere.example.com/dav%20files/f", "/dav%20files/bad%FFname"})
    void neverFollowsAddressesOutsideTheFolder(String href) throws IOException {
        try (var connector = open()) {
            answer("PROPFIND", 207, folder("/dav%20files/"), folder(href));
            fails(Reason.OTHER, () -> connector.listFiles(""));
            assertThat(server.requests).allMatch(request -> request.equals("PROPFIND /dav%20files/"));
        }
    }

    @Test
    void ignoresDeeperEntriesAndOnesThatVanished() throws IOException {
        try (var connector = open()) {
            answer("PROPFIND", 207, folder("/dav%20files"), file("/dav%20files/a?x=1"), file("/dav%20files/d/deep"),
                    response("/dav%20files/gone", "<d:status>HTTP/1.1 404 Not Found</d:status>"));
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path).containsExactly("a");
        }
    }

    @Test
    void reportsFailuresInsideMultiStatusListings() throws IOException {
        try (var connector = open()) {
            answer("PROPFIND", 207, folder("/dav%20files/"),
                    response("/dav%20files/x", "<d:status>HTTP/1.1 403 private</d:status>"));
            fails(Reason.ACCESS_DENIED, () -> connector.listFiles(""));
            answer("PROPFIND", 207, folder("/dav%20files/"), response("/dav%20files/x",
                    "<d:propstat><d:prop><d:getcontentlength/></d:prop><d:status>HTTP/1.1 403 Forbidden</d:status></d:propstat>"));
            assertThatThrownBy(() -> connector.listFiles("")).hasMessage("The WebDAV server did not report the size of a file");
        }
    }

    @Test
    void refusesDtdsAndExternalEntities() throws IOException {
        Path secret = Files.createTempFile("webdav-xxe", ".txt");
        try (var connector = open()) {
            Files.writeString(secret, "private");
            String body = "<d:multistatus xmlns:d=\"DAV:\">" + folder("/dav%20files/") + file("/dav%20files/&x;") + "</d:multistatus>";
            for (String dtd : new String[]{"<!DOCTYPE d [<!ENTITY x SYSTEM \"" + secret.toUri() + "\">]>",
                    "<!DOCTYPE d [<!ENTITY x SYSTEM \"" + server.url() + "/xxe\">]>",
                    "<!DOCTYPE d [<!ENTITY y \"yy\"><!ENTITY x \"&y;&y;\">]>",
                    "<!DOCTYPE d SYSTEM \"" + server.url() + "/xxe\">", ""}) {
                server.answers.put("PROPFIND", Map.entry(207, "<?xml version=\"1.0\"?>" + dtd + body));
                assertThatThrownBy(() -> connector.listFiles("")).as(dtd).isInstanceOf(StorageException.class)
                        .hasMessage("The WebDAV server sent an invalid multi-status response").hasNoCause();
            }
            // A DTD alone is refused too, without any entity being used.
            server.answers.put("PROPFIND", Map.entry(207, "<!DOCTYPE d><d:multistatus xmlns:d=\"DAV:\">"
                    + folder("/dav%20files/") + "</d:multistatus>"));
            fails(Reason.OTHER, () -> connector.listFiles(""));
            assertThat(server.requests).noneMatch(request -> request.contains("xxe"));
        } finally {
            Files.delete(secret);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "<html><body>private</body></html>", "<d:multistatus xmlns:d=\"DAV:\"><d:response>"})
    void refusesBrokenMultiStatusBodies(String body) throws IOException {
        try (var connector = open()) {
            server.answers.put("PROPFIND", Map.entry(207, body));
            fails(Reason.OTHER, connector::checkConnectivity);
        }
    }

    // ---- Servers

    @Test
    void addsTheSlashThatFolderRedirectsAskFor() throws IOException {
        server.redirectFolders = true;
        try (var connector = open()) {
            connector.write("d/f", bytes("x"), 1, StorageTier.HOT);
            assertThat(connector.stat("d")).isPresent();
            assertThat(connector.listFiles("d")).hasSize(2);
            fails(Reason.UNSUPPORTED, () -> connector.openRead("d", -1));
        }
    }

    @Test
    void followsNoOtherRedirects() throws IOException {
        server.file("/f", "x");
        try (var elsewhere = new uk.appsthatmatter.storage.connector.rest.FakeServer(exchange -> {
            throw new AssertionError("followed a redirect");
        }); var redirecting = new uk.appsthatmatter.storage.connector.rest.FakeServer(exchange -> {
            exchange.getResponseHeaders().set("Location", elsewhere.url() + "/login");
            exchange.sendResponseHeaders(302, -1);
        }); var connector = Connectors.open(provider, config("/", redirecting.url()), user, ConnectorContext.standalone("webdav"))) {
            fails(Reason.INVALID_CONFIGURATION, connector::checkConnectivity);
            fails(Reason.INVALID_CONFIGURATION, () -> connector.openRead("f", 1));
        }
    }

    @Test
    void explainsUrlsThatAreNotWebDav() throws IOException {
        try (var connector = open()) {
            for (int status : new int[]{200, 405, 501}) {
                server.answers.put("PROPFIND", Map.entry(status, "<html/>"));
                fails(Reason.INVALID_CONFIGURATION, connector::checkConnectivity);
            }
        }
        server.answers.clear();
        try (var connector = Connectors.open(provider, config("/a", server.url() + "/missing"), user,
                ConnectorContext.standalone("webdav"))) {
            fails(Reason.NOT_FOUND, connector::checkConnectivity);
            fails(Reason.NOT_FOUND, () -> connector.write("f", bytes("x"), 1, StorageTier.HOT));
        }
    }

    // ---- Files

    @Test
    void hidesStagingAndReportsCreationDates() throws IOException {
        try (var connector = open()) {
            connector.testAccess();
            connector.write("f", bytes("x"), 1, StorageTier.HOT);
            assertThat(server.nodes).containsKey("/.koonj-transfer");
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path).containsExactly("f");
            assertThat(connector.listFiles(".koonj-transfer")).isEmpty();
            assertThat(connector.attributes("f").createdAt()).isEqualTo(Instant.parse("2024-05-06T07:08:09Z"));
            nothingStaged();
        }
    }

    @Test
    void refusesToReplaceOrDeleteFolders() throws IOException {
        try (var connector = open()) {
            connector.write("d/inner", bytes("x"), 1, StorageTier.HOT);
            fails(Reason.CONFLICT, () -> connector.write("d", bytes("x"), 1, StorageTier.HOT));
            fails(Reason.CONFLICT, () -> connector.write("d/inner/f", bytes("x"), 1, StorageTier.HOT));
            fails(Reason.UNSUPPORTED, () -> connector.delete("d"));
            connector.delete("missing");
            assertThat(connector.stat("d/inner")).isPresent();
            nothingStaged();
        }
    }

    @Test
    void neverReplacesAFolderThatAppearsDuringAnUpload() throws IOException {
        try (var connector = open()) {
            server.beforeMove = () -> { server.folder("/late"); server.file("/late/inner", "x"); };
            fails(Reason.CONFLICT, () -> connector.write("late", bytes("x"), 1, StorageTier.HOT));
            assertThat(server.nodes).containsKey("/late/inner");
            server.beforeMove = () -> server.file("/file", "theirs");
            connector.write("file", bytes("ours"), 4, StorageTier.HOT);
            assertThat(server.nodes.get("/file").content()).isEqualTo("ours".getBytes(StandardCharsets.UTF_8));
            nothingStaged();
        }
    }

    @Test
    void leavesNothingBehindWhenAnUploadFails() throws IOException {
        try (var connector = open()) {
            connector.write("f", bytes("old"), 3, StorageTier.HOT);
            server.storeAtMost = 2;
            fails(Reason.OTHER, () -> connector.write("f", bytes("newer"), 5, StorageTier.HOT));
            server.storeAtMost = -1;
            // A MOVE can fail for one resource while the request as a whole reports 207.
            answer("MOVE", 207, response(server.url() + "/f", "<d:status>HTTP/1.1 423 Locked</d:status>"));
            fails(Reason.CONFLICT, () -> connector.write("f", bytes("newer"), 5, StorageTier.HOT));
            server.answers.put("MOVE", Map.entry(500, "<d:error xmlns:d=\"DAV:\">private</d:error>"));
            long moves = server.requests.stream().filter(request -> request.startsWith("MOVE")).count();
            fails(Reason.OTHER, () -> connector.write("f", bytes("newer"), 5, StorageTier.HOT));
            assertThat(server.requests.stream().filter(request -> request.startsWith("MOVE")).count()).isEqualTo(moves + 1);
            assertThat(server.nodes.get("/f").content()).isEqualTo("old".getBytes(StandardCharsets.UTF_8));
            nothingStaged();
        }
    }

    @Test
    void removesTheUploadOfAnInterruptedTransfer() throws IOException {
        try (var connector = open()) {
            var writer = Thread.currentThread();
            // The interrupt arrives while the connector waits for the answer to MOVE, which then fails.
            server.beforeMove = () -> {
                writer.interrupt();
                try {
                    Thread.sleep(200);
                } catch (InterruptedException ignored) {
                    // Only the writer is interrupted.
                }
                throw new uk.appsthatmatter.storage.connector.rest.FakeServer.Status(500, null);
            };
            assertThatThrownBy(() -> connector.write("f", bytes("x"), 1, StorageTier.HOT))
                    .isInstanceOf(java.io.InterruptedIOException.class);
            assertThat(Thread.interrupted()).as("the interrupt is kept").isTrue();
            nothingStaged();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void readsNeitherFoldersNorNamesItCannotAddress() throws IOException {
        server.folder("/d");
        server.file("/a\\b", "x");
        server.file("/c", "x");
        try (var connector = open()) {
            server.answers.put("GET", Map.entry(200, "This is the WebDAV interface."));
            fails(Reason.UNSUPPORTED, () -> connector.openRead("d", -1));
            fails(Reason.CONFLICT, () -> connector.openRead("d", 1));
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path).containsExactly("c", "d");
        }
    }

    @Test
    void refusesFilesThatChangedSize() throws IOException {
        server.file("/f", "four");
        try (var connector = open()) {
            fails(Reason.CONFLICT, () -> connector.openRead("f", 3));
            fails(Reason.NOT_FOUND, () -> connector.openRead("missing", -1));
            try (var in = new SizedInputStream(bytes("abc"), 5)) {
                fails(Reason.CONFLICT, in::readAllBytes);
            }
        }
    }

    @Test
    void treatsAFolderCreatedByAnotherTransferAsCreated() throws IOException {
        try (var connector = open()) {
            server.folder("/.koonj-transfer");
            server.folder("/d");
            // The server reports 405 for folders that exist, although this connector had just found them missing.
            server.answers.put("MKCOL", Map.entry(405, ""));
            connector.write("d/f", bytes("x"), 1, StorageTier.HOT);
            assertThat(connector.stat("d/f")).isPresent();
        }
    }
}
