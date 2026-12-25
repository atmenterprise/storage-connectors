<p align="center">
  <a href="https://atmenterprise.github.io/storage-connectors/">
    <img src="ui/public/favicon.svg" alt="Storage connectors logo" width="112" height="112">
  </a>
</p>

<h1 align="center">Storage connectors</h1>

<p align="center">
  Installable, reusable storage connectors for Java, behind one small SPI.
</p>

<p align="center">
  <a href="https://github.com/atmenterprise/storage-connectors/actions/workflows/ci.yml"><img src="https://github.com/atmenterprise/storage-connectors/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI status"></a>
  <a href="https://github.com/atmenterprise/storage-connectors/releases/latest"><img src="https://img.shields.io/github/v/release/atmenterprise/storage-connectors" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Java-21%2B-252620" alt="Java 21 or newer">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue" alt="License: Apache-2.0"></a>
</p>

<p align="center">
  <a href="https://atmenterprise.github.io/storage-connectors/"><b>Connector catalog</b></a> ·
  <a href="#quick-start">Quick start</a> ·
  <a href="#connectors">Connectors</a> ·
  <a href="#the-spi-in-brief">SPI</a> ·
  <a href="CONTRIBUTING.md">Contributing</a>
</p>

Each connector moves bytes and lists files for one kind of storage, with no Spring, JPA or host dependencies. Use
connectors in two ways:

