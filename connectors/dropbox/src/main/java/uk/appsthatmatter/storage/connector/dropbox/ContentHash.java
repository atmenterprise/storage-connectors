package uk.appsthatmatter.storage.connector.dropbox;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Dropbox's {@code content_hash}: the SHA-256 of the concatenated SHA-256 digests of each 4 MiB block. It is not the
 * SHA-256 of the file, so it is checked here and not offered as a provider checksum.
 *
 * @see <a href="https://www.dropbox.com/developers/reference/content-hash">Content hash</a>
 */
final class ContentHash {
    static final int BLOCK = 4 * 1024 * 1024;

    private final MessageDigest overall = sha256();
    private final MessageDigest block = sha256();
    private int inBlock;

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    void update(byte[] bytes, int offset, int count) {
        while (count > 0) {
            int part = Math.min(count, BLOCK - inBlock);
            block.update(bytes, offset, part);
            inBlock += part;
            offset += part;
            count -= part;
            if (inBlock == BLOCK) finishBlock();
        }
    }

    private void finishBlock() {
        overall.update(block.digest());
        inBlock = 0;
    }

    /** The hash in lower-case hex. Ends the computation. */
    String hex() {
        if (inBlock > 0) finishBlock();
        return HexFormat.of().formatHex(overall.digest());
    }

    static String of(byte[] bytes) {
        var hash = new ContentHash();
        hash.update(bytes, 0, bytes.length);
        return hash.hex();
    }

    /** A stream that hashes what is read through it. */
    static final class Tracking extends FilterInputStream {
        final ContentHash hash = new ContentHash();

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

        @Override
        public boolean markSupported() { return false; }
    }
}
