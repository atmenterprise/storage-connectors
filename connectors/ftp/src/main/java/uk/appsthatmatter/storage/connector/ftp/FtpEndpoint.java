package uk.appsthatmatter.storage.connector.ftp;

import java.net.URI;
import java.net.URISyntaxException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * The server to connect to and how to protect the connection.
 *
 * @param authorities    certificates to trust instead of the JVM's trust store, or an empty list to use that store
 * @param connectTimeout how long to wait for a connection, either control or data
 * @param requestTimeout how long the server may stay silent, during a command or a transfer
 */
record FtpEndpoint(String host, int port, Security security, List<X509Certificate> authorities,
                   Duration connectTimeout, Duration requestTimeout) {
    /** How the control and data connections are protected. */
    enum Security {
        /** The connection starts in the clear and is upgraded with {@code AUTH TLS} before logging in. */
        EXPLICIT("ftps", 21),
        /** The connection uses TLS from the first byte. */
        IMPLICIT("ftps", 990),
        /** Nothing is encrypted. */
        NONE("ftp", 21);

        final String scheme;
        final int defaultPort;

        Security(String scheme, int defaultPort) {
            this.scheme = scheme;
            this.defaultPort = defaultPort;
        }
    }

    /** The server URL when it is {@code <scheme>://host[:port]}, otherwise {@code null}. */
    static URI parse(String endpoint, Security security) {
        try {
            var uri = new URI(endpoint.strip());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            boolean onlyServer = uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                    && uri.getRawFragment() == null && (uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"));
            boolean portOk = uri.getPort() == -1 || uri.getPort() >= 1 && uri.getPort() <= 65535;
            return scheme.equals(security.scheme) && onlyServer && portOk ? uri : null;
        } catch (URISyntaxException invalid) {
            return null;
        }
    }

    static String host(URI uri) {
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
    }

    static int port(URI uri, Security security) {
        return uri.getPort() == -1 ? security.defaultPort : uri.getPort();
    }
}
