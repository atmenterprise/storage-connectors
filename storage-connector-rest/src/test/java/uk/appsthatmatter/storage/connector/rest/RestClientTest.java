package uk.appsthatmatter.storage.connector.rest;

import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorSettings;
import uk.appsthatmatter.storage.connector.api.StorageException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RestClientTest {
    private final ConnectorContext context = ConnectorContext.standalone("test",
            ConnectorSettings.of(Map.of("max-retries", "3")));

    @Test
    void retriesThrottledRequestsHonouringRetryAfter() throws IOException {
        var calls = new AtomicInteger();
        try (var server = new FakeServer(exchange -> {
            if (calls.incrementAndGet() < 3) {
                exchange.getResponseHeaders().set("Retry-After", "0");
                FakeServer.send(exchange, 429);
            } else {
                FakeServer.sendJson(exchange, 200, Json.object().put("ok", true));
            }
        })) {
            var client = new RestClient("Test", RestClient.NO_AUTH, context, body -> null);
            var json = client.json("get", () -> HttpRequest.newBuilder(URI.create(server.url() + "/x")));
            assertThat(json.get("ok").asBoolean()).isTrue();
            assertThat(calls).hasValue(3);
        }
    }

    @Test
    void doesNotRetryServerErrorsOfRequestsThatAreNotIdempotent() throws IOException {
        var calls = new AtomicInteger();
        try (var server = new FakeServer(exchange -> {
            calls.incrementAndGet();
            FakeServer.send(exchange, 502);
        })) {
            var client = new RestClient("Test", RestClient.NO_AUTH, context, body -> null);
            var response = client.send("post", RestClient.Call.NOT_IDEMPOTENT,
                    () -> HttpRequest.newBuilder(URI.create(server.url() + "/x")).POST(HttpRequest.BodyPublishers.noBody()),
                    HttpResponse.BodyHandlers.discarding());
            assertThat(response.statusCode()).isEqualTo(502);
            assertThat(calls).hasValue(1);
        }
    }

    @Test
    void refreshesCredentialsOnceAfterA401() throws IOException {
        var invalidated = new AtomicInteger();
        var auth = new RestClient.Auth() {
            @Override public void apply(HttpRequest.Builder request) {
                request.setHeader("Authorization", "Bearer token-" + invalidated.get());
            }
            @Override public void invalidate() { invalidated.incrementAndGet(); }
        };
        try (var server = new FakeServer(exchange -> {
            boolean fresh = "Bearer token-1".equals(exchange.getRequestHeaders().getFirst("Authorization"));
            FakeServer.send(exchange, fresh ? 204 : 401);
        })) {
            var client = new RestClient("Test", auth, context, body -> null);
            var response = client.send("get", () -> HttpRequest.newBuilder(URI.create(server.url() + "/x")),
                    HttpResponse.BodyHandlers.discarding());
            assertThat(response.statusCode()).isEqualTo(204);
            assertThat(invalidated).hasValue(1);
        }
    }

    @Test
    void translatesErrorsWithOnlyASafeCode() throws IOException {
        try (var server = new FakeServer(exchange -> FakeServer.sendJson(exchange, 403, Json.object()
                .set("error", Json.object().put("code", "accessDenied").put("message", "user x@y.com has no access"))))) {
            var client = new RestClient("Test", RestClient.NO_AUTH, context, body -> Json.text(body.get("error"), "code"));
            assertThatThrownBy(() -> client.json("get", () -> HttpRequest.newBuilder(URI.create(server.url() + "/x"))))
                    .isInstanceOfSatisfying(StorageException.class, failure -> {
                        assertThat(failure.reason()).isEqualTo(StorageException.Reason.ACCESS_DENIED);
                        assertThat(failure.providerStatus()).isEqualTo(403);
                        assertThat(failure).hasMessage("Test request failed with HTTP 403 (accessDenied)");
                    });
        }
    }

    @Test
    void reportsUnreachableServicesAsCommunicationFailures() {
        var client = new RestClient("Test", RestClient.NO_AUTH, ConnectorContext.standalone("test",
                ConnectorSettings.of(Map.of("max-retries", "0"))), body -> null);
        assertThatThrownBy(() -> client.json("get", () -> HttpRequest.newBuilder(URI.create("http://127.0.0.1:1/x"))))
                .isInstanceOfSatisfying(StorageException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(StorageException.Reason.COMMUNICATION));
    }

    @Test
    void encodesPathsAndQueryValues() {
        assertThat(UrlPaths.encodePath("a b/c#d/ü%")).isEqualTo("a%20b/c%23d/%C3%BC%25");
        assertThat(UrlPaths.encode("a/b&c=d+e")).isEqualTo("a%2Fb%26c%3Dd%2Be");
    }

    @Test
    void validatesServiceUrls() {
        assertThat(HttpUrls.problem("https://example.com/base", false, "the URL")).isNull();
        assertThat(HttpUrls.problem("http://example.com", false, "the URL")).contains("https");
        assertThat(HttpUrls.problem("http://example.com", true, "the URL")).isNull();
        assertThat(HttpUrls.problem("https://user:pw@example.com", false, "the URL")).isNotNull();
        assertThat(HttpUrls.problem("https://example.com?sig=x", false, "the URL")).isNotNull();
    }

    @Test
    void recognisesStagingPaths() {
        assertThat(RemotePaths.isStaging(".koonj-transfer")).isTrue();
        assertThat(RemotePaths.isStaging(".koonj-transfer/abc")).isTrue();
        assertThat(RemotePaths.isStaging(".koonj-transferx")).isFalse();
        assertThat(RemotePaths.parent("a/b/c")).isEqualTo("a/b");
        assertThat(RemotePaths.parent("c")).isEmpty();
        assertThat(RemotePaths.name("a/b/c")).isEqualTo("c");
    }
}
