import type { Target } from '../catalog/stores'

/** Copy-ready instructions for one store and version. Pure, so the store page and its tests share them. */
export const repository = 'atmenterprise/storage-connectors'

export type { Target }

export function mavenDependency(target: Target) {
  return `<!-- pom.xml: from Maven Central, so no repository or token is needed -->
<dependency>
    <groupId>uk.appsthatmatter</groupId>
    <artifactId>storage-connector-${target.id}</artifactId>
    <version>${target.version}</version>
</dependency>`
}

export function openOnClassPath(target: Target) {
  const preset = target.preset ? `"${target.preset}"` : 'null'
  return `// The connector is on the class path, so Connectors finds it by id${target.preset ? '; the preset sets the store\'s defaults' : ''}.
var config = new ConnectionConfig("my-connection", ${preset}, "bucket-or-path", null, Map.of(),
        AccessRole.READ_WRITE);
try (Connector connector = Connectors.open("${target.id}", config, CredentialMaterial.none(),
        ConnectorContext.standalone("${target.id}"))) {
    connector.visitFiles("", file -> System.out.println(file.path()));
}`
}

export function runtimeDependencies(version: string) {
  return `<dependency>
    <groupId>uk.appsthatmatter</groupId>
    <artifactId>storage-connector-api</artifactId>
    <version>${version}</version>
</dependency>
<dependency>
    <groupId>uk.appsthatmatter</groupId>
    <artifactId>storage-connector-bundle</artifactId>
    <version>${version}</version>
</dependency>`
}

export function loadBundle(target: Target) {
  return `// Verify the signed bundle, extract it, and load it in its own class loader.
var trusted = TrustedKeys.parse(Files.readString(Path.of("release-keys.pub")));
var bundle = new BundleVerifier(trusted, false).verifyAndExtract(
        Files.readAllBytes(Path.of("${target.file}")), Path.of("connectors", "${target.id}-${target.version}"));

try (LoadedConnector loaded = LoadedConnector.load(bundle);
     Connector connector = Connectors.open(loaded.provider(), config, credentials,
             ConnectorContext.standalone("${target.id}"))) {
    connector.visitFiles("", file -> System.out.println(file.path()));
}`
}

export function download(target: Target) {
  return `curl -fLO ${target.url}
curl -fLO https://github.com/${repository}/releases/download/v${target.version}/release-keys.pub`
}

export function checksum(target: Target) {
  return `echo "${target.sha256}  ${target.file}" | shasum -a 256 -c -`
}

export function verifySignature(target: Target) {
  return `curl -fLO https://github.com/${repository}/releases/download/v${target.version}/storage-connector-bundle-${target.version}-tool.jar
java -jar storage-connector-bundle-${target.version}-tool.jar verify --trusted-keys release-keys.pub ${target.file}`
}
