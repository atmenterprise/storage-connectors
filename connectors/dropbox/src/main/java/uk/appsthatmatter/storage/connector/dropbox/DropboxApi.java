package uk.appsthatmatter.storage.connector.dropbox;

import com.fasterxml.jackson.databind.JsonNode;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.rest.Json;
import uk.appsthatmatter.storage.connector.rest.RestClient;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * Calls to the Dropbox API v2. RPC endpoints take JSON in the body and live on the API host; upload and download
 * endpoints take it in the {@code Dropbox-API-Arg} header and live on the content host. Dropbox answers every
 * endpoint-specific error, "not found" included, with HTTP 409, so calls return a {@link Reply} whose
 * {@link Failure} callers inspect.
 *
 * <p>For teams, each call also names the team member to act as and the namespace that paths are relative to. The
 * account's root namespace is looked up on first use, and again when Dropbox reports that it changed.
 */
final class DropboxApi {
    /** Supplies a fresh request body for each attempt. */
    @FunctionalInterface
    interface Body {
        BodyPublisher create() throws IOException;
    }

    /** The namespaces of the connected account. */
    record Account(String rootNamespace, String homeNamespace) {}

    /** A result, or the 409 failure that the caller may expect. */
    record Reply<T>(T value, Failure failure) {
        T require() throws StorageException {
            if (failure != null) throw failure.exception();
            return value;
        }
    }

    /**
     * An endpoint-specific error.
     *
     * @param code  the error's tags joined with dots, such as {@code path.not_found}
     * @param error the error itself, which carries details such as {@code correct_offset}
     */
    record Failure(int status, String code, JsonNode error) {
        boolean is(String prefix) { return code.equals(prefix) || code.startsWith(prefix + "."); }

        StorageException exception() {
            var tags = List.of(code.split("\\."));
            // An expired upload session is also "not found", but the file is not what is missing.
            if (tags.contains("lookup_failed")) return exception(Reason.OTHER, "Dropbox could not finish the upload");
            for (String tag : tags) {
                switch (tag) {
                    case "not_found", "not_file", "not_folder" -> {
                        return exception(Reason.NOT_FOUND, "File or folder not found");
                    }
                    case "conflict" -> {
                        return exception(Reason.CONFLICT, "Another file or folder is in the way");
                    }
                    case "locked" -> {
                        return exception(Reason.CONFLICT, "The file is locked in Dropbox");
                    }
                    case "malformed_path", "disallowed_name" -> {
                        return exception(Reason.INVALID_CONFIGURATION, "Dropbox does not accept this file name");
                    }
                    case "unsupported_file", "unsupported_content_type", "too_large", "encryption_not_supported" -> {
                        return exception(Reason.UNSUPPORTED, "Dropbox does not support this for the file");
                    }
                    case "insufficient_space", "team_folder_insufficient_space", "member_folder_insufficient_space" -> {
                        return exception(Reason.OTHER, "There is not enough space in Dropbox");
                    }
                    case "upload_traffic_limit_reached" -> {
                        return exception(Reason.OTHER, "The Dropbox account reached its monthly upload limit");
                    }
                    case "too_many_write_operations" -> {
                        return exception(Reason.OTHER, "Dropbox is busy with other changes; try again later");
                    }
                    default -> {
                        if (DENIED.contains(tag)) return exception(Reason.ACCESS_DENIED, "Dropbox denied access");
                    }
                }
            }
            return exception(Reason.OTHER, "Dropbox request failed with HTTP " + status);
        }

        private StorageException exception(Reason reason, String message) {
            return new StorageException(reason, message + (code.isEmpty() ? "" : " (" + code + ")"), status, null);
        }
    }

    private static final Set<String> DENIED = Set.of("no_write_permission", "access_restricted", "restricted_content",
            "team_folder", "operation_suppressed", "no_permission");
    private static final long MAX_BUSY_WAIT_MILLIS = 8000;

    private final URI api;
    private final URI content;
    private final RestClient client;
    private final int maxRetries;
    private final boolean team;
    private final String namespace;
    private volatile Account account;

