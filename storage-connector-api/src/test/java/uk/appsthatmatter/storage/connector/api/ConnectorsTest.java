package uk.appsthatmatter.storage.connector.api;

import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.fixture.SampleConnector;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ConnectorsTest {
    @Test
    void presetDefaultsApplyBeforeUserOptions() {
        var merged = Connectors.withPresetDefaults(SampleConnector.descriptor(),
                new ConnectionConfig(null, "minio", "bucket", null, Map.of("region", "eu-west-2"), AccessRole.READ));
        assertThat(merged.options()).containsEntry("region", "eu-west-2").containsEntry("pathStyle", true);
        var defaults = Connectors.withPresetDefaults(SampleConnector.descriptor(), ConnectionConfig.of("bucket", AccessRole.READ));
        assertThat(defaults.preset()).isEqualTo("aws");
        assertThat(defaults.options()).containsEntry("pathStyle", false);
    }
}
