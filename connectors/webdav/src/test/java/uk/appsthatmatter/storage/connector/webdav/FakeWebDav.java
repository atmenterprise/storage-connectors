package uk.appsthatmatter.storage.connector.webdav;

import com.sun.net.httpserver.HttpExchange;
import uk.appsthatmatter.storage.connector.rest.FakeServer;
import uk.appsthatmatter.storage.connector.rest.UrlPaths;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * An in-memory WebDAV server below {@code /dav files}, following RFC 4918: it refuses {@code Depth: infinity},
 * does not create missing parents, and answers {@code MKCOL} on anything that exists with 405. Every request needs the
 * right password. Fields switch on the differences between real servers, and faults.
 */
final class FakeWebDav implements AutoCloseable {
    static final String USER = "alice";
    static final String BASE = "/dav files";

    record Node(boolean directory, byte[] content, Instant modified) {}

    /** By path below {@link #BASE}; the empty path is the root. */
    final Map<String, Node> nodes = new ConcurrentSkipListMap<>();
    /** {@code METHOD path} of every request, with the raw path. */
    final List<String> requests = new CopyOnWriteArrayList<>();
    /** Fixed answers by method, as a status and an XML body. */
    final Map<String, Map.Entry<Integer, String>> answers = new ConcurrentHashMap<>();
    volatile String password = "s3cret:pass";
    /** Redirect folders without a trailing slash, as Apache does. */
    volatile boolean redirectFolders;
    /** What to put before paths in {@code href}, such as {@code http://host}. */
    volatile String hrefPrefix = "";
    /** Store only this many bytes of an upload; {@code -1} for all. */
    volatile int storeAtMost = -1;
    /** Runs before a MOVE, to simulate other writers. */
    volatile Runnable beforeMove = () -> { };
    private final FakeServer server = new FakeServer(this::handle);

    FakeWebDav() { folder(""); }

    String url() { return server.url() + UrlPaths.encodePath(BASE); }

    void folder(String path) { nodes.put(path, new Node(true, null, Instant.now())); }

    void file(String path, String content) {
        nodes.put(path, new Node(false, content.getBytes(StandardCharsets.UTF_8), Instant.now()));
    }

    @Override
    public void close() { server.close(); }

    private static FakeServer.Status error(int status) { return new FakeServer.Status(status, null); }

    private static String parent(String path) { return path.substring(0, path.lastIndexOf('/')); }

    private void requireParent(String path) {
        Node parent = nodes.get(parent(path));
        if (parent == null || !parent.directory()) throw error(409);
    }

    private List<String> children(String path) {
        var children = new ArrayList<String>();
        for (String key : nodes.keySet()) {
            if (key.startsWith(path + "/") && key.indexOf('/', path.length() + 1) < 0) children.add(key);
        }
        return children;
    }

    private static void sendXml(HttpExchange exchange, int status, String xml) throws IOException {
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        requests.add(method + " " + exchange.getRequestURI().getRawPath());
        String expected = "Basic " + Base64.getEncoder().encodeToString((USER + ":" + password).getBytes(StandardCharsets.UTF_8));
        if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Basic realm=\"private details\"");
            throw error(401);
        }
        var answer = answers.get(method);
        if (answer != null) {
            sendXml(exchange, answer.getKey(), answer.getValue());
            return;
        }
        String full = FakeServer.path(exchange);
        if (!full.equals(BASE) && !full.startsWith(BASE + "/")) throw error(404);
        boolean slash = full.endsWith("/");
        String path = full.substring(BASE.length(), full.length() - (slash ? 1 : 0));
        Node node = nodes.get(path);
        if (redirectFolders && !slash && node != null && node.directory()) {
            // The scheme and port a server behind a TLS proxy would give.
            exchange.getResponseHeaders().set("Location", "http://backend.internal" + exchange.getRequestURI().getRawPath() + "/");
            throw error(301);
        }
        switch (method) {
            case "PROPFIND" -> propfind(exchange, path, node);
            case "GET" -> {
                if (node == null) throw error(404);
                if (node.directory()) throw error(405);
                FakeServer.sendBytes(exchange, 200, node.content());
            }
            case "PUT" -> {
                byte[] body = exchange.getRequestBody().readAllBytes();
                requireParent(path);
                if (node != null && node.directory()) throw error(405);
                if (storeAtMost >= 0) body = Arrays.copyOf(body, Math.min(body.length, storeAtMost));
                nodes.put(path, new Node(false, body, Instant.now()));
                throw error(node == null ? 201 : 204);
            }
            case "MKCOL" -> {
                if (node != null) throw error(405);
                requireParent(path);
                folder(path);
                throw error(201);
            }
            case "MOVE" -> move(exchange, path, node);
            case "DELETE" -> {
                if (node == null) throw error(404);
                nodes.keySet().removeIf(key -> key.equals(path) || key.startsWith(path + "/"));
                throw error(204);
            }
            default -> throw error(501);
        }
    }

    private void move(HttpExchange exchange, String path, Node node) {
        beforeMove.run();
        if (node == null) throw error(404);
        var destination = URI.create(exchange.getRequestHeaders().getFirst("Destination"));
        if (!url().startsWith("http://" + destination.getAuthority() + "/")) throw error(502);
        String target = destination.getPath().substring(BASE.length());
        requireParent(target);
        boolean exists = nodes.containsKey(target);
        if (exists && "F".equals(exchange.getRequestHeaders().getFirst("Overwrite"))) throw error(412);
        nodes.keySet().removeIf(key -> key.startsWith(target + "/"));
        nodes.put(target, node);
        nodes.remove(path);
        throw error(exists ? 204 : 201);
    }

    private void propfind(HttpExchange exchange, String path, Node node) throws IOException {
        String depth = exchange.getRequestHeaders().getFirst("Depth");
        if (!"0".equals(depth) && !"1".equals(depth)) throw error(403);
        if (node == null) throw error(404);
        var xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<d:multistatus xmlns:d=\"DAV:\" xmlns:x=\"urn:x\">");
        describe(xml, path, node);
        if (depth.equals("1")) for (String child : children(path)) describe(xml, child, nodes.get(child));
        sendXml(exchange, 207, xml.append("</d:multistatus>").toString());
    }

    private void describe(StringBuilder xml, String path, Node node) {
        String modified = DateTimeFormatter.RFC_1123_DATE_TIME.format(node.modified().atOffset(ZoneOffset.UTC));
        xml.append("<d:response><d:href>").append(hrefPrefix).append(UrlPaths.encodePath(BASE + path))
                .append(node.directory() ? "/" : "").append("</d:href><d:propstat><d:prop><d:resourcetype>")
                .append(node.directory() ? "<d:collection/>" : "").append("</d:resourcetype><d:getlastmodified>").append(modified)
                .append("</d:getlastmodified><d:creationdate>2024-05-06T07:08:09Z</d:creationdate>")
                .append(node.directory() ? "" : "<d:getcontentlength>" + node.content().length + "</d:getcontentlength>")
                .append("<x:getcontentlength>999</x:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>")
                .append(node.directory() ? "<d:propstat><d:prop><d:getcontentlength/></d:prop><d:status>HTTP/1.1 404 Not Found"
                        + "</d:status></d:propstat>" : "").append("</d:response>");
    }
}
