# smb connector

SMB/CIFS shares. The connector reuses the `local` connector's code, so its behaviour, stubs and safety checks are
the same.

| | |
| --- | --- |
| Id | `smb` |
| Presets | `smb`, `fsx-windows` (Amazon FSx for Windows File Server), `fsx-ontap` (Amazon FSx for NetApp ONTAP over SMB) |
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

The presets differ only in name. For FSx, mount the share with the file system's DNS name, such as
`//fs-0123456789abcdef0.example.com/share`. For an ONTAP volume mounted over NFS, use the `fsx-ontap` preset of the
[local](local.md) connector instead.

## Missing mounts are not detected

This connector does not check that the share is mounted, with any preset. If it is not, the empty mount-point directory
looks like a share whose files were all deleted, and files written there go to the host's own disk. Make sure the share
is mounted before the host starts, for example with an `/etc/fstab` entry and a dependency on the mount in the host's
service definition. As a further guard, let only root write to the unmounted directory.

## Least privilege

Give the mount account read access to catalog, plus write access where archive and recall run.
