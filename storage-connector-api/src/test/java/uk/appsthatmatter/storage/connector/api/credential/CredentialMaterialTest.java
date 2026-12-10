package uk.appsthatmatter.storage.connector.api.credential;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CredentialMaterialTest {
    @Test
    void secretsAreRedactedAndRequired() {
        var secrets = (CredentialMaterial.Secrets) CredentialMaterial.secrets("access-keys", Map.of("accessKeyId", "AKIA"));
        assertThat(secrets.toString()).doesNotContain("AKIA");
        assertThat(secrets.require("accessKeyId")).isEqualTo("AKIA");
        assertThatThrownBy(() -> secrets.require("secretAccessKey")).isInstanceOf(CredentialUnavailableException.class);
    }
}
