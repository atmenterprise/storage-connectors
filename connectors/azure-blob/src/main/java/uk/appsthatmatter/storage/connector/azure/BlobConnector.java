package uk.appsthatmatter.storage.connector.azure;

import com.azure.core.http.HttpClient;
import com.azure.core.http.netty.NettyAsyncHttpClientBuilder;
import com.azure.core.util.BinaryData;
import com.azure.storage.blob.BlobClient;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClientBuilder;
import com.azure.storage.blob.models.AccessTier;
import com.azure.storage.blob.models.ArchiveStatus;
import com.azure.storage.blob.models.BlobHttpHeaders;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.BlobItemProperties;
import com.azure.storage.blob.models.BlobProperties;
import com.azure.storage.blob.models.ListBlobsOptions;
import com.azure.storage.blob.models.ParallelTransferOptions;
import com.azure.storage.blob.models.RehydratePriority;
import com.azure.storage.blob.options.BlobParallelUploadOptions;
import com.azure.storage.blob.options.BlobSetAccessTierOptions;
import com.azure.storage.blob.options.BlobUploadFromFileOptions;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.FileAttributes;
import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;
import uk.appsthatmatter.storage.connector.api.util.StagedData;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One container, optionally limited to a prefix, through the Blob endpoint. Uploads are staged so their MD5 is
 * known up front; Azure stores it as the blob's Content-MD5, and the host compares it with its own checksum.
 * Larger files go up as blocks in parallel and become visible atomically when the block list is committed.
 */
class BlobConnector implements Connector {
    static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;
    static final int REHYDRATION_ESTIMATE_HOURS = 15;
    static final Duration REHYDRATION_ESTIMATE = Duration.ofHours(REHYDRATION_ESTIMATE_HOURS);
    /** Metadata that marks directory placeholders on accounts with a hierarchical namespace. */
    static final String FOLDER_MARKER = "hdi_isfolder";

    protected final String container;
    protected final String prefix;
    protected final AzureEndpoints endpoints;
    protected final AccessRole access;
    protected final System.Logger log;
    protected final Path stagingParent;
    protected final ParallelTransferOptions transfer;
    protected final HttpClient httpClient;
    protected final BlobContainerClient blobs;

