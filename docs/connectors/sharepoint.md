# sharepoint connector

SharePoint Online document libraries and OneDrive for Business, through Microsoft Graph. It can be archived from
and archived to.

| | |
| --- | --- |
| Id | `sharepoint` |
| Presets | `sharepoint` (a site's document library), `onedrive` (a user's OneDrive) |
| Kind | `REMOTE_FS`; archive source and target, without cold tiers; reports capacity (the site or OneDrive quota) |
| Stubs | `NONE`: archiving copies files and leaves the originals |
| Location | `sharepoint`: the site URL, such as `https://contoso.sharepoint.com/sites/Finance` (or `https://contoso.sharepoint.com` for the root site). `onedrive`: the user's principal name, such as `user@contoso.com`, or object id. |
| Endpoint | Leave it empty for the global cloud. For national clouds, the Graph URL: `https://graph.microsoft.us` (GCC High), `https://dod-graph.microsoft.us` (DoD) or `https://microsoftgraph.chinacloudapi.cn`. Tokens then come from the matching Entra ID authority. |

## Options

| Option | Default | Meaning |
| --- | --- | --- |
| `library` | the site's default library | `sharepoint` only. The document library's name, such as `Documents`. |
| `prefix` | none | A folder inside the library or OneDrive that the connection is limited to. |

## Credentials

| Kind or mode | Fields |
| --- | --- |
| `client-secret` | `tenantId`, `clientId`, `clientSecret` (secret): an app registration with application permissions. |
| `client-certificate` | `tenantId`, `clientId`, `certificatePem` (secret): the certificate and its unencrypted PKCS#8 private key, in PEM. |
| `access-token` | `accessToken` (secret): a Graph token that the host obtains and renews; read again for every request. |
| `azure-default-credential` | None. Uses the Azure default credential chain, such as a managed identity or workload identity. |

## Least privilege

Use the `Sites.Selected` application permission and grant the app `write` (or `read`) on just the sites it needs,
rather than `Sites.ReadWrite.All`. OneDrive connections need `Files.ReadWrite.All`, which covers every user's
OneDrive; prefer SharePoint libraries where you can.

## Settings

| Setting | Default | Meaning |
| --- | --- | --- |
| `chunk-size` | `10485760` (10 MiB) | Upload session chunk: a multiple of 320 KiB, at most 60 MiB. |
| `max-retries` | `6` | Retries of throttled (429, 503) and failed requests. `Retry-After` is honoured. |
| `connect-timeout`, `request-timeout` | `30s`, `10m` | Per attempt. |

In Koonj these are `KOONJ_CONNECTOR_SHAREPOINT_<SETTING>`, such as `KOONJ_CONNECTOR_SHAREPOINT_CHUNK_SIZE`.

## Transfers and checksums

Every upload is staged first (in memory up to 8 MiB, otherwise in a private `rwx------` temporary directory), so a
source that is shorter or longer than declared is refused before anything is sent, and its QuickXorHash is computed
on the way. Files up to 4 MiB are uploaded in one request; larger ones go through an upload session, which only
creates or replaces the file when the last chunk arrives. Upload and download URLs are pre-authenticated, so the
Graph token is never sent to them. The connector then compares the QuickXorHash SharePoint reports with its own and
deletes the file if they differ.

Business drives keep only QuickXorHash, which `ProviderChecksum` has no algorithm for, so `providerChecksums`
returns a SHA-256 only when the drive keeps one, and is usually empty.

Deleted files go to the site's recycle bin. Replaced files keep their earlier versions in version history.
`testAccess` writes, reads back and deletes a one-byte probe under `.koonj-transfer/`; that folder stays and is
hidden from scans. OneNote notebooks and other packages are neither files nor folders and are skipped.

## Testing

`SharePointConformanceTest` runs the TCK in every build against an in-memory Microsoft Graph (`FakeGraph`).
`SharePointLiveConformanceTest` runs it against a real site when `SHAREPOINT_TEST_SITE`, `SHAREPOINT_TEST_TENANT`,
`SHAREPOINT_TEST_CLIENT_ID` and `SHAREPOINT_TEST_CLIENT_SECRET` are set (optionally `SHAREPOINT_TEST_LIBRARY`).
