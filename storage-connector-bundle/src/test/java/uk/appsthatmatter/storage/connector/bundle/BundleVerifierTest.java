package uk.appsthatmatter.storage.connector.bundle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import uk.appsthatmatter.storage.connector.bundle.fixture.FixtureBundles;
import uk.appsthatmatter.storage.connector.bundle.signing.Ed25519Keys;
import uk.appsthatmatter.storage.connector.bundle.signing.TrustedKeys;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BundleVerifierTest {
    @TempDir Path work;
    private final KeyPair keys = Ed25519Keys.generate();
    private final TrustedKeys trusted = new TrustedKeys(List.of(keys.getPublic()));

    private Path bundle(boolean signed) throws IOException {
        return FixtureBundles.bundle(work, signed ? "signed.zip" : "unsigned.zip", signed ? keys.getPrivate() : null);
    }

    @Test
    void bundlesAreReproducible() throws IOException {
        Path first = bundle(false);
        byte[] firstBytes = Files.readAllBytes(first);
        Files.delete(first);
        assertThat(Files.readAllBytes(bundle(false))).isEqualTo(firstBytes);
    }

    @Test
    void unsignedBundlesNeedExplicitPermission() throws IOException {
        byte[] bytes = Files.readAllBytes(bundle(false));
        assertThatThrownBy(() -> new BundleVerifier(trusted, false).verify(bytes)).hasMessage("The bundle is not signed");
        assertThat(new BundleVerifier(TrustedKeys.NONE, true).verify(bytes).signed()).isFalse();
    }

    @Test
    void untrustedSignersAreRejected() throws IOException {
        byte[] bytes = Files.readAllBytes(bundle(true));
        var other = new TrustedKeys(List.of(Ed25519Keys.generate().getPublic()));
        assertThatThrownBy(() -> new BundleVerifier(other, true).verify(bytes)).hasMessageContaining("not trusted");
    }

    @Test
    void tamperedLibrariesAndManifestsAreRejected() throws IOException {
        byte[] original = Files.readAllBytes(bundle(true));
        byte[] swappedLibrary = FixtureBundles.rewrite(original, "lib/fixture.jar", "not the signed jar".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> new BundleVerifier(trusted, false).verify(swappedLibrary))
                .hasMessage("Checksum mismatch for lib/fixture.jar");

        byte[] editedManifest = FixtureBundles.rewrite(original, "connector.json",
                new String(FixtureBundles.read(original, "connector.json"), StandardCharsets.UTF_8)
                        .replace("1.2.3", "9.9.9").getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> new BundleVerifier(trusted, false).verify(editedManifest))
                .hasMessage("Signature does not match");

        byte[] extraEntry = FixtureBundles.add(original, "lib/evil.jar", new byte[]{1});
        assertThatThrownBy(() -> new BundleVerifier(trusted, false).verify(extraEntry))
                .hasMessage("The bundle's libraries do not match connector.json");

        byte[] traversal = FixtureBundles.add(original, "../outside.txt", new byte[]{1});
        assertThatThrownBy(() -> new BundleVerifier(trusted, false).verify(traversal))
                .hasMessage("Unexpected entry ../outside.txt");
    }

    @Test
    void extractionLeavesNothingBehindWhenVerificationFails() throws IOException {
        byte[] bytes = Files.readAllBytes(bundle(false));
        Path target = work.resolve("cache/rejected");
        assertThatThrownBy(() -> new BundleVerifier(trusted, false).verifyAndExtract(bytes, target))
                .isInstanceOf(BundleException.class);
        assertThat(target).doesNotExist();
        try (var leftovers = Files.list(work.resolve("cache"))) {
            assertThat(leftovers).isEmpty();
        }
    }
}
