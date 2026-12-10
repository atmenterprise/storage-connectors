package uk.appsthatmatter.storage.connector.gcs;

import com.google.auth.Credentials;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.cloud.NoCredentials;
import com.google.cloud.storage.Blob;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.Storage.BlobListOption;
import com.google.cloud.storage.Storage.BlobWriteOption;
import com.google.cloud.storage.StorageClass;
import com.google.cloud.storage.StorageOptions;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.FileAttributes;
import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;
import uk.appsthatmatter.storage.connector.api.util.StagedData;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One bucket, optionally limited to a prefix. Uploads are staged first, so their CRC32C and MD5 are known before
 * any byte is sent: GCS rejects an upload whose content does not match them. Uploads use resumable sessions, which
 * survive transient failures; files above {@value #MEMORY_FILE_LIMIT} bytes are staged in a private file.
 */
public final class GcsConnector implements Connector {
    static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;
    static final int CHUNK_GRANULARITY = 256 * 1024;
    public static final int DEFAULT_CHUNK_SIZE = 16 * 1024 * 1024;

    private final String bucket;
    private final String prefix;
    private final URI endpoint;
    private final AccessRole access;
    private final System.Logger log;
    private final Path stagingParent;
    private final int chunkSize;
    private final Storage storage;

    GcsConnector(ConnectionConfig config, CredentialMaterial material, ConnectorContext context) throws IOException {
        this.bucket = config.location();
        String configuredPrefix = config.string("prefix");
        String trimmed = configuredPrefix == null ? "" : StoragePaths.trimSlashes(configuredPrefix);
        StoragePaths.requireSafe(trimmed);
        this.prefix = trimmed.isEmpty() ? null : trimmed;
        this.endpoint = config.endpoint() == null ? null : URI.create(config.endpoint());
        this.access = config.access();
        this.log = context.logger();
        this.stagingParent = context.stagingDirectory();
        this.chunkSize = context.settings().integer("chunk-size", DEFAULT_CHUNK_SIZE);
        if (chunkSize < CHUNK_GRANULARITY || chunkSize % CHUNK_GRANULARITY != 0) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                    "chunk-size must be a positive multiple of 256 KiB");
        }
        Credentials credentials = credentials(material);
        var builder = StorageOptions.http().setCredentials(credentials);
        String projectId = config.string("projectId");
        if (projectId == null && credentials instanceof ServiceAccountCredentials account) projectId = account.getProjectId();
        // Object operations need no project; set one so the SDK does not probe the metadata server for it.
        if (projectId == null && !(material instanceof CredentialMaterial.Identity identity
                && GcsConnectorProvider.ADC.equals(identity.mode()))) projectId = "unused";
        if (projectId != null) builder.setProjectId(projectId);
        if (endpoint != null) builder.setHost(StoragePaths.trimTrailingSlashes(endpoint.toString()));
        this.storage = builder.build().getService();
    }

    private static Credentials credentials(CredentialMaterial material) throws IOException {
        return switch (material) {
            case CredentialMaterial.Secrets secrets when GcsConnectorProvider.SERVICE_ACCOUNT.equals(secrets.kind()) -> {
                byte[] json = secrets.require("json").getBytes(StandardCharsets.UTF_8);
                try {
                    // ServiceAccountCredentials accepts only type "service_account". GoogleCredentials.fromStream would
                    // also accept external account configurations, which can make the host read local files or URLs.
                    yield ServiceAccountCredentials.fromStream(new ByteArrayInputStream(json));
                } catch (IOException | RuntimeException invalid) {
                    throw new StorageException(StorageException.Reason.CREDENTIALS,
                            "The GCS credential must be a service account key in JSON");
                }
            }
            case CredentialMaterial.Identity identity when GcsConnectorProvider.ADC.equals(identity.mode()) -> {
                try {
                    yield GoogleCredentials.getApplicationDefault();
                } catch (IOException unavailable) {
                    throw new StorageException(StorageException.Reason.CREDENTIALS,
                            "Google application default credentials are not available");
                }
            }
            case CredentialMaterial.Identity identity when GcsConnectorProvider.ANONYMOUS.equals(identity.mode()) ->
                    NoCredentials.getInstance();
            default -> throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                    "GCS needs a service account key, application default credentials or anonymous access");
        };
    }

    private String key(String relative) { return StoragePaths.join(prefix, relative); }

    private String root() { return key(""); }

    private BlobId blob(String path) {
        StoragePaths.requireSafe(StoragePaths.trimTrailingSlashes(path));
        return BlobId.of(bucket, key(path));
    }

    @Override
    public StorageLocation location() {
        String service = endpoint == null ? "google" : endpoint.getScheme().toLowerCase(Locale.ROOT) + "://"
                + endpoint.getHost().toLowerCase(Locale.ROOT) + (endpoint.getPort() == -1 ? "" : ":" + endpoint.getPort());
        return new StorageLocation("gcs:" + service + "/" + bucket, Objects.requireNonNullElse(prefix, ""), false);
    }

    private Optional<Blob> first() {
        var page = storage.list(bucket, BlobListOption.prefix(root()), BlobListOption.pageSize(1));
        var values = page.getValues().iterator();
        return values.hasNext() ? Optional.of(values.next()) : Optional.empty();
    }

    @Override
    public void checkConnectivity() throws IOException {
        GcsErrors.call(log, "checkConnectivity", this::first);
    }

    @Override
    public void testAccess() throws IOException {
        GcsErrors.call(log, "testAccess", () -> {
            var sample = first();
            if (access.reads() && sample.isPresent() && !sample.get().getName().endsWith("/")) {
                try (var reader = storage.reader(sample.get().getBlobId())) {
                    reader.setChunkSize(0);
                    reader.limit(1);
                    Channels.newInputStream(reader).read();
                }
            }
            if (access.writes()) {
                BlobId probe = BlobId.of(bucket, key(StoragePaths.STAGING_PREFIX + UUID.randomUUID()));
                storage.create(BlobInfo.newBuilder(probe).build(), new byte[]{42});
                try {
                    byte[] back = storage.readAllBytes(probe);
                    if (back.length != 1 || back[0] != 42) {
                        throw new StorageException(StorageException.Reason.OTHER, "GCS probe readback failed");
                    }
                } finally {
                    storage.delete(probe);
                }
            }
            return null;
        });
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        StoragePaths.requireSafe(StoragePaths.trimTrailingSlashes(subPath));
        String children = subPath.isEmpty() || subPath.endsWith("/") ? subPath : subPath + "/";
        String root = root();
        GcsErrors.call(log, "visitFiles", () -> {
            for (Blob item : storage.list(bucket, BlobListOption.prefix(root + subPath)).iterateAll()) {
                if (!item.getName().startsWith(root) || item.getName().length() == root.length()) continue;
                String key = item.getName().substring(root.length());
                if (StoragePaths.isStagingKey(key) || !(key.equals(subPath) || key.startsWith(children))) continue;
                visitor.accept(info(key, item));
            }
            return null;
        });
    }

    @Override
    public void visitFolder(String folder, Consumer<ScannedFileInfo> visitor) throws IOException {
        visitFiles(folder, visitor);
    }

    private static ScannedFileInfo info(String key, Blob item) {
        long size = Objects.requireNonNullElse(item.getSize(), 0L);
        EntryType type = key.endsWith("/") && size == 0 ? EntryType.DIRECTORY : EntryType.FILE;
        Instant modified = item.getUpdateTimeOffsetDateTime() != null ? item.getUpdateTimeOffsetDateTime().toInstant()
                : item.getUpdateTime() != null ? Instant.ofEpochMilli(item.getUpdateTime()) : null;
        StorageClass storageClass = item.getStorageClass();
        return new ScannedFileInfo(key, size, modified, storageClass == null ? null : storageClass.name(),
                StorageClasses.tier(storageClass), type, null);
    }

    private Optional<Blob> get(String path) throws IOException {
        BlobId id = blob(path);
        return GcsErrors.call(log, "stat", () -> Optional.ofNullable(storage.get(id)));
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        return get(path).map(item -> info(path, item));
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        var item = get(path).orElseThrow(() -> new StorageException(StorageException.Reason.NOT_FOUND, "File not found"));
        return FileAttributes.from(null, item.getCreateTimeOffsetDateTime() == null ? null
                : item.getCreateTimeOffsetDateTime().toInstant(), null, item.getMetadata());
    }

    @Override
    public List<ProviderChecksum> providerChecksums(String path) throws IOException {
        var item = get(path).orElseThrow(() -> new StorageException(StorageException.Reason.NOT_FOUND, "File not found"));
        var checksums = new ArrayList<ProviderChecksum>();
        if (item.getCrc32c() != null) checksums.add(new ProviderChecksum(ProviderChecksum.CRC32C, item.getCrc32cToHexString()));
        // Composite objects have no MD5.
        if (item.getMd5() != null) checksums.add(new ProviderChecksum(ProviderChecksum.MD5, item.getMd5ToHexString()));
        return checksums;
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        BlobId id = blob(path);
        return GcsErrors.call(log, "openRead", () -> {
            if (storage.get(id) == null) throw new StorageException(StorageException.Reason.NOT_FOUND, "File not found");
            var reader = storage.reader(id);
            reader.setChunkSize(chunkSize);
            return Channels.newInputStream(reader);
        });
    }

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        BlobId id = blob(path);
        StorageClass storageClass = StorageClasses.storageClass(options);
        try (var staged = StagedData.stage(data, length, MEMORY_FILE_LIMIT, stagingParent,
                List.of(ProviderChecksum.CRC32C, ProviderChecksum.MD5))) {
            var info = BlobInfo.newBuilder(id).setStorageClass(storageClass)
                    .setCrc32cFromHexString(hex(staged, ProviderChecksum.CRC32C))
                    .setMd5FromHexString(hex(staged, ProviderChecksum.MD5)).build();
            // The match options send the staged checksums, and GCS refuses the object if its content differs.
            BlobWriteOption[] verify = {BlobWriteOption.crc32cMatch(), BlobWriteOption.md5Match()};
            GcsErrors.call(log, "write", () -> {
                if (staged.inMemory()) {
                    try (InputStream in = staged.open()) {
                        return storage.createFrom(info, in, verify);
                    }
                }
                return storage.createFrom(info, staged.file(), chunkSize, verify);
            });
        }
    }

    private static String hex(StagedData staged, String algorithm) {
        return staged.checksums().stream().filter(checksum -> checksum.algorithm().equals(algorithm))
                .findFirst().orElseThrow().value();
    }

    @Override
    public void delete(String path) throws IOException {
        BlobId id = blob(path);
        GcsErrors.call(log, "delete", () -> storage.delete(id));
    }

    @Override
    public void close() throws IOException {
        try {
            storage.close();
        } catch (Exception failure) {
            log.log(System.Logger.Level.DEBUG, "Closing the GCS client failed", failure);
        }
    }
}
