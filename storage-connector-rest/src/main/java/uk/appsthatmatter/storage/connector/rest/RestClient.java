package uk.appsthatmatter.storage.connector.rest;

import com.fasterxml.jackson.databind.JsonNode;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.credential.CredentialUnavailableException;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * An HTTP client for one REST service. It authenticates each attempt, refreshes credentials once after a 401,
 * honours {@code Retry-After} on throttling (429, 503), retries other transient failures with exponential backoff,
 * and translates failures into {@link StorageException}s whose messages are safe to show. Redirects are never
 * followed automatically, so credentials are never sent to a host the caller did not choose.
 *
 * <p>Settings: {@code max-retries} (default 6), {@code connect-timeout} (default 30s) and {@code request-timeout}
 * (default 10m, per attempt).
 */
public final class RestClient {
    /** Adds credentials to a request. */
    public interface Auth {
        void apply(HttpRequest.Builder request) throws IOException;

        /** Forgets cached credentials after the service rejected them, so the next {@link #apply} fetches new ones. */
        default void invalidate() { }
    }

    public static final Auth NO_AUTH = request -> { };

    /** Builds a fresh request for each attempt, so bodies and credentials can be replayed. */
    @FunctionalInterface
    public interface RequestFactory {
        HttpRequest.Builder create() throws IOException;
    }

    /**
     * How a call may be retried.
     *
     * @param authenticate add credentials with {@link Auth}; off for pre-authenticated URLs such as download links
     * @param idempotent   repeating the request is harmless, so network failures and 5xx responses may be retried.
     *                     Other requests are only retried when the service throttled them before processing.
     */
    public record Call(boolean authenticate, boolean idempotent) {
        public static final Call DEFAULT = new Call(true, true);
        public static final Call NOT_IDEMPOTENT = new Call(true, false);
        public static final Call UNAUTHENTICATED = new Call(false, true);
    }

    private static final Set<Integer> THROTTLED = Set.of(429, 503);
    private static final Set<Integer> TRANSIENT = Set.of(500, 502, 504);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(60);

    private final String service;
    private final HttpClient http;
    private final Auth auth;
    private final System.Logger log;
    private final int maxRetries;
    private final Duration requestTimeout;
    private final Function<JsonNode, String> errorCode;
    private final Predicate<JsonNode> throttledError;

    /**
     * @param service   the service's name in messages, such as {@code Microsoft Graph}
     * @param errorCode extracts a short, non-sensitive error code from an error response body, such as
     *                  {@code itemNotFound}; may return {@code null}
     */
    public RestClient(String service, Auth auth, ConnectorContext context, Function<JsonNode, String> errorCode) {
        this(service, auth, context, errorCode, null);
    }

