# ftp connector

FTP servers, over TLS (FTPS) or plain FTP. It can be archived from and archived to.

| | |
| --- | --- |
| Id | `ftp` |
| Presets | `ftps` (explicit TLS, the default), `ftps-implicit` (implicit TLS), `ftp` (not encrypted) |
| Kind | `REMOTE_FS`; archive source and target, without cold tiers |
| Stubs | `NONE`: archiving copies files and leaves the originals |
| Location | An absolute path as the login sees it, such as `/archive/team-a`, or `/` |
| Endpoint | Required: `ftps://host[:port]` for both FTPS presets, `ftp://host[:port]` for `ftp`. The port defaults to 21, or 990 for `ftps-implicit`. |

**Plain FTP sends passwords and data unencrypted.** Anyone on the network path can read and change them. Use the `ftp`
preset only on a network you trust, for servers that offer no TLS. The connector never falls back to it: if a server
refuses TLS or an encrypted data channel (`PROT P`), an FTPS connection fails. SFTP is a different protocol, over SSH,
which this connector does not speak.

## Credentials

| Kind or mode | Fields |
| --- | --- |
| `password` | `username`, `password` (secret). Read again at each login. |
| `anonymous` | None. Logs in as `anonymous`, for public servers. |

## Certificates

FTPS checks the server's certificate and that it was issued for the endpoint's host name, on the control connection and on
every data connection. For a private certificate authority or a self-signed certificate, set `caCertificate` to its PEM
text (`-----BEGIN CERTIFICATE-----`). The connection then trusts only that, instead of the JVM's trust store. The
certificate still has to name the host, as a subject alternative name. There is no option to skip these checks.

## TLS session reuse

Some servers, such as vsftpd and ProFTPD by default, only accept a data connection that resumes the TLS session of its
control connection. The connector does this, and was tested against vsftpd 3.0 and ProFTPD 1.3.8 with the requirement
on. Two things to know:

- **vsftpd limited to TLS 1.2** (as on older systems) gives its session tickets a lifetime that Java rejects, and then
  refuses transfers with `522 SSL connection failed; session reuse required`. Enable TLS 1.3 on the server, start the
  host's JVM with `-Djdk.tls.client.enableSessionTicketExtension=false`, or set `require_ssl_reuse=NO` in vsftpd.
- **ProFTPD with TLS 1.3** sends no new ticket after an upload, and Java uses each ticket once. The connector therefore
  logs in again after each upload to such a server, which costs a moment per file.

## Connections and firewalls

An FTP connection carries one transfer at a time, so the connector keeps a pool. A download holds its connection until it
completes; closing it early drops the connection. When all are busy, other operations wait for `connection-wait`, then
fail. Servers often limit connections per user or address, so set `max-connections` below that limit.

Transfers are binary and passive: the client opens the data connections, with `EPSV`, or `PASV` where that is refused.
The address in a `PASV` reply is ignored and data always goes to the control connection's host, so servers behind NAT
work and a reply cannot direct the connector elsewhere. The firewall must allow the server's passive ports.
The control connection sends TCP keep-alives, so that firewalls do not drop it during a long transfer.

## Settings

As `KOONJ_CONNECTOR_FTP_<SETTING>`:

| Setting | Default | Meaning |
| --- | --- | --- |
| `max-connections` | 8 | Connections per storage connection |
| `connection-wait` | 5m | How long to wait for a free one |
| `connect-timeout` | 30s | Opening a control or data connection |
| `request-timeout` | 2m | How long the server may stay silent, during a command or a transfer |

## Transfers

Uploads are staged first, then written to a file under `.koonj-transfer/` in the connection's directory, checked for
size, and renamed over the target. Servers differ on renaming over an existing file. Where it is refused, the old file is
moved aside first, and moved back if the rename fails; for that moment the file is missing. Scans hide the staging
directory. If the connection is lost for good at that point, the old file remains there with the suffix `-previous`, and
the log says where.

A download is complete only when the server confirms it, so a broken transfer fails rather than ending early.

## Listings and times

- **Servers with `MLSD` and `MLST`** report exact types, sizes and modification times in UTC.
- **Servers without them**, such as vsftpd, are read with `LIST` in Unix or Windows format, plus `SIZE`, and with
  `MDTM` for the exact time of each file, which makes scans of large directories slower. Hidden files are asked for with
  `LIST -a`, which some servers ignore.
- **Servers with neither `MLSD` nor `MDTM`** leave only the time in the `LIST` output. It has minutes, or only the day
  for older files, and no time zone; the connector reads it as UTC, so it can be hours off. Directories and links
  always have this time in scans of servers without `MLSD`.

Links are listed as `SYMLINK` entries, without following them, and are neither deleted nor replaced. Servers
follow links when asked about a single path, so `stat` and reads may describe the file behind one. Names are sent as
UTF-8; on servers that use another encoding, files with non-ASCII names cannot be read. FTP servers give the same reply for
missing and for forbidden files, so the connector checks the parent directory: a scan fails, rather than leaving files
out, when a listed directory cannot be opened. Paths with line breaks are refused, since they would start another FTP
command.

FTP has no standard checksum command, so `providerChecksums` is empty. Two logins to the same server that see different
root directories look like the same location to a host that checks for overlapping connections.

## Testing

The TCK runs in every build against an embedded Apache FtpServer: over plain FTP, over FTPS with explicit and implicit
TLS, and against a server without `MLSD`, `MLST` and `EPSV`, as vsftpd is. Windows servers were not tested.
