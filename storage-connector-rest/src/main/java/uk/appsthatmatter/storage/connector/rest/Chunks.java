package uk.appsthatmatter.storage.connector.rest;

import uk.appsthatmatter.storage.connector.api.util.StagedData;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/** Reads ranges of staged data, for chunked and resumable uploads. */
public final class Chunks {
    private Chunks() {}

    public static byte[] read(StagedData staged, long offset, int length) throws IOException {
        if (staged.inMemory()) return Arrays.copyOfRange(staged.bytes(), (int) offset, (int) offset + length);
        byte[] chunk = new byte[length];
        try (var channel = FileChannel.open(staged.file(), StandardOpenOption.READ)) {
            var buffer = ByteBuffer.wrap(chunk);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, offset + buffer.position()) < 0) throw new IOException("Staged data is shorter than expected");
            }
        }
        return chunk;
    }
}
