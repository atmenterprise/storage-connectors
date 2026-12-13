# local connector

Directories on the host: local disks, NAS and NFS mounts. It is the archive source for mounted storage, and Koonj builds
it in because FUSE and Samba rely on it.

| | |
| --- | --- |
| Id | `local` |
| Presets | `local` (local directory), `nas` (NAS mount), `nfs` (NFS mount) |
| Kind | `MOUNTED`; archive source and recall target |
| Stubs | `SYMLINK`: an archived file becomes a link to `koonj-ref://<uuid>` |
| Location | The absolute path of the root directory |
| Options | `verifyNfsMount` (default `false`; `true` for the `nfs` preset) |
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

## Least privilege

Run the host with an account that can read the tree it catalogs. Archive and recall also need write access to
create staging files, links and backups in each directory.
