package uk.appsthatmatter.storage.connector.sftp;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/** The server of a connection, from a URL such as {@code sftp://files.example.com:2222}. */
record Endpoint(String host, int port) {
    private static final int DEFAULT_PORT = 22;
    private static final String PROBLEM =
            "Enter the server as sftp://host or sftp://host:port, without a user name or path";

    static String problem(String value) {
        if (value == null) return PROBLEM;
        try {
            var uri = new URI(value);
            boolean valid = "sftp".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && (uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"))
                    && uri.getPort() != 0 && uri.getPort() <= 65535;
            return valid ? null : PROBLEM;
        } catch (URISyntaxException invalid) {
            return PROBLEM;
        }
    }

    static Endpoint parse(String value) {
        URI uri = URI.create(value);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.startsWith("[")) host = host.substring(1, host.length() - 1);
        return new Endpoint(host, uri.getPort() == -1 ? DEFAULT_PORT : uri.getPort());
    }

    @Override
    public String toString() { return (host.contains(":") ? "[" + host + "]" : host) + ":" + port; }
}
