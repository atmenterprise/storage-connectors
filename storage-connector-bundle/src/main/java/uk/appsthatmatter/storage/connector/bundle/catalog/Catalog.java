package uk.appsthatmatter.storage.connector.bundle.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import uk.appsthatmatter.storage.connector.bundle.BundleException;
import uk.appsthatmatter.storage.connector.bundle.BundleManifest;
import uk.appsthatmatter.storage.connector.bundle.BundleVerifier;
import uk.appsthatmatter.storage.connector.bundle.VerifiedBundle;
import uk.appsthatmatter.storage.connector.bundle.signing.DetachedSignature;
import uk.appsthatmatter.storage.connector.bundle.signing.TrustedKeys;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;

/**
 * The release index hosts read to offer connectors for installation: {@code catalog.json}, signed in
 * {@code catalog.json.sig}. Each entry points at a bundle and pins its SHA-256, so a host can verify a download
 * against the catalog before it verifies the bundle's own signature.
 */
public record Catalog(Instant generatedAt, List<Entry> connectors) {
    public static final String FILE = "catalog.json";
    public static final String SIGNATURE = "catalog.json.sig";
    private static final ObjectMapper JSON = new ObjectMapper();

    public Catalog {
        Objects.requireNonNull(generatedAt, "generatedAt");
        connectors = connectors.stream()
                .sorted(Comparator.comparing(Entry::id).thenComparing(Entry::version)).toList();
    }

    /**
     * @param url          absolute HTTPS URL of the bundle, or a relative path resolved against the catalog URL
     * @param signerKeyId  the key that signed the bundle, or {@code null} for an unsigned bundle
     * @param descriptor   the bundle's descriptor, so hosts can show capabilities before downloading
     */
    public record Entry(String id, String version, String apiVersion, String displayName, String url, String sha256,
                        long size, String signerKeyId, ObjectNode descriptor) {
        public Entry {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(version, "version");
            Objects.requireNonNull(url, "url");
            if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid SHA-256");
            URI uri = URI.create(url);
            if (uri.isAbsolute() && !"https".equals(uri.getScheme())) {
                throw new IllegalArgumentException("Catalog bundle URLs must use HTTPS");
            }
        }

        public static Entry of(VerifiedBundle bundle, String url) {
            BundleManifest manifest = bundle.manifest();
            return new Entry(manifest.id(), manifest.version(), manifest.apiVersion(), manifest.displayName(), url,
                    bundle.sha256(), bundle.size(), bundle.signerKeyId(), manifest.descriptor());
        }
    }

    /** Builds a catalog from bundle files, each verified first. Bundle URLs are {@code baseUrl + file name}. */
    public static Catalog fromBundles(List<Path> bundles, String baseUrl, BundleVerifier verifier) throws IOException {
        String prefix = baseUrl == null || baseUrl.isEmpty() || baseUrl.endsWith("/") ? Objects.toString(baseUrl, "") : baseUrl + "/";
        return fromBundles(bundles, (bundle, file) -> prefix + file, verifier);
    }

    /**
     * Builds a catalog from bundle files, each verified first, with each bundle's URL from {@code url}, given the
     * verified bundle and its file name.
     */
    public static Catalog fromBundles(List<Path> bundles, BiFunction<VerifiedBundle, String, String> url,
                                      BundleVerifier verifier) throws IOException {
        var entries = new ArrayList<Entry>();
        for (Path bundle : bundles) {
            VerifiedBundle verified = verifier.verify(Files.readAllBytes(bundle));
            entries.add(Entry.of(verified, url.apply(verified, bundle.getFileName().toString())));
        }
        return new Catalog(Instant.now(), entries);
    }

    /**
     * Expands a bundle URL template such as
     * {@code https://github.com/owner/repo/releases/download/v{version}/{file}}. Placeholders are {@code {id}},
     * {@code {version}} and {@code {file}}; values are URL-path encoded.
     */
    public static String expand(String template, VerifiedBundle bundle, String file) {
        return template.replace("{id}", pathSegment(bundle.manifest().id()))
                .replace("{version}", pathSegment(bundle.manifest().version()))
                .replace("{file}", pathSegment(file));
    }

    private static String pathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /**
     * Adds {@code additions} to this catalog, keeping every version already listed. Published versions never change:
     * a version listed in both with a different SHA-256 is refused.
     */
    public Catalog merge(Catalog additions) throws BundleException {
        var merged = new LinkedHashMap<String, Entry>();
        for (Entry entry : connectors) merged.put(entry.id() + "@" + entry.version(), entry);
        for (Entry entry : additions.connectors()) {
            Entry existing = merged.putIfAbsent(entry.id() + "@" + entry.version(), entry);
            if (existing != null && !existing.sha256().equals(entry.sha256())) {
                throw new BundleException("Connector " + entry.id() + " " + entry.version()
                        + " is already published with different contents; release a new version");
            }
        }
        return new Catalog(Instant.now(), List.copyOf(merged.values()));
    }

    /** Writes {@code catalog.json} and, when {@code signingKey} is set, {@code catalog.json.sig} to {@code directory}. */
    public void write(Path directory, PrivateKey signingKey) throws IOException {
        Files.createDirectories(directory);
        byte[] bytes = toBytes();
        Files.write(directory.resolve(FILE), bytes);
        if (signingKey != null) Files.write(directory.resolve(SIGNATURE), DetachedSignature.sign(signingKey, bytes).toBytes());
        else Files.deleteIfExists(directory.resolve(SIGNATURE));
    }

    byte[] toBytes() throws IOException {
        ObjectNode root = JSON.createObjectNode();
        root.put("format", 1);
        root.put("generatedAt", generatedAt.toString());
        ArrayNode items = root.putArray("connectors");
        for (Entry entry : connectors) {
            ObjectNode item = items.addObject();
            item.put("id", entry.id());
            item.put("version", entry.version());
            item.put("apiVersion", entry.apiVersion());
            item.put("displayName", entry.displayName());
            item.put("url", entry.url());
            item.put("sha256", entry.sha256());
            item.put("size", entry.size());
            item.put("signerKeyId", entry.signerKeyId());
            item.set("descriptor", entry.descriptor());
        }
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(root);
    }

    /**
     * Parses a downloaded catalog. With a signature, it must verify against {@code trusted}; without one, the
     * catalog is accepted only when {@code allowUnsigned} is set.
     */
    public static Catalog parse(byte[] catalog, byte[] signature, TrustedKeys trusted, boolean allowUnsigned)
            throws BundleException {
        if (signature != null) DetachedSignature.parse(signature).verify(catalog, trusted);
        else if (!allowUnsigned) throw new BundleException("The connector catalog is not signed");
        try {
            JsonNode root = JSON.readTree(catalog);
            if (root.path("format").asInt(-1) != 1) throw new BundleException("Unsupported catalog format");
            var entries = new ArrayList<Entry>();
            for (JsonNode item : root.path("connectors")) {
                entries.add(new Entry(item.path("id").asText(null), item.path("version").asText(null),
                        item.path("apiVersion").asText(null), item.path("displayName").asText(null),
                        item.path("url").asText(null), item.path("sha256").asText(null), item.path("size").asLong(),
                        item.path("signerKeyId").isTextual() ? item.get("signerKeyId").asText() : null,
                        item.get("descriptor") instanceof ObjectNode descriptor ? descriptor : null));
            }
            return new Catalog(Instant.parse(root.path("generatedAt").asText()), entries);
        } catch (BundleException failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw new BundleException("The connector catalog is invalid");
        }
    }
}
