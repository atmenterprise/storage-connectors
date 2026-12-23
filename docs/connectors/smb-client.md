# smb-client connector

SMB 2 and 3 shares on Windows servers, NAS systems and Samba, without mounting them. It can be archived from and
archived to.

Use the [`smb`](smb.md) connector for shares that the host has mounted: it also leaves stubs in place of archived files.

| | |
| --- | --- |
| Id | `smb-client` |
| Preset | `smb-client` |
| Kind | `REMOTE_FS`; archive source and target, without cold tiers |
| Stubs | `NONE`: archiving copies files and leaves the originals |
| Endpoint | Required: the server, such as `smb://files.example.com`. The port is 445 unless you add one (`smb://files.example.com:1445`). |
| Location | The share and an optional folder in it, such as `archive` or `archive/team-a` |
| Options | `requireEncryption` (default `false`): refuse servers without SMB 3 encryption |

The connector uses [smbj](https://github.com/hierynomus/smbj). SMB 1 is not supported.

## Credentials

| Kind | Fields |
| --- | --- |
| `password` | `username`, `password` (secret), `domain` (optional) |

Enter the domain in its own field, or the user as `user@domain`. Leave the domain empty for accounts on the server
itself. The connector signs in with NTLMv2; Kerberos is not supported, so servers and domains that refuse NTLM, and
accounts in the *Protected Users* group, cannot be used. Guest and anonymous access are refused.

The connector signs in on first use and stays signed in. It reads the credentials again whenever it reconnects, so a
rotated password is used from the next connection on.

## Security

- **Signing** is always required. A server that cannot sign or encrypt is not used.
- **Encryption** (SMB 3.0 and later) is used whenever the server supports it. Set `requireEncryption` to refuse other
  servers. A server that does not support it is refused before the credentials are sent.
- The host's allow-list (`ConnectorContext.checkHost`) is checked for the server, which is the only one the connector
  contacts: it does not follow DFS referrals or links to other servers. A path that is on another server through DFS
  fails with `UNSUPPORTED`; connect to the server that holds it instead.
- Do not turn on debug or trace logging for `com.hierynomus` in applications that log through SLF4J: smbj then logs
  parts of the sign-in messages.

## Least privilege

Give the account read access to the folder to archive from it, and also permission to create, write and delete files and
folders to archive to it. Both the share permissions and the file permissions apply.

## Names and links

SMB does not allow `< > : " \ | ? *` or control characters in names, nor names that end with a dot or a space. The
connector refuses such paths with `UNSUPPORTED`. Most servers ignore case, so `Report.txt` replaces `report.txt`.

Symbolic links, junctions and DFS links that the server reports are listed as `SYMLINK` entries and not followed, and
their targets are not reported. Deduplicated files and cloud placeholders are ordinary files; reading a placeholder can
make the server download it.

Paths below such a link are refused with `UNSUPPORTED`, because it could lead out of the connection's folder. The folder
in the connection's location must not be a link either.

Samba follows links itself by default, so they look like ordinary files and folders. Set `follow symlinks = no` on the
share to prevent this.

## Settings

`connect-timeout` (30s) and `request-timeout` (1m, for each request rather than each file), as
`KOONJ_CONNECTOR_SMB_CLIENT_<SETTING>`.

## Transfers

All threads share one connection. If it drops, the connector signs in again and repeats the request or upload once. A
read that is cut short fails with `COMMUNICATION`, and the host has to start it again.

Uploads are staged first, then written next to the target as `.koonj-transfer-<id>.koonj.tmp`, flushed to disk, checked
for size and renamed over the target in one step. Staging in the same folder matters on Windows, where a file moved from
another folder keeps that folder's permissions. If a host stops during an upload, the staging file remains; scans hide
it, and you can delete it. Windows may refuse to replace a file that another program has open, with `ACCESS_DENIED` or
`CONFLICT`; the old file is then unchanged.

A scan stops with `ACCESS_DENIED` at a folder that the account may not list, and names it. `System Volume Information`,
at the root of Windows drives, is left out. A file that no longer has the size the host expects is not read
(`CONFLICT`).

Scans report the access times the server gives. Windows servers may not update them, depending on their settings.
SMB keeps no checksums, so `providerChecksums` is empty. Capacity is that of the share, or of the user's quota.

## Testing

`SmbClientConformanceTest` (the TCK) and `SmbClientServerTest` need a server: they run when `SMB_TEST_ENDPOINT`,
`SMB_TEST_SHARE`, `SMB_TEST_USER` and `SMB_TEST_PASSWORD` are set, and are skipped otherwise. CI runs them against
Samba; see [CONTRIBUTING.md](../../CONTRIBUTING.md#smb-with-samba) to do the same. Windows Server and NAS systems are not covered.
