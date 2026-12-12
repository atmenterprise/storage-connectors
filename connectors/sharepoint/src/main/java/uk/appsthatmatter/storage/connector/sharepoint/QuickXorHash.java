package uk.appsthatmatter.storage.connector.sharepoint;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;

/**
 * Microsoft's QuickXorHash, the content hash OneDrive for Business and SharePoint keep for every file. It is not a
 * cryptographic hash; the connector uses it to check that an upload arrived intact.
 */
final class QuickXorHash {
    private static final int WIDTH_IN_BITS = 160;
    private static final int SHIFT = 11;

    private final long[] cells = new long[(WIDTH_IN_BITS - 1) / 64 + 1];
    private int shiftSoFar;
    private long length;

    void update(byte[] bytes, int offset, int count) {
        int vectorIndex = shiftSoFar / 64;
        int vectorOffset = shiftSoFar % 64;
        int iterations = Math.min(count, WIDTH_IN_BITS);
        for (int i = 0; i < iterations; i++) {
            boolean lastCell = vectorIndex == cells.length - 1;
            int bitsInCell = lastCell ? WIDTH_IN_BITS % 64 : 64;
            if (vectorOffset <= bitsInCell - 8) {
                for (int j = offset + i; j < offset + count; j += WIDTH_IN_BITS) {
                    cells[vectorIndex] ^= (long) (bytes[j] & 0xFF) << vectorOffset;
                }
            } else {
                int next = lastCell ? 0 : vectorIndex + 1;
                int low = bitsInCell - vectorOffset;
                int xored = 0;
                for (int j = offset + i; j < offset + count; j += WIDTH_IN_BITS) xored ^= bytes[j] & 0xFF;
                cells[vectorIndex] ^= (long) xored << vectorOffset;
                cells[next] ^= (long) xored >>> low;
            }
            vectorOffset += SHIFT;
            while (vectorOffset >= bitsInCell) {
                vectorIndex = lastCell ? 0 : vectorIndex + 1;
                vectorOffset -= bitsInCell;
                lastCell = vectorIndex == cells.length - 1;
                bitsInCell = lastCell ? WIDTH_IN_BITS % 64 : 64;
            }
        }
        shiftSoFar = (int) ((shiftSoFar + (long) SHIFT * (count % WIDTH_IN_BITS)) % WIDTH_IN_BITS);
        length += count;
    }

    /** The digest, base64-encoded as Graph reports it. */
    String base64() {
        byte[] digest = new byte[(WIDTH_IN_BITS - 1) / 8 + 1];
        for (int i = 0; i < cells.length - 1; i++) putLittleEndian(cells[i], digest, i * 8, 8);
        putLittleEndian(cells[cells.length - 1], digest, (cells.length - 1) * 8, digest.length - (cells.length - 1) * 8);
        for (int i = 0; i < 8; i++) digest[WIDTH_IN_BITS / 8 - 8 + i] ^= (byte) (length >>> (8 * i));
        return Base64.getEncoder().encodeToString(digest);
    }

    private static void putLittleEndian(long value, byte[] into, int offset, int count) {
        for (int i = 0; i < count; i++) into[offset + i] = (byte) (value >>> (8 * i));
    }

    static String of(byte[] bytes) {
        var hash = new QuickXorHash();
        hash.update(bytes, 0, bytes.length);
        return hash.base64();
    }

    /** A stream that hashes what is read through it. */
    static final class Tracking extends FilterInputStream {
        final QuickXorHash hash = new QuickXorHash();

        Tracking(InputStream in) { super(in); }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1) hash.update(new byte[]{(byte) b}, 0, 1);
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int count) throws IOException {
            int read = super.read(buffer, offset, count);
            if (read > 0) hash.update(buffer, offset, read);
            return read;
        }

        @Override
        public long skip(long n) { throw new UnsupportedOperationException(); }
    }
}