    /**
     * @param throttledError recognises 403 error bodies that mean throttling, for services such as Google Drive that
     *                       report rate limits that way; {@code null} when 403 always means access denied
     */
    public RestClient(String service, Auth auth, ConnectorContext context, Function<JsonNode, String> errorCode,
                      Predicate<JsonNode> throttledError) {
        this.service = service;
        this.throttledError = throttledError;
        this.auth = auth;
        this.log = context.logger();
        this.errorCode = errorCode;
        var settings = context.settings();
        this.maxRetries = settings.integer("max-retries", 6);
        if (maxRetries < 0) throw new IllegalArgumentException("Connector setting max-retries cannot be negative");
        this.requestTimeout = settings.duration("request-timeout", Duration.ofMinutes(10));
        this.http = HttpClient.newBuilder().connectTimeout(settings.duration("connect-timeout", Duration.ofSeconds(30)))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    public String service() { return service; }

    public System.Logger log() { return log; }

    /**
     * Sends a request and returns any response the caller should see, including 3xx and 4xx; only exhausted
     * retries and network failures throw. Responses that are retried have their bodies discarded.
     */
    public <T> HttpResponse<T> send(String operation, Call call, RequestFactory factory, BodyHandler<T> handler)
            throws IOException {
        boolean refreshed = false;
        for (int attempt = 0; ; attempt++) {
            HttpResponse<T> response;
            try {
                var builder = factory.create().timeout(requestTimeout);
                if (call.authenticate()) auth.apply(builder);
                response = http.send(builder.build(), handler);
            } catch (StorageException failure) {
                throw failure;
            } catch (CredentialUnavailableException failure) {
                throw new StorageException(Reason.CREDENTIALS, failure.getMessage(), failure);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException(service + " request was interrupted");
            } catch (IOException failure) {
                if (call.idempotent() && attempt < maxRetries) {
                    log.log(System.Logger.Level.DEBUG, "{0} {1} failed, retrying: {2}", service, operation,
                            describe(failure));
                    pause(backoff(attempt));
                    continue;
                }
                log.log(System.Logger.Level.WARNING, "Could not communicate with {0} operation={1} cause={2}",
                        service, operation, describe(failure));
                throw new StorageException(Reason.COMMUNICATION, "Could not communicate with " + service, failure);
            }
            int status = response.statusCode();
            if (status == 401 && call.authenticate() && !refreshed) {
                discard(response);
                auth.invalidate();
                refreshed = true;
                continue;
            }
            if (status == 403 && throttledError != null) {
                byte[] body = body(response);
                boolean throttled;
                try {
                    throttled = throttledError.test(Json.parse(body, service));
                } catch (StorageException notJson) {
                    throttled = false;
                }
                // The body has been read, so the response cannot be handed back; its failure is the same either way.
                if (!throttled || attempt >= maxRetries) throw failure(status, body);
                Duration wait = retryAfter(response).orElse(backoff(attempt));
                log.log(System.Logger.Level.DEBUG, "{0} {1} was rate limited, retrying in {2}", service, operation, wait);
                pause(wait);
                continue;
            }
            boolean retry = THROTTLED.contains(status) && (call.idempotent() || status == 429)
                    || TRANSIENT.contains(status) && call.idempotent();
            if (retry && attempt < maxRetries) {
                Duration wait = retryAfter(response).orElse(backoff(attempt));
                log.log(System.Logger.Level.DEBUG, "{0} {1} returned HTTP {2}, retrying in {3}", service, operation,
                        status, wait);
                discard(response);
                pause(wait);
                continue;
            }
            return response;
        }
    }

    public <T> HttpResponse<T> send(String operation, RequestFactory factory, BodyHandler<T> handler) throws IOException {
        return send(operation, Call.DEFAULT, factory, handler);
    }

    /** Sends a request and returns its body as JSON, failing unless the status is 2xx. */
    public JsonNode json(String operation, Call call, RequestFactory factory) throws IOException {
        var response = send(operation, call, factory, HttpResponse.BodyHandlers.ofByteArray());
        requireSuccess(response);
        return Json.parse(response.body(), service);
    }

    public JsonNode json(String operation, RequestFactory factory) throws IOException {
        return json(operation, Call.DEFAULT, factory);
    }

    /** Throws the translated failure unless {@code response} has a 2xx status. Closes streamed bodies on failure. */
    public void requireSuccess(HttpResponse<?> response) throws StorageException {
        int status = response.statusCode();
        if (status >= 200 && status < 300) return;
        throw failure(response);
    }

    /** The {@link StorageException} for an unsuccessful response. Closes a streamed body. */
    public StorageException failure(HttpResponse<?> response) {
        return failure(response.statusCode(), body(response));
    }

    private static byte[] body(HttpResponse<?> response) {
        return switch (response.body()) {
            case byte[] bytes -> bytes;
            case InputStream stream -> {
                try (stream) {
                    yield stream.readNBytes(64 * 1024);
                } catch (IOException ignored) {
                    yield new byte[0];
                }
            }
            case null, default -> new byte[0];
        };
    }

    public StorageException failure(int status, byte[] body) {
        String code = null;
        if (body != null && body.length > 0) {
            try {
                code = errorCode.apply(Json.parse(body, service));
            } catch (IOException | RuntimeException notJson) {
                // Some failures, such as those from proxies, are not JSON.
            }
        }
        String detail = code == null || !code.matches("[A-Za-z0-9_.:-]{1,80}") ? "" : " (" + code + ")";
        return new StorageException(reason(status), service + " request failed with HTTP " + status + detail,
                status, null);
    }

    public static Reason reason(int status) {
        return switch (status) {
            case 404, 410 -> Reason.NOT_FOUND;
            case 401 -> Reason.CREDENTIALS;
            case 403 -> Reason.ACCESS_DENIED;
            case 409, 412, 423 -> Reason.CONFLICT;
            default -> Reason.OTHER;
        };
    }

    /** The redirect target of a 3xx response, resolved against the request URI. */
    public URI location(HttpResponse<?> response) throws StorageException {
        var header = response.headers().firstValue("Location");
        if (header.isEmpty()) {
            throw new StorageException(Reason.OTHER, service + " sent a redirect without a location");
        }
        try {
            return response.uri().resolve(header.get());
        } catch (IllegalArgumentException invalid) {
            throw new StorageException(Reason.OTHER, service + " sent an invalid redirect");
        }
    }

    public static void discard(HttpResponse<?> response) {
        if (response.body() instanceof InputStream stream) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // Nothing to do.
            }
        }
    }

    private static java.util.Optional<Duration> retryAfter(HttpResponse<?> response) {
        return response.headers().firstValue("Retry-After").map(value -> {
            try {
                return Duration.ofSeconds(Math.max(0, Long.parseLong(value.strip())));
            } catch (NumberFormatException notSeconds) {
                try {
                    var when = ZonedDateTime.parse(value.strip(), DateTimeFormatter.RFC_1123_DATE_TIME);
                    var wait = Duration.between(ZonedDateTime.now(when.getZone()), when);
                    return wait.isNegative() ? Duration.ZERO : wait;
                } catch (DateTimeParseException unknown) {
                    return null;
                }
            }
        }).map(wait -> wait.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : wait);
    }

    private static Duration backoff(int attempt) {
        long base = Math.min(MAX_BACKOFF.toMillis(), 500L << Math.min(attempt, 7));
        return Duration.ofMillis(base / 2 + ThreadLocalRandom.current().nextLong(base / 2 + 1));
    }

    private void pause(Duration wait) throws InterruptedIOException {
        try {
            Thread.sleep(wait);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException(service + " request was interrupted");
        }
    }

    /** A one-line description of a failure chain for logs. Messages may name hosts but never carry credentials. */
    public static String describe(Throwable failure) {
        var chain = new StringBuilder();
        for (Throwable cause = failure; cause != null && chain.length() < 1024; cause = cause.getCause()) {
            if (!chain.isEmpty()) chain.append(" <- ");
            chain.append(cause.getClass().getSimpleName());
            if (cause.getMessage() != null) chain.append(": ").append(cause.getMessage().lines().findFirst().orElse(""));
            if (cause.getCause() == cause) break;
        }
        return chain.toString().toLowerCase(Locale.ROOT).contains("bearer") ? failure.getClass().getSimpleName()
                : chain.toString();
    }
}