    DropboxApi(ConnectionConfig config, URI api, URI content, RestClient.Auth auth, ConnectorContext context) {
        this.api = api;
        this.content = content;
        this.team = DropboxConnectorProvider.BUSINESS.equals(config.preset());
        this.namespace = config.string(DropboxConnectorProvider.NAMESPACE);
        String member = config.string(DropboxConnectorProvider.MEMBER);
        String select = config.bool(DropboxConnectorProvider.AS_ADMIN, false) ? "Dropbox-API-Select-Admin"
                : "Dropbox-API-Select-User";
        this.maxRetries = context.settings().integer("max-retries", 6);
        this.client = new RestClient("Dropbox", member == null ? auth : acting(auth, select, member), context,
                DropboxApi::code);
    }

    private static RestClient.Auth acting(RestClient.Auth auth, String header, String member) {
        return new RestClient.Auth() {
            @Override
            public void apply(HttpRequest.Builder request) throws IOException {
                auth.apply(request);
                request.setHeader(header, member);
            }

            @Override
            public void invalidate() { auth.invalidate(); }
        };
    }

    /** {@code path/not_found/..} as {@code path.not_found}. Dropbox appends varying punctuation. */
    static String code(JsonNode body) {
        String summary = Json.text(body, "error_summary");
        if (summary == null) return "";
        String code = Arrays.stream(summary.split("/")).takeWhile(tag -> tag.matches("[a-z0-9_]+"))
                .collect(Collectors.joining("."));
        return code.length() <= 80 ? code : "";
    }

