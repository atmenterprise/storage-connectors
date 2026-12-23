# sftp connector

Files on any server that speaks SFTP over SSH, such as OpenSSH. It can be archived from and archived to.

| | |
| --- | --- |
| Id | `sftp` |
| Presets | `sftp` |
| Kind | `REMOTE_FS`; archive source and target, without cold tiers |
| Stubs | `SYMLINK`: an archived file becomes a link to `koonj-ref://<uuid>` |
| Location | An absolute path on the server, such as `/archive/team-a`. It must exist. |
| Endpoint | Required: `sftp://host` or `sftp://host:port`. The port defaults to 22. |
| Options | `hostKey`: the server's public host key. Required. |

It uses the Apache MINA SSHD client, with Bouncy Castle for Ed25519 and encrypted private keys. It does not read the
host user's `~/.ssh`, and does not register a security provider in the host's JVM.

## Credentials

| Kind | Fields |
| --- | --- |
| `password` | `username`, `password` (secret). Also answers servers that ask for the password interactively. |
| `private-key` | `username`, `privateKey` (secret), `passphrase` (secret, for encrypted keys) |

Private keys can be in OpenSSH or PEM format. Convert PuTTY keys to OpenSSH format with PuTTYgen first. ECDSA keys in
PEM format must name their curve, which those from `ssh-keygen -m PEM` on macOS do not. `ssh-keygen -p -f <copy of the
key>` converts them to OpenSSH format.

## Host key

The host key proves that the server is the right one, so a connection without it is not valid. The connector never
accepts an unknown key, not even on the first connection, and sends no credentials before the key has been checked.

Copy a public key from the server, for example `/etc/ssh/ssh_host_ed25519_key.pub`, or fetch it:

```bash
ssh-keyscan -t ed25519 files.example.com
```

`ssh-keyscan` trusts whatever answers. Compare the fingerprint, which `ssh-keygen -lf <file>` prints, with one from the
server's administrator before you use the key.

`hostKey` takes lines from `.pub` files, `ssh-keyscan` or `known_hosts`. Only the key counts; host names in front of it
are ignored. Ed25519, ECDSA and RSA keys work. RSA keys need a server that signs with SHA-2, as OpenSSH has since 7.2.

If the server presents another key, requests fail with `INVALID_CONFIGURATION` and a message with that key's
fingerprint. To change a server's key without downtime, enter the old and the new key on separate lines, both of the
same type, and remove the old one afterwards. With keys of several types, the server's key of the first type that both
sides support is used, so pin every type that the server may present.

## Settings

`connect-timeout` (default 30s) covers connecting and logging in, and `request-timeout` (10m) is the longest wait for
the answer to one request. Set them as `KOONJ_CONNECTOR_SFTP_<SETTING>`.

## Behaviour

- All requests share one SSH session. It opens on first use and again after it has been lost, with credentials read
  anew for each login. Requests that only read are repeated once on the new session. Writes fail and can be retried.
- Locations are compared after the server has resolved links in them, as OpenSSH does. Servers that do not resolve them
  can hide that two connections overlap.
- Paths never escape the location. Paths through links are refused, and scans report links without following them.
- Uploads are staged as `.koonj-transfer-*.koonj.tmp` in the destination directory, checked for size and renamed into
  place. Scans skip these files.
- New and recalled files are readable only by the account that connects (`rw-------`), as with the `local` connector.
  Replacing a file keeps its permissions. Servers that do not accept permissions use their own defaults.
- Replacing a file is atomic on servers with OpenSSH's `posix-rename@openssh.com` extension. On others, the old file
  is moved aside first and put back if the rename fails, so the path is missing for a moment.
- Stubbing and restoring keep the old file until the host's commit succeeds, and put it back if the commit fails.
- Servers that refuse links, or change their targets, fail stubbing with `UNSUPPORTED` and keep the file.
- Scans need the server to report file types, as OpenSSH does. Servers should also describe links themselves in
  listings. If one follows them, the connector checks each entry separately once it notices, which is slower.
- Files and directories whose names are not valid UTF-8 cannot be read. Directories are skipped with a warning in the
  log.
- SFTP has no standard checksums, so `providerChecksums` is empty. Owners are reported as numeric user ids.

## Least privilege

Use an account that can only use SFTP and only reach the location, for example with OpenSSH's `ForceCommand
internal-sftp` and `ChrootDirectory`. With a chroot, the location is the path inside it. Scans need read access.
Archiving and recall also need write access to each directory, to create staging files and links.

## Testing

`SftpConformanceTest` and `SftpBasicServerConformanceTest` run the TCK in every build against MINA SSHD's embedded
server, with OpenSSH's extensions and without them.
