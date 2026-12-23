# Separate the UI deployment from releases, and add the missing data sources

## Context

1. **UI deployment: not separated yet.** Commit `19a12a4` only stopped the UI's POM being signed and installed. The
   page is still deployed only by `.github/workflows/release.yml`, so every UI fix needs a new connector version.
2. **Data sources.** About half of the requested list already exists. This plan adds the rest, in groups.

Outcome: UI changes go live when merged to `main`, and every store on the list is covered or has a stated reason not
to be.

## What already exists (no work)

| Requested | Covered by |
| --- | --- |
| NFS v3/v4 as a first-class type | `local/nfs`, with a mount check |
| HDFS | `hdfs` |
| Databricks Volumes, DBFS | `databricks` |
| SharePoint Online, OneDrive for Business | `sharepoint` |
| Google Drive, shared drives | `google-drive` |
| Azure Blob Archive tier | `azure-blob`, with rehydration |
| GCS Archive class | `gcs` (readable without a restore) |
| Glacier Deep Archive | `s3/aws` storage class `DEEP_ARCHIVE`; the native vault API is skipped |

**Not planned: SCP.** It cannot list, stat or delete, which the SPI requires. SFTP covers the same servers.

## Part 1: Deploy the UI on its own

**New `.github/workflows/pages.yml`**
- Runs on pushes to `main` that touch `ui/**` or the workflow itself, and on `workflow_dispatch`.
- Uses its own `pages` concurrency group with `cancel-in-progress: false`, the `github-pages` environment, and only
  `contents: read`, `pages: write` and `id-token: write`. It never sees the signing or Central secrets.
- In `ui/`: `npm ci`, `npm test`, `npm run build`.
- Copies `catalog.json`, `catalog.json.sig` and `release-keys.pub` unchanged from the most recently published release,
  pre-releases included. It stops without deploying if any is missing, because hosts read them from the same site.
- Deploys to GitHub Pages.

The catalog comes from release assets, not the live site, because Pages is cached: a UI deploy just after a release
could otherwise put the old catalog back. The live file and the v0.1.2 asset are byte-identical today.

**Changes to `release.yml`**
- Merge the new catalog from the latest release's assets instead of the live site, still checking its signature.
- Remove the Node, Pages configuration, UI copy, upload and deploy steps. Pass `-Dui.skip` to Maven.
- After creating the GitHub release, run `gh workflow run pages.yml --ref main`. Swap the `pages` and `id-token`
  permissions for `actions: write`.
- Drop the `github-pages` environment. Tag-push releases then no longer need the `v*` environment rule.

`ui` stays a Maven module, so `mvn verify` and CI still test it. Update `catalog/README.md`, `ui/README.md`,
`README.md` and the workflow comments.

## Part 2: The missing data sources

### Group A: mounted file systems (presets, no new modules)

| Connector | New presets |
| --- | --- |
| `local` | `efs`, `fsx-lustre`, `fsx-ontap` (NFS), `lustre`, `spectrum-scale`, `beegfs`, `cephfs`, `glusterfs` |
| `smb` | `fsx-windows`, `fsx-ontap` (SMB) |
| `hdfs` | `ezmeral` (MapR / HPE Ezmeral, through HttpFS) |

- `LocalConnector` already takes one `requiredFilesystem` prefix. Accept a set, and add a `filesystem` option
  (`lustre`, `gpfs`, `beegfs`, `ceph`, `glusterfs`) that the presets set, so a missing mount is not mistaken for an
  empty directory. `efs` and `fsx-ontap` use the existing `verifyNfsMount`, which keeps working for saved connections.
- FUSE clients report other type names (such as `fuse.glusterfs`). Confirm each name from vendor documentation.

### Group B: network protocols (four new modules)

| Module | Library | Presets | Stubs | Tests in every build |
| --- | --- | --- | --- | --- |
| `sftp` | Apache MINA SSHD 2.21.0 | `sftp` | `SYMLINK` | Its embedded server |
| `webdav` | `storage-connector-rest` | `webdav`, `nextcloud`, `owncloud` | `NONE` | Fake on `FakeServer` |
| `ftp` | Commons Net 3.13.0 | `ftps`, `ftps-implicit`, `ftp` | `NONE` | Apache FtpServer 1.2.1 |
| `smb-client` | smbj 0.15.0 | `smb-client` | `NONE` | No: Samba container, `SMB_TEST_*`, started in `ci.yml` |

