package uk.appsthatmatter.storage.connector.smbclient;

import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.share.DiskShare;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;

/** The disposable server named by the {@code SMB_TEST_*} variables. */
final class SmbTestServer {
    static final String ENDPOINT = System.getenv("SMB_TEST_ENDPOINT");
    static final String SHARE = System.getenv("SMB_TEST_SHARE");
    static final String USER = System.getenv("SMB_TEST_USER");
    static final String PASSWORD = System.getenv("SMB_TEST_PASSWORD");

    private SmbTestServer() {}

    static ConnectionConfig config(String endpoint, String location, AccessRole access) {
        return new ConnectionConfig("tck", null, location, endpoint, Map.of(), access);
    }

    static CredentialMaterial credentials(String password) {
        return CredentialMaterial.secrets(SmbClientConnectorProvider.PASSWORD,
                Map.of("username", USER, "password", password));
    }

    /** The names in a folder, including the staging files that the connector hides. */
    static List<String> names(String location) throws IOException {
        var server = URI.create(ENDPOINT);
        int slash = location.indexOf('/');
        try (var client = new SMBClient();
             var connection = client.connect(server.getHost(), server.getPort() < 0 ? 445 : server.getPort());
             var session = connection.authenticate(new AuthenticationContext(USER, PASSWORD.toCharArray(), ""));
             var share = (DiskShare) session.connectShare(location.substring(0, slash))) {
            return share.list(location.substring(slash + 1)).stream().map(FileIdBothDirectoryInformation::getFileName)
                    .filter(name -> !name.equals(".") && !name.equals("..")).toList();
        }
    }
}
