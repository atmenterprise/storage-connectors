package uk.appsthatmatter.storage.connector.egnyte;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EgnyteConnectorProviderTest {
    private final EgnyteConnectorProvider provider = new EgnyteConnectorProvider();
    private final CredentialMaterial token = token(FakeEgnyte.TOKEN);
    private FakeEgnyte egnyte;
    private Connector connector;

    @BeforeEach
    void open() throws IOException {
        egnyte = new FakeEgnyte();
        connector = open(token, Map.of("chunk-size", Integer.toString(EgnyteConnector.MIN_CHUNK_SIZE), "max-retries", "2"));
    }

    @AfterEach
    void close() throws IOException {
        connector.close();
        egnyte.close();
    }

    private Connector open(CredentialMaterial credentials, Map<String, String> settings) throws IOException {
        return Connectors.open(provider, config("/Shared/Archive", egnyte.url()), credentials,
                ConnectorContext.standalone("egnyte", ConnectorSettings.of(settings)));
    }

    private static CredentialMaterial token(String value) {
        return CredentialMaterial.secrets(EgnyteConnectorProvider.ACCESS_TOKEN, Map.of("token", value));
    }

    private static ConnectionConfig config(String location, String endpoint) {
        return new ConnectionConfig("test", null, location, endpoint, Map.of(), AccessRole.READ_WRITE);
    }

    private void write(String path, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        connector.write(path, new ByteArrayInputStream(bytes), bytes.length, StorageTier.HOT);
    }

    private void write(String path, byte[] bytes) throws IOException {
        connector.write(path, new ByteArrayInputStream(bytes), bytes.length, StorageTier.HOT);
    }

    private byte[] read(String path) throws IOException {
        try (var in = connector.openRead(path, -1)) {
            return in.readAllBytes();
        }
    }

    private static byte[] random(int size) {
        byte[] bytes = new byte[size];
        new Random(7).nextBytes(bytes);
        return bytes;
    }

    private static void assertFails(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, Reason reason, String message) {
        assertThatThrownBy(call).isInstanceOfSatisfying(StorageException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure).hasMessageContaining(message).hasMessageNotContaining("secret detail");
        });
    }

    @Test
    void describesOnePresetWithoutStubs() {
        var descriptor = provider.descriptor();
        assertThat(descriptor.id()).isEqualTo("egnyte");
        assertThat(descriptor.presets()).singleElement().satisfies(preset -> assertThat(preset.id()).isEqualTo("egnyte"));
        assertThat(descriptor.capabilities().kind()).isEqualTo(StorageKind.REMOTE_FS);
        assertThat(descriptor.capabilities().stub()).isEqualTo(StubStrategy.NONE);
        assertThat(descriptor.toJson()).contains("\"writeOnly\":true");
    }

    @Test
    void validatesDomainsAndFolders() {
        String domain = "https://acme.egnyte.com";
        assertThat(provider.validate(config("/Shared/Archive", domain), token)).isEmpty();
        assertThat(provider.validate(config("/Private/jsmith/a b/", domain + "/"), token)).isEmpty();
        assertThat(provider.validate(config("/Shared/Archive", null), token))
                .containsExactly("Enter your Egnyte domain's URL, such as https://acme.egnyte.com");
        assertThat(provider.validate(config("/Shared/Archive", "http://acme.egnyte.com"), token))
                .containsExactly("Enter the Egnyte URL as an https URL");
        assertThat(provider.validate(config("/Shared/Archive", domain + "/app/index.do"), token))
                .containsExactly("Enter the Egnyte URL without a path, such as https://acme.egnyte.com");
        for (String location : List.of("/", "/Shared", "/Private/", "Shared/Archive", "/Other/x", "/Shared/../x", "/Shared//x")) {
            assertThat(provider.validate(config(location, domain), token)).as(location)
                    .containsExactly("Enter a folder path inside /Shared or /Private, such as /Shared/Archive");
        }
        assertThat(provider.validate(config("/Shared/Archive", domain), CredentialMaterial.none())).isNotEmpty();
    }

    @Test
    void opensWithoutCallsAndChecksTheHost() throws IOException {
        assertThat(connector.location().path()).isEqualTo("/shared/archive");
        assertThat(egnyte.requests).hasValue(0);
        var checked = new AtomicReference<String>();
        var context = new ConnectorContext() {
            @Override public System.Logger logger() { return System.getLogger("egnyte"); }
            @Override public ConnectorMetrics metrics() { return ConnectorMetrics.NOOP; }
            @Override public ConnectorSettings settings() { return ConnectorSettings.EMPTY; }
            @Override public Path stagingDirectory() { return null; }
            @Override public void checkHost(String host) { checked.set(host); }
        };
        provider.open(config("/Shared/Archive", "https://acme.egnyte.com"), token, context).close();
        assertThat(checked).hasValue("acme.egnyte.com");
        assertFails(() -> open(token, Map.of("chunk-size", "1024")), Reason.INVALID_CONFIGURATION, "chunk-size must be between");
    }

    @Test
    void readsTheTokenForEachRequestAndHidesRejectedOnes() throws IOException {
        var current = new AtomicReference<>("wrong-token");
        try (var rotating = open(CredentialMaterial.secrets(EgnyteConnectorProvider.ACCESS_TOKEN,
                () -> Map.of("token", current.get())), Map.of())) {
            assertFails(rotating::checkConnectivity, Reason.CREDENTIALS, "Egnyte request failed with HTTP 401 (E401)");
            current.set(FakeEgnyte.TOKEN);
            rotating.checkConnectivity();
            current.set("line\nbreak");
            assertThatThrownBy(rotating::checkConnectivity).hasMessage("The Egnyte access token contains invalid characters");
        }
    }

    @Test
    void encodesSpecialCharactersInPaths() throws IOException {
        for (String name : List.of("a b.txt", "a+b.txt", "a#b.txt", "100%.txt", "a%20b.txt", "q&a;=@$,!'.txt", "été-日本-😀.txt")) {
            String path = "odd " + name + "/" + name;
            write(path, name);
            assertThat(egnyte.nodes).containsKey("/Shared/Archive/" + path);
            assertThat(read(path)).isEqualTo(name.getBytes(StandardCharsets.UTF_8));
            assertThat(connector.listFiles("odd " + name)).extracting(ScannedFileInfo::path)
                    .containsExactly("odd " + name, path);
            connector.delete(path);
            assertThat(connector.stat(path)).isEmpty();
        }
    }

    @Test
    void pagesThroughFoldersAndHidesStaging() throws IOException {
        for (int i = 0; i < 5; i++) write("many/f" + i, "x");
        for (int i = 0; i < 3; i++) write("many/sub" + i + "/f", "x");
        connector.testAccess();
        assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path).containsExactlyInAnyOrder("many",
                "many/f0", "many/f1", "many/f2", "many/f3", "many/f4", "many/sub0", "many/sub1", "many/sub2",
                "many/sub0/f", "many/sub1/f", "many/sub2/f");
        assertThat(connector.listFiles("many/f1")).extracting(ScannedFileInfo::path).containsExactly("many/f1");
        assertThat(connector.attributes("many/f0").lastModifiedBy()).isEqualTo("jsmith");
    }

    @Test
    void missesNothingWhenEntriesDisappearDuringAScan() throws IOException {
        for (int i = 0; i < 6; i++) write("many/f" + i, "x");
        var paths = new ArrayList<String>();
        connector.visitFiles("many", file -> {
            paths.add(file.path());
            if (file.path().equals("many/f1")) egnyte.nodes.remove("/Shared/Archive/many/f0");
        });
        assertThat(paths).containsExactly("many", "many/f0", "many/f1", "many/f2", "many/f3", "many/f4", "many/f5");
    }

    @Test
    void createsAFolderFromSeveralTransfersAtOnce() throws Exception {
        try (var threads = Executors.newFixedThreadPool(8)) {
            var writes = new ArrayList<Future<?>>();
            for (int i = 0; i < 8; i++) {
                String path = "new/deep/f" + i;
                writes.add(threads.submit(() -> {
                    write(path, "x");
                    return null;
                }));
            }
            for (var write : writes) write.get();
        }
        assertThat(connector.listFiles("new/deep")).hasSize(9);
    }

    @Test
    void keepsAVersionThatSomeoneElseUploadedMeanwhile() throws IOException {
        write("f", "one");
        var versions = egnyte.nodes.get("/Shared/Archive/f").versions();
        egnyte.afterBareUpload = () -> { };
        write("f", "two");
        egnyte.afterBareUpload = () -> versions.add(new FakeEgnyte.Version("theirs", new byte[]{1},
                FakeEgnyte.sha512(new byte[]{1}), Instant.now()));
        write("f", "three");
        assertThat(versions).hasSize(4).last().satisfies(version -> assertThat(version.id()).isEqualTo("theirs"));
    }

    @Test
    void usesOneCallToReplaceAFile() throws IOException {
        write("f", "one");
        int before = egnyte.requests.get();
        write("f", "two");
        assertThat(egnyte.requests.get() - before).isEqualTo(1);
    }

    @Test
    void computesTheCompositeChecksumEgnyteDocuments() throws IOException {
        // The example in Egnyte's File System API guide, "Calculating the Final Checksum".
        assertThat(UploadChecksums.composite(List.of(
                "886a81ec5f9e4f66aaa77d95ccb58dc6ca4000bfb12d13351adf8cd6fb09933e0e16d057983eb8a81fffc71d71f6fc5c1649d08b20b0dc30d64ea449850b4f41",
                "8ae7b487d9ad803e0ad85dee9320a1c3203f021e2fffe07573588e2869f097589eaa97923d75ada6f84a5eaeb7ad63f7f0a0ddc1e78053f570b8a6363abcd9f3",
                "eef77c3e9fef9277e0a3bbc8a4faaf2727481296b3d6e0143c5c661d2cd1441eeccc54d4bc086c29ea3ee918a79dcba122bd077fe3232f30f54afc7ed452cc8d"),
                10485761)).isEqualTo("2-3-10485761-"
                + "41e3a616682407fd721ef2843ac5f3966c73ae2ef0bc00fc3d8c27d69327fc3d326ce64b13163cbc7664be3e1bc1a9f8bf4c1d257fdfdab20919edbc6813f30f");
        assertThat(UploadChecksums.of(new ByteArrayInputStream(new byte[6]), 3).chunks()).hasSize(2);
        assertThat(UploadChecksums.of(new ByteArrayInputStream(new byte[7]), 3).chunks()).hasSize(3);
    }

    @Test
    void uploadsLargeFilesInChunksAndResumesAfterThrottling() throws IOException {
        byte[] data = random(25 * 1024 * 1024);
        egnyte.forbidden.set(1);
        write("new/large.bin", data);
        assertThat(egnyte.chunkRequests).hasValue(3);
        assertThat(read("new/large.bin")).isEqualTo(data);
        byte[] exact = random(EgnyteConnector.MIN_CHUNK_SIZE * 2);
        write("new/large.bin", exact);
        assertThat(egnyte.chunkRequests).hasValue(5);
        assertThat(read("new/large.bin")).isEqualTo(exact);
        write("new/single.bin", random(EgnyteConnector.MIN_CHUNK_SIZE));
        assertThat(egnyte.chunkRequests).hasValue(5);
    }

    @Test
    void retriesBothFormsOfThrottling() throws IOException {
        egnyte.forbidden.set(2);
        write("f", "x");
        egnyte.tooMany.set(2);
        assertThat(read("f")).isEqualTo("x".getBytes(StandardCharsets.UTF_8));
        egnyte.forbidden.set(1);
        assertThat(read("f")).isEqualTo("x".getBytes(StandardCharsets.UTF_8));

        egnyte.conflicts.set(1);
        write("f", "y");

        egnyte.forbidden.set(3);
        assertFails(() -> connector.stat("f"), Reason.OTHER, "calls per second");
        egnyte.tooMany.set(3);
        assertFails(() -> connector.stat("f"), Reason.OTHER, "calls per second");
        assertThat(connector.stat("f")).isPresent();
    }

    @Test
    void failsAtOnceWhenTheDailyQuotaIsUsedUp() {
        egnyte.quotaForbidden = true;
        assertFails(() -> connector.stat("f"), Reason.OTHER, "used up its Egnyte API calls for the day");
        assertThat(egnyte.requests).hasValue(1);
        egnyte.quotaForbidden = false;
        egnyte.quotaTooMany = true;
        assertFails(() -> connector.stat("f"), Reason.OTHER, "used up its Egnyte API calls for the day");
        assertThat(egnyte.requests).hasValue(2);
    }

    @Test
    void acceptsUploadsWhoseReplyWasLost() throws IOException {
        egnyte.nodes.put("/Shared/Archive", new FakeEgnyte.Node("root", null));
        egnyte.loseReplies.set(1);
        write("small", "x");
        assertThat(egnyte.nodes.get("/Shared/Archive/small").versions()).hasSize(1);
        egnyte.loseReplies.set(1);
        write("large", random(EgnyteConnector.MIN_CHUNK_SIZE + 1));
        assertThat(egnyte.nodes.get("/Shared/Archive/large").versions()).hasSize(1);
        egnyte.failCommits.set(1);
        write("large", random(EgnyteConnector.MIN_CHUNK_SIZE + 2));
        assertThat(egnyte.nodes.get("/Shared/Archive/large").versions()).hasSize(2);
    }

    @Test
    void leavesNoFileBehindWhenUploadsFail() throws IOException {
        write("kept", "before");
        egnyte.failCommits.set(3);
        assertFails(() -> write("small", "x"), Reason.OTHER, "HTTP 502");
        egnyte.failCommits.set(3);
        assertFails(() -> write("large", random(EgnyteConnector.MIN_CHUNK_SIZE + 1)), Reason.OTHER, "HTTP 502");
        egnyte.corruptChunks = true;
        assertFails(() -> write("large", random(EgnyteConnector.MIN_CHUNK_SIZE + 1)), Reason.OTHER, "different content");
        egnyte.corruptUploads = true;
        assertFails(() -> write("small", "x"), Reason.OTHER, "different content");
        assertFails(() -> write("kept", "after"), Reason.OTHER, "different content");
        assertThat(connector.stat("small")).isEmpty();
        assertThat(connector.stat("large")).isEmpty();
        assertThat(read("kept")).isEqualTo("before".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void refusesToReplaceOrDeleteFolders() throws IOException {
        write("dir/inner.txt", "x");
        assertFails(() -> write("dir", "x"), Reason.CONFLICT, "A folder is in the way");
        assertFails(() -> write("dir", random(EgnyteConnector.MIN_CHUNK_SIZE + 1)), Reason.CONFLICT, "A folder is in the way");
        assertFails(() -> write("dir/inner.txt/below", "x"), Reason.CONFLICT, "A file is in the way");
        assertFails(() -> connector.delete("dir"), Reason.UNSUPPORTED, "Only files can be deleted");
        assertFails(() -> connector.openRead("missing", -1), Reason.NOT_FOUND, "File not found");
        connector.delete("missing");
        assertThat(read("dir/inner.txt")).isEqualTo("x".getBytes(StandardCharsets.UTF_8));
    }
}
