package uk.appsthatmatter.storage.connector.api;

import java.time.Duration;
import java.util.Map;

/** A metrics hook. Names are dotted lower case, for example {@code storage.requests}; tags have low cardinality. */
public interface ConnectorMetrics {
    ConnectorMetrics NOOP = new ConnectorMetrics() {
        @Override public void count(String name, long amount, Map<String, String> tags) { }
        @Override public void time(String name, Duration duration, Map<String, String> tags) { }
    };

    void count(String name, long amount, Map<String, String> tags);

    void time(String name, Duration duration, Map<String, String> tags);
}
