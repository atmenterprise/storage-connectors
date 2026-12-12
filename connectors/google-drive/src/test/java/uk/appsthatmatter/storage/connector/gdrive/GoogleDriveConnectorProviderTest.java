package uk.appsthatmatter.storage.connector.gdrive;

import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GoogleDriveConnectorProviderTest {
    private final GoogleDriveConnectorProvider provider = new GoogleDriveConnectorProvider();
    private final CredentialMaterial token = CredentialMaterial.secrets(GoogleDriveConnectorProvider.ACCESS_TOKEN,
            Map.of("accessToken", FakeDrive.TOKEN));

    private static ConnectionConfig config(String preset, String location, String endpoint, Map<String, Object> options) {
        return new ConnectionConfig("test", preset, location, endpoint, options, AccessRole.READ_WRITE);
    }

    private Connector open(FakeDrive drive) throws IOException {
        return Connectors.open(provider, config("my-drive", "root", drive.url(), Map.of()), token,
                ConnectorContext.standalone("google-drive"));
    }

    private static ByteArrayInputStream bytes(String text) { return new ByteArrayInputStream(text.getBytes()); }

    @Test
    void validatesLocationsAndImpersonation() {
        assertThat(provider.validate(config("my-drive", "root", null, Map.of()), token)).isEmpty();
        assertThat(provider.validate(config("shared-drive", "0AbCdEfGhIjKlMnOpQ", null, Map.of()), token)).isEmpty();
        assertThat(provider.validate(config("shared-drive", "root", null, Map.of()), token))
                .containsExactly("Enter the shared drive's ID");
        assertThat(provider.validate(config("my-drive", "../x", null, Map.of()), token))
                .containsExactly("Enter a folder ID, or root for the whole My Drive");
        assertThat(provider.validate(config("my-drive", "root", null, Map.of("subject", "a@b.com")), token))
                .containsExactly("Only service accounts can impersonate a user");
    }

    @Test
    void refusesCredentialTypesOtherThanServiceAccounts() {
        String external = """
                {"type": "external_account", "audience": "x", "subject_token_type": "x",
                 "token_url": "https://sts.googleapis.com/v1/token", "credential_source": {"file": "/etc/passwd"}}""";
        var credentials = CredentialMaterial.secrets(GoogleDriveConnectorProvider.SERVICE_ACCOUNT, Map.of("json", external));
        assertThatThrownBy(() -> Connectors.open(provider, config("my-drive", "root", null, Map.of()), credentials,
                ConnectorContext.standalone("google-drive")))
                .isInstanceOfSatisfying(StorageException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(StorageException.Reason.CREDENTIALS));
    }

    @Test
    void skipsNativeFilesAndReportsShortcutsAsLinks() throws IOException {
        try (var drive = new FakeDrive(); var connector = open(drive)) {
            drive.add("root", "Budget", "application/vnd.google-apps.spreadsheet", null);
            drive.add("root", "link", DriveConnector.SHORTCUT, null).target = "target-id";
            connector.write("data.bin", bytes("x"), 1, StorageTier.HOT);
            assertThat(connector.listFiles("")).extracting(ScannedFileInfo::path, ScannedFileInfo::type, ScannedFileInfo::linkTarget)
                    .containsExactlyInAnyOrder(
                            org.assertj.core.groups.Tuple.tuple("link", EntryType.SYMLINK, "gdrive:target-id"),
                            org.assertj.core.groups.Tuple.tuple("data.bin", EntryType.FILE, null));
            assertThat(connector.stat("Budget")).isEmpty();
            assertThatThrownBy(() -> connector.openRead("link", -1)).isInstanceOf(StorageException.class);
        }
    }

    @Test
    void refusesAmbiguousNamesAndReusesTheOldestFolder() throws IOException {
        try (var drive = new FakeDrive(); var connector = open(drive)) {
            var first = drive.add("root", "dup", DriveConnector.FOLDER, null);
            drive.add("root", "dup", DriveConnector.FOLDER, null);
            connector.write("dup/file.txt", bytes("a"), 1, StorageTier.HOT);
            assertThat(drive.items.values()).filteredOn(item -> item.name.equals("file.txt"))
                    .singleElement().satisfies(item -> assertThat(item.parent).isEqualTo(first.id));

            drive.add("root", "twice.txt", "text/plain", "1".getBytes());
            drive.add("root", "twice.txt", "text/plain", "2".getBytes());
            assertThatThrownBy(() -> connector.stat("twice.txt")).isInstanceOfSatisfying(StorageException.class,
                    failure -> assertThat(failure.reason()).isEqualTo(StorageException.Reason.CONFLICT));
            assertThatThrownBy(() -> connector.write("twice.txt", bytes("3"), 1, StorageTier.HOT))
                    .isInstanceOf(StorageException.class);
        }
    }

    @Test
    void replacingAFileKeepsItsIdAndDeletingTrashesIt() throws IOException {
        try (var drive = new FakeDrive(); var connector = open(drive)) {
            connector.write("a/f.txt", bytes("one"), 3, StorageTier.HOT);
            String id = drive.items.values().stream().filter(item -> item.name.equals("f.txt")).findFirst().orElseThrow().id;
            connector.write("a/f.txt", bytes("two!"), 4, StorageTier.HOT);
            assertThat(drive.items.get(id).content).isEqualTo("two!".getBytes());
            connector.delete("a/f.txt");
            assertThat(drive.items.get(id).trashed).isTrue();
            assertThat(connector.stat("a/f.txt")).isEmpty();
            assertThatThrownBy(() -> connector.delete("a")).isInstanceOf(StorageException.class);
        }
    }

    @Test
    void retriesRateLimitErrors() throws IOException {
        try (var drive = new FakeDrive(); var connector = open(drive)) {
            drive.throttle.set(2);
            connector.checkConnectivity();
            assertThat(drive.throttle).hasValue(0);
        }
    }
}
