package uk.appsthatmatter.storage.connector.smbclient;

import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What a connection points at.
 *
 * @param host   the server name or address, without the brackets of an IPv6 address
 * @param folder the folder in the share, using {@code /}; empty for the whole share
 */
record SmbTarget(String host, int port, String share, String folder) {
    static final int DEFAULT_PORT = 445;

    // Not java.net.URI, which refuses the underscores that Windows server names may have.
    private static final Pattern ENDPOINT = Pattern.compile(
            "(?i)smb://([a-z0-9](?:[a-z0-9._-]{0,253}[a-z0-9])?|\\[[0-9a-f:.]+])(?::([0-9]{1,5}))?/?");
    /** [MS-FSCC] 2.1.6: the characters and length a share name may have. */
    private static final Pattern SHARE = Pattern.compile("[^\"\\\\/\\[\\]:|<>+=;,*?\\x00-\\x1f]{1,80}");

    /** Every problem with an endpoint and location, as messages for the user. */
    static final class InvalidTargetException extends Exception {
        final transient List<String> problems;

        InvalidTargetException(List<String> problems) {
            super(String.join("; ", problems));
            this.problems = List.copyOf(problems);
        }
    }

    static SmbTarget of(String endpoint, String location) throws InvalidTargetException {
        var problems = new ArrayList<String>();
        String host = null;
        int port = DEFAULT_PORT;
        var server = ENDPOINT.matcher(endpoint == null ? "" : endpoint.strip());
        if (server.matches()) {
            host = server.group(1).replaceAll("[\\[\\]]", "");
            if (server.group(2) != null) port = Integer.parseInt(server.group(2));
            if (port < 1 || port > 65535) problems.add("Enter a port from 1 to 65535");
        } else {
            problems.add("Enter the SMB server, such as smb://files.example.com or smb://files.example.com:445");
        }
        String path = StoragePaths.trimSlashes(location);
        int slash = path.indexOf('/');
        String share = slash < 0 ? path : path.substring(0, slash);
        String folder = slash < 0 ? "" : path.substring(slash + 1);
        if (!SHARE.matcher(share).matches() || share.isBlank() || share.equals(".") || share.equals("..")) {
            problems.add("Enter the share name and an optional folder, such as archive/team-a");
        } else {
            try {
                StoragePaths.requireSafe(folder);
                String problem = SmbPaths.problem(folder);
                if (problem != null) problems.add(problem);
            } catch (IllegalArgumentException invalid) {
                problems.add("Enter the folder with / between names and without . or .. segments, such as archive/team-a");
            }
        }
        if (!problems.isEmpty()) throw new InvalidTargetException(problems);
        return new SmbTarget(host, port, share, folder);
    }

    /** Lower case, because SMB servers and Windows file systems ignore case. */
    StorageLocation location() {
        return new StorageLocation("smb:" + host.toLowerCase(Locale.ROOT) + ":" + port + "/" + share.toLowerCase(Locale.ROOT),
                folder.toLowerCase(Locale.ROOT), false);
    }
}
