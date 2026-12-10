package uk.appsthatmatter.storage.connector.bundle;

import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.bundle.signing.DetachedSignature;
import uk.appsthatmatter.storage.connector.bundle.signing.Hashes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.PrivateKey;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes a bundle: {@code connector.json}, an optional {@code connector.json.sig} and {@code lib/*.jar}. Entries
 * are sorted and timestamps fixed, so the same inputs give the same bytes.
 */
public final class BundleWriter {
    static final String MANIFEST = "connector.json";
    static final String SIGNATURE = "connector.json.sig";
    private static final FileTime EPOCH = FileTime.fromMillis(315532800000L); // 1980-01-01, the ZIP minimum

    private BundleWriter() {}

    /**
     * @param libraries the connector's jar and its runtime dependencies, excluding storage-connector-api
     * @param signingKey Ed25519 key, or {@code null} for an unsigned development bundle
     */
    public static BundleManifest write(Path bundle, String providerClass, ConnectorDescriptor descriptor,
                                       List<Path> libraries, PrivateKey signingKey) throws IOException {
        var named = new TreeMap<String, Path>();
        for (Path library : libraries) {
            String path = "lib/" + library.getFileName();
            if (!BundleManifest.isLibraryPath(path)) throw new BundleException("Unsupported library name " + library.getFileName());
            if (named.put(path, library) != null) throw new BundleException("Two libraries are named " + library.getFileName());
        }
        Map<String, String> hashes = new LinkedHashMap<>();
        for (var entry : named.entrySet()) hashes.put(entry.getKey(), Hashes.sha256(entry.getValue()));
        BundleManifest manifest = BundleManifest.of(providerClass, descriptor, hashes);
        byte[] manifestBytes = manifest.toBytes();

        Files.createDirectories(bundle.toAbsolutePath().getParent());
        try (var zip = new ZipOutputStream(Files.newOutputStream(bundle))) {
            put(zip, MANIFEST, manifestBytes);
            if (signingKey != null) put(zip, SIGNATURE, DetachedSignature.sign(signingKey, manifestBytes).toBytes());
            for (var entry : named.entrySet()) {
                zip.putNextEntry(entry(entry.getKey()));
                try (var in = Files.newInputStream(entry.getValue())) {
                    in.transferTo(zip);
                }
                zip.closeEntry();
            }
        }
        return manifest;
    }

    private static void put(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(entry(name));
        zip.write(bytes);
        zip.closeEntry();
    }

    private static ZipEntry entry(String name) {
        var entry = new ZipEntry(name);
        entry.setLastModifiedTime(EPOCH);
        return entry;
    }

}
