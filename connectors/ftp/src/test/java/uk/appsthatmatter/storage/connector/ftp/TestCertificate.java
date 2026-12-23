package uk.appsthatmatter.storage.connector.ftp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Base64;

/** A self-signed certificate and its key, made with the JDK's {@code keytool} when a test starts. */
record TestCertificate(Path keyStore, String pem) {
    static final String STORE_PASSWORD = "changeit";

    /** @param names the subject alternative names, such as {@code ip:127.0.0.1,dns:localhost} */
    static TestCertificate create(String names) {
        try {
            Path directory = Files.createTempDirectory("ftp-test-tls-");
            Path store = directory.resolve("server.p12");
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                    "-genkeypair", "-alias", "server", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=ftp-test",
                    "-validity", "2", "-ext", "san=" + names, "-storetype", "PKCS12", "-keystore", store.toString(),
                    "-storepass", STORE_PASSWORD).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (process.waitFor() != 0) throw new IllegalStateException("keytool failed: " + output);
            var keys = KeyStore.getInstance("PKCS12");
            try (var in = Files.newInputStream(store)) {
                keys.load(in, STORE_PASSWORD.toCharArray());
            }
            // Deleted on exit in reverse order, so the store before its directory.
            directory.toFile().deleteOnExit();
            store.toFile().deleteOnExit();
            return new TestCertificate(store, "-----BEGIN CERTIFICATE-----\n"
                    + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(keys.getCertificate("server").getEncoded())
                    + "\n-----END CERTIFICATE-----\n");
        } catch (IOException | GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}
