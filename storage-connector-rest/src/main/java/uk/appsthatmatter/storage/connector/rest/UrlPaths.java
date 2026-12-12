package uk.appsthatmatter.storage.connector.rest;

import java.nio.charset.StandardCharsets;

/** Percent-encoding for URL paths and query values, as RFC 3986 defines it (spaces become {@code %20}). */
public final class UrlPaths {
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private UrlPaths() {}

    /** Encodes each segment of a {@code /}-separated path, keeping the slashes. */
    public static String encodePath(String path) {
        var out = new StringBuilder(path.length() + 16);
        for (byte b : path.getBytes(StandardCharsets.UTF_8)) append(out, b, true);
        return out.toString();
    }

    /** Encodes a query parameter value, or one path segment. */
    public static String encode(String value) {
        var out = new StringBuilder(value.length() + 16);
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) append(out, b, false);
        return out.toString();
    }

    private static void append(StringBuilder out, byte b, boolean keepSlash) {
        int c = b & 0xFF;
        if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '.' || c == '_'
                || c == '~' || keepSlash && c == '/') {
            out.append((char) c);
        } else {
            out.append('%').append(HEX[c >> 4]).append(HEX[c & 0xF]);
        }
    }
}
