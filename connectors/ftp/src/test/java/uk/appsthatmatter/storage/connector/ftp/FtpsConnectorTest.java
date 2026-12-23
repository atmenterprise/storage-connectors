package uk.appsthatmatter.storage.connector.ftp;

import org.apache.commons.net.ftp.FTPReply;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.Socket;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static uk.appsthatmatter.storage.connector.ftp.FtpConnectorProviderTest.assertReason;

/** Certificate checks and TLS session reuse. */
class FtpsConnectorTest {
    private static final TestCertificate RIGHT = TestCertificate.create("ip:127.0.0.1");
    private static final TestCertificate WRONG_HOST = TestCertificate.create("dns:other.example,ip:192.0.2.1");

    private static Connector open(TestFtpServer server, Map<String, Object> options) throws IOException {
        return Connectors.open(new FtpConnectorProvider(), server.config(AccessRole.READ_WRITE, options),
                TestFtpServer.credentials(), ConnectorContext.standalone("ftp"));
    }

    private static void assertCertificateRefused(TestFtpServer server, Map<String, Object> options) throws IOException {
        try (var connector = open(server, options)) {
            assertReason(connector::checkConnectivity, Reason.INVALID_CONFIGURATION);
            assertThatThrownBy(connector::checkConnectivity).hasMessageContaining("certificate");
        }
        assertThat(server.count("USER")).as("nothing is sent to a server that is not verified").isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {FtpConnectorProvider.FTPS, FtpConnectorProvider.FTPS_IMPLICIT})
    void refusesCertificatesItCannotVerify(String preset) throws IOException {
        try (var server = new TestFtpServer(preset, RIGHT)) {
            assertCertificateRefused(server, Map.of());
            assertCertificateRefused(server, Map.of("caCertificate", WRONG_HOST.pem()));
        }
        try (var server = new TestFtpServer(preset, WRONG_HOST)) {
            assertCertificateRefused(server, Map.of("caCertificate", WRONG_HOST.pem()));
        }
    }

    @Test
    void neverFallsBackToPlainFtp() throws IOException {
        try (var server = new TestFtpServer(FtpConnectorProvider.FTPS, null);
             var connector = open(server, Map.of("caCertificate", RIGHT.pem()))) {
            assertReason(connector::checkConnectivity, Reason.INVALID_CONFIGURATION);
            assertThat(server.count("USER")).isZero();
        }
        for (String command : new String[]{"PBSZ", "PROT"}) {
            try (var server = new TestFtpServer(FtpConnectorProvider.FTPS, RIGHT).intercept(command, argument -> "534 No");
                 var connector = open(server, Map.of("caCertificate", RIGHT.pem()))) {
                assertReason(() -> connector.listFiles(""), Reason.INVALID_CONFIGURATION);
                assertThat(server.count("MLSD")).isZero();
            }
        }
    }

    @Test
    void keepsOneConnectionThroughManyUploads() throws IOException {
        try (var server = new TestFtpServer(FtpConnectorProvider.FTPS, RIGHT);
             var connector = open(server, Map.of("caCertificate", RIGHT.pem()))) {
            for (int i = 0; i < 6; i++) connector.write("f" + i, new ByteArrayInputStream(new byte[]{1}), 1, StorageTier.HOT);
            assertThat(server.count("PROT P")).isEqualTo(server.count("USER")).isEqualTo(1);
        }
    }

    /**
     * Servers such as vsftpd and ProFTPD refuse data connections that do not resume the control connection's session.
     * A full handshake checks the certificate, so counting the checks shows which handshakes were resumed.
     */
    @ParameterizedTest
    @ValueSource(strings = {"TLSv1.2", "TLSv1.3"})
    void resumesTheControlSessionOnDataConnections(String protocol) throws Exception {
        var handshakes = new AtomicInteger();
        var context = SSLContext.getInstance(protocol);
        context.init(null, new TrustManager[]{new CountingTrust(handshakes)}, null);
        try (var server = new TestFtpServer(FtpConnectorProvider.FTPS, RIGHT)) {
            var url = java.net.URI.create(server.endpoint());
            var client = new SecureFtpClient(false, context, url.getHost(), url.getPort());
            client.connect(url.getHost(), url.getPort());
            client.enterLocalPassiveMode();
            assertThat(client.login(TestFtpServer.USER, TestFtpServer.PASSWORD)).isTrue();
            client.protectData();
            for (int i = 0; i < 4; i++) {
                client.initiateMListParsing("/");
                assertThat(FTPReply.isPositiveCompletion(client.getReplyCode())).isTrue();
                try (var out = client.storeFileStream("/file")) {
                    out.write(1);
                    out.flush();
                    client.finishUpload();
                }
                assertThat(client.completePendingCommand()).isTrue();
                assertThat(client.spent()).isFalse();
            }
            client.disconnect();
        }
        assertThat(handshakes).as("full handshakes").hasValue(1);
    }

    @Test
    void reportsBrokenTlsAsACommunicationProblem() throws IOException {
        // An explicit server answers an implicit client in plain text.
        try (var server = TestFtpServer.plain()) {
            var config = new uk.appsthatmatter.storage.connector.api.config.ConnectionConfig("test",
                    FtpConnectorProvider.FTPS_IMPLICIT, "/", server.endpoint().replace("ftp:", "ftps:"), Map.of(), AccessRole.READ);
            try (var connector = Connectors.open(new FtpConnectorProvider(), config, TestFtpServer.credentials(),
                    ConnectorContext.standalone("ftp"))) {
                assertThatThrownBy(connector::checkConnectivity).isInstanceOfSatisfying(StorageException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(Reason.COMMUNICATION));
            }
        }
    }

    private static final class CountingTrust extends X509ExtendedTrustManager {
        private final AtomicInteger checks;

        CountingTrust(AtomicInteger checks) { this.checks = checks; }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String type, Socket socket) { checks.incrementAndGet(); }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String type, SSLEngine engine) { checks.incrementAndGet(); }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String type) { checks.incrementAndGet(); }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String type, Socket socket) throws CertificateException {
            throw new CertificateException();
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String type, SSLEngine engine) throws CertificateException {
            throw new CertificateException();
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
            throw new CertificateException();
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }
}
