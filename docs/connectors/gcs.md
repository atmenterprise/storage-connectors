# gcs connector

Google Cloud Storage. It is an archive target for mounted storage.

| | |
| --- | --- |
| Id | `gcs` |
| Presets | `gcs` |
| Kind | `OBJECT`; archive target and recall source, without cold tiers |
| Stubs | `NONE` |
| Location | The bucket name |
| Endpoint | Leave it empty for Google Cloud. Set it only for private endpoints or emulators: `http` or `https`, without user information or query. |

## Options

| Option | Default | Meaning |
| --- | --- | --- |
| `projectId` | the key's project | The project that requests are billed to. Object operations do not need it. |
| `prefix` | none | A folder inside the bucket that the connection is limited to. |

## Credentials

| Kind or mode | Fields |
| --- | --- |
| `service-account` | `json` (secret): a service account key file. Only `"type": "service_account"` is accepted. |
| `gcp-adc` | None. Uses Application Default Credentials, such as GKE workload identity or the metadata server. |
| `anonymous` | None. For public buckets and emulators. |

Other credential files, such as `external_account` (workload identity federation) configurations, are refused: they
can make the host read local files or call URLs named in the file. Koonj lets connections use `gcp-adc` only when
`KOONJ_GCP_ALLOW_ADC=true`.

## Settings

| Setting | Default | Meaning |
| --- | --- | --- |
| `chunk-size` | `16777216` (16 MiB) | Resumable upload and download chunk, a multiple of 256 KiB. |

In Koonj this is `KOONJ_CONNECTOR_GCS_CHUNK_SIZE`.

## Storage tiers

| Tier | Written as | Read from |
| --- | --- | --- |
| `HOT` | `STANDARD` | `STANDARD`, `MULTI_REGIONAL`, `REGIONAL`, `DURABLE_REDUCED_AVAILABILITY` |
| `COOL` | `NEARLINE` | `NEARLINE` |
| `COLD` | `COLDLINE` | `COLDLINE` |
| `ARCHIVE` | `ARCHIVE` | `ARCHIVE` |

`WriteOptions.storageClass` overrides the tier with any GCS class. Every class, Archive included, is readable at
once, so `requestColdRestore` always returns empty. Reading from Nearline, Coldline or Archive has retrieval fees
and minimum storage durations.

## Transfers and checksums

Every upload is staged first (in memory up to 8 MiB, otherwise in a private `rwx------` temporary directory) while
its CRC32C and MD5 are computed. The upload then runs as a resumable session that carries both checksums, and GCS
refuses the object if the bytes it received do not match. Transient failures resume the session instead of
starting again.

`providerChecksums` returns the object's CRC32C and, except for composite objects, its MD5. Koonj's own checksum
stays the source of truth.

`testAccess` writes, reads back and deletes a one-byte probe under `.koonj-transfer/` when the connection writes.

## Least privilege

Grant `roles/storage.objectAdmin` on the bucket, not the project. A connection that only reads needs
`roles/storage.objectViewer`.

## Testing

`GcsConformanceTest` runs against [fake-gcs-server](https://github.com/fsouza/fake-gcs-server) when
`GCS_TEST_ENDPOINT` and `GCS_TEST_BUCKET` are set. fake-gcs-server ignores the storage class of resumable uploads,
so it stores everything as `STANDARD`.