    /** JSON for an HTTP header: 0x7F and everything beyond ASCII as {@code \}{@code uXXXX}. */
    static String headerSafe(JsonNode json) {
        String text = new String(Json.bytes(json), StandardCharsets.UTF_8);
        var out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x7F) out.append(c);
            else out.append(String.format("\\u%04x", (int) c));
        }
        return out.toString();
    }

    // ---- Calls

    Reply<JsonNode> rpc(String operation, String route, JsonNode argument) throws IOException {
        return json(send(operation, () -> HttpRequest.newBuilder(URI.create(api + "/2/" + route))
                .header("Content-Type", "application/json").POST(Json.body(argument)), true, BodyHandlers.ofByteArray()));
    }

    Reply<JsonNode> upload(String operation, String route, JsonNode argument, Body body) throws IOException {
        String header = headerSafe(argument);
        return json(send(operation, () -> HttpRequest.newBuilder(URI.create(content + "/2/" + route))
                .header("Content-Type", "application/octet-stream").header("Dropbox-API-Arg", header)
                .POST(body.create()), true, BodyHandlers.ofByteArray()));
    }

    /** The content of a file. The entry's metadata comes with it, so links are refused without another call. */
    Reply<InputStream> download(String operation, JsonNode argument) throws IOException {
        String header = headerSafe(argument);
        var metadata = new AtomicReference<>("");
        Reply<InputStream> reply = send(operation, () -> HttpRequest.newBuilder(URI.create(content + "/2/files/download"))
                .header("Dropbox-API-Arg", header).POST(BodyPublishers.noBody()), true, info -> {
                    metadata.set(info.headers().firstValue("Dropbox-API-Result").orElse(""));
                    return BodySubscribers.ofInputStream();
                });
        if (reply.failure() == null
                && jsonOrEmpty(metadata.get().getBytes(StandardCharsets.UTF_8)).path("symlink_info").has("target")) {
            reply.value().close();
            throw new StorageException(Reason.UNSUPPORTED, "Links cannot be read");
        }
        return reply;
    }

    /** The connected account, or the team member it acts as. */
    Account account() throws IOException {
        Account known = account;
        if (known != null) return known;
        synchronized (this) {
            if (account == null) {
                var reply = json(send("account", () -> HttpRequest.newBuilder(URI.create(api + "/2/users/get_current_account"))
                        .POST(BodyPublishers.noBody()), false, BodyHandlers.ofByteArray()));
                JsonNode root = reply.require().path("root_info");
                String rootId = Json.text(root, "root_namespace_id");
                String homeId = Json.text(root, "home_namespace_id");
                if (rootId == null || homeId == null) {
                    throw new StorageException(Reason.OTHER, "Dropbox did not return the account's namespaces");
                }
                account = new Account(rootId, homeId);
            }
            return account;
        }
    }

    /** The namespace that paths are relative to. Namespace IDs are unique across Dropbox. */
    String namespace() throws IOException {
        if (namespace != null) return namespace;
        return team ? account().rootNamespace() : account().homeNamespace();
    }

    /** Dropbox uses the account's home when there is no header, which is what a personal connection wants. */
    private String pathRoot(Account rootedAt) {
        if (rootedAt != null) {
            return headerSafe(Json.object().put(".tag", "root").put("root", rootedAt.rootNamespace()));
        }
        return namespace == null ? null
                : headerSafe(Json.object().put(".tag", "namespace_id").put("namespace_id", namespace));
    }

    private <T> Reply<T> send(String operation, RestClient.RequestFactory factory, boolean rooted, BodyHandler<T> handler)
            throws IOException {
        boolean lookedUpAgain = false;
        for (int busy = 0; ; ) {
            Account rootedAt = rooted && team && namespace == null ? account() : null;
            String root = rooted ? pathRoot(rootedAt) : null;
            HttpResponse<T> response = client.send(operation, () -> {
                var request = factory.create();
                return root == null ? request : request.setHeader("Dropbox-API-Path-Root", root);
            }, handler);
            int status = response.statusCode();
            if (status >= 200 && status < 300) return new Reply<>(response.body(), null);

            byte[] bytes = errorBody(response);
            JsonNode body = jsonOrEmpty(bytes);
            var failure = new Failure(status, code(body), body.path("error"));
            if (status == 422 && failure.is("invalid_root") && rootedAt != null && !lookedUpAgain) {
                // The user joined, left or changed teams, which gives the account another root.
                client.log().log(System.Logger.Level.INFO, "The Dropbox account has a new root namespace");
                forget(rootedAt);
                lookedUpAgain = true;
                continue;
            }
            if (status == 409 && failure.code().endsWith("too_many_write_operations") && busy < maxRetries) {
                pause(Math.min(MAX_BUSY_WAIT_MILLIS, 250L << Math.min(busy, 5)));
                busy++;
                continue;
            }
            if (status == 409) return new Reply<>(null, failure);
            throw translate(failure, bytes);
        }
    }

    private synchronized void forget(Account stale) {
        // Another thread may already have looked up the new root.
        if (account == stale) account = null;
    }

    private StorageException translate(Failure failure, byte[] body) {
        if (failure.status() == 422) {
            return new StorageException(Reason.ACCESS_DENIED,
                    "The Dropbox account has no access to this namespace", failure.status(), null);
        }
        if (failure.is("missing_scope")) {
            String scope = Json.text(failure.error(), "required_scope");
            boolean safe = scope != null && scope.matches("[a-z_.]{1,64}");
            return new StorageException(Reason.ACCESS_DENIED, "The Dropbox app lacks a permission"
                    + (safe ? ": " + scope : "") + ". Add it, then connect the account again", failure.status(), null);
        }
        return client.failure(failure.status(), body);
    }

    private static byte[] errorBody(HttpResponse<?> response) {
        return switch (response.body()) {
            case byte[] bytes -> bytes;
            case InputStream stream -> {
                try (stream) {
                    yield stream.readNBytes(64 * 1024);
                } catch (IOException unreadable) {
                    yield new byte[0];
                }
            }
            case null, default -> new byte[0];
        };
    }

    /** Some errors, such as malformed requests, are plain text; those give an empty object. */
    private static JsonNode jsonOrEmpty(byte[] body) {
        try {
            return Json.parse(body, "Dropbox");
        } catch (StorageException notJson) {
            return Json.object();
        }
    }

    private static Reply<JsonNode> json(Reply<byte[]> reply) throws StorageException {
        return new Reply<>(reply.failure() == null ? Json.parse(reply.value(), "Dropbox") : null, reply.failure());
    }

    private static void pause(long millis) throws InterruptedIOException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Dropbox request was interrupted");
        }
    }
}
