package uk.appsthatmatter.storage.connector.sharepoint;

import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorSettings;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageCapacity;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SharePointConnectorProviderTest {
    private final SharePointConnectorProvider provider = new SharePointConnectorProvider();
    private final CredentialMaterial token = CredentialMaterial.secrets(SharePointConnectorProvider.ACCESS_TOKEN,
            Map.of("accessToken", FakeGraph.TOKEN));

    private static ConnectionConfig config(String preset, String location, String endpoint, Map<String, Object> options) {
        return new ConnectionConfig("test", preset, location, endpoint, options, AccessRole.READ_WRITE);
    }

    @Test
    void validatesSitesUsersAndEndpoints() {
        assertThat(provider.validate(config("sharepoint", "https://contoso.sharepoint.com/sites/x", null, Map.of()), token))
                .isEmpty();
        assertThat(provider.validate(config("sharepoint", "http://contoso.sharepoint.com/sites/x", null, Map.of()), token))
                .singleElement().asString().contains("site URL");
        assertThat(provider.validate(config("onedrive", "user@contoso.com", null, Map.of()), token)).isEmpty();
        assertThat(provider.validate(config("onedrive", "https://contoso-my.sharepoint.com", null, Map.of()), token))
                .singleElement().asString().contains("principal name");
        assertThat(provider.validate(config("onedrive", "user@contoso.com", null, Map.of("library", "Documents")), token))
                .containsExactly("Document libraries apply only to SharePoint sites");
        assertThat(provider.validate(config("sharepoint", "https://contoso.sharepoint.com", "ftp://graph", Map.of()), token))
                .singleElement().asString().contains("Microsoft Graph URL");
    }

    @Test
    void picksTheAuthorityOfNationalClouds() {
        assertThat(GraphAuth.authorityHost("graph.microsoft.com")).contains("login.microsoftonline.com");
        assertThat(GraphAuth.authorityHost("graph.microsoft.us")).contains("login.microsoftonline.us");
        assertThat(GraphAuth.authorityHost("microsoftgraph.chinacloudapi.cn")).contains("chinacloudapi.cn");
    }

    @Test
    void reportsCanonicalLocationsWithoutNetworkCalls() throws IOException {
        try (var connector = Connectors.open(provider, config("sharepoint", "https://Contoso.sharepoint.com/sites/Finance/",
                "http://127.0.0.1:1", Map.of("library", "Documents", "prefix", "/a/b/")), token, ConnectorContext.standalone("sharepoint"))) {
            assertThat(connector.location().namespace()).isEqualTo("m365:127.0.0.1/site/contoso.sharepoint.com/sites/finance/documents");
            assertThat(connector.location().path()).isEqualTo("a/b");
        }
    }

    @Test
    void resolvesOneDriveUsersAndReportsCapacity() throws IOException {
        try (var graph = new FakeGraph(); Connector connector = Connectors.open(provider,
                config("onedrive", "user@contoso.com", graph.url(), Map.of()), token, ConnectorContext.standalone("sharepoint"))) {
            connector.write("a/b.txt", new ByteArrayInputStream("hi".getBytes()), 2, StorageTier.HOT);
            assertThat(connector.stat("a")).hasValueSatisfying(info -> assertThat(info.type()).isEqualTo(EntryType.DIRECTORY));
            assertThat(connector.listFiles("").stream().map(ScannedFileInfo::path)).containsExactly("a", "a/b.txt");
            assertThat(connector.capacity()).contains(new StorageCapacity(1000, 100, 900));
            assertThat(connector.attributes("a/b.txt").createdBy()).isEqualTo("test@contoso.com");
            assertThatThrownBy(() -> connector.delete("a")).isInstanceOf(StorageException.class);
        }
    }

    @Test
    void usesUploadSessionsForLargeFilesAndHidesStaging() throws IOException {
        var settings = ConnectorSettings.of(Map.of("chunk-size", String.valueOf(GraphConnector.CHUNK_GRANULARITY)));
        try (var graph = new FakeGraph(); Connector connector = Connectors.open(provider,
                config("onedrive", "user@contoso.com", graph.url(), Map.of()), token, ConnectorContext.standalone("sharepoint", settings))) {
            byte[] data = new byte[GraphConnector.SIMPLE_UPLOAD_LIMIT + 12345];
            new java.util.Random(1).nextBytes(data);
            connector.write("big.bin", new ByteArrayInputStream(data), data.length, StorageTier.HOT);
            assertThat(graph.sessionUploads).hasValue(1);
            try (var in = connector.openRead("big.bin", data.length)) {
                assertThat(in.readAllBytes()).isEqualTo(data);
            }
            connector.testAccess();
            assertThat(connector.listFiles("").stream().map(ScannedFileInfo::path)).containsExactly("big.bin");
        }
    }

    @Test
    void refusesChunkSizesGraphDoesNotAccept() {
        assertThatThrownBy(() -> Connectors.open(provider, config("onedrive", "user@contoso.com", null, Map.of()), token,
                ConnectorContext.standalone("sharepoint", ConnectorSettings.of(Map.of("chunk-size", "1000000")))))
                .hasMessageContaining("320 KiB");
    }

    @Test
    void reportsMissingLibrariesAndRejectedTokens() throws IOException {
        try (var graph = new FakeGraph()) {
            try (var connector = Connectors.open(provider, config("sharepoint", "https://contoso.sharepoint.com/sites/Finance",
                    graph.url(), Map.of("library", "Nope")), token, ConnectorContext.standalone("sharepoint"))) {
                assertThatThrownBy(connector::checkConnectivity).hasMessage("Document library not found");
            }
            var wrong = CredentialMaterial.secrets(SharePointConnectorProvider.ACCESS_TOKEN, Map.of("accessToken", "wrong"));
            try (var connector = Connectors.open(provider, config("onedrive", "user@contoso.com", graph.url(), Map.of()),
                    wrong, ConnectorContext.standalone("sharepoint"))) {
                assertThatThrownBy(connector::checkConnectivity).isInstanceOfSatisfying(StorageException.class, failure -> {
                    assertThat(failure.reason()).isEqualTo(StorageException.Reason.CREDENTIALS);
                    assertThat(failure).hasMessage("Microsoft Graph request failed with HTTP 401 (InvalidAuthenticationToken)");
                });
            }
        }
    }
}
