# google-drive connector

Google Drive, through the Drive API v3: a folder in a My Drive, or a shared drive. It can be archived from and
archived to.

| | |
| --- | --- |
| Id | `google-drive` |
| Presets | `my-drive`, `shared-drive` |
| Kind | `REMOTE_FS`; archive source and target, without cold tiers |
| Stubs | `NONE`: archiving copies files and leaves the originals |
| Location | `my-drive`: a folder ID (from the folder's URL), or `root` for the whole My Drive. `shared-drive`: the shared drive's ID. |
| Endpoint | Leave it empty. Set it only for private endpoints and tests. |

## Options

| Option | Default | Meaning |
| --- | --- | --- |
| `prefix` | none | A folder path below the location that the connection is limited to. |
| `subject` | none | Service accounts with domain-wide delegation only: the Workspace user to act as. |
| `trash` | `true` | Deleted files go to the trash. When `false`, they are removed permanently, which needs the Manager role on shared drives. |

## Credentials

| Kind or mode | Fields |
| --- | --- |
| `service-account` | `json` (secret): a service account key. Only `"type": "service_account"` is accepted, as for the `gcs` connector. |
| `oauth-client` | `clientId`, `clientSecret` (secret), `refreshToken` (secret): an OAuth client and a user's refresh token. |
| `access-token` | `accessToken` (secret): a token with the `drive` scope that the host renews. |
| `gcp-adc` | None. Application Default Credentials, scoped to `https://www.googleapis.com/auth/drive`. |

A service account sees only what is shared with it. Add it to a shared drive as a Content manager, share a folder
with it, or give it domain-wide delegation for the `drive` scope and set `subject`. Service accounts have no
storage quota of their own, so upload to shared drives or with `subject`, not to a service account's own My Drive.

## Settings

| Setting | Default | Meaning |
| --- | --- | --- |
| `chunk-size` | `8388608` (8 MiB) | Resumable upload chunk, a multiple of 256 KiB. |
| `folder-cache-ttl` | `60s` | How long folder IDs are remembered between operations. |
| `max-retries`, `connect-timeout`, `request-timeout` | `6`, `30s`, `10m` | As for every REST connector. 403 rate-limit errors are retried like 429. |

## Paths in a store without paths

Drive addresses files by ID, and a folder can hold several items with the same name. The connector resolves paths
one folder at a time:

- When several folders share a name, the oldest is used, and new files go into it.
- A path that names several files is refused with `CONFLICT` rather than guessed. Scans still report each of them.
- Google Docs, Sheets, Slides and other native files have no bytes to transfer; scans skip them.
- Shortcuts are reported as `SYMLINK` entries whose `linkTarget` is `gdrive:<target id>`, and are not followed.
- Writing to an existing path uploads a new revision of the same file, so its ID, sharing and history are kept.

## Transfers and checksums

Uploads are staged first while their MD5 is computed, then sent through a resumable session that creates the file,
or its new revision, only once every byte has arrived. The connector compares Drive's MD5 and size with its own and
removes a new file whose content differs. `providerChecksums` returns Drive's MD5 and, where Drive has it, SHA-256.

## Testing

`GoogleDriveConformanceTest` runs the TCK in every build against an in-memory Drive API (`FakeDrive`).
`GoogleDriveLiveConformanceTest` runs it against a shared drive when `GDRIVE_TEST_SHARED_DRIVE` and
`GDRIVE_TEST_KEY_FILE` (a service account key file) are set.
