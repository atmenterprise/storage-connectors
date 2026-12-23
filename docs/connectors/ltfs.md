# ltfs connector

Tape cartridges mounted on the host with LTFS, the Linear Tape File System. The connector is an archive target only:
it stores files on tape and reads them back. It reuses the `local` connector's code, with safety checks for tape.

| | |
| --- | --- |
| Id | `ltfs` |
| Presets | `ltfs` |
| Kind | `MOUNTED`; archive target only, without cold tiers |
| Stubs | `NONE` |
| Location | The absolute path where the tape is mounted, such as `/ltfs`, or a folder on it |
| Options | None |
| Credentials | None. The connector uses the host process's own filesystem identity (`host`). |

**Real tape hardware is not covered by tests.** The conformance tests run on a temporary directory that claims to be
an LTFS volume. Try your own drive and cartridge with files you can lose before you rely on it.

## Setup

Mount a formatted cartridge with the [LTFS](https://github.com/LinearTapeFileSystem/ltfs) `ltfs` command, then
register the mount path:

```bash
ltfs -o devname=/dev/sg43 /ltfs
```

LTFS lets other accounts use the volume when root mounts it. If the host runs as another account, use the `uid` and
`gid` mount options to give it the files, or mount the tape as that account.

A connection stands for a mount path, not for one cartridge: the connector does not check which tape is mounted there.
Use a separate mount path and connection for each cartridge, and do not mount another one in its place.

## Mount check

LTFS mounts a volume with the name `ltfs:<device>`, as the first column of `/proc/mounts` shows. The connector checks
for that name before every operation. It does not accept the filesystem type `fuse`, which many other filesystems
share. Without a mounted tape, operations fail with `INVALID_CONFIGURATION`: "The storage root is not on a mounted
LTFS volume". So nothing is written to the empty directory underneath, and a missing tape does not look like deleted
files.

| Platform | Support |
| --- | --- |
| Linux | Supported, with the open-source LTFS or a product built on it that keeps the `ltfs:` name |
| macOS | Should work, as LTFS sets the same name there, but no mount has been tried |
| Windows | Not supported: Java reports the volume label there instead of the `ltfs:` name |

## Transfers

**Run one transfer at a time.** A drive has one head and writes in one place. Parallel transfers make it seek back and
forth, which is slow, wears the tape and spreads files over it. Set the host to one transfer for this connection, and
do not read from a tape while writing to it.

- Files are written once, as `.koonj-transfer-<uuid>.koonj.tmp` in the destination folder, and then renamed into
  place. Scans skip these names.
- When a restore to this storage replaces a file, the old one is renamed to such a hidden name, never copied, since a
  copy would be written to tape again. It is deleted after the host's commit succeeds, and renamed back if the commit
  fails.
- If the process stops between those renames, the old file stays under its hidden name, and its normal name may be
  missing. Find it with `ls -A`, and rename it back or delete it. An interrupted write can leave a hidden partial file
  too, so check the size and content first.

A scan can fail with `NOT_FOUND` if a file is renamed while its folder is being listed, so scan when no transfer is
running. Files named `*.koonj.symlink`, the stub markers of other stores, are refused.

### When a file is safe

LTFS writes its index, the list of files, every 5 minutes by default and when the tape is unmounted. **A finished
transfer is not in the index yet**: after a power or drive failure, files written since the last index may be lost, or
need recovery with `ltfsck`. The connector does not write the index itself. Before originals are deleted or replaced by
stubs, either mount with `-o sync_type=close`, which writes the index each time a file is closed and uses more tape and
time, or unmount the tape cleanly. Wait for the `ltfs` process to end before you eject the tape.

## Space

Tape is only ever written at the end. **Deleting or replacing a file does not free its space**; only formatting the
cartridge again does, which erases everything on it. Even a failed transfer uses up the tape it wrote.

`capacity()` reports what LTFS reports: the total and the remaining capacity of the tape. Used space therefore
includes deleted and replaced files.

## Least privilege

Run the host with an account that can read and write the folder on the tape. It needs no access to the tape device.
