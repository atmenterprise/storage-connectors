package uk.appsthatmatter.storage.connector.bundle;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The {@code connector.json} of a bundle.
 *
 * @param format     bundle format version, currently {@value #FORMAT}
 * @param provider   fully qualified class name of the {@code ConnectorProvider} the bundle registers
 * @param descriptor the provider's descriptor as JSON, readable without loading the connector
 * @param files      SHA-256 of every library in the bundle, keyed by path such as {@code lib/aws-sdk.jar}
 */
public record BundleManifest(int format, String provider, ObjectNode descriptor, Map<String, String> files) {
    public static final int FORMAT = 1;
    static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern LIBRARY = Pattern.compile("lib/[A-Za-z0-9][A-Za-z0-9._+-]{0,200}\\.jar");
    private static final Pattern CLASS_NAME = Pattern.compile("[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)+");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    public BundleManifest {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(descriptor, "descriptor");
        if (!CLASS_NAME.matcher(provider).matches()) throw new IllegalArgumentException("Invalid provider class name");
        files = Collections.unmodifiableMap(new TreeMap<>(files));
        files.forEach((path, hash) -> {
            if (!LIBRARY.matcher(path).matches()) throw new IllegalArgumentException("Invalid library path " + path);
            if (!SHA256.matcher(hash).matches()) throw new IllegalArgumentException("Invalid SHA-256 for " + path);
        });
        if (files.isEmpty()) throw new IllegalArgumentException("A bundle needs at least one library");
        for (String field : new String[]{"id", "version", "apiVersion"}) {
            if (!descriptor.path(field).isTextual()) throw new IllegalArgumentException("Descriptor is missing " + field);
        }
    }

    public static BundleManifest of(String provider, ConnectorDescriptor descriptor, Map<String, String> files) {
        try {
            return new BundleManifest(FORMAT, provider, (ObjectNode) JSON.readTree(descriptor.toJson()), files);
        } catch (IOException impossible) {
            throw new IllegalStateException("Descriptor JSON could not be parsed", impossible);
        }
    }

    public String id() { return descriptor.get("id").asText(); }

    public String version() { return descriptor.get("version").asText(); }

    public String apiVersion() { return descriptor.get("apiVersion").asText(); }

    public String displayName() { return descriptor.path("displayName").asText(id()); }

    static boolean isLibraryPath(String path) { return LIBRARY.matcher(path).matches(); }

    byte[] toBytes() throws IOException {
        ObjectNode root = JSON.createObjectNode();
        root.put("format", format);
        root.put("provider", provider);
        root.set("descriptor", descriptor);
        ObjectNode libraries = root.putObject("files");
        files.forEach(libraries::put);
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(root);
    }

    static BundleManifest parse(byte[] bytes) throws BundleException {
        try {
            JsonNode root = JSON.readTree(bytes);
            int format = root.path("format").asInt(-1);
            if (format != FORMAT) throw new BundleException("Unsupported bundle format " + format);
            if (!(root.get("descriptor") instanceof ObjectNode descriptor)) throw new BundleException("Bundle has no descriptor");
            var files = new TreeMap<String, String>();
            root.path("files").fields().forEachRemaining(entry -> files.put(entry.getKey(), entry.getValue().asText()));
            return new BundleManifest(format, root.path("provider").asText(null), descriptor, files);
        } catch (BundleException failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw new BundleException("connector.json is invalid: " + failure.getMessage());
        }
    }
}
