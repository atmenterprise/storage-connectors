package uk.appsthatmatter.storage.connector.ltfs;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LtfsConnectorProviderTest {
    private final LtfsConnectorProvider provider = new LtfsConnectorProvider();

    @Test
    void describesATapeTargetWithoutStubs() {
        var descriptor = provider.descriptor();
        assertThat(descriptor.id()).isEqualTo("ltfs");
        assertThat(descriptor.version()).isNotBlank().doesNotContain("$");
        assertThat(descriptor.presets()).singleElement().satisfies(preset -> {
            assertThat(preset.id()).isEqualTo("ltfs");
            assertThat(preset.icon()).isEqualTo("package");
        });
        var capabilities = descriptor.capabilities();
        assertThat(capabilities.kind()).isEqualTo(StorageKind.MOUNTED);
        assertThat(capabilities.archiveSource()).isFalse();
        assertThat(capabilities.archiveTarget()).isTrue();
        assertThat(capabilities.stub()).isEqualTo(StubStrategy.NONE);
        assertThat(capabilities.capacity()).isTrue();
    }

    @Test
    void needsAnAbsolutePath(@TempDir Path mount) {
        assertThat(provider.validate(ConnectionConfig.of(mount.toString(), AccessRole.WRITE), CredentialMaterial.none()))
                .isEmpty();
        assertThat(provider.validate(ConnectionConfig.of("ltfs", AccessRole.WRITE), CredentialMaterial.none()))
                .containsExactly("LTFS requires the absolute path where the tape is mounted, such as /ltfs");
    }

    @Test
    void acceptsOnlyTheHostIdentity(@TempDir Path mount) throws IOException {
        var config = ConnectionConfig.of(mount.toString(), AccessRole.WRITE);
        var context = ConnectorContext.standalone("ltfs");
        provider.open(config, new CredentialMaterial.Identity("host"), context).close();
        assertThatThrownBy(() -> provider.open(config, new CredentialMaterial.Identity("other"), context))
                .isInstanceOfSatisfying(StorageException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(StorageException.Reason.INVALID_CONFIGURATION));
    }

    /** The registered provider asks the operating system, so an ordinary directory never passes for a tape. */
    @Test
    void refusesAnOrdinaryDirectory(@TempDir Path directory) throws IOException {
        var connector = Connectors.open(provider, ConnectionConfig.of(directory.toString(), AccessRole.READ_WRITE),
                CredentialMaterial.none(), ConnectorContext.standalone("ltfs"));
        assertThatThrownBy(connector::testAccess).hasMessageContaining("not on a mounted LTFS volume");
        assertThatThrownBy(() -> connector.write("a.txt", new ByteArrayInputStream(new byte[1]), 1,
                WriteOptions.DEFAULT))
                .hasMessageContaining("not on a mounted LTFS volume");
        assertThat(directory).isEmptyDirectory();
    }
}
