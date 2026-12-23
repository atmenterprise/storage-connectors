# egnyte connector

Folders of an Egnyte domain, through the Egnyte Public API. It can be archived from and archived to.

| | |
| --- | --- |
| Id | `egnyte` |
| Presets | `egnyte` |
| Kind | `REMOTE_FS`; archive source and target, without cold tiers |
| Stubs | `NONE`: archiving copies files and leaves the originals |
| Location | An absolute folder path inside `/Shared` or `/Private`, such as `/Shared/Archive`. Egnyte does not accept files directly in `/Shared` or `/Private`. The folder is created if it is missing. |
| Endpoint | Required: your domain's URL without a path, such as `https://acme.egnyte.com`. Only `https`, except for `localhost`. |

The connector has no options.

## Credentials

| Kind | Fields |
| --- | --- |
| `access-token` | `token` (secret): an OAuth access token. Read again for every request, so the host can rotate it. |

Get an API key and a token as Egnyte's [authentication guide](https://developers.egnyte.com/integration/cfs/api-docs/authentication)
describes; the `Egnyte.filesystem` scope is enough. The connector sees what the token's user sees, so use an account
with access to only the folders it needs: Viewer to read, and Full to write and delete. Tokens expire after 30 days or
when the user changes their password; the connector then fails with `CREDENTIALS` until the host supplies a new one.

## Rate limits

Egnyte limits every token. By default that is **2 calls per second and 1,000 calls per day**; higher plans allow more,
and Egnyte can raise the limits. Calls add up as follows:

| Operation | Calls |
| --- | --- |
| Read or replace a file | 1 |
| Write the first file to a new folder | 6, and 2 for each further missing parent |
| Delete a file | 2 |
| Write a file larger than `chunk-size` | 3, and 1 for each chunk |
| Scan | 1 for each folder, and 1 more for each further 1,000 entries. A folder that loses entries meanwhile is listed again. |

So a large tree needs a higher quota or several days, and one or two transfers at a time are usually enough.

- Over the limit per second, Egnyte answers with a 429, a 403 with an `X-Mashery-Error-Code` header, or a 409 with
  `Retry-After`. The connector waits as long as `Retry-After` says and tries again, up to `max-retries` times.
- Once the daily quota is used up, requests fail with a message that says so, rather than wait. The quota resets at
  00:00 UTC. If Egnyte reports this as a 429 with a long `Retry-After`, the connector waits up to a minute first.

## Settings

`max-retries` (default 6), `connect-timeout` (30s), `request-timeout` (10m) and `chunk-size` (104857600 bytes, which is
100 MiB; at least 10485760), as `KOONJ_CONNECTOR_EGNYTE_<SETTING>`. On a slow connection, a chunk must fit in
`request-timeout`: raise the timeout or lower `chunk-size`. Smaller chunks cost more calls.

## Transfers

Uploads are staged first and sent with their SHA-512, which Egnyte checks. The connector also compares the checksum
Egnyte reports for the stored file, and removes that version if it differs.

- Files up to `chunk-size` are sent in one request.
- Larger files are sent in chunks. Egnyte creates or replaces the file when the last chunk arrives, and drops the
  chunks of an unfinished upload after 24 hours. A failed upload therefore leaves no file, and no staging file or
  rename is needed.
- If the connection breaks while Egnyte is storing a file, the connector looks for the file before sending it again.

Replacing a file adds a version, and deleting one moves it to Egnyte's trash. Both use storage until the domain's
retention rules remove them.

Writes fail for files above the plan's size limit and for names Egnyte does not support, such as `.tmp` files, names
that end with a period or a space, and names with any of `\ " : < > | * ?`, control characters or emoji. Names that
differ only in case are the same file.

Egnyte's checksums are SHA-512, which has no `ProviderChecksum` algorithm, so `providerChecksums` is empty. Attributes
report who uploaded the current version as `lastModifiedBy`.

## Testing

`EgnyteConformanceTest` runs the TCK in every build against an in-memory domain (`FakeEgnyte`).
`EgnyteLiveConformanceTest` runs it against a real domain when `EGNYTE_TEST_DOMAIN`, `EGNYTE_TEST_PATH` and
`EGNYTE_TEST_TOKEN` are set. Use a disposable folder; a run uses roughly 100 API calls.
