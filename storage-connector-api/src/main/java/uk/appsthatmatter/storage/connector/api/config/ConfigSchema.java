package uk.appsthatmatter.storage.connector.api.config;

import uk.appsthatmatter.storage.connector.api.internal.Json;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A flat set of settings. It is deliberately simpler than JSON Schema so that hosts can render a form from it
 * without a schema library, and it can be published as JSON Schema with {@link #toJsonSchema()}.
 */
public record ConfigSchema(List<ConfigField> fields) {
    public static final ConfigSchema EMPTY = new ConfigSchema(List.of());

    public ConfigSchema {
        fields = List.copyOf(fields);
        var names = new HashSet<String>();
        for (ConfigField field : fields) {
            if (!names.add(field.name())) throw new IllegalArgumentException("Duplicate field " + field.name());
        }
    }

    public static ConfigSchema of(ConfigField... fields) {
        return new ConfigSchema(List.of(fields));
    }

    public ConfigField field(String name) {
        return fields.stream().filter(field -> field.name().equals(name)).findFirst().orElse(null);
    }

    public boolean hasSecrets() {
        return fields.stream().anyMatch(ConfigField::secret);
    }

    /**
     * Returns the problems with {@code values}, or an empty list. Unknown keys are problems too, so a typo
     * cannot silently fall back to a default. Messages name fields but never echo secret values.
     */
    public List<String> validate(Map<String, ?> values) {
        Map<String, ?> input = values == null ? Map.of() : values;
        var problems = new ArrayList<String>();
        for (String key : input.keySet()) {
            if (field(key) == null) problems.add("Unknown setting '" + key + "'");
        }
        for (ConfigField field : fields) {
            Object value = input.get(field.name());
            if (value == null || (value instanceof String text && text.isEmpty())) {
                if (field.required() && field.defaultValue() == null) problems.add("'" + field.title() + "' is required");
                continue;
            }
            String problem = check(field, value);
            if (problem != null) problems.add(problem);
        }
        return Collections.unmodifiableList(problems);
    }

    /** Like {@link #validate} but throws {@link IllegalArgumentException} listing every problem. */
    public void requireValid(Map<String, ?> values) {
        var problems = validate(values);
        if (!problems.isEmpty()) throw new IllegalArgumentException(String.join("; ", problems));
    }

    /** Returns a copy of {@code values} with defaults filled in and empty strings removed. */
    public Map<String, Object> withDefaults(Map<String, ?> values) {
        var result = new LinkedHashMap<String, Object>();
        for (ConfigField field : fields) {
            if (field.defaultValue() != null) result.put(field.name(), field.defaultValue());
        }
        if (values != null) {
            values.forEach((key, value) -> {
                if (value != null && !(value instanceof String text && text.isEmpty())) result.put(key, value);
            });
        }
        return result;
    }

    private static String check(ConfigField field, Object value) {
        String label = "'" + field.title() + "'";
        if (!ConfigField.matchesType(field.type(), value)) {
            return label + " must be " + switch (field.type()) {
                case STRING -> "text";
                case INTEGER -> "a whole number";
                case BOOLEAN -> "true or false";
            };
        }
        if (value instanceof Number number) {
            long n = number.longValue();
            if (field.minimum() != null && n < field.minimum()) return label + " must be at least " + field.minimum();
            if (field.maximum() != null && n > field.maximum()) return label + " must be at most " + field.maximum();
        }
        if (value instanceof String text) {
            if (text.length() > field.maxLength()) return label + " is longer than " + field.maxLength() + " characters";
            if (!field.allowedValues().isEmpty() && !field.allowedValues().contains(text)) {
                return label + " must be one of " + String.join(", ", field.allowedValues());
            }
            if (field.pattern() != null && !Pattern.compile(field.pattern()).matcher(text).matches()) {
                return label + " has an unsupported format";
            }
            if (field.format() != null) return checkFormat(field.format(), label, text);
        }
        return null;
    }

    private static String checkFormat(String format, String label, String text) {
        switch (format) {
            case "uri" -> {
                try {
                    var uri = new URI(text);
                    if (!uri.isAbsolute() || uri.getHost() == null) return label + " must be an absolute URL";
                    if (uri.getUserInfo() != null) return label + " must not contain user information";
                } catch (URISyntaxException invalid) {
                    return label + " must be an absolute URL";
                }
            }
            case "absolute-path" -> {
                try {
                    if (!Path.of(text).isAbsolute()) return label + " must be an absolute path";
                } catch (InvalidPathException invalid) {
                    return label + " must be an absolute path";
                }
            }
            case "relative-path" -> {
                try {
                    StoragePaths.requireSafe(StoragePaths.trimSlashes(text));
                } catch (IllegalArgumentException invalid) {
                    return label + " must be a relative path without traversal segments";
                }
            }
            default -> { }
        }
        return null;
    }

    /** This schema as a JSON Schema (draft 2020-12) object. Secret fields carry {@code "writeOnly": true}. */
    public String toJsonSchema() {
        return Json.write(toJsonSchemaTree());
    }

    /** This schema as a JSON Schema tree of maps and lists, for embedding in larger documents. */
    public Map<String, Object> toJsonSchemaTree() {
        var properties = new LinkedHashMap<String, Object>();
        var required = new ArrayList<String>();
        for (ConfigField field : fields) {
            var property = new LinkedHashMap<String, Object>();
            property.put("type", switch (field.type()) {
                case STRING -> "string";
                case INTEGER -> "integer";
                case BOOLEAN -> "boolean";
            });
            property.put("title", field.title());
            if (field.description() != null) property.put("description", field.description());
            if (field.defaultValue() != null) property.put("default", field.defaultValue());
            if (!field.allowedValues().isEmpty()) property.put("enum", field.allowedValues());
            if (field.pattern() != null) property.put("pattern", "^(?:" + field.pattern() + ")$");
            if (field.format() != null) property.put("format", field.format());
            if (field.minimum() != null) property.put("minimum", field.minimum());
            if (field.maximum() != null) property.put("maximum", field.maximum());
            if (field.type() == ConfigField.Type.STRING) property.put("maxLength", field.maxLength());
            if (field.secret()) property.put("writeOnly", true);
            properties.put(field.name(), property);
            if (field.required() && field.defaultValue() == null) required.add(field.name());
        }
        var schema = new LinkedHashMap<String, Object>();
        schema.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        schema.put("type", "object");
        schema.put("properties", properties);
        if (!required.isEmpty()) schema.put("required", required);
        schema.put("additionalProperties", false);
        return schema;
    }
}
