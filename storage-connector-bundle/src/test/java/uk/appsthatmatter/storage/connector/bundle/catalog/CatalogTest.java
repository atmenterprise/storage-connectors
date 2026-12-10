package uk.appsthatmatter.storage.connector.bundle.catalog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import uk.appsthatmatter.storage.connector.bundle.BundleVerifier;
import uk.appsthatmatter.storage.connector.bundle.fixture.FixtureBundles;
import uk.appsthatmatter.storage.connector.bundle.signing.Ed25519Keys;
import uk.appsthatmatter.storage.connector.bundle.signing.Hashes;
import uk.appsthatmatter.storage.connector.bundle.signing.TrustedKeys;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CatalogTest {
    @TempDir Path work;
    private final KeyPair keys = Ed25519Keys.generate();
    private final TrustedKeys trusted = new TrustedKeys(List.of(keys.getPublic()));

    private Path bundle(boolean signed) throws IOException {
        return FixtureBundles.bundle(work, signed ? "signed.zip" : "unsigned.zip", signed ? keys.getPrivate() : null);
    }

    @Test
    void catalogsAreSignedAndPinBundleHashes() throws IOException {
        Path bundle = bundle(true);
        var catalog = Catalog.fromBundles(List.of(bundle), "https://releases.example/connectors/",
                new BundleVerifier(trusted, false));
        catalog.write(work.resolve("site"), keys.getPrivate());
        byte[] json = Files.readAllBytes(work.resolve("site/catalog.json"));
        byte[] signature = Files.readAllBytes(work.resolve("site/catalog.json.sig"));

        var parsed = Catalog.parse(json, signature, trusted, false);
        assertThat(parsed.connectors()).singleElement().satisfies(entry -> {
            assertThat(entry.id()).isEqualTo("fixture");
            assertThat(entry.url()).isEqualTo("https://releases.example/connectors/signed.zip");
            assertThat(entry.sha256()).isEqualTo(Hashes.sha256(bundle));
            assertThat(entry.descriptor().path("capabilities").path("archiveTarget").asBoolean()).isTrue();
        });
        byte[] tampered = new String(json, StandardCharsets.UTF_8).replace("signed.zip", "evil.zip").getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> Catalog.parse(tampered, signature, trusted, false)).hasMessage("Signature does not match");
        assertThatThrownBy(() -> Catalog.parse(json, null, trusted, false)).hasMessageContaining("not signed");
        assertThatThrownBy(() -> new Catalog.Entry("x", "1.0.0", "1.0", "X", "http://insecure/x.zip", "0".repeat(64), 1, null, null))
                .hasMessageContaining("HTTPS");
    }
}
