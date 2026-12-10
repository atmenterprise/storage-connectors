package uk.appsthatmatter.storage.connector.bundle;

import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.bundle.signing.DetachedSignature;
import uk.appsthatmatter.storage.connector.bundle.signing.Hashes;
import uk.appsthatmatter.storage.connector.bundle.signing.TrustedKeys;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;

/**
 * Checks bundles before a host loads them: the archive layout, every library's SHA-256 against the manifest,
 * the manifest's signature against trusted keys, and API compatibility. Hosts verify again every time they load
 * a bundle from their store.
 */
public final class BundleVerifier {
    public static final long MAX_BUNDLE_BYTES = 256L * 1024 * 1024;
    private static final long MAX_ENTRY_BYTES = 256L * 1024 * 1024;
    private static final int MAX_MANIFEST_BYTES = 1024 * 1024;
    private static final int MAX_ENTRIES = 1024;

    private final TrustedKeys trusted;
    private final boolean allowUnsigned;

    public BundleVerifier(TrustedKeys trusted, boolean allowUnsigned) {
        this.trusted = Objects.requireNonNull(trusted, "trusted");
        this.allowUnsigned = allowUnsigned;
    }

    public VerifiedBundle verify(byte[] bundle) throws BundleException {
        try {
            return read(bundle, null);
        } catch (BundleException failure) {
            throw failure;
        } catch (IOException failure) {
            throw new BundleException("The bundle could not be read", failure);
        }
    }

    /**
     * Verifies {@code bundle} and extracts its libraries into {@code directory}, which must not exist yet. The
     * directory appears only once everything has been verified.
     */
    public VerifiedBundle verifyAndExtract(byte[] bundle, Path directory) throws IOException {
        if (Files.exists(directory)) throw new IOException("Extraction directory already exists");
        Path parent = directory.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path staging = Files.createTempDirectory(parent, ".extract-");
        try {
            VerifiedBundle verified = read(bundle, staging);
            Files.move(staging, directory, ATOMIC_MOVE);
            List<Path> libraries = verified.libraries().stream()
                    .map(path -> directory.resolve(staging.relativize(path))).toList();
            return new VerifiedBundle(verified.manifest(), verified.sha256(), verified.size(),
                    verified.signerKeyId(), directory, libraries);
        } finally {
            deleteRecursively(staging);
        }
    }

    private VerifiedBundle read(byte[] bundle, Path extractTo) throws IOException {
        if (bundle.length > MAX_BUNDLE_BYTES) throw new BundleException("The bundle is larger than " + MAX_BUNDLE_BYTES + " bytes");
        byte[] manifestBytes = null;
        byte[] signatureBytes = null;
        Map<String, String> actual = new HashMap<>();
        List<Path> libraries = new ArrayList<>();
        var seen = new HashSet<String>();
        long total = 0;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bundle))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                String name = entry.getName();
                if (!seen.add(name)) throw new BundleException("The bundle contains " + name + " twice");
                if (seen.size() > MAX_ENTRIES) throw new BundleException("The bundle has too many entries");
                if (entry.isDirectory()) {
                    if (!name.equals("lib/")) throw new BundleException("Unexpected directory " + name);
                    continue;
                }
                switch (name) {
                    case BundleWriter.MANIFEST -> manifestBytes = readLimited(zip, MAX_MANIFEST_BYTES, name);
                    case BundleWriter.SIGNATURE -> signatureBytes = readLimited(zip, MAX_MANIFEST_BYTES, name);
                    default -> {
                        if (!BundleManifest.isLibraryPath(name)) throw new BundleException("Unexpected entry " + name);
                        var digest = Hashes.digest();
                        Path target = extractTo == null ? null : extractTo.resolve(name);
                        if (target != null) Files.createDirectories(target.getParent());
                        try (OutputStream sink = target == null ? OutputStream.nullOutputStream() : Files.newOutputStream(target);
                             var out = new DigestOutputStream(sink, digest)) {
                            total += copyLimited(zip, out, MAX_ENTRY_BYTES, name);
                        }
                        if (total > MAX_BUNDLE_BYTES * 4) throw new BundleException("The bundle expands too much");
                        actual.put(name, HexFormat.of().formatHex(digest.digest()));
                        if (target != null) libraries.add(target);
                    }
                }
            }
        } catch (ZipException failure) {
            throw new BundleException("The bundle is not a valid ZIP file");
        }
        if (manifestBytes == null) throw new BundleException("The bundle has no connector.json");
        BundleManifest manifest = BundleManifest.parse(manifestBytes);

        String signer = null;
        if (signatureBytes != null) {
            signer = DetachedSignature.parse(signatureBytes).verify(manifestBytes, trusted);
        } else if (!allowUnsigned) {
            throw new BundleException("The bundle is not signed");
        }

        if (!actual.keySet().equals(manifest.files().keySet())) {
            throw new BundleException("The bundle's libraries do not match connector.json");
        }
        for (var expected : manifest.files().entrySet()) {
            if (!Hashes.same(expected.getValue(), actual.get(expected.getKey()))) {
                throw new BundleException("Checksum mismatch for " + expected.getKey());
            }
        }
        if (!ConnectorApi.supports(manifest.apiVersion())) {
            throw new BundleException("The connector needs API " + manifest.apiVersion()
                    + " but this host supports API " + ConnectorApi.VERSION);
        }
        return new VerifiedBundle(manifest, Hashes.sha256(bundle), bundle.length, signer, extractTo, libraries);
    }

    private static byte[] readLimited(InputStream in, int limit, String name) throws IOException {
        var out = new ByteArrayOutputStream();
        copyLimited(in, out, limit, name);
        return out.toByteArray();
    }

    private static long copyLimited(InputStream in, OutputStream out, long limit, String name) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long copied = 0;
        for (int read; (read = in.read(buffer)) != -1; ) {
            copied += read;
            if (copied > limit) throw new BundleException(name + " is too large");
            out.write(buffer, 0, read);
        }
        return copied;
    }

    static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }
}
