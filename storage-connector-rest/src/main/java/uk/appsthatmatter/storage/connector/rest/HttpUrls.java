package uk.appsthatmatter.storage.connector.rest;

import java.net.URI;
import java.util.Locale;

/** Checks for service URLs taken from connection settings. */
public final class HttpUrls {
    private HttpUrls() {}

    /**
     * Returns a problem with {@code value} as a service base URL, or {@code null}. Base URLs are absolute
     * {@code https} URLs ({@code http} too when {@code allowHttp}), without user information, query or fragment.
     */
    public static String problem(String value, boolean allowHttp, String what) {
        try {
            var uri = new URI(value);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            boolean schemeOk = scheme.equals("https") || allowHttp && scheme.equals("http");
            if (!schemeOk || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                return "Enter " + what + " as " + (allowHttp ? "an http or https" : "an https")
                        + " URL without credentials, query or fragment";
            }
            return null;
        } catch (java.net.URISyntaxException invalid) {
            return "Enter " + what + " as a valid URL";
        }
    }

    /** Whether {@code host} is this machine, where plain HTTP is acceptable for emulators and tests. */
    public static boolean isLoopback(String host) {
        String h = host == null ? "" : host.toLowerCase(Locale.ROOT);
        return h.equals("localhost") || h.equals("127.0.0.1") || h.equals("[::1]") || h.equals("::1");
    }

    /** Like {@link #problem(String, boolean, String)}, allowing {@code http} only for loopback hosts. */
    public static String httpsProblem(String value, String what) {
        String problem = problem(value, true, what);
        if (problem != null) return problem;
        var uri = URI.create(value);
        if (uri.getScheme().equalsIgnoreCase("http") && !isLoopback(uri.getHost())) {
            return "Enter " + what + " as an https URL";
        }
        return null;
    }

    /** {@code value} without trailing slashes, as a URI. */
    public static URI base(String value) {
        String trimmed = value;
        while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
        return URI.create(trimmed);
    }

    /** {@code scheme://host[:port]} in lower case, for canonical locations. */
    public static String origin(URI uri) {
        return uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getHost().toLowerCase(Locale.ROOT)
                + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
    }

    public static boolean sameOrigin(URI a, URI b) {
        return origin(a).equals(origin(b));
    }
}
