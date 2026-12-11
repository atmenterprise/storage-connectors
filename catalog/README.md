# Connector catalog

The catalog is how people and hosts find signed connector bundles.

| What | Where |
| --- | --- |
| Catalog page | <https://atmenterprise.github.io/storage-connectors/> |
| Signed catalog index, for `KOONJ_CONNECTOR_CATALOG_URL` | <https://atmenterprise.github.io/storage-connectors/catalog.json> (signature in `catalog.json.sig`) |
| Release public key, for `KOONJ_CONNECTOR_TRUSTED_KEYS` | <https://atmenterprise.github.io/storage-connectors/release-keys.pub>, also [`release-keys.pub`](release-keys.pub) here |
| Bundles (`<id>-<version>.connector.zip`) | Assets of the GitHub release `v<version>`; the catalog links to each one |
| Maven artifacts, for developers | GitHub Packages: `https://maven.pkg.github.com/atmenterprise/storage-connectors` |

End users download bundles from GitHub releases, which public repositories serve without signing in. GitHub Packages
requires a token even to read public Maven packages, so it is only for developers who build against the API.

The index lists every published version of every connector, with each bundle's SHA-256, size, signer and descriptor.
Hosts check the catalog signature, check a downloaded bundle against the SHA-256 pinned in the catalog, and then
check the bundle's own signature, so a compromised download location cannot substitute a bundle.

## One-time setup

1. Create the release key on a trusted machine:

   ```bash
   mvn -B -pl storage-connector-bundle -am package -DskipTests
   java -jar storage-connector-bundle/target/storage-connector-bundle-*-tool.jar keygen release-key.pem catalog/release-keys.pub
   ```

2. Store the private key, `release-key.pem`, as the Actions secret `CONNECTOR_SIGNING_KEY`, keep an offline copy, and
   delete the file. `*.pem` is ignored by git so it cannot be committed by accident.
3. Commit `catalog/release-keys.pub`. Hosts trust it, and the release workflow verifies every bundle and the
   published catalog against it.
4. In the repository settings, under **Pages**, set the source to **GitHub Actions**.

To rotate the key, add the new public key to `release-keys.pub` (it may hold several PEM blocks), release with the new
private key, and remove the old public key once hosts trust the new one.

## Releasing

Push a version tag. [`release.yml`](../.github/workflows/release.yml) does the rest:

```bash
git tag v0.2.0 && git push origin v0.2.0
```

1. Sets every module to the tag's version, builds and tests, signs each bundle and publishes the Maven artifacts.
2. Verifies the bundles against `release-keys.pub` and creates the GitHub release with them attached.
3. Merges the bundles into the published catalog, after checking that catalog's signature, signs the result and
   deploys it to GitHub Pages with the catalog page.

Published versions never change. A version already in the catalog with a different SHA-256 fails the release; release
a new patch version instead. Tags with a pre-release suffix, such as `v0.2.0-rc.1`, become GitHub pre-releases and
still appear in the catalog.

## By hand

The same steps with the bundle tool, for example to build a private catalog:

```bash
TOOL=storage-connector-bundle/target/storage-connector-bundle-*-tool.jar
mvn -B verify -Dconnector.signing.key="$CONNECTOR_SIGNING_KEY"
java -jar $TOOL verify --trusted-keys catalog/release-keys.pub connectors/*/target/*.connector.zip
java -jar $TOOL catalog --trusted-keys catalog/release-keys.pub --signing-key release-key.pem \
  --url-template 'https://downloads.example.com/connectors/v{version}/{file}' \
  --merge published/catalog.json --out target/catalog connectors/*/target/*.connector.zip
```

`--url-template` takes `{id}`, `{version}` and `{file}`. `--base-url URL` instead sets every URL to `URL + file name`.
`--merge` reads `catalog.json.sig` next to the published catalog and verifies it before merging.
