# azure-blob connector

Azure Blob Storage and Azure Data Lake Storage Gen2. It is an archive target for mounted storage.

| | |
| --- | --- |
| Id | `azure-blob` |
| Presets | `blob` (Blob Storage), `adls-gen2` (accounts with a hierarchical namespace) |
| Kind | `OBJECT`; archive target and recall source, with cold tiers |
| Stubs | `NONE` |
| Location | The container (the file system, for ADLS Gen2) |
| Endpoint | Required: the account URL, `https://<account>.blob.core.windows.net` or `https://<account>.dfs.core.windows.net`. Either works for both presets; the other is derived. No SAS query: the token goes in the credentials. |

## Options

| Option | Default | Meaning |
| --- | --- | --- |
| `prefix` | none | A folder inside the container that the connection is limited to. |

## Credentials

| Kind or mode | Fields |
| --- | --- |
| `shared-key` | `accountName`, `accountKey` (secret) |
| `sas` | `sasToken` (secret): scope it to the container, with read, add, create, write, delete and list permissions |
| `client-secret` | `tenantId`, `clientId`, `clientSecret` (secret): a service principal |
| `azure-default-credential` | None. Uses `DefaultAzureCredential`: managed identity, workload identity or environment variables. |

Koonj lets connections use `azure-default-credential` only when `KOONJ_AZURE_ALLOW_DEFAULT_CREDENTIAL=true`.

## Settings

| Setting | Default | Meaning |
| --- | --- | --- |
| `block-size` | `8388608` (8 MiB) | Size of each block in a parallel upload (at least 64 KiB). |
| `max-concurrency` | `8` | Blocks uploaded at once for one file (1–64). |
| `max-single-upload-size` | `33554432` (32 MiB) | Files up to this size go up in one request. |

In Koonj these are `KOONJ_CONNECTOR_AZURE_BLOB_BLOCK_SIZE`, `KOONJ_CONNECTOR_AZURE_BLOB_MAX_CONCURRENCY` and
`KOONJ_CONNECTOR_AZURE_BLOB_MAX_SINGLE_UPLOAD_SIZE`.

## Storage tiers

| Tier | Access tier |
| --- | --- |
| `HOT` | `Hot` (and `Premium` when read) |
| `COOL` | `Cool` |
| `COLD` | `Cold` |
| `ARCHIVE` | `Archive` |

`WriteOptions.storageClass` may name `HOT`, `COOL`, `COLD` or `ARCHIVE` directly. Archive blobs cannot be read:
`openRead` fails with `COLD_STORAGE`, and `requestColdRestore` starts a Standard-priority rehydration to Hot and
returns an estimate 15 hours ahead. Asking again while rehydration is pending does not start another.

## Transfers and checksums

Uploads are staged first (in memory up to 8 MiB, otherwise in a private `rwx------` temporary directory) while
their MD5 is computed, then sent with it as the blob's `Content-MD5`.

- **`blob`**: files up to `max-single-upload-size` go up in one request, and Azure checks the body against the
  MD5. Larger files are uploaded as parallel blocks and appear atomically when the block list is committed.
- **`adls-gen2`**: the file is written through the DFS endpoint to a staging path under `.koonj-transfer/`, then
  renamed over the target in one atomic operation. Directories are real, and a missing parent directory is created.

`providerChecksums` returns the stored `Content-MD5`. For block uploads Azure stores that value without
recomputing it, so it confirms the staged bytes match the source; Koonj's own checksum stays the source of truth.
Listings report ADLS directories (`hdi_isfolder`) as `DIRECTORY` entries.

## Least privilege

Assign **Storage Blob Data Contributor** on the container, not the account. A connection that only reads needs
**Storage Blob Data Reader**. Setting tiers and rehydrating need no further role.

## Testing

`AzureBlobConformanceTest` runs against [Azurite](https://github.com/Azure/Azurite) (start it with
`--skipApiVersionCheck`) when `AZURE_TEST_ENDPOINT`, `AZURE_TEST_CONTAINER`, `AZURE_TEST_ACCOUNT` and
`AZURE_TEST_KEY` are set. Azurite has no DFS endpoint, so `DataLakeConformanceTest` needs a real account with a
hierarchical namespace: set `ADLS_TEST_ENDPOINT`, `ADLS_TEST_FILESYSTEM`, `ADLS_TEST_ACCOUNT` and `ADLS_TEST_KEY`.
