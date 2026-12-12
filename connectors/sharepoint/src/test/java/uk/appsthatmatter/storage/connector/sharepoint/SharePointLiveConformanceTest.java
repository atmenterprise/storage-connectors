package uk.appsthatmatter.storage.connector.sharepoint;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.testkit.ConnectorConformanceTest;

import java.util.HashMap;
import java.util.Map;

/**
 * Runs the TCK against a real SharePoint site. Set {@code SHAREPOINT_TEST_SITE} (a site URL), optionally
 * {@code SHAREPOINT_TEST_LIBRARY}, and {@code SHAREPOINT_TEST_TENANT}, {@code SHAREPOINT_TEST_CLIENT_ID} and
 * {@code SHAREPOINT_TEST_CLIENT_SECRET} for an app with {@code Sites.Selected} write access to the site.
 */
@EnabledIfEnvironmentVariable(named = "SHAREPOINT_TEST_SITE", matches = "https://.+")
class SharePointLiveConformanceTest extends ConnectorConformanceTest {
    @Override
    protected ConnectorProvider provider() { return new SharePointConnectorProvider(); }

    @Override
    protected ConnectionConfig config(AccessRole access) {
        var options = new HashMap<String, Object>(Map.of("prefix", "koonj-conformance"));
        String library = System.getenv("SHAREPOINT_TEST_LIBRARY");
        if (library != null && !library.isBlank()) options.put("library", library);
        return new ConnectionConfig("tck", SharePointConnectorProvider.SHAREPOINT, System.getenv("SHAREPOINT_TEST_SITE"),
                null, options, access);
    }

    @Override
    protected CredentialMaterial credentials() {
        return CredentialMaterial.secrets(SharePointConnectorProvider.CLIENT_SECRET, Map.of(
                "tenantId", System.getenv("SHAREPOINT_TEST_TENANT"),
                "clientId", System.getenv("SHAREPOINT_TEST_CLIENT_ID"),
                "clientSecret", System.getenv("SHAREPOINT_TEST_CLIENT_SECRET")));
    }
}
