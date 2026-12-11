package uk.appsthatmatter.storage.connector.bundle.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import uk.appsthatmatter.storage.connector.bundle.catalog.Catalog;
import uk.appsthatmatter.storage.connector.bundle.fixture.FixtureBundles;
import uk.appsthatmatter.storage.connector.bundle.signing.TrustedKeys;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BundleToolTest {
    @TempDir Path work;

    private Path bundle() throws IOException {
        return FixtureBundles.bundle(work, "unsigned.zip", null);
    }

    @Test
    void toolGeneratesKeysVerifiesAndBuildsCatalogs() throws IOException {
        Path bundle = bundle();
        var out = new ByteArrayOutputStream();
        var print = new PrintStream(out, true, StandardCharsets.UTF_8);
        assertThat(BundleTool.run(new String[]{"keygen", work.resolve("k.pem").toString(), work.resolve("k.pub").toString()}, print)).isZero();
        assertThat(BundleTool.run(new String[]{"verify", "--allow-unsigned", bundle.toString()}, print)).isZero();
        assertThat(BundleTool.run(new String[]{"catalog", "--allow-unsigned", "--out", work.resolve("cat").toString(),
                "--signing-key", work.resolve("k.pem").toString(), "--base-url", "https://x.example", bundle.toString()}, print)).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("fixture@1.2.3").contains("unsigned").contains("wrote 1 connectors");
        assertThat(work.resolve("cat/catalog.json.sig")).exists();
        var trustedByTool = TrustedKeys.parse(Files.readString(work.resolve("k.pub")));
        assertThat(Catalog.parse(Files.readAllBytes(work.resolve("cat/catalog.json")),
                Files.readAllBytes(work.resolve("cat/catalog.json.sig")), trustedByTool, false).connectors()).hasSize(1);
    }

    @Test
    void toolMergesIntoThePublishedCatalogAndRefusesChangedVersions() throws IOException {
        Path bundle = bundle();
        var print = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        assertThat(BundleTool.run(new String[]{"keygen", work.resolve("k.pem").toString(), work.resolve("k.pub").toString()}, print)).isZero();
        String template = "https://github.com/owner/repo/releases/download/v{version}/{file}";
        assertThat(BundleTool.run(new String[]{"catalog", "--allow-unsigned", "--out", work.resolve("v1").toString(),
                "--signing-key", work.resolve("k.pem").toString(), "--url-template", template, bundle.toString()}, print)).isZero();
        var trusted = TrustedKeys.parse(Files.readString(work.resolve("k.pub")));
        var first = Catalog.parse(Files.readAllBytes(work.resolve("v1/catalog.json")),
                Files.readAllBytes(work.resolve("v1/catalog.json.sig")), trusted, false);
        assertThat(first.connectors().getFirst().url())
                .isEqualTo("https://github.com/owner/repo/releases/download/v1.2.3/unsigned.zip");

        // Republishing the same bytes keeps one entry; the published catalog's signature is checked first.
        assertThat(BundleTool.run(new String[]{"catalog", "--allow-unsigned", "--trusted-keys", work.resolve("k.pub").toString(),
                "--out", work.resolve("v2").toString(), "--signing-key", work.resolve("k.pem").toString(),
                "--url-template", template, "--merge", work.resolve("v1/catalog.json").toString(), bundle.toString()}, print)).isZero();
        assertThat(Catalog.parse(Files.readAllBytes(work.resolve("v2/catalog.json")),
                Files.readAllBytes(work.resolve("v2/catalog.json.sig")), trusted, false).connectors()).hasSize(1);

        Files.writeString(work.resolve("v1/catalog.json"), Files.readString(work.resolve("v1/catalog.json")).replace("1.2.3", "1.2.4"));
        assertThatThrownBy(() -> BundleTool.run(new String[]{"catalog", "--allow-unsigned", "--trusted-keys", work.resolve("k.pub").toString(),
                "--out", work.resolve("v3").toString(), "--url-template", template,
                "--merge", work.resolve("v1/catalog.json").toString(), bundle.toString()}, print))
                .isInstanceOf(IOException.class);
    }

    @Test
    void mergeKeepsOlderVersionsAndRefusesChangedContents() throws IOException {
        var published = Catalog.parse(Files.readAllBytes(catalogOf("a")), null, TrustedKeys.NONE, true);
        var entry = published.connectors().getFirst();
        var newer = new Catalog.Entry(entry.id(), "2.0.0", entry.apiVersion(), entry.displayName(), entry.url(),
                "b".repeat(64), entry.size(), entry.signerKeyId(), entry.descriptor());
        var changed = new Catalog.Entry(entry.id(), entry.version(), entry.apiVersion(), entry.displayName(), entry.url(),
                "c".repeat(64), entry.size(), entry.signerKeyId(), entry.descriptor());
        assertThat(published.merge(new Catalog(java.time.Instant.now(), java.util.List.of(newer))).connectors())
                .extracting(Catalog.Entry::version).containsExactly("1.2.3", "2.0.0");
        assertThatThrownBy(() -> published.merge(new Catalog(java.time.Instant.now(), java.util.List.of(changed))))
                .hasMessageContaining("already published with different contents");
    }

    private Path catalogOf(String name) throws IOException {
        var print = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        BundleTool.run(new String[]{"catalog", "--allow-unsigned", "--out", work.resolve(name).toString(), bundle().toString()}, print);
        return work.resolve(name).resolve("catalog.json");
    }
}
