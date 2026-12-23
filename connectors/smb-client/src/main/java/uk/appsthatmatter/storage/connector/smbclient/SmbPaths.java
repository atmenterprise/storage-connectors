package uk.appsthatmatter.storage.connector.smbclient;

import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;

import java.util.Locale;
import java.util.UUID;

/** Translates between connection paths and share paths, and recognises staging names and reparse points. */
final class SmbPaths {
    // Next to the target rather than in one folder: Windows keeps a moved file's permissions, so a file staged
    // elsewhere would not inherit those of the folder it ends up in.
    private static final String TEMP_PREFIX = ".koonj-transfer-";
    private static final String TEMP_SUFFIX = ".koonj.tmp";
    private static final String STAGING_DIRECTORY = StoragePaths.trimTrailingSlashes(StoragePaths.STAGING_PREFIX);

    // [MS-FSCC] 2.6 and 2.1.2.1.
    static final long DIRECTORY = 0x10;
    static final long REPARSE_POINT = 0x400;
    private static final long NAME_SURROGATE = 0x20000000L;
    static final long TAG_SYMLINK = 0xA000000CL;
    private static final long TAG_DFS = 0x8000000AL;
    private static final long TAG_NFS = 0x80000014L;

    private SmbPaths() {}

    /** Checks a path given by the host and drops trailing slashes. */
    static String safe(String path) throws StorageException {
        String trimmed = StoragePaths.trimTrailingSlashes(path);
        StoragePaths.requireSafe(trimmed);
        String problem = problem(trimmed);
        if (problem != null) throw new StorageException(Reason.UNSUPPORTED, problem);
        return trimmed;
    }

    /**
     * Why Windows forbids {@code path}, or {@code null}. A colon would address an alternate data stream, and a final
     * dot or space may be dropped, so that the name reaches another file.
     */
    static String problem(String path) {
        for (int i = 0; i < path.length(); i++) {
            char character = path.charAt(i);
            if (character < 0x20 || "<>:\"\\|?*".indexOf(character) >= 0) {
                return "SMB file names cannot contain < > : \" \\ | ? * or control characters";
            }
        }
        if (!path.isEmpty()) {
            for (String name : path.split("/", -1)) {
                if (name.endsWith(".") || name.endsWith(" ")) return "SMB file names cannot end with a dot or a space";
            }
        }
        return null;
    }

    /** The path the server expects: relative to the share, with backslashes. */
    static String remote(String folder, String relative) {
        return join(folder, relative).replace('/', '\\');
    }

    static String join(String a, String b) {
        if (a.isEmpty()) return b;
        return b.isEmpty() ? a : a + "/" + b;
    }

    /** The parent of a path with either separator, or the empty string at the top level. */
    static String parent(String path) {
        return path.substring(0, Math.max(0, Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'))));
    }

    static String stagingName() { return TEMP_PREFIX + UUID.randomUUID() + TEMP_SUFFIX; }

    /** Whether scans hide this path: a staged upload, or the folder hosts stage in. */
    static boolean isStaging(String relative) {
        String path = relative.toLowerCase(Locale.ROOT);
        String name = path.substring(path.lastIndexOf('/') + 1);
        return path.equals(STAGING_DIRECTORY) || path.startsWith(StoragePaths.STAGING_PREFIX)
                || (name.startsWith(TEMP_PREFIX) && name.endsWith(TEMP_SUFFIX));
    }

    /**
     * Classifies an entry. Reparse points that stand for something else (symbolic links, junctions, DFS and NFS links)
     * are links; others, such as deduplicated files and cloud placeholders, are ordinary files and folders.
     */
    static EntryType type(long attributes, long reparseTag) {
        if ((attributes & REPARSE_POINT) != 0) {
            long tag = reparseTag & 0xFFFFFFFFL;
            if ((tag & NAME_SURROGATE) != 0 || tag == TAG_DFS || tag == TAG_NFS) return EntryType.SYMLINK;
        }
        return (attributes & DIRECTORY) != 0 ? EntryType.DIRECTORY : EntryType.FILE;
    }
}
