package uk.appsthatmatter.storage.connector.s3;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.SdkClientException;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorSettings;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Regression for archives of files around 1 GB failing with "Could not communicate with the S3 endpoint".
 * A multipart upload queues every part at once, so parts beyond the connection pool wait for a connection.
 * Netty's 10 second acquire timeout expired on slower endpoints and the whole upload was aborted.
 * The test scales the scenario down: one pooled connection, slow part uploads and a 32 MiB file (4 parts).
 */
class S3MultipartUploadTest {
    private static final int PART_DELAY_MILLIS = 300;
    private static final byte[] BODY = new byte[32 * 1024 * 1024];

    private final AtomicInteger uploadedParts = new AtomicInteger();
    private final AtomicInteger completedUploads = new AtomicInteger();
    private final AtomicInteger abortedUploads = new AtomicInteger();
    private HttpServer server;
    private ExecutorService handlers;

    @BeforeEach
    void startFakeS3() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        handlers = Executors.newFixedThreadPool(8);
        server.setExecutor(handlers);
        server.createContext("/archive", this::handle);
        server.start();
    }

    @AfterEach
    void stopFakeS3() {
        server.stop(0);
        handlers.shutdownNow();
    }

    private Connector connector(Map<String, String> settings) throws IOException {
        var config = new ConnectionConfig("test", "custom", "archive",
                "http://127.0.0.1:" + server.getAddress().getPort(), Map.of("prefix", "project-root"),
                AccessRole.READ_WRITE);
        var credentials = CredentialMaterial.secrets(S3ConnectorProvider.ACCESS_KEYS,
                Map.of("accessKeyId", "fixture-access", "secretAccessKey", "fixture-secret"));
        return Connectors.open(new S3ConnectorProvider(), config, credentials,
                ConnectorContext.standalone("s3", ConnectorSettings.of(settings)));
    }

    @Test
    void queuedPartsWaitForAPooledConnectionInsteadOfAbortingTheUpload() throws IOException {
        try (var connector = connector(Map.of("max-connections", "1"))) {
            connector.write("large-file", new ByteArrayInputStream(BODY), BODY.length, StorageTier.HOT);
        }
        assertThat(uploadedParts.get()).isEqualTo(4);
        assertThat(completedUploads.get()).isEqualTo(1);
        assertThat(abortedUploads.get()).isZero();
    }

    @Test
    void anAcquireTimeoutShorterThanThePartQueueStillFailsAndIsReportedAsCommunicationFailure() throws IOException {
        // Reproduces the original failure mode: the last parts wait ~900 ms for the only connection.
        try (var connector = connector(Map.of("max-connections", "1", "connection-acquire-timeout", "100ms"))) {
            assertThatThrownBy(() -> connector.write("large-file", new ByteArrayInputStream(BODY), BODY.length,
                    StorageTier.HOT))
                    .isInstanceOfSatisfying(StorageException.class, failure -> {
                        assertThat(failure.reason()).isEqualTo(StorageException.Reason.COMMUNICATION);
                        assertThat(failure).hasMessage(S3Errors.COMMUNICATION_FAILURE);
                    });
        }
        assertThat(completedUploads.get()).isZero();
    }

    @Test
    void connectorRejectsUnusablePoolSettings() {
        assertThatThrownBy(() -> connector(Map.of("max-connections", "0"))).hasMessageContaining("max-connections");
        assertThatThrownBy(() -> connector(Map.of("connection-acquire-timeout", "0s")))
                .hasMessageContaining("connection-acquire-timeout");
    }

    @Test
    void maskedCommunicationFailuresKeepTheirRootCauseForLogs() {
        var failure = SdkClientException.create("Unable to execute HTTP request: Acquire operation took longer",
                new TimeoutException("Acquire operation took longer than 10000 milliseconds.\nsecond line"));
        assertThat(S3Errors.describe(failure))
                .contains("SdkClientException: Unable to execute HTTP request")
                .contains("TimeoutException: Acquire operation took longer than 10000 milliseconds.")
                .doesNotContain("second line");
    }

    private void handle(HttpExchange exchange) throws IOException {
        String query = exchange.getRequestURI().getRawQuery();
        String verb = exchange.getRequestMethod();
        exchange.getRequestBody().transferTo(OutputStream.nullOutputStream());
        exchange.getResponseHeaders().set("Content-Type", "application/xml");
        if (!"/archive/project-root/large-file".equals(exchange.getRequestURI().getPath()) || query == null) {
            respond(exchange, 400, "<Error><Code>InvalidRequest</Code></Error>");
        } else if ("POST".equals(verb) && query.contains("uploads")) {
            respond(exchange, 200, """
                    <InitiateMultipartUploadResult><Bucket>archive</Bucket><Key>project-root/large-file</Key>
                    <UploadId>test-upload</UploadId></InitiateMultipartUploadResult>
                    """);
        } else if ("PUT".equals(verb) && query.contains("partNumber")) {
            try {
                Thread.sleep(PART_DELAY_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            uploadedParts.incrementAndGet();
            exchange.getResponseHeaders().set("ETag", "\"part-etag\"");
            respond(exchange, 200, "");
        } else if ("POST".equals(verb) && query.contains("uploadId")) {
            completedUploads.incrementAndGet();
            respond(exchange, 200, """
                    <CompleteMultipartUploadResult><Bucket>archive</Bucket><Key>project-root/large-file</Key>
                    <ETag>"completed"</ETag></CompleteMultipartUploadResult>
                    """);
        } else if ("DELETE".equals(verb) && query.contains("uploadId")) {
            abortedUploads.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        } else {
            respond(exchange, 400, "<Error><Code>InvalidRequest</Code></Error>");
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
