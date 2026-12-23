package uk.appsthatmatter.storage.connector.smb;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SmbConnectorTest extends ConnectorConformanceTest {
    @TempDir Path mount;

    @Override
    protected ConnectorProvider provider() { return new SmbConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) { return ConnectionConfig.of(mount.toString(), access); }

    @Override
    protected CredentialMaterial credentials() { return CredentialMaterial.none(); }

    @Test
    void acceptsMountPathsAndUncSharesOnly() {
        var provider = new SmbConnectorProvider();
        assertThat(provider.validate(ConnectionConfig.of("//server/share", AccessRole.READ), CredentialMaterial.none())).isEmpty();
        assertThat(provider.validate(ConnectionConfig.of("smb://server/share", AccessRole.READ), CredentialMaterial.none())).isEmpty();
        assertThat(provider.validate(ConnectionConfig.of("share", AccessRole.READ), CredentialMaterial.none()))
                .containsExactly("SMB requires an absolute mount path or a Windows UNC share");
    }

    @Test
    void offersFsxPresetsAfterTheDefault() {
        var descriptor = new SmbConnectorProvider().descriptor();
        assertThat(descriptor.presets()).extracting(Preset::id).containsExactly("smb", "fsx-windows", "fsx-ontap");
        assertThat(descriptor.preset(null).id()).isEqualTo("smb");
    }

    @Test
    void uncSharesNeedWindows() throws StorageException {
        assertThatThrownBy(() -> SmbConnectorProvider.mountPath("//server/share", false))
                .hasMessageContaining("Mount the SMB share");
        assertThat(SmbConnectorProvider.mountPath("/mnt/share", false)).isEqualTo(Path.of("/mnt/share"));
    }
}
