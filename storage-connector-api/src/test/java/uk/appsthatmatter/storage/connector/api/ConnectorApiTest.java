package uk.appsthatmatter.storage.connector.api;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ConnectorApiTest {
    @Test
    void apiVersionCompatibilityFollowsSemver() {
        assertThat(ConnectorApi.supports(1, 2, "1.0")).isTrue();
        assertThat(ConnectorApi.supports("1.0")).as("1.2 hosts run 1.0 connectors").isTrue();
        assertThat(ConnectorApi.supports("1.1")).as("1.2 hosts run 1.1 connectors").isTrue();
        assertThat(ConnectorApi.supports(1, 2, "1.2")).isTrue();
        assertThat(ConnectorApi.supports(1, 2, "1.3")).isFalse();
        assertThat(ConnectorApi.supports(1, 2, "2.0")).isFalse();
        assertThat(ConnectorApi.supports(1, 2, "1")).isFalse();
        assertThat(ConnectorApi.supports(ConnectorApi.VERSION)).isTrue();
    }
}
