package uk.appsthatmatter.storage.connector.ftp;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.List;

/** The certificates an FTPS connection trusts. */
final class TlsTrust {
    private TlsTrust() {}

    /** Reads one or more PEM certificates. */
    static List<X509Certificate> parse(String pem) throws CertificateException {
        if (!pem.contains("-----BEGIN CERTIFICATE-----")) throw new CertificateException("Not a PEM certificate");
        var certificates = CertificateFactory.getInstance("X.509")
                .generateCertificates(new ByteArrayInputStream(pem.strip().getBytes(StandardCharsets.US_ASCII)));
        if (certificates.isEmpty()) throw new CertificateException("No certificate found");
        return certificates.stream().map(X509Certificate.class::cast).toList();
    }

    /** A context that trusts {@code authorities}, or the JVM's trust store when there are none. */
    static SSLContext context(List<X509Certificate> authorities) throws IOException {
        try {
            TrustManager[] trust = null;
            if (!authorities.isEmpty()) {
                var store = KeyStore.getInstance(KeyStore.getDefaultType());
                store.load(null, null);
                for (int i = 0; i < authorities.size(); i++) store.setCertificateEntry("authority-" + i, authorities.get(i));
                var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                factory.init(store);
                trust = factory.getTrustManagers();
            }
            var context = SSLContext.getInstance("TLS");
            context.init(null, trust, null);
            return context;
        } catch (GeneralSecurityException failure) {
            throw new IOException("Could not set up TLS", failure);
        }
    }
}
