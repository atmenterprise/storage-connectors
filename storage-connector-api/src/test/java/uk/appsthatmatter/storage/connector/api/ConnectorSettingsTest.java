package uk.appsthatmatter.storage.connector.api;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnectorSettingsTest {
    @Test
    void settingsParseDurationsAndNumbers() {
        var settings = ConnectorSettings.of(Map.of("timeout", "10m", "iso", "PT5S", "count", "8", "bad", "ten"));
        assertThat(settings.duration("timeout", Duration.ZERO)).isEqualTo(Duration.ofMinutes(10));
        assertThat(settings.duration("iso", Duration.ZERO)).isEqualTo(Duration.ofSeconds(5));
        assertThat(settings.duration("missing", Duration.ofSeconds(1))).isEqualTo(Duration.ofSeconds(1));
        assertThat(settings.integer("count", 1)).isEqualTo(8);
        assertThatThrownBy(() -> settings.integer("bad", 1)).hasMessageContaining("whole number");
    }
}
