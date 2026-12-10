# Migrating Koonj's built-in connectors

The `local`, `smb` and `s3` connectors here replace `LocalStorageConnector`, `SmbStorageConnector` and
`S3CompatibleStorageConnector` in `koonj-server`. Their behaviour is unchanged; this page maps the old types onto
the API, for the Koonj side of phase 0 (connector runtime, data migration and schema-driven UI).

## Connection settings

| Koonj `StorageConnection` | `ConnectionConfig` |
| --- | --- |
| `providerType` `LOCAL` / `NAS` | connector `local`, preset `local` / `nas` |
| `providerType` `SMB` | connector `smb`, preset `smb` |
| `providerType` `AWS_S3` / `MINIO` / `RUSTFS` / `SCALITY` / `CUSTOM_S3` | connector `s3`, preset `aws` / `minio` / `rustfs` / `scality` / `custom` |
| `id` | `connectionId` |
| `basePathOrBucket` | `location` |
| `endpointUrl` | `endpoint` |
| `region`, `objectPrefix`, `pathStyleAccessEnabled` | `options.region`, `options.prefix`, `options.pathStyle` |
| `role` `SOURCE` / `TARGET` / `BOTH` | `access` `READ` / `WRITE` / `READ_WRITE` |

## Authentication

| Koonj `StorageAuthMode` | `CredentialMaterial` |
| --- | --- |
| `HOST_IDENTITY` | `identity("host")` (or `none()`) |
| `AWS_DEFAULT_CHAIN` | `identity("aws-default-chain")`, only when `KOONJ_AWS_ALLOW_DEFAULT_CHAIN` allows it |
| `ENCRYPTED_CREDENTIALS` | `secrets("access-keys", source)`, where `source` decrypts the envelope through the existing TTL cache (`RefreshingSecretCredentials`) |
| `SECRET_REF` (`aws-sm:`) | `secrets("access-keys", source)`, where `source` reads Secrets Manager through the same cache |
| `AWS_ASSUME_ROLE` | `secrets("access-keys", source)` with `sessionToken`, where `source` reads the core's `StsAssumeRoleCredentialsProvider` (session policy and external ID stay in the core) |

Throw `CredentialUnavailableException` from a source to report a credential failure. The S3 connector reports it
as `StorageException.Reason.CREDENTIALS` with the source's message, as `StorageCredentialException` did.

## Methods

| `StorageConnector` (config passed per call) | `Connector` (one instance per connection) |
| --- | --- |
| `objectStorage()` | `descriptor().capabilities()`: `kind()`, `archiveSource()`, `archiveTarget()`, `stub()` |
| `checkConnectivity`, `capacity` | same names |
| `testConnection(config)` | `testAccess()` |
| `testConnection(config, AwsCredentials)` | open a temporary connector with `CredentialMaterial.secrets("access-keys", Map.of(...))`, call `testAccess()`, close it |
| `listFiles`, `visitFiles`, `visitFolderFiles` | `listFiles`, `visitFiles`, `visitFolder` |
| `statFile`, `fileAttributes` | `stat`, `attributes` |
| `openReadStream`, `openTransferStream(…, size)` | `openRead(path, -1)`, `openRead(path, size)` |
| `writeStream(…, storageClass)` | `write(path, data, length, WriteOptions.storageClass(StorageTier.HOT, storageClass))` |
| `replaceWithSymlink(…, RestoreCommit)` | `writeStub(path, reference, Commit)` |
| `isSymlink` | `readStub(path).isPresent()` |
| `restore`, `deleteFile`, `requestColdRestore` | `restore`, `delete`, `requestColdRestore` |
| `LocalStorageConnector.storageRoot` (reservations) | `location()`: `mount` + real path, or `s3:<endpoint>/<bucket>` + prefix |
| `LocalStorageConnector.ARCHIVE_REFERENCE` | `LocalConnector.ARCHIVE_REFERENCE` (`koonj-ref://`) |
| `StoragePaths.ARCHIVE_STAGING_PREFIX`, `isArchiveStagingKey` | `StoragePaths.STAGING_PREFIX`, `isStagingKey` |

## Errors

SDK exceptions no longer reach the core. Map `StorageException.reason()` instead: `NOT_FOUND` replaces checks for
`S3Exception` status 404, `COMMUNICATION` replaces `StorageSdkErrors.COMMUNICATION_FAILURE`, and `CREDENTIALS`
replaces `StorageCredentialException` raised during storage calls. `providerStatus()` keeps the HTTP status.

## Settings

`koonj.storage.s3.max-connections` and `koonj.storage.s3.connection-acquire-timeout` become the S3 connector's
`max-connections` and `connection-acquire-timeout` settings, passed through `ConnectorContext.settings()` from
`KOONJ_CONNECTOR_S3_*`. Keep reading the old `KOONJ_S3_*` variables as fallbacks during the migration.
