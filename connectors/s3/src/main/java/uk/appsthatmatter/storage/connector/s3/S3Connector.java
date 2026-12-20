package uk.appsthatmatter.storage.connector.s3;

import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.transfer.s3.S3TransferManager;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.FileAttributes;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * One bucket, optionally limited to a prefix. Small objects go through a synchronous client; objects above
 * {@value #MEMORY_FILE_LIMIT} bytes are staged in a private temporary file and moved with the transfer manager's
 * multipart support, so failed parts can be retried without rereading the source.
 */
public final class S3Connector implements Connector {
    static final Duration METADATA_REQUEST_TIMEOUT = Duration.ofSeconds(8);
    static final int MEMORY_FILE_LIMIT = 8 * 1024 * 1024;
    public static final int DEFAULT_MAX_CONNECTIONS = 64;
    public static final Duration DEFAULT_CONNECTION_ACQUIRE_TIMEOUT = Duration.ofMinutes(10);
    // Each concurrent file queues all of its parts; a 1 GB file alone is about 128 parts.
    private static final int MAX_PENDING_CONNECTION_ACQUIRES = 10_000;

    private final String bucket;
    private final String prefix;
    private final URI endpoint;
    private final String region;
    private final boolean pathStyle;
    private final S3Dialect dialect;
    private final AccessRole access;
    private final S3Credentials.Provider credentials;
    private final System.Logger log;
    private final Path stagingParent;
    private final int maxConnections;
    private final Duration connectionAcquireTimeout;

    private S3Client sync;
    private S3AsyncClient async;
    private S3TransferManager transfers;

    S3Connector(ConnectionConfig config, CredentialMaterial material, ConnectorContext context) throws IOException {
        this.bucket = config.location();
        String configuredPrefix = config.string("prefix");
        this.prefix = configuredPrefix == null ? null : nonEmpty(StoragePaths.trimSlashes(configuredPrefix));
        if (prefix != null) StoragePaths.requireSafe(prefix);
        this.dialect = S3Dialect.of(config.preset());
        String configuredEndpoint = config.endpoint() != null ? config.endpoint() : dialect.defaultEndpoint();
        this.endpoint = configuredEndpoint == null ? null : URI.create(configuredEndpoint);
        this.region = Objects.requireNonNullElse(config.string("region"), "us-east-1");
        this.pathStyle = config.bool("pathStyle", true);
        this.access = config.access();
        this.log = context.logger();
        this.stagingParent = context.stagingDirectory();
        // A multipart upload queues every part of a file at once, so parts beyond max-connections wait for a pooled
        // connection. The acquire timeout must cover that wait for the largest files; Netty's 10 second default
        // aborted uploads of files around 1 GB on slower endpoints.
        this.maxConnections = context.settings().integer("max-connections", DEFAULT_MAX_CONNECTIONS);
        this.connectionAcquireTimeout = context.settings().duration("connection-acquire-timeout",
                DEFAULT_CONNECTION_ACQUIRE_TIMEOUT);
        if (maxConnections < 1) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION, "max-connections must be at least 1");
        }
        if (connectionAcquireTimeout.isNegative() || connectionAcquireTimeout.isZero()) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                    "connection-acquire-timeout must be positive");
        }
        this.credentials = S3Credentials.of(material);
    }

    private static String nonEmpty(String value) { return value.isEmpty() ? null : value; }

    private String key(String relative) { return StoragePaths.join(prefix, relative); }

    private String root() { return key(""); }

    private static String safe(String path) {
        StoragePaths.requireSafe(StoragePaths.trimTrailingSlashes(path));
        return path;
    }

    private synchronized S3Client sync() {
        if (sync == null) {
            var builder = S3Client.builder().region(Region.of(region)).forcePathStyle(pathStyle)
                    .credentialsProvider(credentials)
                    .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                    .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED);
            if (endpoint != null) builder.endpointOverride(endpoint);
            sync = builder.build();
        }
        return sync;
    }

    private synchronized S3TransferManager transfers() {
        if (transfers == null) {
            var builder = S3AsyncClient.builder().region(Region.of(region)).forcePathStyle(pathStyle)
                    .credentialsProvider(credentials)
                    .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                    .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                    .httpClientBuilder(NettyNioAsyncHttpClient.builder().maxConcurrency(maxConnections)
                            .maxPendingConnectionAcquires(MAX_PENDING_CONNECTION_ACQUIRES)
                            .connectionAcquisitionTimeout(connectionAcquireTimeout))
                    .multipartEnabled(true)
                    .multipartConfiguration(multipart -> multipart.thresholdInBytes(16L * 1024 * 1024)
                            .minimumPartSizeInBytes(8L * 1024 * 1024).apiCallBufferSizeInBytes(32L * 1024 * 1024));
            if (endpoint != null) builder.endpointOverride(endpoint);
            async = builder.build();
            try {
                transfers = S3TransferManager.builder().s3Client(async).build();
            } catch (RuntimeException failure) {
                async.close();
                async = null;
                throw failure;
            }
        }
        return transfers;
    }

    @Override
    public synchronized void close() {
        try (credentials; var syncToClose = sync; var asyncToClose = async; var transfersToClose = transfers) {
            // Close the transfer manager before its client, and clients before their credential provider.
        } finally {
            sync = null;
            async = null;
            transfers = null;
        }
    }

    @Override
    public StorageLocation location() {
        String service;
        if (endpoint == null) {
            service = region.startsWith("cn-") ? "aws-cn" : region.startsWith("us-gov-") ? "aws-us-gov" : "aws";
        } else {
            String scheme = endpoint.getScheme().toLowerCase(Locale.ROOT);
            int port = endpoint.getPort();
            boolean defaultPort = port == -1 || ("https".equals(scheme) && port == 443) || ("http".equals(scheme) && port == 80);
            service = scheme + "://" + endpoint.getHost().toLowerCase(Locale.ROOT) + (defaultPort ? "" : ":" + port);
        }
        return new StorageLocation("s3:" + service + "/" + bucket, Objects.requireNonNullElse(prefix, ""), false);
    }

    @Override
    public void checkConnectivity() throws IOException {
        S3Errors.call(log, "checkConnectivity", () -> sync().listObjectsV2(request -> request.bucket(bucket)
                .prefix(root()).maxKeys(1)
                .overrideConfiguration(options -> options.apiCallTimeout(METADATA_REQUEST_TIMEOUT))));
    }

    @Override
    public void testAccess() throws IOException {
        S3Errors.call(log, "testAccess", () -> {
            S3Client client = sync();
            String root = root();
            var sample = client.listObjectsV2(request -> request.bucket(bucket).prefix(root).maxKeys(1)
                    .overrideConfiguration(options -> options.apiCallTimeout(METADATA_REQUEST_TIMEOUT))).contents();
            if (access.reads() && !sample.isEmpty() && sample.getFirst().key().startsWith(root)
                    && !dialect.requiresRestore(sample.getFirst().storageClassAsString())) {
                try (var response = client.getObject(request -> request.bucket(bucket).key(sample.getFirst().key())
                        .overrideConfiguration(options -> options.apiCallTimeout(METADATA_REQUEST_TIMEOUT)))) {
                    response.read();
                    response.abort();
                }
            }
            if (access.writes()) {
                String probe = key(StoragePaths.STAGING_PREFIX + UUID.randomUUID());
                client.putObject(request -> request.bucket(bucket).key(probe)
                                .storageClass(dialect.storageClass(StorageTier.HOT))
                                .overrideConfiguration(options -> options.apiCallTimeout(METADATA_REQUEST_TIMEOUT)),
                        RequestBody.fromBytes(new byte[]{42}));
                try (InputStream stream = client.getObject(request -> request.bucket(bucket).key(probe)
                        .overrideConfiguration(options -> options.apiCallTimeout(METADATA_REQUEST_TIMEOUT)))) {
                    if (stream.read() != 42 || stream.read() != -1) {
                        throw new StorageException(StorageException.Reason.OTHER, "S3 probe readback failed");
                    }
                } finally {
                    client.deleteObject(request -> request.bucket(bucket).key(probe)
                            .overrideConfiguration(options -> options.apiCallTimeout(METADATA_REQUEST_TIMEOUT)));
                }
            }
            return null;
        });
    }

    @Override
    public void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
        safe(subPath);
        String children = subPath.isEmpty() || subPath.endsWith("/") ? subPath : subPath + "/";
        String root = root();
        var request = ListObjectsV2Request.builder().bucket(bucket).prefix(root + subPath).build();
        S3Errors.call(log, "visitFiles", () -> {
            for (S3Object item : sync().listObjectsV2Paginator(request).contents()) {
                if (!item.key().startsWith(root) || item.key().length() == root.length()) continue;
                String key = item.key().substring(root.length());
                if (StoragePaths.isStagingKey(key) || !(key.equals(subPath) || key.startsWith(children))) continue;
                EntryType type = key.endsWith("/") && item.size() == 0 ? EntryType.DIRECTORY : EntryType.FILE;
                String storageClass = item.storageClassAsString();
                visitor.accept(new ScannedFileInfo(key, item.size(), item.lastModified(), storageClass,
                        StorageClasses.tier(storageClass), type, null));
            }
            return null;
        });
    }

    @Override
    public void visitFolder(String folder, Consumer<ScannedFileInfo> visitor) throws IOException {
        visitFiles(folder, visitor);
    }

    @Override
    public Optional<ScannedFileInfo> stat(String path) throws IOException {
        safe(path);
        try {
            return S3Errors.call(log, "stat", () -> {
                var head = sync().headObject(request -> request.bucket(bucket).key(key(path))
                        .overrideConfiguration(options -> options.apiCallTimeout(METADATA_REQUEST_TIMEOUT)));
                EntryType type = path.endsWith("/") && head.contentLength() == 0 ? EntryType.DIRECTORY : EntryType.FILE;
                String storageClass = Objects.requireNonNullElse(head.storageClassAsString(), "STANDARD");
                return Optional.of(new ScannedFileInfo(path, head.contentLength(), head.lastModified(), storageClass,
                        StorageClasses.tier(storageClass), type, null));
            });
        } catch (StorageException failure) {
            if (failure.reason() == StorageException.Reason.NOT_FOUND) return Optional.empty();
            throw failure;
        }
    }

    @Override
    public FileAttributes attributes(String path) throws IOException {
        safe(path);
        return S3Errors.call(log, "attributes", () -> {
            var head = sync().headObject(request -> request.bucket(bucket).key(key(path))
                    .overrideConfiguration(options -> options.apiCallTimeout(METADATA_REQUEST_TIMEOUT)));
            return FileAttributes.from(null, null, null, head.metadata());
        });
    }

    @Override
    public Optional<Instant> requestColdRestore(String path) throws IOException {
        safe(path);
        return S3Errors.call(log, "requestColdRestore", () -> {
            S3Client client = sync();
            String objectKey = key(path);
            var head = client.headObject(request -> request.bucket(bucket).key(objectKey)
                    .overrideConfiguration(options -> options.apiCallTimeout(METADATA_REQUEST_TIMEOUT)));
            String storageClass = head.storageClassAsString();
            if (!dialect.requiresRestore(storageClass)) return Optional.empty();
            String restore = head.restore();
            if (restore != null && restore.contains("ongoing-request=\"false\"")) return Optional.empty();
            if (restore == null || !restore.contains("ongoing-request=\"true\"")) {
                if (dialect.restoreTier() == null) {
                    throw new StorageException(StorageException.Reason.UNSUPPORTED,
                            "This store does not restore archived objects through its S3 API; restore it with the "
                                    + "provider's console or API first");
                }
                try {
                    client.restoreObject(request -> request.bucket(bucket).key(objectKey)
                            .overrideConfiguration(options -> options.apiCallTimeout(METADATA_REQUEST_TIMEOUT))
                            .restoreRequest(restoreRequest -> restoreRequest.days(2)
                                    .glacierJobParameters(parameters -> parameters.tier(dialect.restoreTier()))));
                } catch (S3Exception failure) {
                    if (failure.awsErrorDetails() == null
                            || !"RestoreAlreadyInProgress".equals(failure.awsErrorDetails().errorCode())) throw failure;
                }
            }
            return Optional.of(Instant.now().plus(dialect.restoreTime(storageClass)));
        });
    }

    @Override
    public InputStream openRead(String path, long size) throws IOException {
        safe(path);
        if (size <= MEMORY_FILE_LIMIT) {
            return S3Errors.call(log, "openRead", () -> sync().getObject(request -> request.bucket(bucket).key(key(path))));
        }
        var request = GetObjectRequest.builder().bucket(bucket).key(key(path)).build();
        Path directory = createStagingDirectory("koonj-download-");
        Path staging = directory.resolve("object");
        try {
            S3Errors.call(log, "openRead", () -> await(transfers().downloadFile(download -> download.getObjectRequest(request)
                    .destination(staging)).completionFuture()));
            if (Files.size(staging) != size) {
                throw new StorageException(StorageException.Reason.CONFLICT, "Archive object length changed during transfer");
            }
            return new FilterInputStream(Files.newInputStream(staging)) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        removeStaging(staging, directory);
                    }
                }
            };
        } catch (IOException | RuntimeException failure) {
            removeStaging(staging, directory);
            throw failure;
        }
    }

    @Override
    public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
        safe(path);
        var request = PutObjectRequest.builder().bucket(bucket).key(key(path))
                .storageClass(StorageClasses.storageClass(dialect, options)).build();
        if (length <= MEMORY_FILE_LIMIT) {
            byte[] bytes = data.readNBytes((int) length);
            if (bytes.length != length) throw new IOException("Source ended before its cataloged length");
            requireEnd(data);
            S3Errors.call(log, "write", () -> await(transfers().upload(call -> call.putObjectRequest(request)
                    .requestBody(AsyncRequestBody.fromBytesUnsafe(bytes))).completionFuture()));
            return;
        }
        // A file-backed request can replay parts on retries without rereading the original stream.
        Path directory = createStagingDirectory("koonj-upload-");
        Path staging = directory.resolve("object");
        try {
            try (var output = Files.newOutputStream(staging, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                byte[] buffer = new byte[1024 * 1024];
                for (long remaining = length; remaining > 0; ) {
                    int count = data.readNBytes(buffer, 0, (int) Math.min(remaining, buffer.length));
                    if (count == 0) throw new IOException("Source ended before its cataloged length");
                    output.write(buffer, 0, count);
                    remaining -= count;
                }
                requireEnd(data);
            }
            S3Errors.call(log, "write", () -> await(transfers().uploadFile(call -> call.putObjectRequest(request)
                    .source(staging)).completionFuture()));
        } finally {
            removeStaging(staging, directory);
        }
    }

    @Override
    public void delete(String path) throws IOException {
        safe(path);
        S3Errors.call(log, "delete", () -> sync().deleteObject(request -> request.bucket(bucket).key(key(path))));
    }

    private Path createStagingDirectory(String name) throws IOException {
        var owner = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
        try {
            return stagingParent == null ? Files.createTempDirectory(name, owner)
                    : Files.createTempDirectory(stagingParent, name, owner);
        } catch (UnsupportedOperationException failure) {
            throw new IOException("Transfer staging requires a temporary filesystem with POSIX permissions", failure);
        }
    }

    private static <T> T await(CompletableFuture<T> future) {
        return future.join();
    }

    private void removeStaging(Path... paths) {
        for (Path path : paths) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException failure) {
                log.log(System.Logger.Level.WARNING, "Could not remove local transfer staging", failure);
            }
        }
    }

    private static void requireEnd(InputStream stream) throws IOException {
        if (stream.read() != -1) throw new IOException("Source grew during transfer");
    }
}
