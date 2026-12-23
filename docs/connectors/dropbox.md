# dropbox connector

Dropbox, through its API v2: one account's own files, or the team folders and team space of a Dropbox team. It can be
archived from and archived to.

| | |
| --- | --- |
| Id | `dropbox` |
| Presets | `personal` (an account's own files), `business` (what a member of a team can reach, including team folders) |
| Kind | `REMOTE_FS`; archive source and target, without cold tiers |
| Stubs | `NONE`: archiving copies files and leaves the originals |
| Location | A folder that starts with `/`, such as `/Archive`, or `/` for everything. For an app with App folder access, paths start in the app's folder. |
| Endpoint | Leave empty. The connector uses `api.dropboxapi.com` and `content.dropboxapi.com`, and both must be on the host's allow-list. A configured endpoint replaces both, for a gateway or tests. Only `https`, except for `localhost`. |

## Options

All of them are for the `business` preset.

| Option | Meaning |
| --- | --- |
| `teamMemberId` | The member to act as, such as `dbmid:AAH…`. Required with a team-linked app's token; leave it empty when a member connected the app. |
| `asAdmin` | The team member is an administrator, and reaches all team folders and the team space, but cannot change files in members' own folders. Default `false`. |
| `namespaceId` | The team folder or shared folder that paths start from. Empty means the account's root: the whole team space, or the member's Dropbox in teams that have no team space. |

## Credentials

| Kind | Fields |
| --- | --- |
| `refresh-token` | `appKey`, `appSecret` (secret), `refreshToken` (secret). Access tokens come from `/oauth2/token` and are renewed before they expire. Leave `appSecret` empty for a refresh token obtained with PKCE. |
| `access-token` | `token` (secret). Read again for every request. Dropbox access tokens expire after about four hours, so use this only when the host renews them. |

Create an app in the [Dropbox App Console](https://www.dropbox.com/developers/apps), and authorise it with
`token_access_type=offline` to get a refresh token. It needs these permissions (scopes):

- `account_info.read`, to find the account's namespaces;
- `files.metadata.read` and `files.content.read`;
- `files.content.write`, also for connections that only write;
- `team_data.member`, for a team-linked app.

Permissions added later only apply after the account is connected again.

## Settings

`chunk-size` (bytes per upload request, default 16 MiB; a multiple of 4 MiB, at most 148 MiB), `max-retries`
(default 6), `connect-timeout` (30s) and `request-timeout` (10m), as `KOONJ_CONNECTOR_DROPBOX_<SETTING>`. Each transfer
of a large file holds one chunk in memory. Some team plans limit the number of upload calls per month; larger chunks
use fewer.

## Names and case

Dropbox paths are case-insensitive but keep their case: `Report.txt` and `report.txt` are the same file. So:

- writing `report.txt` replaces `Report.txt`;
- archiving from a case-sensitive file system, where both can exist, keeps only the one written last;
- reading, `stat` and deleting work with any case, and `stat` returns the path as it was asked for;
- scans report names with the case that Dropbox keeps.

Dropbox refuses some names, such as those that end with a space. These fail with `INVALID_CONFIGURATION`.

## Transfers

Uploads are staged first. Files up to the chunk size are sent in one request, and larger ones through an upload
session. Dropbox creates or replaces the file only when it commits the complete upload, so there is no staging name in
Dropbox, and a failed upload leaves nothing behind. Abandoned sessions expire after seven days. Files can be up to 2 TiB.

Every request carries Dropbox's content hash (SHA-256 over the SHA-256 of each 4 MiB block), which Dropbox checks
before it accepts the data. Afterwards the connector compares the stored file's hash and size. If they differ,
it puts back the previous revision, or deletes the file if there was none. When the answer to a chunk is lost, the connector continues from the offset that Dropbox reports.

The content hash is not the SHA-256 of the file and has no `ProviderChecksum` algorithm, so `providerChecksums` is empty.

Google Docs and other documents that Dropbox can only export are skipped by scans. Symbolic links are reported as
`SYMLINK` entries, and are not followed, read or deleted. Folders that the account can see but not open are reported
without their contents, with a warning in the log. Replaced and deleted files stay in Dropbox's version history for as
long as the account's plan keeps them.

Throttled requests wait as long as Dropbox asks in `Retry-After`. Many parallel writes to one account or team folder make
Dropbox answer that it is busy; those are retried too, but fewer parallel transfers are faster.

## Teams

Dropbox addresses folders within namespaces. `personal` starts from the account's home folder, even for a member of a
team. `business` starts from the account's root namespace, which in teams with a team space contains the team folders and
the member's own folder. If the member changes teams, that root changes, and the connector follows it to the same path
in the new root; set `namespaceId` to stay in one team folder.

A connection's canonical location is the namespace and the path. Dropbox can show one folder in several namespaces, so
overlaps are only detected between connections that start from the same namespace. Dropbox does not say where an app
with App folder access keeps its folder, so for such apps the location is only right among connections of one app.

## Testing

`PersonalConformanceTest` and `BusinessConformanceTest` run the TCK in every build against an in-memory Dropbox
(`FakeDropbox`). `DropboxLiveConformanceTest` runs it against a real account when these are set; use a disposable folder
that exists:

- `DROPBOX_TEST_FOLDER`, such as `/tck`;
- `DROPBOX_TEST_TOKEN`, or `DROPBOX_TEST_REFRESH_TOKEN` and `DROPBOX_TEST_APP_KEY` with `DROPBOX_TEST_APP_SECRET` if the
  app has one;
- for a team, `DROPBOX_TEST_PRESET=business`, and optionally `DROPBOX_TEST_TEAM_MEMBER_ID` and
  `DROPBOX_TEST_NAMESPACE_ID`.
