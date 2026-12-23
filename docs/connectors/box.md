# box connector

Box, through the Box API: a folder and everything below it. It can be archived from and archived to.

| | |
| --- | --- |
| Id | `box` |
| Presets | `box` |
| Kind | `REMOTE_FS`; archive source and target, without cold tiers |
| Stubs | `NONE`: archiving copies files and leaves the originals |
| Location | A folder ID: the number at the end of the folder's URL, such as `123456789` in `https://app.box.com/folder/123456789`. `0` is the account's top folder. |
| Endpoint | Leave it empty. Set it only for tests: API, token and upload requests then all go to it. |

## Options

| Option | Default | Meaning |
| --- | --- | --- |
| `prefix` | none | A folder path below the location that the connection is limited to. |

## Credentials

| Kind | Fields |
| --- | --- |
| `client-credentials` | `clientId`, `clientSecret` (secret), `subjectType` (`enterprise`, the default, or `user`), `subjectId`: the client credentials grant of a Box Platform App. |
| `access-token` | `accessToken` (secret): an OAuth access token that the host renews. |

For `client-credentials`, create a Platform App with server authentication (client credentials grant) in the Box
Developer Console, let it read and write all files and folders, and have an administrator authorize it.

- `enterprise`, with the enterprise ID, acts as the app's service account. The account sees only what is shared with
  it: invite its email address, shown in the Developer Console, to the folder as an Editor.
- `user`, with a user ID, acts as that user. The app also needs permission to generate user access tokens and, for
  users other than its own app users, App + Enterprise Access.

Tokens last about an hour. The connector reuses each one and reads the client secret again for the next.

## Settings

| Setting | Default | Meaning |
| --- | --- | --- |
| `processing-timeout` | `10m` | How long to wait while Box assembles a large upload or prepares a download. |
| `max-retries`, `connect-timeout`, `request-timeout` | `6`, `30s`, `10m` | As for every REST connector. |

In Koonj these are `KOONJ_CONNECTOR_BOX_<SETTING>`.

## Hosts

The host must allow `api.box.com` and `upload.box.com`. Large uploads can continue on a regional host that Box chooses
below `box.com`, and downloads are redirected to a host below `boxcloud.com`, such as `dl.boxcloud.com`. Each one is
checked with the host before it is used. Credentials are sent only to Box's API and upload hosts, never to download
hosts.

## Paths in a store without paths

Box addresses items by ID. The connector finds a path by listing one folder at a time, and remembers the IDs of up to
10,000 recent items. Before it uses a remembered ID it asks Box where that item is now, so items that were moved,
renamed, deleted or recreated are looked up again.

- Finding a file for the first time lists its folder, 1,000 items to a request. Avoid folders with very many files.
- Box treats names that differ only in case as the same, but archives may not. Writing `report.txt` beside
  `Report.txt` is refused with `CONFLICT` rather than replacing it.
- Names of more than 255 characters or with trailing spaces are refused with `UNSUPPORTED`.
- Web links are reported as `SYMLINK` entries whose `linkTarget` is `box:web_link/<id>`. They are not followed or
  deleted.
- Deleted files go to the trash, unless the enterprise's settings remove them at once.

Box limits each user to about 1,000 API requests a minute and also counts requests against a monthly allowance. The
connector waits as long as Box asks when it is throttled.

## Transfers and checksums

Uploads are staged first while their SHA-1 is computed. Files under 20 MiB are sent in one request. Larger ones go
through a chunked upload session, in parts of the size Box chooses, each with its own SHA-1. Either way, the file
appears only once every byte has arrived. The connector cancels a session that fails; if it cannot, Box discards the
session after 7 days.

Writing to an existing path adds a new version of the same file, so its ID, sharing and history are kept. How many
versions Box keeps depends on the plan.

After each upload the connector compares Box's SHA-1 and size with its own, and checks that the file is still at the
requested path. If not, it removes the new file, or restores the previous version of a replaced one, and the write fails. Box keeps only SHA-1, which the API has no name
for, so `providerChecksums` is empty.

## Testing

`BoxConformanceTest` runs the TCK in every build against an in-memory Box (`FakeBox`). `BoxLiveConformanceTest` runs it
against a real account when `BOX_TEST_FOLDER` is set to the ID of a disposable folder, together with either
`BOX_TEST_TOKEN`, or `BOX_TEST_CLIENT_ID`, `BOX_TEST_CLIENT_SECRET`, `BOX_TEST_SUBJECT_ID` and, for a user,
`BOX_TEST_SUBJECT_TYPE=user`.
