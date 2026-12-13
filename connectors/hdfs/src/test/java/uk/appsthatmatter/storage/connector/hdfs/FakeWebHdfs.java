package uk.appsthatmatter.storage.connector.hdfs;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import uk.appsthatmatter.storage.connector.rest.FakeServer;
import uk.appsthatmatter.storage.connector.rest.Json;
import uk.appsthatmatter.storage.connector.rest.UrlPaths;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * An in-memory HDFS behind WebHDFS: a NameNode that redirects OPEN and CREATE to a separate DataNode server, as
 * real clusters do. Simple authentication is required ({@code user.name=hdfs}); the DataNode refuses requests that
 * carry an Authorization header, so tests catch credentials leaking to DataNodes. {@link #httpFsLike} switches off
 * {@code LISTSTATUS_BATCH} and rename options, as HttpFS and older servers lack them.
 */
final class FakeWebHdfs implements AutoCloseable {
    static final String USER = "hdfs";
    private static final int BATCH = 2;

    private record Node(boolean directory, byte[] content, Instant modified, Instant accessed) {}

    final Map<String, Node> nodes = new ConcurrentSkipListMap<>();
    private final AtomicLong ids = new AtomicLong();
    volatile boolean httpFsLike;
    /** Whether the cluster records access times; NameNodes report 0 otherwise. */
    volatile boolean accessTimes = true;
    private final FakeServer nameNode;
    private final FakeServer dataNode;

    FakeWebHdfs() {
        nodes.put("/", new Node(true, null, Instant.now(), Instant.now()));
        mkdirs("/data/tck");
        dataNode = new FakeServer(this::dataNode);
        nameNode = new FakeServer(this::nameNode);
    }

    String url() { return nameNode.url(); }

    @Override
    public void close() {
        nameNode.close();
        dataNode.close();
    }

    private static FakeServer.Status error(int status, String exception) {
        var body = Json.object();
        body.putObject("RemoteException").put("exception", exception).put("javaClassName", "org.apache.hadoop." + exception)
                .put("message", "private details");
        return new FakeServer.Status(status, body);
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    private boolean mkdirs(String path) {
        if (path.equals("/")) return true;
        String current = "";
        for (String segment : path.substring(1).split("/")) {
            current += "/" + segment;
            Node node = nodes.get(current);
            if (node != null && !node.directory()) throw error(409, "ParentNotDirectoryException");
            nodes.putIfAbsent(current, new Node(true, null, Instant.now(), Instant.now()));
        }
        return true;
    }

    private ArrayList<String> children(String path) {
        String prefix = path.equals("/") ? "/" : path + "/";
        var children = new ArrayList<String>();
        for (String key : nodes.keySet()) {
            if (key.startsWith(prefix) && key.length() > prefix.length() && key.indexOf('/', prefix.length()) < 0) children.add(key);
        }
        return children;
    }

    private ObjectNode status(String path, Node node, boolean withSuffix) {
        return Json.object().put("pathSuffix", withSuffix ? path.substring(path.lastIndexOf('/') + 1) : "")
                .put("type", node.directory() ? "DIRECTORY" : "FILE").put("length", node.directory() ? 0 : node.content().length)
                .put("owner", "alice").put("group", "staff").put("permission", "644").put("fileId", ids.incrementAndGet())
                .put("modificationTime", node.modified().toEpochMilli())
                .put("accessTime", accessTimes ? node.accessed().toEpochMilli() : 0)
                .put("replication", 3).put("blockSize", 134217728);
    }

    private void nameNode(HttpExchange exchange) throws IOException {
        var query = FakeServer.query(exchange);
        if (!USER.equals(query.get("user.name"))) throw error(401, "SecurityException");
        String raw = FakeServer.path(exchange);
        if (!raw.startsWith("/webhdfs/v1/")) throw error(404, "IllegalArgumentException");
        String path = raw.substring("/webhdfs/v1".length());
        if (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
        Node node = nodes.get(path);
        String op = query.get("op");
        switch (op) {
            case "GETFILESTATUS" -> {
                if (node == null) throw error(404, "FileNotFoundException");
                var body = Json.object();
                body.set("FileStatus", status(path, node, false));
                FakeServer.sendJson(exchange, 200, body);
            }
            case "LISTSTATUS", "LISTSTATUS_BATCH" -> {
                if (op.equals("LISTSTATUS_BATCH") && httpFsLike) throw error(400, "IllegalArgumentException");
                if (node == null) throw error(404, "FileNotFoundException");
                var children = children(path);
                int start = 0;
                if (op.equals("LISTSTATUS_BATCH") && query.containsKey("startAfter")) {
                    String after = (path.equals("/") ? "/" : path + "/") + query.get("startAfter");
                    while (start < children.size() && children.get(start).compareTo(after) <= 0) start++;
                }
                int end = op.equals("LISTSTATUS") ? children.size() : Math.min(children.size(), start + BATCH);
                var statuses = Json.object();
                var array = statuses.putArray("FileStatus");
                for (int i = start; i < end; i++) array.add(status(children.get(i), nodes.get(children.get(i)), true));
                var body = Json.object();
                if (op.equals("LISTSTATUS")) {
                    body.set("FileStatuses", statuses);
                } else {
                    var listing = body.putObject("DirectoryListing");
                    listing.putObject("partialListing").set("FileStatuses", statuses);
                    listing.put("remainingEntries", children.size() - end);
                }
                FakeServer.sendJson(exchange, 200, body);
            }
            case "OPEN", "CREATE" -> {
                if (op.equals("OPEN") && (node == null || node.directory())) throw error(404, "FileNotFoundException");
                if (op.equals("CREATE") && node != null && (node.directory() || !"true".equals(query.get("overwrite")))) {
                    throw error(403, "FileAlreadyExistsException");
                }
                exchange.getResponseHeaders().set("Location", dataNode.url() + "/webhdfs/v1" + UrlPaths.encodePath(path)
                        + "?op=" + op + "&namenoderpcaddress=nn:8020");
                FakeServer.send(exchange, 307);
            }
            case "MKDIRS" -> FakeServer.sendJson(exchange, 200, Json.object().put("boolean", mkdirs(path)));
            case "RENAME" -> rename(exchange, path, node, query);
            case "DELETE" -> {
                if (node != null && node.directory() && !children(path).isEmpty()) throw error(403, "PathIsNotEmptyDirectoryException");
                FakeServer.sendJson(exchange, 200, Json.object().put("boolean", nodes.remove(path) != null));
            }
            default -> throw error(400, "IllegalArgumentException");
        }
    }

    private void rename(HttpExchange exchange, String path, Node node, Map<String, String> query) throws IOException {
        String destination = query.get("destination");
        boolean overwrite = !httpFsLike && "OVERWRITE".equals(query.get("renameoptions"));
        Node existing = nodes.get(destination);
        boolean possible = node != null && !node.directory() && nodes.containsKey(parent(destination))
                && (existing == null || overwrite && !existing.directory());
        if (possible) {
            nodes.put(destination, node);
            nodes.remove(path);
        }
        if (overwrite) {
            if (!possible) throw error(403, "FileAlreadyExistsException");
            FakeServer.send(exchange, 200);
        } else {
            FakeServer.sendJson(exchange, 200, Json.object().put("boolean", possible));
        }
    }

    private void dataNode(HttpExchange exchange) throws IOException {
        if (exchange.getRequestHeaders().containsKey("Authorization")) throw error(400, "IllegalArgumentException");
        String path = FakeServer.path(exchange).substring("/webhdfs/v1".length());
        var query = FakeServer.query(exchange);
        if (query.containsKey("user.name")) throw error(400, "IllegalArgumentException");
        switch (query.get("op")) {
            case "OPEN" -> {
                Node node = nodes.get(path);
                if (node == null) throw error(404, "FileNotFoundException");
                FakeServer.sendBytes(exchange, 200, node.content());
            }
            case "CREATE" -> {
                mkdirs(parent(path));
                nodes.put(path, new Node(false, exchange.getRequestBody().readAllBytes(), Instant.now(), Instant.now()));
                exchange.getResponseHeaders().set("Location", "hdfs://nn:8020" + path);
                FakeServer.send(exchange, 201);
            }
            default -> throw error(400, "IllegalArgumentException");
        }
    }
}
