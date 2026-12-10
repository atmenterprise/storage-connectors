package uk.appsthatmatter.storage.connector.s3;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkException;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.credential.CredentialUnavailableException;

/** Adapts {@link CredentialMaterial} to the SDK. Secrets are read from the host on every resolution. */
final class S3Credentials {
    private S3Credentials() {}

    interface Provider extends AwsCredentialsProvider, AutoCloseable {
        @Override
        void close();
    }

    static Provider of(CredentialMaterial material) throws StorageException {
        return switch (material) {
            case CredentialMaterial.Secrets secrets when S3ConnectorProvider.ACCESS_KEYS.equals(secrets.kind()) ->
                    new Provider() {
                        @Override
                        public AwsCredentials resolveCredentials() {
                            var values = secrets.current();
                            String token = values.get("sessionToken");
                            return token == null || token.isEmpty()
                                    ? AwsBasicCredentials.create(secrets.require("accessKeyId"), secrets.require("secretAccessKey"))
                                    : AwsSessionCredentials.create(secrets.require("accessKeyId"),
                                    secrets.require("secretAccessKey"), token);
                        }

                        @Override
                        public void close() { }

                        @Override
                        public String toString() { return "S3 access keys"; }
                    };
            case CredentialMaterial.Identity identity when S3ConnectorProvider.DEFAULT_CHAIN.equals(identity.mode()) ->
                    new WorkloadIdentity();
            default -> throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                    "S3 storage needs access keys or the AWS default credential chain");
        };
    }

    /** The AWS default chain, limited to temporary credentials such as instance, task or pod roles. */
    private static final class WorkloadIdentity implements Provider {
        private final DefaultCredentialsProvider chain = DefaultCredentialsProvider.builder().build();

        @Override
        public AwsCredentials resolveCredentials() {
            AwsCredentials credentials;
            try {
                credentials = chain.resolveCredentials();
            } catch (SdkException failure) {
                throw new CredentialUnavailableException("AWS workload identity did not provide credentials");
            }
            if (!(credentials instanceof AwsSessionCredentials)) {
                throw new CredentialUnavailableException("AWS workload identity requires temporary session credentials");
            }
            return credentials;
        }

        @Override
        public void close() {
            chain.close();
        }
    }
}
