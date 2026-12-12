package uk.appsthatmatter.storage.connector.rest;

import uk.appsthatmatter.storage.connector.api.util.StoragePaths;

/** Path helpers for remote filesystems, which have real directories. */
public final class RemotePaths {
    /** The directory, at the connection root, that holds staged uploads and access probes. */
    public static final String STAGING_DIRECTORY = StoragePaths.trimTrailingSlashes(StoragePaths.STAGING_PREFIX);

    private RemotePaths() {}

    /** Whether {@code relative} is the staging directory or inside it; scans skip these. */
    public static boolean isStaging(String relative) {
        return relative.equals(STAGING_DIRECTORY) || relative.startsWith(StoragePaths.STAGING_PREFIX);
    }

    /** The parent of a relative path, or the empty string at the top level. */
    public static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    /** The last segment of a path. */
    public static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** Checks a relative path and drops trailing slashes. */
    public static String safe(String path) {
        String trimmed = StoragePaths.trimTrailingSlashes(path);
        StoragePaths.requireSafe(trimmed);
        return trimmed;
    }

    /** Joins two relative paths, either of which may be empty. */
    public static String join(String a, String b) {
        if (a == null || a.isEmpty()) return b;
        if (b == null || b.isEmpty()) return a;
        return a + "/" + b;
    }
}
