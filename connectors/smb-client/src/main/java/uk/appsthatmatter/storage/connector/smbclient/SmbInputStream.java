package uk.appsthatmatter.storage.connector.smbclient;

import com.hierynomus.smbj.share.File;
import uk.appsthatmatter.storage.connector.smbclient.SmbLinks.Link;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/** Reads an open file, translating smbj's unchecked failures, and closes its handle on the server. */
final class SmbInputStream extends InputStream {
    private final SmbLinks links;
    private final Link link;
    private final File file;
    private final InputStream data;
    private boolean closed;

    SmbInputStream(SmbLinks links, Link link, File file) {
        this.links = links;
        this.link = link;
        this.file = file;
        this.data = file.getInputStream();
    }

    @Override
    public int read() throws IOException {
        byte[] single = new byte[1];
        return read(single, 0, 1) < 0 ? -1 : single[0] & 0xFF;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        Objects.checkFromIndexSize(offset, length, buffer.length);
        if (closed) throw new IOException("The stream is closed");
        if (length == 0) return 0;
        try {
            return data.read(buffer, offset, length);
        } catch (IOException | RuntimeException failure) {
            throw links.failed(link, "read", failure);
        }
    }

    @Override
    public void close() throws IOException {
        if (closed) return;
        closed = true;
        data.close();
        try {
            SmbLinks.uninterrupted(file::close);
        } catch (RuntimeException failure) {
            // What was read is good, and the server closes the handle with the connection at the latest.
            links.discardIfLost(link, failure);
        }
    }
}
