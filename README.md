# storage-connectors

Installable, reusable storage connectors for products of apps that matter. Each connector moves bytes and lists
files for one kind of storage through a small Java SPI with no Spring, JPA or host dependencies. Applications can
use connectors as ordinary Maven dependencies, and hosts such as Koonj install them at runtime from signed bundles,
each in its own class loader.

**Download connectors:** the [connector catalog](https://atmenterprise.github.io/storage-connectors/) lists every
signed bundle and version, with download links to the GitHub release assets.

| Module | Purpose |
| --- | --- |
| `storage-connector-api` | The SPI: `ConnectorProvider`, `Connector`, descriptors, capabilities, schemas and credentials. Pure Java 21, no dependencies, semantic versioning (`ConnectorApi.VERSION`). |
| `storage-connector-testkit` | The conformance kit (TCK). Every connector extends `ConnectorConformanceTest`. |
| `storage-connector-bundle` | The bundle format: building, Ed25519 signing, verification, the signed catalog index, the child-first `ConnectorClassLoader` and `LoadedConnector`. Also a CLI (`-tool.jar`). |
| `storage-connector-bundle-maven-plugin` | Builds `<id>-<version>.connector.zip` at `package`, from the module's jar and runtime dependencies. |
| `connectors/local` | Local directories, NAS and NFS mounts. Archive source with symbolic-link stubs. |
| `connectors/smb` | SMB shares mounted on the host (or UNC paths on Windows). Same behaviour as `local`. |
| `connectors/s3` | Amazon S3 and S3-compatible stores, with presets `aws`, `minio`, `rustfs`, `scality` and `custom`. Archive target with Glacier restore. |
| `connectors/gcs` | Google Cloud Storage. Archive target with resumable, CRC32C-checked uploads. |
| `connectors/azure-blob` | Azure Blob Storage and ADLS Gen2 (presets `blob`, `adls-gen2`). Archive target with parallel block uploads and Archive-tier rehydration. |
| `connectors/sharepoint` | SharePoint Online libraries and OneDrive for Business through Microsoft Graph (presets `sharepoint`, `onedrive`). Upload sessions checked with QuickXorHash. |
| `connectors/google-drive` | Google Drive folders and shared drives (presets `my-drive`, `shared-drive`). Resumable, MD5-checked uploads. |
| `connectors/databricks` | Databricks Unity Catalog volumes and DBFS (presets `volume`, `dbfs`). |
| `connectors/hdfs` | HDFS through WebHDFS, HttpFS or Knox (presets `webhdfs`, `httpfs`, `knox`), with Kerberos (SPNEGO). |
| `storage-connector-rest` | Helpers the REST-based connectors bundle privately: retries with `Retry-After`, JSON, error translation. Not part of the API. Its test jar has `FakeServer`, for in-memory service fakes. |
| `catalog/` | How releases publish bundles and the signed catalog index, and the release public key. |
| `ui` | The public catalog page (React and Vite, the same design system as the Koonj console), built by Maven and deployed to GitHub Pages with the catalog. Needs Node.js 20.19+; skip it with `-Dui.skip`. |

## Packages

| Package | Contents |
| --- | --- |
| `uk.appsthatmatter.storage.connector.api` | Entry points: `ConnectorProvider`, `Connector`, `Connectors`, `ConnectorApi`, `ConnectorContext`, `ConnectorSettings`, `ConnectorMetrics`, `StorageException` |
| `….api.descriptor` | `ConnectorDescriptor`, `ConnectorCapabilities`, `Preset`, `CredentialKind`, `StorageKind`, `StubStrategy` |
| `….api.config` | `ConnectionConfig`, `AccessRole`, `ConfigSchema`, `ConfigField` |
| `….api.credential` | `CredentialMaterial`, `CredentialUnavailableException` |
| `….api.storage` | Values connectors read and write: `ScannedFileInfo`, `FileAttributes`, `EntryType`, `StorageTier`, `WriteOptions`, `StorageCapacity`, `StorageLocation`, `Commit` |
| `….api.util` | `StoragePaths`, `ConnectorVersion` |
| `….api.internal` | Implementation helpers; not part of the supported API |
| `uk.appsthatmatter.storage.connector.testkit` | `ConnectorConformanceTest` |
| `uk.appsthatmatter.storage.connector.bundle` | The bundle format: `BundleWriter`, `BundleVerifier`, `BundleManifest`, `VerifiedBundle` |
| `….bundle.signing` | `Ed25519Keys`, `TrustedKeys`, `DetachedSignature`, `Hashes` |
| `….bundle.catalog` | `Catalog` |
| `….bundle.loader` | `ConnectorClassLoader`, `LoadedConnector` |
| `….bundle.tool` | `BundleTool` (the CLI) |
| `….bundle.maven` | The Maven plugin's `BundleMojo` |
| `uk.appsthatmatter.storage.connector.rest` | `RestClient` and helpers for REST connectors (bundled, not shared) |
| `uk.appsthatmatter.storage.connector.<id>` | One package per connector: `local`, `smb`, `s3`, `gcs`, `azure`, `sharepoint`, `gdrive`, `databricks`, `hdfs` |

Everything under `…connector.api` is shared with connectors by the host's class loader; everything else inside a
bundle is private to that connector.

## Using a connector in an application

```xml
<dependency>
    <groupId>uk.appsthatmatter</groupId>
    <artifactId>storage-connector-s3</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

```java
var config = new ConnectionConfig("archive-1", "minio", "my-bucket", "https://minio.example.com",
        Map.of("prefix", "team-a"), AccessRole.READ_WRITE);
var credentials = CredentialMaterial.secrets("access-keys",
        Map.of("accessKeyId", accessKey, "secretAccessKey", secretKey));

try (Connector s3 = Connectors.open("s3", config, credentials, ConnectorContext.standalone("s3"))) {
    s3.write("reports/q3.pdf", input, length, StorageTier.COOL);
    s3.visitFiles("reports", file -> System.out.println(file.path() + " " + file.tier()));
}
```

`Connectors.open` validates the configuration against the connector's descriptor, applies the preset's defaults
and opens the connector. Failures are `StorageException`s with a `reason()` such as `NOT_FOUND`,
`ACCESS_DENIED`, `CREDENTIALS` or `COLD_STORAGE`, and messages that are safe to show to users.

## The SPI in brief

- **`ConnectorDescriptor`** describes a connector without opening it: id, version, the API version it was built
  against, presets, `ConnectorCapabilities`, a `ConfigSchema` for non-secret options, `CredentialKind`s whose
  secret fields are write-only, and identity modes such as `aws-default-chain` or `host`. `toJson()` publishes it
  with JSON Schema for each form, so hosts can render forms without connector-specific UI code.
- **`ConnectorCapabilities`** replace "is this object storage?": `StorageKind` (`MOUNTED`, `OBJECT`,
  `REMOTE_FS`), whether the connector is an archive source and/or target, its `StubStrategy` (`SYMLINK`,
  `STUB_FILE`, `NONE`), cold tiers, capacity reporting and resumable writes.
- **`StorageTier`** (`HOT`, `COOL`, `COLD`, `ARCHIVE`) is mapped by each connector to its own storage classes.
  `WriteOptions` can also carry a provider-specific class, such as S3 `INTELLIGENT_TIERING`.
- **`providerChecksums(path)`** (API 1.1) returns checksums the provider keeps, such as a GCS object's CRC32C or an
  Azure blob's MD5. Hosts keep their own checksum as the source of truth and compare with
  `Checksums.mismatches`. `StagedData` helps connectors stage uploads and compute checksums on the way.
- **`CredentialMaterial`** carries already-resolved credentials. Connectors never see wrapping keys, KMS or secret
  stores, and read secrets through `Secrets.current()` each time they need them, so hosts can rotate them.
- **`ConnectorContext`** gives connectors a logger, metrics, their own settings (for example S3
  `max-connections`) and a host allow-list check. Connectors do not read environment variables.

## Writing a connector

1. Add a module under `connectors/` that depends on `storage-connector-api`, with
   `storage-connector-testkit` in test scope and the bundle plugin in `<build>`. Copy `connectors/local/pom.xml`.
2. Implement `ConnectorProvider` and `Connector`, and register the provider in
   `META-INF/services/uk.appsthatmatter.storage.connector.api.ConnectorProvider`.
3. Read the connector version with `ConnectorVersion.of(MyProvider.class)` from a filtered
   `connector-version.properties` next to the provider, so the descriptor always matches the Maven version.
4. Translate SDK exceptions into `StorageException`. Hosts load connectors in isolated class loaders and cannot
   catch SDK types.
5. Extend `ConnectorConformanceTest` and point it at a disposable location. Connectors that need a service gate
   their TCK on environment variables, as `S3ConformanceTest` does, and CI starts the service.

## Bundles

`mvn package` writes `connectors/<id>/target/<id>-<version>.connector.zip`:

```
connector.json        format, provider class, descriptor, and the SHA-256 of every library
connector.json.sig    Ed25519 signature over connector.json (absent in unsigned development bundles)
lib/*.jar             the connector and its runtime dependencies, without storage-connector-api
```

Bundles are reproducible: entries are sorted and timestamps fixed. Sign them by passing
`-Dconnector.signing.key=<PEM file or PEM text>`. `BundleVerifier` rejects unexpected entries, duplicates,
path traversal, oversize content, library hash mismatches, untrusted signers and incompatible API versions, and
`verifyAndExtract` only creates the target directory once everything checks out. `LoadedConnector` then loads
the declared provider in a `ConnectorClassLoader` that shares only the JDK and the API package with the host.

```bash
TOOL=storage-connector-bundle/target/storage-connector-bundle-*-tool.jar
java -jar $TOOL keygen release-key.pem release-key.pub
java -jar $TOOL verify --trusted-keys release-key.pub connectors/*/target/*.connector.zip
```

See [catalog/README.md](catalog/README.md) for releases and the signed catalog index.

## Building and testing

Requires JDK 21 and Maven 3.9.

```bash
mvn verify
```

The S3 conformance tests run when an S3-compatible service is available:

```bash
docker run -d --rm --name s3 -p 4566:4566 -e SERVICES=s3 localstack/localstack:3.8
curl -X PUT http://127.0.0.1:4566/tck-bucket
S3_TEST_ENDPOINT=http://127.0.0.1:4566 S3_TEST_BUCKET=tck-bucket \
S3_TEST_ACCESS_KEY=test S3_TEST_SECRET_KEY=test mvn verify
```

The GCS and Azure Blob conformance tests run against fake-gcs-server and Azurite:

```bash
docker run -d --rm --name gcs -p 4443:4443 fsouza/fake-gcs-server:1.52.2 \
  -scheme http -port 4443 -public-host 127.0.0.1:4443
curl -X POST -H 'Content-Type: application/json' -d '{"name":"tck-bucket"}' http://127.0.0.1:4443/storage/v1/b
docker run -d --rm --name azurite -p 10000:10000 --entrypoint azurite-blob \
  mcr.microsoft.com/azure-storage/azurite:3.35.0 --blobHost 0.0.0.0 --skipApiVersionCheck
GCS_TEST_ENDPOINT=http://127.0.0.1:4443 GCS_TEST_BUCKET=tck-bucket \
AZURE_TEST_ENDPOINT=http://127.0.0.1:10000/devstoreaccount1 AZURE_TEST_CONTAINER=tck-container \
AZURE_TEST_ACCOUNT=devstoreaccount1 \
AZURE_TEST_KEY='Eby8vdM02xNOcqFlqUwJPLlmEtlCDXJ1OUzFT50uSRZ6IFsuFq2UVErCz4I6tq/K1SZFPTOtr/KBHBeksoGMGw==' mvn verify
```

(That key is Azurite's published development key.) SharePoint, Google Drive, Databricks and HDFS have no
emulators, so their conformance tests run in every build against in-memory fakes of each service's REST API; set the
variables in each connector's guide to run them against real services as well. The ADLS Gen2 tests need a real account; see
[azure-blob](docs/connectors/azure-blob.md#testing).

CI (`.github/workflows/ci.yml`) runs the same build against LocalStack, fake-gcs-server and Azurite, and verifies
every bundle.

## Connector guides

- [local](docs/connectors/local.md)
- [smb](docs/connectors/smb.md)
- [s3](docs/connectors/s3.md)
- [gcs](docs/connectors/gcs.md)
- [azure-blob](docs/connectors/azure-blob.md)
- [sharepoint](docs/connectors/sharepoint.md)
- [google-drive](docs/connectors/google-drive.md)
- [databricks](docs/connectors/databricks.md)
- [hdfs](docs/connectors/hdfs.md)
- [Migrating Koonj's built-in connectors](docs/connectors/koonj-migration.md)
