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
}