All are `REMOTE_FS`, source and target. Koonj only archives from storage with stubs, so there `sftp` is a source and
a target, and the other three are targets only. Mounted SMB shares remain sources through `smb`.

- **All:** upload to a staging name, then rename into place. Call `checkHost` first, and read secrets on each login.
- **`sftp`:** password or private key. A pinned host key is required; an unknown key is never accepted. Stubs follow
  `LocalConnector`'s backup, commit and rollback order. Servers that refuse links return `UNSUPPORTED`.
- **`webdav`:** walk with `Depth: 1`, since many servers refuse `infinity`. Parse XML with external entities off.
  Check that `RestClient` copes with XML error bodies. Passwords go over HTTPS only, except to loopback.
- **`ftp`:** pool connections, as each carries one transfer. Ignore the address in `PASV` replies. Document that
  plain FTP is unencrypted. Risk: servers that require TLS session reuse may refuse Commons Net; test early.
- **`smb-client`:** a separate module, because capabilities belong to a connector, not a preset. smbj is Apache-2.0;
  jcifs-ng is LGPL.

### Group C: SaaS file services (three new modules)

All use `storage-connector-rest`, with an in-memory fake for every build and a `*LiveConformanceTest` for real
accounts. All are `REMOTE_FS` with `NONE` stubs, so they are targets only in Koonj.

| Module | Presets | Credentials | Notes |
| --- | --- | --- | --- |
| `dropbox` | `personal`, `business` | Refresh token with app key, or access token | Upload sessions, content-hash check, team folders |
| `box` | `box` | Client credentials, or access token | Addressed by ID, so follow `DriveConnector`; chunked uploads, SHA-1 check |
| `egnyte` | `egnyte` | Access token | Chunked uploads, SHA-512 check; low API rate limits, so rely on `Retry-After` |

Provider hashes are checked inside each connector, as SharePoint does with QuickXorHash. The API stays at 1.2, so
existing hosts can load every new bundle.

### Group D: tape (one new module)

`ltfs` reuses `LocalConnector`, as `smb` does, but is an archive **target** only, with `NONE` stubs. It checks that the
LTFS volume is mounted. When replacing a file it renames the old one instead of copying it, since a copy would be
rewritten to tape. The guide recommends one transfer at a time. Real tape hardware is not covered by tests.

### For every new store

- Follow "Adding a connector" in `AGENTS.md`: root `pom.xml`, provider and service file, TCK and provider tests,
  `docs/connectors/<id>.md`, README tables and the CONTRIBUTING test table.
- `ui/src/catalog/stores.ts`: add the groups **Network protocols** and **Tape and offline archive**, and rename "Data
  platforms" to **Big data and HPC**. Place EFS and FSx in file shares, the parallel file systems in Big data and HPC,
  and Dropbox, Box and Egnyte in documents. `stores.test.ts` uses `webdav` as its unknown connector; change that id.
- Add brand marks to `connectorBrands.ts` where Simple Icons has one, and an entry in `news.ts`. Preset icons must
  exist in `ui/src/shared/ui/primitives.tsx`.

## Order

One branch and pull request per step, each releasable alone:

1. UI deployment
2. Group A
3. `sftp`, then `webdav`, `ftp`, `smb-client`
4. `dropbox`, `box`, `egnyte`
5. `ltfs`

I will not tag, release or change versions. New stores appear in the catalog at your next release. Koonj builds in
`local`, so its new presets also need a Koonj dependency update.

## Verification

- **UI deployment:** run `actionlint` on both workflows. After merging, confirm that the page updates with no new
  release, and that the live `catalog.json`, `.sig` and key still match the latest release's assets by SHA-256. The
  release path is proven only by your next release; check then that it starts `pages.yml` and the new version appears.
- **Each connector:** `mvn verify -pl connectors/<id> -am`, with the TCK passing and not skipped. For `smb-client`, run
  it against Samba locally.
- **Group A:** unit tests with a stubbed filesystem type, as `LocalConnectorTest` does. Real Lustre, GPFS, BeeGFS and
  FSx mounts are not tested.
- **SaaS:** the live tests need accounts from you. Without them, the pull request says only the fakes were run.
- **Before each pull request:** full `mvn verify`, then the bundle tool's `verify --allow-unsigned` on all bundles.
  Build a local catalog, run `npm run dev` and check that each new store is in the right group.
