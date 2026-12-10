package uk.appsthatmatter.storage.connector.azure;

import com.azure.core.credential.AzureSasCredential;
import com.azure.core.credential.TokenCredential;
import com.azure.identity.ClientSecretCredentialBuilder;
import com.azure.identity.DefaultAzureCredentialBuilder;
import com.azure.storage.blob.BlobServiceClientBuilder;
import com.azure.storage.common.StorageSharedKeyCredential;
import com.azure.storage.file.datalake.DataLakeServiceClientBuilder;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;

/**
 * One of the three credential types the Azure SDK accepts, resolved once when the connector opens. Hosts reopen
 * the connector when a connection's credentials change.
 */
sealed interface AzureCredential {
    record SharedKey(StorageSharedKeyCredential credential) implements AzureCredential {}

    record Sas(AzureSasCredential credential) implements AzureCredential {}

    record Token(TokenCredential credential) implements AzureCredential {}

    static AzureCredential of(CredentialMaterial material) throws StorageException {
        return switch (material) {
            case CredentialMaterial.Secrets secrets -> switch (secrets.kind()) {
                case AzureBlobConnectorProvider.SHARED_KEY -> new SharedKey(new StorageSharedKeyCredential(
                        secrets.require("accountName"), secrets.require("accountKey")));
                case AzureBlobConnectorProvider.SAS -> {
                    String token = secrets.require("sasToken");
                    yield new Sas(new AzureSasCredential(token.startsWith("?") ? token.substring(1) : token));
                }
                case AzureBlobConnectorProvider.CLIENT_SECRET -> new Token(new ClientSecretCredentialBuilder()
                        .tenantId(secrets.require("tenantId")).clientId(secrets.require("clientId"))
                        .clientSecret(secrets.require("clientSecret")).build());
                default -> throw unsupported();
            };
            case CredentialMaterial.Identity identity when AzureBlobConnectorProvider.DEFAULT_CREDENTIAL.equals(identity.mode()) ->
                    new Token(new DefaultAzureCredentialBuilder().build());
            default -> throw unsupported();
        };
    }

    private static StorageException unsupported() {
        return new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                "Azure storage needs an account key, a SAS token, a service principal or the default Azure credential");
    }

    default BlobServiceClientBuilder apply(BlobServiceClientBuilder builder) {
        return switch (this) {
            case SharedKey key -> builder.credential(key.credential());
            case Sas sas -> builder.credential(sas.credential());
            case Token token -> builder.credential(token.credential());
        };
    }

    default DataLakeServiceClientBuilder apply(DataLakeServiceClientBuilder builder) {
        return switch (this) {
            case SharedKey key -> builder.credential(key.credential());
            case Sas sas -> builder.credential(sas.credential());
            case Token token -> builder.credential(token.credential());
        };
    }
}
