package uk.appsthatmatter.storage.connector.api.util;

import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32C;

/**
 * Computes {@link ProviderChecksum}s while data streams through, so hosts and connectors can verify provider
 * checksums without reading a file twice.
 */
public final class Checksums {
    private Checksums() {}

    /** Wraps {@code in}; once it is fully read, {@link Tracking#checksums()} returns the requested checksums. */
    public static Tracking track(InputStream in, Collection<String> algorithms) {
        return new Tracking(in, algorithms);
    }

    /**
     * Compares the host's own checksums with the provider's: every algorithm both sides know must match.
     *
     * @return the algorithms that did not match; empty when everything shared matches, or nothing is shared
     */
    public static List<String> mismatches(Collection<ProviderChecksum> expected, Collection<ProviderChecksum> provider) {
        var mine = new LinkedHashMap<String, String>();
        expected.forEach(checksum -> mine.put(checksum.algorithm(), checksum.value()));
        var failed = new ArrayList<String>();
        for (ProviderChecksum theirs : provider) {
            String value = mine.get(theirs.algorithm());
            if (value != null && !value.equals(theirs.value())) failed.add(theirs.algorithm());
        }
        return failed;
    }

    /** An input stream that updates checksums as it is read. */
    public static final class Tracking extends FilterInputStream {
        private final Map<String, Updater> updaters = new LinkedHashMap<>();
        private long count;

        private Tracking(InputStream in, Collection<String> algorithms) {
            super(in);
            for (String algorithm : algorithms) updaters.put(algorithm, updater(algorithm));
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1) {
                byte[] one = {(byte) b};
                update(one, 0, 1);
            }
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = super.read(buffer, offset, length);
            if (n > 0) update(buffer, offset, n);
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            byte[] buffer = new byte[(int) Math.min(n, 8192)];
            long skipped = 0;
            while (skipped < n) {
                int read = read(buffer, 0, (int) Math.min(buffer.length, n - skipped));
                if (read < 0) break;
                skipped += read;
            }
            return skipped;
        }

        @Override
        public boolean markSupported() { return false; }

        private void update(byte[] buffer, int offset, int length) {
            count += length;
            updaters.values().forEach(updater -> updater.update(buffer, offset, length));
        }

        /** Bytes read so far. */
        public long count() { return count; }

        /** The checksums of everything read so far. */
        public List<ProviderChecksum> checksums() {
            var result = new ArrayList<ProviderChecksum>();
            updaters.forEach((algorithm, updater) -> result.add(ProviderChecksum.of(algorithm, updater.result())));
            return result;
        }

        /** The raw digest bytes of one algorithm, for providers that want them as headers. */
        public byte[] digest(String algorithm) {
            Updater updater = updaters.get(algorithm);
            if (updater == null) throw new IllegalArgumentException(algorithm + " is not tracked");
            return updater.result();
        }
    }

    private interface Updater {
        void update(byte[] buffer, int offset, int length);

        byte[] result();
    }

    private static Updater updater(String algorithm) {
        if (ProviderChecksum.CRC32C.equals(algorithm)) {
            var crc = new CRC32C();
            return new Updater() {
                public void update(byte[] buffer, int offset, int length) { crc.update(buffer, offset, length); }

                public byte[] result() { return ByteBuffer.allocate(4).putInt((int) crc.getValue()).array(); }
            };
        }
        if (!ProviderChecksum.MD5.equals(algorithm) && !ProviderChecksum.SHA256.equals(algorithm)) {
            throw new IllegalArgumentException("Unsupported checksum algorithm " + algorithm);
        }
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        return new Updater() {
            public void update(byte[] buffer, int offset, int length) { digest.update(buffer, offset, length); }

            public byte[] result() {
                try {
                    return ((MessageDigest) digest.clone()).digest();
                } catch (CloneNotSupportedException unavailable) {
                    throw new IllegalStateException(unavailable);
                }
            }
        };
    }
}
