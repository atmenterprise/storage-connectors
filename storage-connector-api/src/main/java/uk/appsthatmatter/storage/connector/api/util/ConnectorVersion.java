package uk.appsthatmatter.storage.connector.api.util;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Reads a connector's version from {@code connector-version.properties} next to its provider class, which the
 * build fills in from the Maven project version.
 */
public final class ConnectorVersion {
    private ConnectorVersion() {}

    public static String of(Class<?> provider) {
        try (InputStream in = provider.getResourceAsStream("connector-version.properties")) {
            if (in == null) throw new IllegalStateException("connector-version.properties is missing for " + provider.getName());
            var properties = new Properties();
            properties.load(in);
            String version = properties.getProperty("version");
            if (version == null || version.startsWith("$")) {
                throw new IllegalStateException("connector-version.properties was not filtered for " + provider.getName());
            }
            return version;
        } catch (IOException failure) {
            throw new IllegalStateException("Could not read the connector version", failure);
        }
    }
}
