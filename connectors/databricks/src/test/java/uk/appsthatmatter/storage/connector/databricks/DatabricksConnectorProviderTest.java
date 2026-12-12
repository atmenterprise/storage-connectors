package uk.appsthatmatter.storage.connector.databricks;

import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatabricksConnectorProviderTest {
    private final DatabricksConnectorProvider provider = new DatabricksConnectorProvider();
    private final CredentialMaterial pat = CredentialMaterial.secrets(DatabricksConnectorProvider.TOKEN, Map.of("token", FakeDatabricks.PAT));

    private static ConnectionConfig config(String preset, String location, String endpoint) {
        return new ConnectionConfig("test", preset, location, endpoint, Map.of(), AccessRole.READ_WRITE);
    }

    @Test
    void validatesWorkspacesAndPaths() {
        String host = "https://adb-1.2.azuredatabricks.net";
        assertThat(provider.validate(config("volume", "/Volumes/main/s/v", host), pat)).isEmpty();
        assertThat(provider.validate(config("volume", "/Volumes/main/s/v/sub/dir", host), pat)).isEmpty();
        assertThat(provider.validate(config("volume", "/Volumes/main/s", host), pat)).singleElement().asString().contains("volume path");
        assertThat(provider.validate(config("volume", "/Volumes/main/s/v/../../x", host), pat)).isNotEmpty();
        assertThat(provider.validate(config("dbfs", "/mnt/archive", host), pat)).isEmpty();
        assertThat(provider.validate(config("dbfs", "/Volumes/main/s/v", host), pat)).isNotEmpty();
        assertThat(provider.validate(config("dbfs", "mnt", host), pat)).isNotEmpty();
        assertThat(provider.validate(config("volume", "/Volumes/a/b/c", null), pat)).singleElement().asString().contains("workspace URL");
        assertThat(provider.validate(config("volume", "/Volumes/a/b/c", "http://adb.example.com"), pat))
                .containsExactly("Enter the workspace URL as an https URL");
        assertThat(provider.validate(config("volume", "/Volumes/a/b/c", "http://127.0.0.1:8080"), pat)).isEmpty();
    }

    @Test
    void authenticatesServicePrincipalsWithOAuth() throws IOException {
        try (var workspace = new FakeDatabricks()) {
            var principal = CredentialMaterial.secrets(DatabricksConnectorProvider.OAUTH_M2M,
                    Map.of("clientId", FakeDatabricks.CLIENT_ID, "clientSecret", FakeDatabricks.CLIENT_SECRET));
            try (var connector = Connectors.open(provider, config("volume", "/Volumes/main/tck/files", workspace.url()), principal,
                    ConnectorContext.standalone("databricks"))) {
                connector.write("x/y.txt", new ByteArrayInputStream("hi".getBytes()), 2, StorageTier.HOT);
                assertThat(connector.stat("x/y.txt")).isPresent();
            }
            var wrong = CredentialMaterial.secrets(DatabricksConnectorProvider.OAUTH_M2M,
                    Map.of("clientId", FakeDatabricks.CLIENT_ID, "clientSecret", "nope"));
            try (var connector = Connectors.open(provider, config("volume", "/Volumes/main/tck/files", workspace.url()), wrong,
                    ConnectorContext.standalone("databricks"))) {
                assertThatThrownBy(connector::checkConnectivity).isInstanceOfSatisfying(StorageException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(StorageException.Reason.CREDENTIALS));
            }
        }
    }

    @Test
    void dbfsReplacesFilesWithoutLeavingStagingBehind() throws IOException {
        try (var workspace = new FakeDatabricks(); var connector = Connectors.open(provider,
                config("dbfs", "/mnt/tck", workspace.url()), pat, ConnectorContext.standalone("databricks"))) {
            byte[] big = new byte[DbfsConnector.BLOCK * 2 + 7];
            new java.util.Random(3).nextBytes(big);
            connector.write("f.bin", new ByteArrayInputStream(big), big.length, StorageTier.HOT);
            connector.write("f.bin", new ByteArrayInputStream("new".getBytes()), 3, StorageTier.HOT);
            try (var in = connector.openRead("f.bin", 3)) {
                assertThat(in.readAllBytes()).isEqualTo("new".getBytes());
            }
            assertThat(workspace.nodes.keySet()).filteredOn(path -> path.startsWith("/mnt/tck/.koonj-transfer/")).isEmpty();
            assertThat(connector.listFiles("")).singleElement().satisfies(info -> assertThat(info.path()).isEqualTo("f.bin"));
        }
    }

    @Test
    void reportsCanonicalLocations() throws IOException {
        try (var connector = Connectors.open(provider, config("volume", "/Volumes/main/s/v/", "https://ADB.example.com/"),
                pat, ConnectorContext.standalone("databricks"))) {
            assertThat(connector.location().namespace()).isEqualTo("databricks:https://adb.example.com/volume");
            assertThat(connector.location().path()).isEqualTo("/Volumes/main/s/v");
        }
    }
}
