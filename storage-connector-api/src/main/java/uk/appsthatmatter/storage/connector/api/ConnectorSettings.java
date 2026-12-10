package uk.appsthatmatter.storage.connector.api;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Instance-wide tuning for one connector, such as connection pool sizes. Hosts supply these, for example from
 * {@code KOONJ_CONNECTOR_<ID>_<SETTING>} variables; connectors never read the environment themselves.
 * Keys are lower case with hyphens, for example {@code max-connections}.
 */
@FunctionalInterface
public interface ConnectorSettings {
    ConnectorSettings EMPTY = key -> Optional.empty();

    Optional<String> get(String key);

    static ConnectorSettings of(Map<String, String> values) {
        Map<String, String> copy = Map.copyOf(values);
        return key -> Optional.ofNullable(copy.get(key)).filter(value -> !value.isBlank());
    }

    default int integer(String key, int fallback) {
        return get(key).map(value -> {
            try {
                return Integer.parseInt(value.strip());
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("Connector setting " + key + " must be a whole number");
            }
        }).orElse(fallback);
    }

    default boolean bool(String key, boolean fallback) {
        return get(key).map(value -> switch (value.strip().toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("Connector setting " + key + " must be true or false");
        }).orElse(fallback);
    }

    /** Accepts ISO-8601 ({@code PT10M}) or a number with a unit: {@code ms}, {@code s}, {@code m}, {@code h}, {@code d}. */
    default Duration duration(String key, Duration fallback) {
        return get(key).map(value -> parseDuration(key, value.strip())).orElse(fallback);
    }

    private static Duration parseDuration(String key, String value) {
        try {
            if (value.startsWith("P") || value.startsWith("p")) return Duration.parse(value);
            var match = java.util.regex.Pattern.compile("(\\d+)(ms|s|m|h|d)").matcher(value.toLowerCase(Locale.ROOT));
            if (match.matches()) {
                long amount = Long.parseLong(match.group(1));
                return switch (match.group(2)) {
                    case "ms" -> Duration.ofMillis(amount);
                    case "s" -> Duration.ofSeconds(amount);
                    case "m" -> Duration.ofMinutes(amount);
                    case "h" -> Duration.ofHours(amount);
                    default -> Duration.ofDays(amount);
                };
            }
        } catch (DateTimeParseException | ArithmeticException ignored) {
            // Reported below.
        }
        throw new IllegalArgumentException("Connector setting " + key + " must be a duration such as 30s or PT30S");
    }
}
