# local connector

Directories on the host: local disks, NAS and NFS mounts, and parallel file systems such as Lustre and CephFS. It is the
archive source for mounted storage, and Koonj builds it in because FUSE and Samba rely on it.

| | |
| --- | --- |
| Id | `local` |
| Presets | `local` (local directory), `nas` (NAS mount), `nfs` (NFS mount), and the [mounted file systems](#mounted-file-systems) `efs`, `fsx-lustre`, `fsx-ontap`, `lustre`, `spectrum-scale`, `beegfs`, `cephfs`, `glusterfs` |
| Kind | `MOUNTED`; archive source and recall target |
| Stubs | `SYMLINK`: an archived file becomes a link to `koonj-ref://<uuid>` |
| Location | The absolute path of the root directory |
| Options | `verifyNfsMount` (default `false`; `true` for the `nfs`, `efs` and `fsx-ontap` presets), `filesystem` (`lustre`, `gpfs`, `beegfs`, `ceph` or `glusterfs`; unset by default) |
| Credentials | None. The connector uses the host process's own filesystem identity (`host`). |

## Behaviour

- Paths never escape the root: traversal segments are rejected, and so are paths whose parent directories are links.
- Scans do not follow links. Links are reported as `SYMLINK` entries with their resolved target, or with the
  canonical `koonj-ref://<uuid>` reference for archive stubs.
- Writes are staged as `.koonj-transfer-*.koonj.tmp` in the destination directory and moved into place atomically.
  Scans skip these staging files.
- Stubbing and restoring keep a hard-link (or copy) backup until the host's commit succeeds, and put it back if
  the commit fails.
- On Windows, where a link target cannot contain `:`, stubs point at `.koonj-ref-<uuid>` and are reported with the
  same canonical reference. A `<name>.koonj.symlink` marker file holding `KOONJ-SYMLINK\ns3://...` is also
  recognised as a stub on filesystems without links.
- Scans report each file's last access time without changing it. The mount decides how it is kept: `relatime` (the
  Linux default) updates it at most about once a day, and `noatime` never does. Backup, antivirus and indexing tools
  that read files can update it too.
- `capacity()` reports the file store's total, used and available space.

## NFS

NFS shares are mounted by the host's operating system, so the `nfs` preset is the `local` connector with one
extra check: `verifyNfsMount`. When it is on, the root must be on a filesystem whose type starts with `nfs`
(`nfs`, `nfs4`), as `/proc/mounts` or the platform equivalent reports it. If the share is not mounted, the empty
mount-point directory underneath would otherwise look like a storage location whose files were all deleted.

The type is checked when the connector first resolves its root, and again on every `checkConnectivity` and
`testAccess`. A mismatch fails with `INVALID_CONFIGURATION`: "Expected a nfs mount at the storage root but found
ext4". FUSE and Samba work as they do for `local`.

## Mounted file systems

Mount the file system on the host with its own client, then register the mount path. Each preset refuses to work until
the root is on the expected file system, so a missing mount is not mistaken for an empty directory.

| Preset | Storage | Check | Mount types accepted |
| --- | --- | --- | --- |
| `efs` | Amazon EFS, with the EFS mount helper or the NFS client | `verifyNfsMount` | `nfs`, `nfs4` |
| `fsx-ontap` | Amazon FSx for NetApp ONTAP over NFS. For SMB, use the [smb](smb.md) connector. | `verifyNfsMount` | `nfs`, `nfs4` |
| `fsx-lustre` | Amazon FSx for Lustre | `filesystem=lustre` | `lustre` |
| `lustre` | Lustre | `filesystem=lustre` | `lustre` |
| `spectrum-scale` | IBM Storage Scale, formerly Spectrum Scale and GPFS | `filesystem=gpfs` | `gpfs` |
| `beegfs` | BeeGFS | `filesystem=beegfs` | `beegfs` |
| `cephfs` | CephFS, with the kernel client or `ceph-fuse` | `filesystem=ceph` | `ceph`, `fuse.ceph`, `fuse.ceph-fuse` |
| `glusterfs` | GlusterFS, with its FUSE client | `filesystem=glusterfs` | `glusterfs`, `fuse.glusterfs` |

`filesystem` is checked at the same times as `verifyNfsMount`, and fails in the same way: "Expected a lustre mount at the
storage root but found ext4". The type must match one of the names above in full. To see what the host reports, run
`findmnt -T <path>`.

- Where one of these file systems is exported over NFS, such as CephFS through NFS-Ganesha, use the `nfs` preset.
- These presets reject an empty `filesystem`, because it would turn the check off. To use a mount without a check, choose
  the `local` or `nas` preset.
- `filesystem` and `verifyNfsMount` cannot be combined.
- Mounts made on demand by systemd or autofs are recognised by the file system they mount, not as `autofs`.

The checks are tested with simulated mount types, not against real mounts of these file systems.

## Least privilege

Run the host with an account that can read the tree it catalogs. Archive and recall also need write access to
create staging files, links and backups in each directory.
