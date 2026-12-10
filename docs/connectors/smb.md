# smb connector

SMB/CIFS shares. The connector reuses the `local` connector's code, so its behaviour, stubs and safety checks are
the same.

| | |
| --- | --- |
| Id | `smb` |
| Presets | `smb` |
| Kind | `MOUNTED`; archive source and recall target |
| Stubs | `SYMLINK` |
| Location | The absolute path where the share is mounted on the host. On Windows, a UNC path (`\\server\share`, `//server/share` or `smb://server/share`) also works. |
| Credentials | None. Mount the share with the credentials it needs; the connector uses the host's identity. |

## Setup

On Linux, mount the share with symbolic-link support so archive stubs can be created, for example with the
`mfsymlinks` option:

```bash
mount -t cifs //nas.example/archive /mnt/archive -o credentials=/etc/smb-archive.cred,uid=koonj,gid=koonj,mfsymlinks
```

UNC paths are only accepted on Windows. On other platforms, registering one fails with
"Mount the SMB share on the server and register its absolute mount path".

## Least privilege

Give the mount account read access to catalog, plus write access where archive and recall run.
