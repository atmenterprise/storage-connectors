package uk.appsthatmatter.storage.connector.api.config;

import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.fixture.SampleConnector;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ConfigSchemaTest {
    @Test
    void schemaReportsEveryProblemWithoutEchoingValues() {
        var problems = SampleConnector.OPTIONS.validate(Map.of("regoin", "x", "region", "EU WEST", "port", 70000,
                "prefix", "../up", "mode", "c", "pathStyle", "yes"));
        assertThat(problems).containsExactlyInAnyOrder(
                "Unknown setting 'regoin'",
                "'Region' has an unsupported format",
                "'Port' must be at most 65535",
                "'Prefix' must be a relative path without traversal segments",
                "'Mode' must be one of a, b",
                "'Path-style access' must be true or false");
        assertThat(SampleConnector.OPTIONS.validate(Map.of())).containsExactly("'Region' is required");
        assertThat(SampleConnector.OPTIONS.validate(Map.of("region", "eu-west-1", "port", 22))).isEmpty();
    }
}
