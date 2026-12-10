package uk.appsthatmatter.storage.connector.api.descriptor;

import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConfigField;
import uk.appsthatmatter.storage.connector.api.config.ConfigSchema;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.fixture.SampleConnector;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnectorDescriptorTest {
    @Test
    void schemaPublishesJsonSchemaWithSecretsWriteOnly() {
        String json = SampleConnector.descriptor().toJson();
        assertThat(json).contains("\"id\":\"s3\"")
                .contains("\"required\":[\"region\"]")
                .contains("\"pattern\":\"^(?:[a-z0-9-]+)$\"")
                .contains("\"secretAccessKey\":{\"type\":\"string\",\"title\":\"Secret access key\",\"maxLength\":2048,\"writeOnly\":true}")
                .contains("\"additionalProperties\":false");
    }

    @Test
    void descriptorRejectsSecretsInOptionsAndInvalidPresetDefaults() {
        var base = SampleConnector.descriptor();
        assertThatThrownBy(() -> new ConnectorDescriptor("s3", "1.0.0", "1.0", "S3", null, base.presets(),
                base.capabilities(), ConfigSchema.of(ConfigField.string("key", "Key").asSecret()),
                base.credentialKinds(), base.identityModes()))
                .hasMessageContaining("credential fields");
        assertThatThrownBy(() -> new ConnectorDescriptor("s3", "1.0.0", "1.0", "S3", null,
                List.of(new Preset("bad", "Bad", null, Map.of("unknown", 1))), base.capabilities(), SampleConnector.OPTIONS,
                base.credentialKinds(), base.identityModes()))
                .hasMessageContaining("invalid defaults");
        assertThatThrownBy(() -> new ConnectorDescriptor("S3", "1.0.0", "1.0", "S3", null, base.presets(),
                base.capabilities(), SampleConnector.OPTIONS, base.credentialKinds(), base.identityModes()))
                .hasMessageContaining("connector id");
        assertThatThrownBy(() -> new ConnectorDescriptor("s3", "1.0", "1.0", "S3", null, base.presets(),
                base.capabilities(), SampleConnector.OPTIONS, base.credentialKinds(), base.identityModes()))
                .hasMessageContaining("semantic versioning");
    }

    @Test
    void descriptorChecksPresetAndCredentials() {
        var descriptor = SampleConnector.descriptor();
        var config = new ConnectionConfig("c1", "minio", "bucket", "https://minio.example", Map.of(), AccessRole.READ_WRITE);
        assertThat(descriptor.validate(config, CredentialMaterial.identity("aws-default-chain"))).isEmpty();
        assertThat(descriptor.validate(config, CredentialMaterial.none())).containsExactly("This connector requires credentials");
        assertThat(descriptor.validate(config, CredentialMaterial.secrets("sas", Map.of())))
                .containsExactly("Credential kind 'sas' is not supported");
        assertThat(descriptor.validate(new ConnectionConfig(null, "gcs", "b", null, Map.of(), AccessRole.READ), null))
                .containsExactly("Unknown preset 'gcs'");
    }
}
