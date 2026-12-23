# Connector catalog

The catalog is how people and hosts find signed connector bundles.

| What | Where |
| --- | --- |
| Catalog page | <https://atmenterprise.github.io/storage-connectors/> |
| Signed catalog index, for `KOONJ_CONNECTOR_CATALOG_URL` | <https://atmenterprise.github.io/storage-connectors/catalog.json> (signature in `catalog.json.sig`) |
| Release public key, for `KOONJ_CONNECTOR_TRUSTED_KEYS` | <https://atmenterprise.github.io/storage-connectors/release-keys.pub>, also [`release-keys.pub`](release-keys.pub) here |
| Bundles (`<id>-<version>.connector.zip`) | Assets of the GitHub release `v<version>`; the catalog links to each one |
| Maven artifacts, for developers | Maven Central, group `uk.appsthatmatter`: <https://central.sonatype.com/namespace/uk.appsthatmatter> |

End users download bundles from GitHub releases, which public repositories serve without signing in. Developers who
build against the API, or use a connector as a dependency, get the POMs and jars from Maven Central. Bundles are not
published to Maven Central.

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
4. In the repository settings, under **Pages**, set the source to **GitHub Actions**. The page is only deployed from
   `main`, which the `github-pages` environment allows by default.
5. Set up publishing to Maven Central, under the namespace `uk.appsthatmatter`, which is already verified in the
   [Central Portal](https://central.sonatype.com):

   1. Create a GPG signing key and publish its public part, so that Central can check the signatures:

      ```bash
      gpg --quick-generate-key "Apps That Matter releases" ed25519 sign 3y
      gpg --keyserver keyserver.ubuntu.com --send-keys <key ID>
      ```

      The key used for other Apps That Matter projects on Central works too.
   2. In the Portal, under **View Account → Generate User Token**, create a token.
   3. Add the Actions secrets `CENTRAL_USERNAME` and `CENTRAL_PASSWORD` (the token), `GPG_PRIVATE_KEY` (from
      `gpg --armor --export-secret-keys <key ID>`) and `GPG_PASSPHRASE`.

   The GPG key signs the Maven artifacts for Central. It is separate from the Ed25519 release key above, which signs
   bundles and the catalog.

To rotate the key, add the new public key to `release-keys.pub` (it may hold several PEM blocks), release with the new
private key, and remove the old public key once hosts trust the new one.

## Releasing

Open **Actions → Release → Run workflow**, keep the branch on `main`, enter the version (such as `0.2.0`, or
`0.2.0-rc.1` for a pre-release) and choose **Run workflow**. Or push a version tag:

```bash
git tag v0.2.0 && git push origin v0.2.0
```

[`release.yml`](../.github/workflows/release.yml) then:

1. Checks the version; a manual run refuses one that is already tagged, so a released version is never rebuilt.
2. Sets every module to that version, builds and tests, and signs each bundle. With the `release` Maven profile it
   adds sources, Javadoc and GPG signatures to the jars and uploads them to the Central Portal, which validates them.
3. Verifies the bundles against `release-keys.pub`, merges them into the previous release's catalog after checking its
   signature, and signs the result. It then creates the GitHub release with the bundles and catalog attached; a manual
   run creates the tag `v<version>` on the commit it built.
4. Starts the [Catalog page workflow](#deploying-the-catalog-page), which deploys the new catalog.

Then, in the [Central Portal](https://central.sonatype.com/publishing/deployments), check the deployment and press
**Publish**. Uploads are not published automatically (`autoPublish` is off), so a broken release can still be dropped
there. Artifacts appear on Maven Central within about 30 minutes of publishing.

To upload to the Portal from your own machine instead, add the token to `~/.m2/settings.xml` under the server ID
`central` and run:

```bash
MAVEN_GPG_PASSPHRASE=... mvn -P release deploy
```

Published versions never change. A version already in the catalog with a different SHA-256 fails the release; release
a new patch version instead. Tags with a pre-release suffix, such as `v0.2.0-rc.1`, become GitHub pre-releases and
still appear in the catalog.

## Deploying the catalog page

The page has its own workflow, [`pages.yml`](../.github/workflows/pages.yml), so changing it needs no release. The
workflow runs when a change to `ui/` reaches `main`, after each release, and from **Actions → Catalog page → Run
workflow**. It tests and builds the page from `main`, adds `catalog.json`, `catalog.json.sig` and `release-keys.pub`
unchanged from the most recently published release, and deploys them together to GitHub Pages.

Every release must therefore keep those three assets. If the page still shows the previous version after a release,
run the workflow again.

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
