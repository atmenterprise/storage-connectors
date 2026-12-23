package uk.appsthatmatter.storage.connector.sftp;

import org.apache.sshd.sftp.client.RawSftpClient;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.extensions.helpers.AbstractSftpClientExtension;

import java.io.IOException;

/** The {@code hardlink@openssh.com} request, which MINA SSHD implements only for servers. */
final class HardLinkExtension extends AbstractSftpClientExtension {
    HardLinkExtension(SftpClient client) {
        super("hardlink@openssh.com", client, (RawSftpClient) client, client.getServerExtensions());
    }

    void link(String existing, String link) throws IOException {
        var buffer = getCommandBuffer(2 * Integer.BYTES + existing.length() + link.length());
        putTarget(buffer, existing);
        putTarget(buffer, link);
        sendAndCheckExtendedCommandStatus(buffer);
    }
}
