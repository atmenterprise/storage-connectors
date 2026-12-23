package uk.appsthatmatter.storage.connector.ftp;

import org.apache.commons.net.ftp.FTPFile;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.HashMap;
import java.util.Locale;

/**
 * One file, directory or link a server listed.
 *
 * @param self whether a listing used this entry for the listed directory or its parent, rather than a member
 */
record FtpEntry(String name, EntryType type, long size, Instant modified, String linkTarget, String owner, boolean self) {
    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder()
            .appendValue(ChronoField.YEAR, 4).appendValue(ChronoField.MONTH_OF_YEAR, 2)
            .appendValue(ChronoField.DAY_OF_MONTH, 2).appendValue(ChronoField.HOUR_OF_DAY, 2)
            .appendValue(ChronoField.MINUTE_OF_HOUR, 2).appendValue(ChronoField.SECOND_OF_MINUTE, 2)
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true).optionalEnd()
            .toFormatter(Locale.ROOT);

    static FtpEntry file(String name, long size, Instant modified, String owner) {
        return new FtpEntry(name, EntryType.FILE, size, modified, null, owner, false);
    }

    static FtpEntry directory(String name) {
        return new FtpEntry(name, EntryType.DIRECTORY, 0, null, null, null, false);
    }

    FtpEntry withModified(Instant time) {
        return new FtpEntry(name, type, size, time, linkTarget, owner, self);
    }

    ScannedFileInfo info(String path) {
        return new ScannedFileInfo(path, size, modified, null, null, type, linkTarget);
    }

    /**
     * Parses a line of an {@code MLSD} or {@code MLST} reply (RFC 3659), such as
     * {@code type=file;size=5;modify=20260102030405; name}. Commons Net rejects the {@code OS.unix=slink:} types that
     * servers use for symbolic links, so this does not use its parser.
     */
    static FtpEntry parseFacts(String line) throws StorageException {
        String text = line.startsWith(" ") ? line.substring(1) : line;
        int end = text.indexOf("; ");
        if (end < 0 || end + 2 == text.length()) throw malformed();
        var facts = new HashMap<String, String>();
        for (String fact : text.substring(0, end).split(";")) {
            int equals = fact.indexOf('=');
            if (equals > 0) facts.put(fact.substring(0, equals).strip().toLowerCase(Locale.ROOT), fact.substring(equals + 1));
        }
        String name = text.substring(end + 2);
        String type = facts.getOrDefault("type", "");
        Instant modified = facts.containsKey("modify") ? time(facts.get("modify")) : null;
        String owner = facts.get("unix.owner");
        String kind = type.toLowerCase(Locale.ROOT);
        switch (kind) {
            case "file" -> {
                try {
                    return file(name, Long.parseLong(facts.getOrDefault("size", "")), modified, owner);
                } catch (NumberFormatException missing) {
                    throw malformed();
                }
            }
            case "dir", "cdir", "pdir" -> {
                return new FtpEntry(name, EntryType.DIRECTORY, 0, modified, null, owner, !kind.equals("dir"));
            }
            default -> {
                // Everything else is specific to the server's system. Devices and pipes are not files to archive
                // either, so they are listed as links, which hosts do not read.
                int target = kind.startsWith("os.unix=slink:") ? "os.unix=slink:".length() : -1;
                if (kind.isEmpty()) throw malformed();
                return new FtpEntry(name, EntryType.SYMLINK, 0, modified, target < 0 ? null : type.substring(target), owner, false);
            }
        }
    }

    /** An entry of a {@code LIST} reply, whose times have no zone and are read as UTC. */
    static FtpEntry of(FTPFile file) throws StorageException {
        if (!file.isValid() || file.getName() == null) {
            throw new StorageException(Reason.UNSUPPORTED, "The FTP server lists directories in a format that is not "
                    + "supported; it needs MLSD, or Unix or Windows LIST output");
        }
        String name = file.getName();
        Instant modified = file.getTimestampInstant();
        boolean self = name.equals(".") || name.equals("..");
        if (file.isDirectory()) return new FtpEntry(name, EntryType.DIRECTORY, 0, modified, null, file.getUser(), self);
        if (file.isFile()) return file(name, file.getSize(), modified, file.getUser());
        return new FtpEntry(name, EntryType.SYMLINK, 0, modified, file.getLink(), file.getUser(), false);
    }

    /** Parses an RFC 3659 time, {@code YYYYMMDDHHMMSS[.fraction]} in UTC. */
    static Instant time(String value) throws StorageException {
        try {
            return LocalDateTime.parse(value.strip(), TIME).toInstant(ZoneOffset.UTC);
        } catch (DateTimeException invalid) {
            throw malformed();
        }
    }

    private static StorageException malformed() {
        return new StorageException(Reason.COMMUNICATION, "The FTP server sent file details that could not be read");
    }
}
