package uk.appsthatmatter.storage.connector.api.internal;

import java.util.Objects;
import java.util.regex.Pattern;

/** Validation of identifiers. Internal: not part of the supported API and may change in any release. */
public final class Identifiers {
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9]*(?:-[a-z0-9]+)*");

    private Identifiers() {}

    /** Requires lower case letters, digits and single hyphens, at most 64 characters, starting with a letter. */
    public static void requireId(String value, String what) {
        Objects.requireNonNull(value, what);
        if (value.length() > 64 || !ID.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid " + what + " '" + value + "': use lower case letters, digits and hyphens");
        }
    }
}
