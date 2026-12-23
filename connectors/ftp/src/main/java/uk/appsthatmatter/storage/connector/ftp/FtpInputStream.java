package uk.appsthatmatter.storage.connector.ftp;

import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/**
 * A download, which keeps its connection until the server confirms that the transfer is complete. The end of the
 * data alone does not prove that, so the confirmation is read before the end of the stream is reported. Closing the
 * stream early drops the connection.
 */
final class FtpInputStream extends InputStream {
    private final FtpPool.Lease lease;
    private final FtpSession session;
    private final InputStream data;
    private final long expected;
    private long count;
    private boolean finished;
    private StorageException failure;

    /** @param expected the size the file should have, or {@code -1} */
    FtpInputStream(FtpPool.Lease lease, FtpSession session, InputStream data, long expected) {
        this.lease = lease;
        this.session = session;
        this.data = data;
        this.expected = expected;
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        Objects.checkFromIndexSize(offset, length, buffer.length);
        if (failure != null) throw failure;
        if (length == 0) return 0;
        if (finished) return -1;
        try {
            int read = data.read(buffer, offset, length);
            if (read >= 0) {
                count += read;
                return read;
            }
            data.close();
            session.finishTransfer("send the file");
        } catch (IOException | RuntimeException broken) {
            failure = FtpFailures.translate(broken);
            finished = true;
            lease.discard();
            throw failure;
        }
        finished = true;
        lease.close();
        if (expected >= 0 && count != expected) {
            failure = new StorageException(Reason.CONFLICT, "The file no longer has the expected size");
            throw failure;
        }
        return -1;
    }

    @Override
    public void close() throws IOException {
        if (finished) return;
        // Callers that know the size stop reading at the last byte; the transfer still has to complete.
        if (count == expected) {
            if (read() >= 0) {
                abandon();
                throw new StorageException(Reason.CONFLICT, "The file no longer has the expected size");
            }
            return;
        }
        abandon();
    }

    private void abandon() {
        finished = true;
        failure = new StorageException(Reason.OTHER, "The stream is closed");
        lease.discard();
        try {
            data.close();
        } catch (IOException ignored) {
            // The connection is gone already.
        }
    }
}
