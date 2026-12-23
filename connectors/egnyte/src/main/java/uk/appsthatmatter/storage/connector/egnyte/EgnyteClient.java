package uk.appsthatmatter.storage.connector.egnyte;

import com.fasterxml.jackson.databind.JsonNode;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.rest.Json;
import uk.appsthatmatter.storage.connector.rest.RestClient;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link RestClient} with Egnyte's throttling. Egnyte limits each token to a few calls per second and a number of
 * calls per day. It reports both as a 429, which {@code RestClient} retries, or as a 403 with an
 * {@code X-Mashery-Error-Code} header and a body that need not be JSON, which is retried here. So is a 409 with
 * {@code Retry-After}, which Egnyte documents as throttling too. A used-up daily quota fails instead, since it can take
 * hours to reset.
 */
final class EgnyteClient {
    private static final String OVER_RATE = "ERR_403_DEVELOPER_OVER_RATE";
    private static final String OVER_QPS = "ERR_403_DEVELOPER_OVER_QPS";
    /** Per-second limits reset within a second, so a longer wait means that the daily quota is used up. */
    private static final Duration MAX_WAIT = Duration.ofSeconds(60);

    private final RestClient client;
    private final int maxRetries;

    EgnyteClient(CredentialMaterial.Secrets secrets, ConnectorContext context) {
        this.client = new RestClient("Egnyte", request -> authorize(request, secrets.require("token")), context,
                EgnyteClient::errorCode);
        this.maxRetries = context.settings().integer("max-retries", 6);
    }

    int maxRetries() { return maxRetries; }

    private static void authorize(HttpRequest.Builder request, String token) throws StorageException {
        // The HTTP client repeats invalid header values in its exceptions, so check the token first.
        if (!token.chars().allMatch(c -> c > ' ' && c < 0x7F)) {
            throw new StorageException(Reason.CREDENTIALS, "The Egnyte access token contains invalid characters");
        }
        request.setHeader("Authorization", "Bearer " + token);
    }

    /** Egnyte documents both {@code {"code": …}} and {@code {"Errors": [{"code": …}]}}. */
    private static String errorCode(JsonNode body) {
        String code = Json.text(body, "code");
        return code != null ? code : Json.text(body.path("Errors").path(0), "code");
    }

    /** Sends a request and returns any response that is not throttled. */
    <T> HttpResponse<T> send(String operation, RestClient.Call call, RestClient.RequestFactory factory,
                             BodyHandler<T> handler) throws IOException {
        for (int attempt = 0; ; attempt++) {
            // RestClient retries a 429 itself; this stops it after the first one that reports a used-up quota.
            var quotaSpent = new AtomicBoolean();
            var response = client.send(operation, call, () -> {
                if (quotaSpent.get()) throw quotaFailure(429);
                return factory.create();
            }, info -> {
                if (info.statusCode() == 429 && isQuotaSpent(info.headers())) quotaSpent.set(true);
                return handler.apply(info);
            });
            int status = response.statusCode();
            boolean throttled = isThrottled(status, response.headers());
            if (status != 429 && !throttled) return response;
            RestClient.discard(response);
            if (isQuotaSpent(response.headers())) throw quotaFailure(status);
            if (!throttled || attempt >= maxRetries) {
                throw new StorageException(Reason.OTHER,
                        "Egnyte is limiting this access token's calls per second; run fewer transfers at once", status, null);
            }
            pause(retryAfter(response.headers()), attempt);
        }
    }

    HttpResponse<byte[]> send(String operation, RestClient.RequestFactory factory) throws IOException {
        return send(operation, RestClient.Call.DEFAULT, factory, HttpResponse.BodyHandlers.ofByteArray());
    }

    void requireSuccess(HttpResponse<?> response) throws StorageException { client.requireSuccess(response); }

    StorageException failure(HttpResponse<?> response) { return client.failure(response); }

    JsonNode json(HttpResponse<byte[]> response) throws StorageException {
        client.requireSuccess(response);
        return Json.parse(response.body(), client.service());
    }

    /** Whether this is throttling that {@code RestClient} does not know about. */
    private static boolean isThrottled(int status, HttpHeaders headers) {
        if (status == 409) return headers.firstValue("Retry-After").isPresent();
        if (status != 403) return false;
        String code = headers.firstValue("X-Mashery-Error-Code").orElse("");
        return code.equals(OVER_QPS) || code.equals(OVER_RATE);
    }

    private static boolean isQuotaSpent(HttpHeaders headers) {
        if (OVER_RATE.equals(headers.firstValue("X-Mashery-Error-Code").orElse(""))) return true;
        long allotted = number(headers, "X-Accesstoken-Quota-Allotted");
        return allotted > 0 && number(headers, "X-Accesstoken-Quota-Current") >= allotted
                || retryAfter(headers).compareTo(MAX_WAIT) > 0;
    }

    private static StorageException quotaFailure(int status) {
        return new StorageException(Reason.OTHER, "This access token has used up its Egnyte API calls for the day. "
                + "Try again after 00:00 UTC, when the quota resets, or ask Egnyte for a higher one", status, null);
    }

    private static long number(HttpHeaders headers, String name) {
        try {
            return headers.firstValue(name).map(value -> Long.parseLong(value.strip())).orElse(-1L);
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    private static Duration retryAfter(HttpHeaders headers) {
        long seconds = number(headers, "Retry-After");
        if (seconds >= 0) return Duration.ofSeconds(seconds);
        try {
            var wait = headers.firstValue("Retry-After").map(value -> Duration.between(ZonedDateTime.now(),
                    ZonedDateTime.parse(value.strip(), DateTimeFormatter.RFC_1123_DATE_TIME))).orElse(Duration.ZERO);
            return wait.isNegative() ? Duration.ZERO : wait;
        } catch (DateTimeParseException invalid) {
            return Duration.ZERO;
        }
    }

    /** Waits {@code atLeast}, plus a growing random time so that parallel transfers do not retry together. */
    static void pause(Duration atLeast, int attempt) throws InterruptedIOException {
        long backoff = 500L << Math.min(attempt, 5);
        try {
            Thread.sleep(atLeast.toMillis() + backoff / 2 + ThreadLocalRandom.current().nextLong(backoff / 2 + 1));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Egnyte request was interrupted");
        }
    }
}
