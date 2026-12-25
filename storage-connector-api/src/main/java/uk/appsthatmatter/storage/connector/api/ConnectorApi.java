package uk.appsthatmatter.storage.connector.api;

import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;

/**
 * Version of this SPI. Connectors record the version they were built against in
 * {@link ConnectorDescriptor#apiVersion()}, and hosts refuse connectors they cannot run.
 *
 * <p>The API follows semantic versioning: a host that implements {@code MAJOR.MINOR} runs connectors built
 * against the same major version and an equal or lower minor version.
 */
public final class ConnectorApi {
    public static final int MAJOR = 1;
    public static final int MINOR = 3;
    public static final String VERSION = MAJOR + "." + MINOR;

    private ConnectorApi() {}

    /** Whether a host implementing this API version can load a connector built against {@code apiVersion}. */
    public static boolean supports(String apiVersion) {
        return supports(MAJOR, MINOR, apiVersion);
    }

    static boolean supports(int hostMajor, int hostMinor, String apiVersion) {
        if (apiVersion == null || !apiVersion.matches("\\d{1,4}\\.\\d{1,4}")) return false;
        String[] parts = apiVersion.split("\\.");
        return Integer.parseInt(parts[0]) == hostMajor && Integer.parseInt(parts[1]) <= hostMinor;
    }
}
