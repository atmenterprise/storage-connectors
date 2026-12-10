package uk.appsthatmatter.storage.connector.bundle.loader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.bundle.BundleVerifier;
import uk.appsthatmatter.storage.connector.bundle.fixture.FixtureBundles;
import uk.appsthatmatter.storage.connector.bundle.fixture.FixtureProvider;
import uk.appsthatmatter.storage.connector.bundle.signing.Ed25519Keys;
import uk.appsthatmatter.storage.connector.bundle.signing.Hashes;
import uk.appsthatmatter.storage.connector.bundle.signing.TrustedKeys;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LoadedConnectorTest {
    @TempDir Path work;
    private final KeyPair keys = Ed25519Keys.generate();
    private final TrustedKeys trusted = new TrustedKeys(List.of(keys.getPublic()));

    private Path bundle(boolean signed) throws IOException {
        return FixtureBundles.bundle(work, signed ? "signed.zip" : "unsigned.zip", signed ? keys.getPrivate() : null);
    }

    @Test
    void signedBundlesVerifyExtractAndLoadInAnIsolatedClassLoader() throws IOException {
        byte[] bytes = Files.readAllBytes(bundle(true));
        var verified = new BundleVerifier(trusted, false).verifyAndExtract(bytes, work.resolve("cache/fixture-1.2.3"));
        assertThat(verified.signerKeyId()).isEqualTo(Ed25519Keys.keyId(keys.getPublic()));
        assertThat(verified.manifest().id()).isEqualTo("fixture");
        assertThat(verified.sha256()).isEqualTo(Hashes.sha256(bytes));
        assertThat(verified.libraries()).singleElement().satisfies(lib -> assertThat(lib).exists());

        try (var loaded = LoadedConnector.load(verified)) {
            assertThat(loaded.provider().descriptor().version()).isEqualTo("1.2.3");
            assertThat(loaded.provider().getClass().getClassLoader()).isSameAs(loaded.classLoader());
            assertThat(loaded.provider().getClass()).as("loaded from the bundle, not the host").isNotSameAs(FixtureProvider.class);
            assertThat(loaded.provider()).as("shares the host's API types").isInstanceOf(ConnectorProvider.class);
        }
    }

    @Test
    void classLoaderSharesOnlyTheApiPackage() {
        assertThat(ConnectorClassLoader.isApiClass("uk.appsthatmatter.storage.connector.api.Connector")).isTrue();
        assertThat(ConnectorClassLoader.isApiClass("uk.appsthatmatter.storage.connector.s3.S3Connector")).isFalse();
        assertThat(ConnectorClassLoader.isApiClass("uk.appsthatmatter.storage.connectorx.Thing")).isFalse();
    }
}
