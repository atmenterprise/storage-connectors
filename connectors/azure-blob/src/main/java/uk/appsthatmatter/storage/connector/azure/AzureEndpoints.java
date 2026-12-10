package uk.appsthatmatter.storage.connector.azure;

import java.net.URI;
import java.util.Locale;

/**
 * The Blob and DFS URLs of one storage account. Users may enter either; the other is derived by swapping
 * {@code .blob.} and {@code .dfs.} in the host. Endpoints without either label, such as emulators, are used as-is.
 */
record AzureEndpoints(String blob, String dfs) {
    static AzureEndpoints of(String endpoint) {
        String trimmed = endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
        URI uri = URI.create(trimmed);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        String blobHost = host.replace(".dfs.", ".blob.");
        String dfsHost = host.replace(".blob.", ".dfs.");
        return new AzureEndpoints(withHost(uri, blobHost), withHost(uri, dfsHost));
    }

    private static String withHost(URI uri, String host) {
        return uri.getScheme().toLowerCase(Locale.ROOT) + "://" + host + (uri.getPort() == -1 ? "" : ":" + uri.getPort())
                + (uri.getRawPath() == null ? "" : uri.getRawPath());
    }
}
