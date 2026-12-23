package uk.appsthatmatter.storage.connector.smbclient;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

/**
 * Runs the TCK against a disposable SMB share, such as a Samba container. Set {@code SMB_TEST_ENDPOINT} (such as
 * {@code smb://127.0.0.1:1445}), {@code SMB_TEST_SHARE}, {@code SMB_TEST_USER} and {@code SMB_TEST_PASSWORD}.
 */
@EnabledIfEnvironmentVariable(named = "SMB_TEST_ENDPOINT", matches = "smb://.+")
class SmbClientConformanceTest extends ConnectorConformanceTest {
    @Override
    protected ConnectorProvider provider() { return new SmbClientConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        return SmbTestServer.config(SmbTestServer.ENDPOINT, SmbTestServer.SHARE + "/conformance", access);
    }

    @Override
    protected CredentialMaterial credentials() { return SmbTestServer.credentials(SmbTestServer.PASSWORD); }
}
