package uk.appsthatmatter.storage.connector.api.config;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One setting a connector accepts, either a connection option or a credential field. Hosts render forms from
 * these fields and validate input with {@link ConfigSchema#validate}.
 *
 * <p>Fields are immutable; the {@code with...} methods return copies, for example
 * {@code ConfigField.string("bucket", "Bucket").asRequired()}.
 *
 * @param secret secret fields are write-only: hosts encrypt them, never return them, and never log them
 * @param format a hint for rendering and validation: {@code uri}, {@code absolute-path}, {@code relative-path},
 *               {@code multiline} or {@code null}
 */
public record ConfigField(String name, Type type, String title, String description, boolean required,
                          boolean secret, Object defaultValue, List<String> allowedValues, String pattern,
                          String format, Long minimum, Long maximum, int maxLength) {
    public enum Type { STRING, INTEGER, BOOLEAN }

    private static final Pattern NAME = Pattern.compile("[a-z][A-Za-z0-9]{0,63}");
    public static final int DEFAULT_MAX_LENGTH = 2048;

    public ConfigField {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        if (!NAME.matcher(name).matches()) throw new IllegalArgumentException("Field names are lower camel case: " + name);
        title = title == null || title.isBlank() ? name : title;
        allowedValues = allowedValues == null ? List.of() : List.copyOf(allowedValues);
        if (pattern != null) Pattern.compile(pattern);
        if (maxLength < 1) throw new IllegalArgumentException("maxLength must be positive");
        if (!allowedValues.isEmpty() && type != Type.STRING) {
            throw new IllegalArgumentException("Only string fields can list allowed values");
        }
        if ((minimum != null || maximum != null) && type != Type.INTEGER) {
            throw new IllegalArgumentException("Only integer fields can have a minimum or maximum");
        }
        if (defaultValue != null && !matchesType(type, defaultValue)) {
            throw new IllegalArgumentException("Default for " + name + " does not match its type");
        }
    }

    public static ConfigField string(String name, String title) {
        return new ConfigField(name, Type.STRING, title, null, false, false, null, List.of(), null, null,
                null, null, DEFAULT_MAX_LENGTH);
    }

    public static ConfigField integer(String name, String title) {
        return new ConfigField(name, Type.INTEGER, title, null, false, false, null, List.of(), null, null,
                null, null, DEFAULT_MAX_LENGTH);
    }

    public static ConfigField bool(String name, String title) {
        return new ConfigField(name, Type.BOOLEAN, title, null, false, false, null, List.of(), null, null,
                null, null, DEFAULT_MAX_LENGTH);
    }

    public ConfigField asRequired() {
        return new ConfigField(name, type, title, description, true, secret, defaultValue, allowedValues, pattern,
                format, minimum, maximum, maxLength);
    }

    public ConfigField asSecret() {
        return new ConfigField(name, type, title, description, required, true, defaultValue, allowedValues, pattern,
                format, minimum, maximum, maxLength);
    }

    public ConfigField withDescription(String text) {
        return new ConfigField(name, type, title, text, required, secret, defaultValue, allowedValues, pattern,
                format, minimum, maximum, maxLength);
    }

    public ConfigField withDefault(Object value) {
        return new ConfigField(name, type, title, description, required, secret, value, allowedValues, pattern,
                format, minimum, maximum, maxLength);
    }

    public ConfigField withAllowedValues(String... values) {
        return new ConfigField(name, type, title, description, required, secret, defaultValue, List.of(values),
                pattern, format, minimum, maximum, maxLength);
    }

    public ConfigField withPattern(String regex) {
        return new ConfigField(name, type, title, description, required, secret, defaultValue, allowedValues, regex,
                format, minimum, maximum, maxLength);
    }

    public ConfigField withFormat(String hint) {
        return new ConfigField(name, type, title, description, required, secret, defaultValue, allowedValues, pattern,
                hint, minimum, maximum, maxLength);
    }

    public ConfigField withRange(Long min, Long max) {
        return new ConfigField(name, type, title, description, required, secret, defaultValue, allowedValues, pattern,
                format, min, max, maxLength);
    }

    public ConfigField withMaxLength(int length) {
        return new ConfigField(name, type, title, description, required, secret, defaultValue, allowedValues, pattern,
                format, minimum, maximum, length);
    }

    static boolean matchesType(Type type, Object value) {
        return switch (type) {
            case STRING -> value instanceof String;
            case BOOLEAN -> value instanceof Boolean;
            case INTEGER -> value instanceof Integer || value instanceof Long || value instanceof Short
                    || value instanceof Byte;
        };
    }

    @Override
    public String toString() {
        return "ConfigField[" + name + ":" + type + (secret ? ", secret" : "") + "]";
    }
}
