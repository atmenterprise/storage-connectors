package uk.appsthatmatter.storage.connector.api.descriptor;

import uk.appsthatmatter.storage.connector.api.internal.Identifiers;

import java.util.Map;
import java.util.Objects;

/**
 * A named starting point within one connector, for example the {@code minio} preset of the {@code s3} connector.
 *
 * @param icon     a lucide icon name, so hosts can render it without loading images from the connector
 * @param defaults option values applied before the user's own; must be valid for the connector's option schema
 */
public record Preset(String id, String displayName, String icon, Map<String, Object> defaults) {
    public Preset {
        Identifiers.requireId(id, "preset id");
        Objects.requireNonNull(displayName, "displayName");
        defaults = defaults == null ? Map.of() : Map.copyOf(defaults);
    }

    public static Preset of(String id, String displayName, String icon) {
        return new Preset(id, displayName, icon, Map.of());
    }
}
