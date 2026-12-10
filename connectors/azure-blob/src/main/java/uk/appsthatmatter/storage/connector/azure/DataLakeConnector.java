package uk.appsthatmatter.storage.connector.azure;

import com.azure.storage.blob.models.AccessTier;
import com.azure.storage.file.datalake.DataLakeFileClient;
import com.azure.storage.file.datalake.DataLakeFileSystemClient;
import com.azure.storage.file.datalake.DataLakeServiceClientBuilder;
import com.azure.storage.file.datalake.models.PathHttpHeaders;
import com.azure.storage.file.datalake.options.FileParallelUploadOptions;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.util.StagedData;
import uk.appsthatmatter.storage.connector.api.util.StoragePaths;

import java.io.IOException;
import java.util.UUID;

/**
 * ADLS Gen2: a container on an account with a hierarchical namespace. Reads, listings and tiers use the Blob
 * endpoint, which serves the same data. Writes go through the DFS endpoint into a staging file, which is then
 * renamed over the target in one atomic operation, so readers never see a partial file and directories are real.
 */
final class DataLakeConnector extends BlobConnector {
    private final DataLakeFileSystemClient files;

    DataLakeConnector(ConnectionConfig config, AzureEndpoints endpoints, AzureCredential credential,
                      ConnectorContext context) throws IOException {
        super(config, endpoints, credential, context);
        this.files = credential.apply(new DataLakeServiceClientBuilder().endpoint(endpoints.dfs()).httpClient(httpClient))
                .buildClient().getFileSystemClient(container);
    }

    @Override
    protected void probeWrite() {
        DataLakeFileClient probe = files.getFileClient(key(StoragePaths.STAGING_PREFIX + UUID.randomUUID()));
        probe.create();
        probe.delete();
    }

    @Override
    protected void upload(String key, StagedData staged, byte[] md5, AccessTier tier) throws IOException {
        DataLakeFileClient staging = files.getFileClient(key(StoragePaths.STAGING_PREFIX + UUID.randomUUID()));
        var headers = new PathHttpHeaders().setContentMd5(md5);
        AzureErrors.call(log, "write", () -> {
            try {
                if (staged.inMemory()) {
                    staging.uploadWithResponse(new FileParallelUploadOptions(
                            com.azure.core.util.BinaryData.fromBytes(staged.bytes())).setHeaders(headers)
                            .setParallelTransferOptions(dataLakeTransfer()), null, null);
                } else {
                    staging.uploadFromFile(staged.file().toString(), dataLakeTransfer(), headers, null, null, null);
                }
                int slash = key.lastIndexOf('/');
                // Renames need the destination's parent directory; creating a path creates its missing parents.
                if (slash > 0) files.getDirectoryClient(key.substring(0, slash)).createIfNotExists();
                // Rename replaces an existing file at the destination atomically.
                var renamed = staging.renameWithResponse(null, key, null, null, null, null).getValue();
                blobs.getBlobClient(renamed.getFilePath()).setAccessTier(tier);
                return null;
            } catch (RuntimeException failure) {
                try {
                    staging.deleteIfExists();
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        });
    }

    private com.azure.storage.common.ParallelTransferOptions dataLakeTransfer() {
        return new com.azure.storage.common.ParallelTransferOptions().setBlockSizeLong(transfer.getBlockSizeLong())
                .setMaxConcurrency(transfer.getMaxConcurrency())
                .setMaxSingleUploadSizeLong(transfer.getMaxSingleUploadSizeLong());
    }
}
