package uk.appsthatmatter.storage.connector.api.config;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The non-secret settings of one connection. Hosts validate {@code options} against the connector's schema and
 * apply preset defaults before opening a connector.
 *
 * @param connectionId the host's identifier for the connection, used in logs and staging names
 * @param preset       the preset id, or {@code null} for the connector's default preset
 * @param location     the base path, share, bucket or container
 * @param endpoint     the service URL, or {@code null} for the provider's default
 * @param options      connector-specific settings
 * @param access       what the host intends to do with the connection
 */
public record ConnectionConfig(String connectionId, String preset, String location, String endpoint,
                               Map<String, Object> options, AccessRole access) {
    public ConnectionConfig {
        Objects.requireNonNull(location, "location");
        Objects.requireNonNull(access, "access");
        var copy = new LinkedHashMap<String, Object>();
        if (options != null) options.forEach((key, value) -> { if (value != null) copy.put(key, value); });
        options = Collections.unmodifiableMap(copy);
        if (endpoint != null && endpoint.isBlank()) endpoint = null;
    }

    public static ConnectionConfig of(String location, AccessRole access) {
        return new ConnectionConfig(null, null, location, null, Map.of(), access);
    }

    public ConnectionConfig withOptions(Map<String, Object> replacement) {
        return new ConnectionConfig(connectionId, preset, location, endpoint, replacement, access);
    }

    public ConnectionConfig withAccess(AccessRole replacement) {
        return new ConnectionConfig(connectionId, preset, location, endpoint, options, replacement);
    }

    public String string(String name) {
        Object value = options.get(name);
        if (value == null) return null;
        if (value instanceof String text) return text.isEmpty() ? null : text;
        throw new IllegalArgumentException("Option " + name + " must be text");
    }

    public boolean bool(String name, boolean fallback) {
        Object value = options.get(name);
        if (value == null) return fallback;
        if (value instanceof Boolean flag) return flag;
        throw new IllegalArgumentException("Option " + name + " must be true or false");
    }

    public long integer(String name, long fallback) {
        Object value = options.get(name);
        if (value == null) return fallback;
        if (value instanceof Number number && !(value instanceof Double) && !(value instanceof Float)) {
            return number.longValue();
        }
        throw new IllegalArgumentException("Option " + name + " must be a whole number");
    }
}
