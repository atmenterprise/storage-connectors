package uk.appsthatmatter.storage.connector.bundle;

import java.nio.file.Path;
import java.util.List;

/**
 * A bundle whose libraries match its manifest, whose signature is trusted (unless unsigned bundles were allowed)
 * and whose API version the host supports.
 *
 * @param sha256    SHA-256 of the whole bundle file
 * @param signerKeyId the trusted key that signed it, or {@code null} for an allowed unsigned bundle
 * @param directory where the libraries were extracted, or {@code null} when only verified
 * @param libraries the extracted libraries, empty when only verified
 */
public record VerifiedBundle(BundleManifest manifest, String sha256, long size, String signerKeyId,
                             Path directory, List<Path> libraries) {
    public VerifiedBundle {
        libraries = List.copyOf(libraries);
    }

    public boolean signed() { return signerKeyId != null; }
}
