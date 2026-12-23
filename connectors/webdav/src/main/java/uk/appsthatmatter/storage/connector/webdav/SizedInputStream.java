package uk.appsthatmatter.storage.connector.webdav;

import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;

import java.io.IOException;
import java.io.InputStream;

/** A download that reports lost connections as {@link StorageException}s and never ends early without an error. */
final class SizedInputStream extends InputStream {
    private final InputStream in;
    private final long expected;
    private long count;

    /** @param expected the size the file must have, or {@code -1} when unknown */
    SizedInputStream(InputStream in, long expected) {
        this.in = in;
        this.expected = expected;
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        int read;
        try {
            read = in.read(buffer, offset, length);
        } catch (IOException failure) {
            throw new StorageException(Reason.COMMUNICATION, "The WebDAV download was interrupted", failure);
        }
        if (read > 0) count += read;
        if (expected >= 0 && (read < 0 ? count != expected : count > expected)) {
            throw new StorageException(Reason.CONFLICT, "The WebDAV server sent a different size than expected");
        }
        return read;
    }

    @Override
    public int available() throws IOException { return in.available(); }

    @Override
    public void close() throws IOException { in.close(); }
}
