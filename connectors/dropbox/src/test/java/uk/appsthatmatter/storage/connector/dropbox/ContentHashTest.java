package uk.appsthatmatter.storage.connector.dropbox;

import org.junit.jupiter.api.Test;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class ContentHashTest {
    private static byte[] sha256(byte[] bytes) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    @Test
    void hashesNothingAsTheEmptyString() {
        assertThat(ContentHash.of(new byte[0])).isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }

    @Test
    void hashesTheDigestsOfBlocks() throws Exception {
        byte[] data = new byte[ContentHash.BLOCK * 2 + 5];
        new Random(7).nextBytes(data);
        byte[] digests = new byte[96];
        for (int i = 0; i < 3; i++) {
            byte[] block = Arrays.copyOfRange(data, i * ContentHash.BLOCK, Math.min(data.length, (i + 1) * ContentHash.BLOCK));
            System.arraycopy(sha256(block), 0, digests, i * 32, 32);
        }
        String expected = HexFormat.of().formatHex(sha256(digests));
        assertThat(ContentHash.of(data)).isEqualTo(expected);

        var pieces = new ContentHash();
        for (int offset = 0; offset < data.length; ) {
            int count = Math.min(data.length - offset, 1_000_003);
            pieces.update(data, offset, count);
            offset += count;
        }
        assertThat(pieces.hex()).as("the same however the data arrives").isEqualTo(expected);

        byte[] oneBlock = Arrays.copyOf(data, ContentHash.BLOCK);
        assertThat(ContentHash.of(oneBlock)).isEqualTo(HexFormat.of().formatHex(sha256(sha256(oneBlock))));
    }

    /** The block digests and the result are the worked example in Dropbox's documentation. */
    @Test
    void agreesWithDropboxsExample() throws Exception {
        byte[] digests = HexFormat.of().parseHex("2a846fa617c3361fc117e1c5c1e1838c336b6a5cef982c1a2d9bdf68f2f1992a"
                + "c68469027410ea393eba6551b9fa1e26db775f00eae70a0c3c129a0011a39cf9"
                + "7376192de020925ce6c5ef5a8a0405e931b0a9a8c75517aacd9ca24a8a56818b");
        assertThat(HexFormat.of().formatHex(sha256(digests)))
                .isEqualTo("485291fa0ee50c016982abbfa943957bcd231aae0492ccbaa22c58e3997b35e0");
    }
}
