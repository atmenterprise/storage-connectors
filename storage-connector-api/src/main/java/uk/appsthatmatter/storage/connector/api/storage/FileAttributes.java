package uk.appsthatmatter.storage.connector.api.storage;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;

/** Optional ownership and authorship details. Every field may be {@code null}. */
public record FileAttributes(String owner, Instant createdAt, Instant lastAccessedAt, String author,
                             String createdBy, String lastModifiedBy, String lastAccessedBy) {
    public static final FileAttributes EMPTY = new FileAttributes(null, null, null, null, null, null, null);

    /**
     * Builds attributes from native values, falling back to user metadata keys {@code created-at},
     * {@code last-accessed-at}, {@code author}, {@code created-by}, {@code last-modified-by} and
     * {@code last-accessed-by}.
     */
    public static FileAttributes from(String owner, Instant createdAt, Instant lastAccessedAt, Map<String, String> metadata) {
        Map<String, String> values = metadata == null ? Map.of() : metadata;
        return new FileAttributes(owner, createdAt != null ? createdAt : timestamp(values.get("created-at")),
                lastAccessedAt != null ? lastAccessedAt : timestamp(values.get("last-accessed-at")),
                values.get("author"), values.get("created-by"), values.get("last-modified-by"),
                values.get("last-accessed-by"));
    }

    private static Instant timestamp(String value) {
        if (value == null) return null;
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }
}
