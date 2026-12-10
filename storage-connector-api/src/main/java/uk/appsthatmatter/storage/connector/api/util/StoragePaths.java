package uk.appsthatmatter.storage.connector.api.util;

import java.util.Arrays;
import java.util.regex.Pattern;

/** Helpers for the relative, {@code /}-separated paths the API uses. */
public final class StoragePaths {
    /** Prefix of the temporary keys hosts and connectors use to stage and probe writes on object storage. */
    public static final String STAGING_PREFIX = ".koonj-transfer/";

    private static final Pattern STAGING_KEY = Pattern.compile(Pattern.quote(STAGING_PREFIX)
            + "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}(?:-previous)?");

    private StoragePaths() {}

    public static boolean isStagingKey(String key) {
        return STAGING_KEY.matcher(key).matches();
    }

    public static String trimSlashes(String path) {
        int start = 0;
        while (start < path.length() && path.charAt(start) == '/') start++;
        return trimTrailingSlashes(path.substring(start));
    }

    public static String trimTrailingSlashes(String path) {
        int end = path.length();
        while (end > 0 && path.charAt(end - 1) == '/') end--;
        return path.substring(0, end);
    }

    /**
     * Rejects paths that could escape the connection root: backslashes, NUL, empty segments, {@code .} and
     * {@code ..}. The empty path, meaning the root, is allowed.
     */
    public static void requireSafe(String path) {
        if (path.isEmpty()) return;
        if (path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0
                || Arrays.stream(path.split("/", -1)).anyMatch(part ->
                part.isEmpty() || part.equals(".") || part.equals(".."))) {
            throw new IllegalArgumentException("Use a relative storage path without traversal segments");
        }
    }

    /** Joins an optional prefix and a relative key with {@code /}. */
    public static String join(String prefix, String relative) {
        return prefix == null || prefix.isEmpty() ? relative : prefix + "/" + relative;
    }
}
