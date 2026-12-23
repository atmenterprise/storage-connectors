package uk.appsthatmatter.storage.connector.egnyte;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * The SHA-512 checksums Egnyte checks uploads with, in lower-case hex.
 *
 * @param file      the checksum of the whole file
 * @param chunks    the checksum of each chunk
 * @param composite what Egnyte keeps for a chunked upload: format version, number of chunks, chunk size and the
 *                  checksum of the joined chunk checksums, such as {@code 2-3-10485760-41e3…}
 */
record UploadChecksums(String file, List<String> chunks, String composite) {
    static UploadChecksums of(InputStream data, long chunkSize) throws IOException {
        var file = sha512();
        var chunk = sha512();
        var chunks = new ArrayList<String>();
        byte[] buffer = new byte[256 * 1024];
        long left = chunkSize;
        for (int count; (count = data.read(buffer, 0, (int) Math.min(left, buffer.length))) >= 0; ) {
            file.update(buffer, 0, count);
            chunk.update(buffer, 0, count);
            left -= count;
            if (left == 0) {
                chunks.add(HexFormat.of().formatHex(chunk.digest()));
                left = chunkSize;
            }
        }
        if (left < chunkSize || chunks.isEmpty()) chunks.add(HexFormat.of().formatHex(chunk.digest()));
        return new UploadChecksums(HexFormat.of().formatHex(file.digest()), List.copyOf(chunks), composite(chunks, chunkSize));
    }

    static String composite(List<String> chunks, long chunkSize) {
        byte[] joined = sha512().digest(String.join("", chunks).getBytes(StandardCharsets.US_ASCII));
        return "2-" + chunks.size() + "-" + chunkSize + "-" + HexFormat.of().formatHex(joined);
    }

    /** Whether {@code reported} describes this file, in either form. */
    boolean matches(String reported) {
        return file.equalsIgnoreCase(reported) || composite.equalsIgnoreCase(reported);
    }

    private static MessageDigest sha512() {
        try {
            return MessageDigest.getInstance("SHA-512");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
