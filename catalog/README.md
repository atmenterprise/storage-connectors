# Connector catalog

Hosts such as Koonj read a signed catalog index to offer connectors for installation. A release publishes:

- one bundle per connector, `<id>-<version>.connector.zip`, signed with the release key
- `catalog.json`, listing every published bundle with its SHA-256, size, signer and descriptor
- `catalog.json.sig`, an Ed25519 signature over the exact bytes of `catalog.json`

## Release steps

```bash
# Once: create the release key. Keep the private key in the CI secret store, never in the repository.
java -jar storage-connector-bundle/target/storage-connector-bundle-*-tool.jar keygen release-key.pem release-key.pub

# Build signed bundles. The key may be a file path or the PEM text itself.
mvn -B verify -Dconnector.signing.key="$CONNECTOR_SIGNING_KEY"

# Check each bundle against the public key, then write the signed index.
java -jar storage-connector-bundle/target/storage-connector-bundle-*-tool.jar verify \
  --trusted-keys release-key.pub connectors/*/target/*.connector.zip
java -jar storage-connector-bundle/target/storage-connector-bundle-*-tool.jar catalog \
  --trusted-keys release-key.pub --signing-key release-key.pem \
  --base-url https://example.invalid/connectors/ --out target/catalog connectors/*/target/*.connector.zip
```

Publish the bundles and both catalog files under the same base URL. Bundle URLs must use HTTPS. Hosts check the
catalog signature, check a downloaded bundle against the SHA-256 pinned in the catalog, and then check the bundle's
own signature, so a compromised download location cannot substitute a bundle.

Each connector is versioned on its own, with tags such as `s3/1.2.0`. A catalog may list several versions of the
same connector.
