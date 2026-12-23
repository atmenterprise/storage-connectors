# Contributing to storage connectors

Thank you for helping. Bug reports, documentation fixes, code and new connectors are all welcome.

## Reporting a problem

[Open an issue](https://github.com/atmenterprise/storage-connectors/issues) with:

- the connector and preset, its version, and whether you use it as a Maven dependency or a bundle;
- your Java version, operating system and, for a bundle, the host that loads it;
- what you did, what you expected and what happened, with the `StorageException` reason and message.

Remove credentials, tokens, account names and private file names from logs first.

**Security problems:** do not put the details in a public issue. Open one that only asks for a private contact, and
share the details there.

## Proposing a change

For a fix, go straight to a pull request. For a new connector or a change to the API, open an issue first so we can
agree on the approach before you spend time on it.

1. Fork the repository and create a branch from `main`.
2. Make the change, with tests and documentation.
3. Run `mvn verify`.
4. Open a pull request against `main`.

## Setup

You need:

- JDK 21 or newer
- Maven 3.9 or newer
- Node.js 22.12+, 24 or 26+, only for the catalog page in `ui`
- Docker, only for the S3, GCS and Azure conformance tests

```bash
mvn verify                                        # everything, as CI runs it
mvn verify -Dui.skip                              # without Node.js
mvn verify -pl connectors/hdfs -am                # one connector and the modules it needs
```

Keep `-am` with `-pl`, so sibling modules and the bundle plugin are built from your checkout. To work on the catalog
page, see [ui/README.md](ui/README.md). The [README](README.md#repository-layout) describes each module.

## Testing

Tests use JUnit 5 and AssertJ. Every connector extends `ConnectorConformanceTest`, the conformance kit (TCK), so all
connectors meet the same contract.

| Connectors | How the conformance tests run |
| --- | --- |
| Storage mounted on the host, such as `local` and `smb` | In every build, against temporary directories |
| Services that a fake or an embedded server can stand in for | In every build, against that fake or server |
| `sharepoint`, `google-drive`, `databricks`, `hdfs` | In every build, against in-memory fakes of each service's REST API |
| `s3`, `gcs`, `azure-blob`, `smb-client` | Only when a service is configured; otherwise they are **skipped** |

So a passing `mvn verify` does not mean the S3, GCS, Azure and SMB client conformance tests ran. If you change one of
those connectors, start its emulator or server and run them.

### S3, with LocalStack

```bash
docker run -d --rm --name s3 -p 4566:4566 -e SERVICES=s3 localstack/localstack:3.8
curl -X PUT http://127.0.0.1:4566/tck-bucket

S3_TEST_ENDPOINT=http://127.0.0.1:4566 S3_TEST_BUCKET=tck-bucket \
S3_TEST_ACCESS_KEY=test S3_TEST_SECRET_KEY=test \
mvn verify -pl connectors/s3 -am
```

### Google Cloud Storage, with fake-gcs-server

```bash
docker run -d --rm --name gcs -p 4443:4443 fsouza/fake-gcs-server:1.52.2 \
  -scheme http -port 4443 -public-host 127.0.0.1:4443
curl -X POST -H 'Content-Type: application/json' -d '{"name":"tck-bucket"}' http://127.0.0.1:4443/storage/v1/b

GCS_TEST_ENDPOINT=http://127.0.0.1:4443 GCS_TEST_BUCKET=tck-bucket \
mvn verify -pl connectors/gcs -am
```

### Azure Blob Storage, with Azurite

The key below is Azurite's published development key, not a secret. The test creates the container.

```bash
docker run -d --rm --name azurite -p 10000:10000 --entrypoint azurite-blob \
  mcr.microsoft.com/azure-storage/azurite:3.35.0 --blobHost 0.0.0.0 --skipApiVersionCheck

AZURE_TEST_ENDPOINT=http://127.0.0.1:10000/devstoreaccount1 AZURE_TEST_CONTAINER=tck-container \
AZURE_TEST_ACCOUNT=devstoreaccount1 \
AZURE_TEST_KEY='Eby8vdM02xNOcqFlqUwJPLlmEtlCDXJ1OUzFT50uSRZ6IFsuFq2UVErCz4I6tq/K1SZFPTOtr/KBHBeksoGMGw==' \
mvn verify -pl connectors/azure-blob -am
```

### SMB, with Samba

The password is for this throwaway container only, not a secret.

```bash
docker run -d --rm --name samba -p 127.0.0.1:1445:445 -e NAME=tck -e USER=tck -e PASS=tck-password \
  dockurr/samba:4.23.10

SMB_TEST_ENDPOINT=smb://127.0.0.1:1445 SMB_TEST_SHARE=tck SMB_TEST_USER=tck SMB_TEST_PASSWORD=tck-password \
mvn verify -pl connectors/smb-client -am
```

Give an emulator a few seconds to start before creating its bucket or running the tests. Stop them with
`docker stop s3 gcs azurite samba`.

### Real services

ADLS Gen2 has no emulator here, so its tests need a real account; see
[azure-blob](docs/connectors/azure-blob.md#testing). SharePoint, Google Drive, Databricks and HDFS can also run
against real services with the variables in each [connector guide](docs/connectors). Use a disposable location: the
tests write and delete files.

CI (`.github/workflows/ci.yml`) builds every pull request with LocalStack, fake-gcs-server, Azurite and Samba, and
verifies every bundle.

## Writing a connector

1. Add a module under `connectors/` that depends on `storage-connector-api`, with `storage-connector-testkit` in test
   scope and the bundle plugin in `<build>`. Copy `connectors/local/pom.xml`, or `connectors/hdfs/pom.xml` for a
   service with a REST API, which also brings in `storage-connector-rest`. Add the module, and the versions of any new
   dependencies, to the root `pom.xml`.
2. Implement `ConnectorProvider` and `Connector`, and register the provider in
   `META-INF/services/uk.appsthatmatter.storage.connector.api.ConnectorProvider`.
3. Read the connector version with `ConnectorVersion.of(MyProvider.class)` from a filtered
   `connector-version.properties` next to the provider, so the descriptor always matches the Maven version.
4. Translate SDK exceptions into `StorageException`. Hosts load connectors in isolated class loaders and cannot
   catch SDK types.
5. Extend `ConnectorConformanceTest` and point it at a disposable location. If the service has an emulator, gate the
   tests on environment variables, as `S3ConformanceTest` does, and start the emulator in CI. If it has none, write an
   in-memory fake with `FakeServer`, as `connectors/databricks` does.
6. Test the descriptor and the validation messages in a provider test.
7. Write a guide in `docs/connectors/<id>.md`, and add the connector to the README's connector and package tables.
8. Place the connector, or any preset that belongs elsewhere, in a group of the catalog page in
   `ui/src/catalog/stores.ts`. If the service has a brand mark, add it to `ui/src/shared/ui/connectorBrands.ts`.

A connector must also:

- be thread-safe, and refuse paths that could leave the connection root (`StoragePaths.requireSafe`);
- write exactly the bytes it was promised, and leave no partial file when a write fails;
- read secrets through `Secrets.current()` each time it needs them, and never log them or put them in messages;
- take settings from `ConnectorContext`, not environment variables, and call `checkHost` before connecting.

## Changing the API

`storage-connector-api` is shared by every host and connector, so it has no dependencies and changes rarely. Add
features compatibly, for example as a `default` method, raise `ConnectorApi.MINOR`, note "Since API x.y" in the
Javadoc, and cover the new behaviour in `ConnectorConformanceTest`.

## Style

- Match the surrounding code: 4-space indentation, lines up to about 120 characters and explicit imports. There is no
  automatic formatter. The compiler runs with `-Xlint:all`; do not add warnings.
- Give public types Javadoc that explains behaviour.
- Write documentation and error messages in plain, concise English, and say what the user should do.
- Write short, imperative commit subjects, such as "Add branded icons to connector cards".

## Pull request checklist

- [ ] `mvn verify` passes.
- [ ] The conformance tests ran for each connector you changed, or the pull request says they did not.
- [ ] New behaviour has tests, and the guides and README match it.
- [ ] There are no credentials, private keys or build output in the change.

Do not change module versions or push version tags; maintainers release from the
[release workflow](catalog/README.md#releasing).

## License

The project is copyright Apps That Matter and licensed under the [Apache License, Version 2.0](LICENSE). Contributions
are accepted under the same license, as section 5 of the license describes. Keep the [NOTICE](NOTICE) file intact.
