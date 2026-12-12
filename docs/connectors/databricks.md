# databricks connector

Databricks storage: Unity Catalog volumes and DBFS. It can be archived from and archived to.

| | |
| --- | --- |
| Id | `databricks` |
| Presets | `volume` (Files API), `dbfs` (DBFS API 2.0) |
| Kind | `REMOTE_FS`; archive source and target, without cold tiers |
| Stubs | `NONE`: archiving copies files and leaves the originals |
| Location | `volume`: `/Volumes/<catalog>/<schema>/<volume>`, optionally with a folder after it. `dbfs`: an absolute DBFS path such as `/mnt/archive`. |
| Endpoint | Required: the workspace URL, such as `https://adb-1234.5.azuredatabricks.net` or `https://dbc-a1b2.cloud.databricks.com`. Only `https`, except for `localhost`. |

The connector has no options.

## Credentials

| Kind | Fields |
| --- | --- |
| `personal-access-token` | `token` (secret). Read again for every request, so the host can rotate it. |
| `oauth-m2m` | `clientId`, `clientSecret` (secret): a service principal's OAuth secret. Tokens come from the workspace's `/oidc/v1/token` and are renewed before they expire. |

Prefer a service principal. On volumes it needs `USE CATALOG`, `USE SCHEMA`, `READ VOLUME` and, to write,
`WRITE VOLUME`.

## Settings

`max-retries` (default 6), `connect-timeout` (30s) and `request-timeout` (10m), as `KOONJ_CONNECTOR_DATABRICKS_<SETTING>`.

## Volumes

Each upload is a single Files API request that replaces the file once it has arrived, after the parent directory is
created. The Files API takes files of up to 5 GiB; larger writes fail with `UNSUPPORTED`. The Files API keeps no
checksums, so `providerChecksums` is empty.

## DBFS

The DBFS API moves data in base64 blocks of 1 MiB, and a file is visible while it is written. So uploads go to a
staging file under `.koonj-transfer/` in the connection's folder. The connector checks its size, then moves it into
place. DBFS cannot move over an existing file, so a file being replaced is first moved aside to
`.koonj-transfer/<id>-previous`, and put back if the second move fails. Blocks are never retried after a network
failure, since a repeated block would be appended twice; the whole write fails instead.

DBFS root and mounts are deprecated in Unity Catalog workspaces; use volumes for new connections.

## Testing

`VolumeConformanceTest` and `DbfsConformanceTest` run the TCK in every build against an in-memory workspace
(`FakeDatabricks`). `DatabricksLiveConformanceTest` runs it against a real volume when `DATABRICKS_TEST_HOST`,
`DATABRICKS_TEST_VOLUME` and `DATABRICKS_TEST_TOKEN` are set.
