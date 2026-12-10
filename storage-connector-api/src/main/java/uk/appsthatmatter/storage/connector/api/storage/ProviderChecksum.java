package uk.appsthatmatter.storage.connector.api.storage;

import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

/**
 * A checksum the storage provider keeps for a file, such as the MD5 of an Azure blob or the CRC32C of a GCS
 * object. Hosts keep their own checksum as the source of truth and compare it with these where they exist.
 *
 * @param algorithm one of {@link #MD5}, {@link #CRC32C} or {@link #SHA256}
 * @param value     lower-case hex
 */
public record ProviderChecksum(String algorithm, String value) {
    public static final String MD5 = "MD5";
    public static final String CRC32C = "CRC32C";
    public static final String SHA256 = "SHA-256";

    public ProviderChecksum {
        Objects.requireNonNull(algorithm, "algorithm");
        Objects.requireNonNull(value, "value");
        if (!algorithm.equals(MD5) && !algorithm.equals(CRC32C) && !algorithm.equals(SHA256)) {
            throw new IllegalArgumentException("Unsupported checksum algorithm " + algorithm);
        }
        value = value.toLowerCase(Locale.ROOT);
        if (!value.matches("[0-9a-f]+")) throw new IllegalArgumentException("Checksums are hex encoded");
    }

    public static ProviderChecksum of(String algorithm, byte[] digest) {
        return new ProviderChecksum(algorithm, HexFormat.of().formatHex(digest));
    }
}