    BlobConnector(ConnectionConfig config, AzureEndpoints endpoints, AzureCredential credential,
                  ConnectorContext context) throws IOException {
        this.container = config.location();
        String configuredPrefix = config.string("prefix");
        String trimmed = configuredPrefix == null ? "" : StoragePaths.trimSlashes(configuredPrefix);
        StoragePaths.requireSafe(trimmed);
        this.prefix = trimmed.isEmpty() ? null : trimmed;
        this.endpoints = endpoints;
        this.access = config.access();
        this.log = context.logger();
        this.stagingParent = context.stagingDirectory();
        var settings = context.settings();
        long blockSize = settings.integer("block-size", 8 * 1024 * 1024);
        int concurrency = settings.integer("max-concurrency", 8);
        long singleUpload = settings.integer("max-single-upload-size", 32 * 1024 * 1024);
        if (blockSize < 64 * 1024 || concurrency < 1 || concurrency > 64 || singleUpload < 1
                || singleUpload > 5000L * 1024 * 1024) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                    "Azure upload settings are out of range: block-size >= 64 KiB, max-concurrency 1-64");
        }
        this.transfer = new ParallelTransferOptions().setBlockSizeLong(blockSize).setMaxConcurrency(concurrency)
                .setMaxSingleUploadSizeLong(singleUpload);
        // Name the HTTP client so the SDK does not look one up through the thread's context class loader, which
        // in a host is not the connector's own.
        this.httpClient = new NettyAsyncHttpClientBuilder().build();
        this.blobs = credential.apply(new BlobServiceClientBuilder().endpoint(endpoints.blob()).httpClient(httpClient))
                .buildClient().getBlobContainerClient(container);
    }

    protected String key(String relative) { return StoragePaths.join(prefix, relative); }

    protected String root() { return key(""); }

    protected String safeKey(String path) {
        StoragePaths.requireSafe(StoragePaths.trimTrailingSlashes(path));
        return key(path);
    }

    protected BlobClient blob(String path) { return blobs.getBlobClient(safeKey(path)); }

    @Override
    public StorageLocation location() {
        URI uri = URI.create(endpoints.blob());
        String service = uri.getScheme() + "://" + uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort())
                + (uri.getRawPath() == null ? "" : uri.getRawPath());
        return new StorageLocation("azure:" + service.toLowerCase(Locale.ROOT) + "/" + container,
                Objects.requireNonNullElse(prefix, ""), false);
    }

    private Optional<BlobItem> first() {
        var options = new ListBlobsOptions().setPrefix(root()).setMaxResultsPerPage(1);
        var page = blobs.listBlobs(options, null).iterableByPage(1).iterator();
        if (!page.hasNext()) return Optional.empty();
        var items = page.next().getValue();
        return items.isEmpty() ? Optional.empty() : Optional.of(items.getFirst());
    }

    @Override
    public void checkConnectivity() throws IOException {
        AzureErrors.call(log, "checkConnectivity", this::first);
    }

    @Override
    public void testAccess() throws IOException {
        AzureErrors.call(log, "testAccess", () -> {
            var sample = first();
            if (access.reads() && sample.isPresent() && !isFolder(sample.get())
                    && Objects.requireNonNullElse(sample.get().getProperties().getContentLength(), 0L) > 0
                    && !AccessTier.ARCHIVE.equals(sample.get().getProperties().getAccessTier())) {
                try (var in = blobs.getBlobClient(sample.get().getName()).openInputStream()) {
                    in.read();
                }
            }
            if (access.writes()) probeWrite();
            return null;
        });
    }

    protected void probeWrite() throws IOException {
        BlobClient probe = blobs.getBlobClient(key(StoragePaths.STAGING_PREFIX + UUID.randomUUID()));
        probe.upload(BinaryData.fromBytes(new byte[]{42}));
        try {
            byte[] back = probe.downloadContent().toBytes();
            if (back.length != 1 || back[0] != 42) {
                throw new StorageException(StorageException.Reason.OTHER, "Azure probe readback failed");
            }
        } finally {
            probe.deleteIfExists();
        }
    }

    private static boolean isFolder(BlobItem item) {
        return (item.getMetadata() != null && "true".equalsIgnoreCase(item.getMetadata().get(FOLDER_MARKER)))
                || Boolean.TRUE.equals(item.isPrefix());
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        StoragePaths.requireSafe(StoragePaths.trimTrailingSlashes(subPath));
        String children = subPath.isEmpty() || subPath.endsWith("/") ? subPath : subPath + "/";
        String root = root();
        AzureErrors.call(log, "visitFiles", () -> {
            var options = new ListBlobsOptions().setPrefix(root + subPath);
            options.getDetails().setRetrieveMetadata(true);
            for (BlobItem item : blobs.listBlobs(options, null)) {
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

    private static ScannedFileInfo info(String key, BlobItem item) {
        BlobItemProperties properties = item.getProperties();
        boolean folder = isFolder(item);
        AccessTier tier = properties.getAccessTier();
        return new ScannedFileInfo(folder && !key.endsWith("/") ? key + "/" : key,
                folder ? 0 : Objects.requireNonNullElse(properties.getContentLength(), 0L),
                properties.getLastModified() == null ? null : properties.getLastModified().toInstant(),
                tier == null ? null : tier.toString(), AccessTiers.tier(tier),
                folder ? EntryType.DIRECTORY : EntryType.FILE, null);
    }

    protected Optional<BlobProperties> properties(String path) throws IOException {
        BlobClient client = blob(path);
        return AzureErrors.call(log, "stat", () -> {
            try {
                return Optional.of(client.getProperties());
            } catch (RuntimeException failure) {
                if (AzureErrors.status(failure) == 404) return Optional.empty();
                throw failure;
            }
        });
    }

    private BlobProperties require(String path) throws IOException {
        return properties(path).orElseThrow(() -> new StorageException(StorageException.Reason.NOT_FOUND, "File not found"));
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        return properties(path).map(properties -> {
            boolean folder = isFolder(properties.getMetadata());
            AccessTier tier = properties.getAccessTier();
            return new ScannedFileInfo(path, folder ? 0 : properties.getBlobSize(),
                    properties.getLastModified() == null ? null : properties.getLastModified().toInstant(),
                    tier == null ? null : tier.toString(), AccessTiers.tier(tier),
                    folder ? EntryType.DIRECTORY : EntryType.FILE, null);
        });
    }

    private static boolean isFolder(Map<String, String> metadata) {
        return metadata != null && "true".equalsIgnoreCase(metadata.get(FOLDER_MARKER));
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        var properties = require(path);
        return FileAttributes.from(null, properties.getCreationTime() == null ? null
                : properties.getCreationTime().toInstant(), null, properties.getMetadata());
    }

    @Override
    public List<ProviderChecksum> providerChecksums(String path) throws IOException {
        byte[] md5 = require(path).getContentMd5();
        return md5 == null || md5.length == 0 ? List.of() : List.of(ProviderChecksum.of(ProviderChecksum.MD5, md5));
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        BlobClient client = blob(path);
        var properties = require(path);
        if (AccessTier.ARCHIVE.equals(properties.getAccessTier())) {
            throw new StorageException(StorageException.Reason.COLD_STORAGE,
                    "The blob is in the Archive tier and must be rehydrated before it can be read");
        }
        // The stream pins the ETag it saw, so a blob replaced mid-read fails instead of mixing two versions.
        return AzureErrors.call(log, "openRead", client::openInputStream);
    }

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        String key = safeKey(path);
        AccessTier tier = AccessTiers.accessTier(options);
        try (var staged = StagedData.stage(data, length, MEMORY_FILE_LIMIT, stagingParent, List.of(ProviderChecksum.MD5))) {
            upload(key, staged, staged.digest(ProviderChecksum.MD5), tier);
        }
    }

    /** Uploads staged data to {@code key}; the blob appears only when the upload completes. */
    protected void upload(String key, StagedData staged, byte[] md5, AccessTier tier) throws IOException {
        BlobClient client = blobs.getBlobClient(key);
        var headers = new BlobHttpHeaders().setContentMd5(md5);
        AzureErrors.call(log, "write", () -> {
            if (staged.inMemory()) {
                // Small uploads are sent in one request, and Azure checks the body against the Content-MD5.
                return client.uploadWithResponse(new BlobParallelUploadOptions(BinaryData.fromBytes(staged.bytes()))
                        .setParallelTransferOptions(transfer).setHeaders(headers).setTier(tier)
                        .setComputeMd5(true), null, null);
            }
            return client.uploadFromFileWithResponse(new BlobUploadFromFileOptions(staged.file().toString())
                    .setParallelTransferOptions(transfer).setHeaders(headers).setTier(tier), null, null);
        });
    }

    @Override
    public void delete(String path) throws IOException {
        BlobClient client = blob(path);
        AzureErrors.call(log, "delete", client::deleteIfExists);
    }

    /**
     * Starts rehydrating an Archive-tier blob to Hot at standard priority, which Azure completes within
     * {@value #REHYDRATION_ESTIMATE_HOURS} hours. Asking again while it is pending changes nothing.
     */
    @Override
    public Optional<Instant> requestColdRestore(String path) throws IOException {
        BlobClient client = blob(path);
        var properties = require(path);
        if (!AccessTier.ARCHIVE.equals(properties.getAccessTier())) return Optional.empty();
        ArchiveStatus status = properties.getArchiveStatus();
        if (status == null) {
            AzureErrors.call(log, "requestColdRestore", () -> client.setAccessTierWithResponse(
                    new BlobSetAccessTierOptions(AccessTier.HOT).setPriority(RehydratePriority.STANDARD), null, null));
        }
        return Optional.of(Instant.now().plus(REHYDRATION_ESTIMATE));
    }

    @Override
    public void close() {
        // The SDK's Netty client shares global event loops and has nothing to release per connector.
    }
}
