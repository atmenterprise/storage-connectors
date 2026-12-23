# AGENTS.md

Guidance for coding agents working in this repository. [README.md](README.md) is the full reference for the SPI,
modules and packages, and [CONTRIBUTING.md](CONTRIBUTING.md) covers the workflow and emulators; this file covers what
you need to change the code safely.

## What this is

Java 21 storage connectors behind a small SPI, with no Spring, JPA or host dependencies. Applications use connectors
as Maven dependencies; hosts such as Koonj install them at runtime from signed bundles, each in its own class loader.

| Path | Role |
| --- | --- |
| `storage-connector-api` | The public SPI. No runtime dependencies. |
| `storage-connector-testkit` | `ConnectorConformanceTest`, the TCK every connector extends. |
| `storage-connector-rest` | Private helpers for REST-based connectors (`RestClient`, `Json`, `CachedToken`) and, in its test jar, `FakeServer`. |
| `storage-connector-bundle` | Bundle format, signing, verification, catalog, class loading and the CLI (`-tool.jar`). |
| `storage-connector-bundle-maven-plugin` | Builds `<id>-<version>.connector.zip` at `package`. |
| `connectors/<id>` | One module per connector. |
| `docs/connectors/<id>.md` | One guide per connector. |
| `ui` | The public catalog page: React 19, TypeScript, Vite, Tailwind CSS 4. See [ui/README.md](ui/README.md). |
| `catalog` | Release process and the release public key. See [catalog/README.md](catalog/README.md). |

## Build and test

Needs JDK 21+ and Maven 3.9+, and Node.js 22.12+, 24 or 26+ for `ui`. There is no Maven wrapper.

```bash
mvn verify                                        # everything, as CI runs it
mvn verify -Dui.skip                              # without Node.js
mvn verify -pl connectors/databricks -am          # one connector and the modules it needs
mvn test -pl connectors/databricks -am \
  -Dtest=VolumeConformanceTest -Dsurefire.failIfNoSpecifiedTests=false   # one test class
mvn package -pl ui                                # the catalog page: npm ci, Vitest, type check, build
```

- Keep `-am` with `-pl`, so sibling modules and the bundle plugin are built from this checkout.
- How the TCK runs depends on the connector. A connector named here may not be in your checkout yet.

  | Connectors | The TCK runs against |
  | --- | --- |
  | `local`, `smb`, `ltfs` | Temporary directories, in every build |
  | `sharepoint`, `google-drive`, `databricks`, `hdfs`, `webdav`, `dropbox`, `box`, `egnyte` | In-memory fakes, in every build |
  | `sftp`, `ftp` | Embedded servers, in every build |
  | `s3`, `gcs`, `azure-blob`, `smb-client` | Containers, only when `S3_TEST_*`, `GCS_TEST_*`, `AZURE_TEST_*` or `SMB_TEST_*` are set |

- Without those variables, the container tests are **skipped**, not failed, so a green local build does not mean they
  ran. When you change one of these connectors, start its container with the commands in
  [CONTRIBUTING.md](CONTRIBUTING.md#testing), or say that the tests were skipped.
- `*LiveConformanceTest` classes need a real service or account, and are skipped without one.

## Rules for the API

- `storage-connector-api` is shared between hosts and connectors. Keep it free of dependencies.
- It follows semantic versioning through `ConnectorApi.MAJOR` and `MINOR`, separately from the Maven version. Add
  features compatibly (a `default` method, for example), bump `MINOR`, and note "Since API x.y" in the Javadoc.
  Do not make breaking changes unless asked to.
- `….api.internal` is not supported API; connectors must not use it.
- When the contract changes, update `ConnectorConformanceTest` so that every connector is held to it.

## Rules for connectors

- Connectors are thread-safe and long-lived. Paths are relative to the connection root and use `/`; check them with
  `StoragePaths.requireSafe`.
- Throw `StorageException` with a fitting `Reason`, never SDK exceptions: hosts cannot load those classes. Messages
  are shown to users, so keep secrets and raw provider responses out of messages and logs.
- `write` takes exactly `length` bytes, fails on short or long streams, and leaves no partial file behind. Use
  `StagedData` to stage uploads and compute checksums.
- Read secrets through `Secrets.current()` each time they are needed; do not cache them, since hosts rotate them.
- Take settings, logging and metrics from `ConnectorContext`, not environment variables. Call `context.checkHost`
  before connecting to a configured endpoint.
- Mark secret fields `asSecret()` in the `ConfigSchema`, and return every problem from `validate` as a message that
  tells the user what to enter.
- REST-based connectors use `storage-connector-rest` rather than adding an SDK or their own HTTP and retry code.

## Adding a connector

1. Create `connectors/<id>`. Copy `connectors/local/pom.xml`, or `connectors/hdfs/pom.xml` for a REST service. Keep
   resource filtering on: it fills in `connector-version.properties`.
2. Add the module to the root `pom.xml`. Dependency versions also belong there, not in module POMs.
3. Implement `ConnectorProvider` and `Connector` in `uk.appsthatmatter.storage.connector.<name>` (a short form of the id), and
   register the provider in `META-INF/services/uk.appsthatmatter.storage.connector.api.ConnectorProvider`.
4. Extend `ConnectorConformanceTest`, and add a provider test for the descriptor and validation. If the service has no
   emulator, use an embedded server, or write a fake on `FakeServer`, so the TCK runs in every build. If it has one,
   start it in `ci.yml`.
5. Write `docs/connectors/<id>.md`, and add the connector to the README's connector and package tables.
6. Place the connector, or any preset that belongs elsewhere, in a group in `ui/src/catalog/stores.ts`. If the
   service has a brand mark, add it to `ui/src/shared/ui/connectorBrands.ts`.

## Conventions

- Java: 4-space indent, lines up to about 120 characters, explicit imports, `var` where the type is clear, and
  records for values. Public types have Javadoc that explains behaviour, not signatures. There is no formatter or
  linter, so match the surrounding code; the compiler runs with `-Xlint:all`.
- Tests use JUnit 5 and AssertJ.
- UI: keep colours in the tokens in `ui/src/app/styles.css` and controls in `ui/src/shared/ui`.
- Docs are plain, concise English, wrapped at about 120 characters. Update them in the same change as the behaviour.
- Commit subjects are short and imperative, such as "Add branded icons to connector cards".

## Do not

- Read, print or commit private keys. `*.pem` is ignored by git, and `release-key.pem` may exist locally.
- Edit `catalog/release-keys.pub`, push `v*` tags or start the Release workflow unless asked. A tag push publishes a
  release, and published versions never change.
- Change module versions by hand for a release; the workflow sets them.
- Weaken bundle verification (signatures, hashes, path and size checks) or bundle reproducibility to make a test pass.
- Commit build output: `target/`, `*.jar`, `*.zip` or a local `ui/public/catalog.json`.