- **In an application**, as ordinary Maven dependencies.
- **In a host**, such as [Koonj](https://www.appsthatmatter.uk/koonj/), which installs them at runtime from signed
  bundles, each in its own class loader.

Every connector passes the same conformance kit, so paths, writes, errors and access checks behave alike whichever
storage is behind them.

## Connectors

| Connector | Storage | Presets | Archive role | Notes |
| --- | --- | --- | --- | --- |
| [`local`](docs/connectors/local.md) | Local directories, NAS and NFS mounts, and mounted parallel file systems | `local`, `nas`, `nfs`, `efs`, `fsx-lustre`, `fsx-ontap`, `lustre`, `spectrum-scale`, `beegfs`, `cephfs`, `glusterfs` | Source | Symbolic-link stubs, capacity; checks that the expected file system is mounted |
| [`smb`](docs/connectors/smb.md) | SMB shares mounted on the host, or UNC paths on Windows | `smb`, `fsx-windows`, `fsx-ontap` | Source | Same behaviour as `local`, without its mount checks |
| [`smb-client`](docs/connectors/smb-client.md) | SMB 2 and 3 shares, without mounting them | `smb-client` | Source and target | Signed, and encrypted where the server offers it; capacity |
| [`sftp`](docs/connectors/sftp.md) | SFTP servers, over SSH | `sftp` | Source and target | Symbolic-link stubs; pinned host key |
| [`ftp`](docs/connectors/ftp.md) | FTP servers, over TLS or unencrypted | `ftps`, `ftps-implicit`, `ftp` | Source and target | Certificate checks; plain FTP is unencrypted |
| [`webdav`](docs/connectors/webdav.md) | WebDAV servers, such as Apache, Nextcloud and ownCloud | `webdav`, `nextcloud`, `owncloud` | Source and target | Basic authentication over HTTPS |
| [`s3`](docs/connectors/s3.md) | Amazon S3 and S3-compatible stores | `aws`, `minio`, `rustfs`, `scality`, `gcs`, `cloudflare-r2`, `backblaze-b2`, `wasabi`, `digitalocean-spaces`, `oracle`, `ibm-cos`, `ceph`, `storagegrid`, `dell-ecs`, `hitachi-hcp`, `cloudian`, `huawei-obs`, `alibaba-oss`, `tencent-cos`, `custom` | Target | Cold tiers with Glacier restore; per-store storage classes |
| [`gcs`](docs/connectors/gcs.md) | Google Cloud Storage | `gcs` | Target | Resumable, CRC32C-checked uploads |
| [`azure-blob`](docs/connectors/azure-blob.md) | Azure Blob Storage and ADLS Gen2 | `blob`, `adls-gen2` | Target | Parallel block uploads, Archive-tier rehydration |
| [`sharepoint`](docs/connectors/sharepoint.md) | SharePoint Online and OneDrive for Business | `sharepoint`, `onedrive` | Source and target | Microsoft Graph, QuickXorHash-checked uploads, capacity |
| [`google-drive`](docs/connectors/google-drive.md) | Google Drive folders and shared drives | `my-drive`, `shared-drive` | Source and target | Resumable, MD5-checked uploads |
| [`dropbox`](docs/connectors/dropbox.md) | Dropbox accounts and team folders | `personal`, `business` | Source and target | Upload sessions, content-hash-checked |
| [`box`](docs/connectors/box.md) | Box folders | `box` | Source and target | Chunked, SHA-1-checked uploads |
| [`egnyte`](docs/connectors/egnyte.md) | Egnyte domains | `egnyte` | Source and target | Chunked, SHA-512-checked uploads; low API rate limits |
| [`databricks`](docs/connectors/databricks.md) | Unity Catalog volumes and DBFS | `volume`, `dbfs` | Source and target | Token or OAuth service principal |
| [`hdfs`](docs/connectors/hdfs.md) | HDFS through WebHDFS, HttpFS or Knox, and HPE Ezmeral | `webhdfs`, `httpfs`, `knox`, `ezmeral` | Source and target | Kerberos (SPNEGO) |
| [`ltfs`](docs/connectors/ltfs.md) | Tape, mounted with LTFS | `ltfs` | Target | Replaces files without copying them; capacity |

Files are archived from a *source* and to a *target*, and recalled the other way. Each guide covers its connector's
location, options, credentials, permissions and limits. All of them are in release 0.1.3; the
[catalog](https://atmenterprise.github.io/storage-connectors/) lists what each version offers. See also
[Migrating Koonj's built-in connectors](docs/connectors/koonj-migration.md).

## Quick start

Needs Java 21 or newer. The [catalog](https://atmenterprise.github.io/storage-connectors/) has the same instructions
filled in for each connector and version.

### As a Maven dependency

Artifacts are on [Maven Central](https://central.sonatype.com/namespace/uk.appsthatmatter), under the group
`uk.appsthatmatter`, so no extra repository or token is needed. Add a connector to your `pom.xml`. The artifact is
`storage-connector-<connector>`; use the
[latest release](https://github.com/atmenterprise/storage-connectors/releases/latest) as the version:

```xml
<dependency>
    <groupId>uk.appsthatmatter</groupId>
    <artifactId>storage-connector-s3</artifactId>
    <version>0.1.3</version>
</dependency>
```

Open a connection by connector id:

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

`Connectors.open` validates the configuration against the connector's descriptor, applies the preset's defaults and
opens the connector. Failures are `StorageException`s with a `reason()` such as `NOT_FOUND`, `ACCESS_DENIED`,
`CREDENTIALS` or `COLD_STORAGE`, and messages that are safe to show to users.

### As a signed bundle

Download a bundle from the catalog or the GitHub release; no sign-in is needed. Check its signature before using it:

```bash
VERSION=0.1.3
BASE=https://github.com/atmenterprise/storage-connectors/releases/download/v$VERSION
curl -fLO $BASE/s3-$VERSION.connector.zip
curl -fLO $BASE/release-keys.pub
curl -fLO $BASE/storage-connector-bundle-$VERSION-tool.jar
java -jar storage-connector-bundle-$VERSION-tool.jar verify --trusted-keys release-keys.pub s3-$VERSION.connector.zip
```

To load it at runtime, depend on `storage-connector-api` and `storage-connector-bundle`, then:

```java
var trusted = TrustedKeys.parse(Files.readString(Path.of("release-keys.pub")));
var bundle = new BundleVerifier(trusted, false).verifyAndExtract(
        Files.readAllBytes(Path.of("s3-0.1.3.connector.zip")), Path.of("connectors", "s3-0.1.3"));

try (LoadedConnector loaded = LoadedConnector.load(bundle);
     Connector s3 = Connectors.open(loaded.provider(), config, credentials, ConnectorContext.standalone("s3"))) {
    s3.visitFiles("", file -> System.out.println(file.path()));
}
```

Koonj installs bundles from the signed catalog index; [catalog/README.md](catalog/README.md) lists its URLs and keys.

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
- **`ScannedFileInfo.lastAccessedAt`** (API 1.2) is when a file was last read. It is `null` where listings do not
  report it: only `local`, `smb`, `hdfs`, `sftp`, `smb-client` and `ltfs` set it. Reading a file can change it, so it
  never means the content changed.
- **`deleteEmptyDirectory(path)`** (API 1.3) removes a directory that has no content. `local`, `smb` and `sftp`
  support it; others return `false`.
- **`CredentialMaterial`** carries already-resolved credentials. Connectors never see wrapping keys, KMS or secret
  stores, and read secrets through `Secrets.current()` each time they need them, so hosts can rotate them.
- **`ConnectorContext`** gives connectors a logger, metrics, their own settings (for example S3
  `max-connections`) and a host allow-list check. Connectors do not read environment variables.

The API has its own semantic version, `ConnectorApi.VERSION`, currently 1.3. A host runs connectors built against the same major version and an equal or lower minor version.

## Repository layout

| Module | Purpose |
| --- | --- |
| `storage-connector-api` | The SPI: `ConnectorProvider`, `Connector`, descriptors, capabilities, schemas and credentials. Pure Java 21, no dependencies. |
| `storage-connector-testkit` | The conformance kit (TCK). Every connector extends `ConnectorConformanceTest`. |
| `storage-connector-rest` | Helpers the REST-based connectors bundle privately: retries with `Retry-After`, JSON, error translation. Not part of the API. Its test jar has `FakeServer`, for in-memory service fakes. |
| `storage-connector-bundle` | The bundle format: building, Ed25519 signing, verification, the signed catalog index, the child-first `ConnectorClassLoader` and `LoadedConnector`. Also a CLI (`-tool.jar`). |
| `storage-connector-bundle-maven-plugin` | Builds `<id>-<version>.connector.zip` at `package`, from the module's jar and runtime dependencies. |
| `connectors/` | One module per [connector](#connectors). |
| `docs/connectors/` | The connector guides. |
| `catalog/` | How releases publish bundles and the signed catalog index, and the release public key. |
| `ui` | The public catalog page (React and Vite), deployed to GitHub Pages separately from releases. See [ui/README.md](ui/README.md). |

<details>
<summary><b>Java packages</b></summary>

| Package | Contents |
| --- | --- |
| `uk.appsthatmatter.storage.connector.api` | Entry points: `ConnectorProvider`, `Connector`, `Connectors`, `ConnectorApi`, `ConnectorContext`, `ConnectorSettings`, `ConnectorMetrics`, `StorageException` |
| `….api.descriptor` | `ConnectorDescriptor`, `ConnectorCapabilities`, `Preset`, `CredentialKind`, `StorageKind`, `StubStrategy` |
| `….api.config` | `ConnectionConfig`, `AccessRole`, `ConfigSchema`, `ConfigField` |
| `….api.credential` | `CredentialMaterial`, `CredentialUnavailableException` |
| `….api.storage` | Values connectors read and write: `ScannedFileInfo`, `FileAttributes`, `EntryType`, `StorageTier`, `WriteOptions`, `ProviderChecksum`, `StorageCapacity`, `StorageLocation`, `Commit` |
| `….api.util` | `StoragePaths`, `ConnectorVersion`, `Checksums`, `StagedData` |
| `….api.internal` | Implementation helpers; not part of the supported API |
| `uk.appsthatmatter.storage.connector.testkit` | `ConnectorConformanceTest` |
| `uk.appsthatmatter.storage.connector.bundle` | The bundle format: `BundleWriter`, `BundleVerifier`, `BundleManifest`, `VerifiedBundle`, `BundleException` |
| `….bundle.signing` | `Ed25519Keys`, `TrustedKeys`, `DetachedSignature`, `Hashes` |
| `….bundle.catalog` | `Catalog` |
| `….bundle.loader` | `ConnectorClassLoader`, `LoadedConnector` |
| `….bundle.tool` | `BundleTool` (the CLI) |
| `….bundle.maven` | The Maven plugin's `BundleMojo` |
| `uk.appsthatmatter.storage.connector.rest` | `RestClient` and helpers for REST connectors (bundled, not shared) |
| `uk.appsthatmatter.storage.connector.<name>` | One package per connector: `local`, `smb`, `s3`, `gcs`, `azure`, `sharepoint`, `gdrive`, `databricks`, `hdfs`, `sftp`, `ftp`, `webdav`, `smbclient`, `dropbox`, `box`, `egnyte`, `ltfs` |

Everything under `…connector.api` is shared with connectors by the host's class loader; everything else inside a
bundle is private to that connector.

</details>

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

To sign bundles with your own key, after a first `mvn package`:

```bash
TOOL=$(ls storage-connector-bundle/target/storage-connector-bundle-*-tool.jar)
java -jar $TOOL keygen dev-key.pem dev-key.pub
mvn package -Dconnector.signing.key="$PWD/dev-key.pem"
java -jar $TOOL verify --trusted-keys dev-key.pub connectors/*/target/*.connector.zip
```

See [catalog/README.md](catalog/README.md) for releases and the signed catalog index.

## Building from source

Needs JDK 21+, Maven 3.9+ and, for the catalog page, Node.js 22.12+, 24 or 26+.

```bash
git clone https://github.com/atmenterprise/storage-connectors.git
cd storage-connectors
mvn verify              # add -Dui.skip to build without Node.js
```

The S3, GCS, Azure and SMB client conformance tests are skipped unless a service is configured.
[CONTRIBUTING.md](CONTRIBUTING.md#testing) shows how to run them against local emulators.

## Contributing and support

Bug reports, fixes and new connectors are welcome. [CONTRIBUTING.md](CONTRIBUTING.md) covers the setup, the tests and
[how to write a connector](CONTRIBUTING.md#writing-a-connector); coding agents should also read
[AGENTS.md](AGENTS.md).

- [Report an issue](https://github.com/atmenterprise/storage-connectors/issues)
- [Support the project on Buy Me a Coffee](https://buymeacoffee.com/atmenterpr4)

## License

Copyright 2026 [Apps That Matter](https://www.appsthatmatter.uk/). Licensed under the
[Apache License, Version 2.0](LICENSE); see [NOTICE](NOTICE) for the attribution to keep when you redistribute.

Made by [Apps That Matter](https://www.appsthatmatter.uk/). Product names and brand marks belong to their owners and
only identify the services that connectors talk to.
