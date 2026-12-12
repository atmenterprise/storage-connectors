package uk.appsthatmatter.storage.connector.rest;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** A bearer token fetched on demand and reused until shortly before it expires. */
public abstract class CachedToken implements RestClient.Auth {
    private static final Duration EARLY_REFRESH = Duration.ofMinutes(2);

    /** A token and when it expires; {@code expiresAt} may be {@code null} for tokens without a known expiry. */
    public record Token(String value, Instant expiresAt) {
        @Override
        public String toString() { return "Token[<redacted>, expiresAt=" + expiresAt + "]"; }
    }

    private final Clock clock;
    private Token token;

    protected CachedToken() { this(Clock.systemUTC()); }

    protected CachedToken(Clock clock) { this.clock = clock; }

    /** Fetches a new token. Failures should be {@link uk.appsthatmatter.storage.connector.api.StorageException}s. */
    protected abstract Token fetch() throws IOException;

    public synchronized String current() throws IOException {
        if (token == null || token.expiresAt() != null
                && clock.instant().isAfter(token.expiresAt().minus(EARLY_REFRESH))) {
            token = fetch();
        }
        return token.value();
    }

    @Override
    public void apply(HttpRequest.Builder request) throws IOException {
        request.setHeader("Authorization", "Bearer " + current());
    }

    @Override
    public synchronized void invalidate() { token = null; }

    /** A token the host supplies and rotates, read again for every request. */
    public static RestClient.Auth bearer(TokenSupplier supplier) {
        return request -> request.setHeader("Authorization", "Bearer " + supplier.get());
    }

    @FunctionalInterface
    public interface TokenSupplier {
        String get() throws IOException;
    }
}
