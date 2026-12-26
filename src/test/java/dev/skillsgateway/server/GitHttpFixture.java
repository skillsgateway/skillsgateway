package dev.skillsgateway.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPInputStream;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.PacketLineOut;
import org.eclipse.jgit.transport.RefAdvertiser;
import org.eclipse.jgit.transport.UploadPack;

/**
 * An in-process git smart-HTTP server, so external plugin source resolution can be exercised
 * against a real transport without a container and without the public internet.
 *
 * <p>Built from the JDK's {@link HttpServer} and JGit's {@link UploadPack} — the same
 * {@code upload-pack} the gateway's own facade serves — rather than a stub, because the thing under
 * test is a JGit fetch over HTTP: a hand-written stub would exercise the test's idea of the
 * protocol instead of the protocol.
 *
 * <p>It is also the adversary. It can answer any request with a redirect, cut a transfer off
 * part-way, or stream more bytes than the gateway will accept; and it records every path it was
 * asked for, so a test can assert that a forbidden target was <em>never contacted</em> rather than
 * only that the ingestion failed.
 */
final class GitHttpFixture implements AutoCloseable {

    private final HttpServer server;
    private final Path root;
    private final Map<String, Repository> repositories = new ConcurrentHashMap<>();
    private final List<String> requested = new CopyOnWriteArrayList<>();
    private final Map<String, String> json = new ConcurrentHashMap<>();

    private volatile String redirectTo;
    private volatile int redirectsRemaining;
    private volatile String truncatePrefix;
    private volatile String floodPrefix;
    private volatile String unauthorizedPrefix;
    private volatile String basicPrefix;
    private volatile String basicExpected;
    private volatile String holdPrefix;
    private volatile java.util.concurrent.CountDownLatch holdRelease;
    private final List<String[]> authorizations = new CopyOnWriteArrayList<>();
    private final Map<String, Route> routes = new ConcurrentHashMap<>();
    private final List<ApiRequest> apiRequests = new CopyOnWriteArrayList<>();

    /** A canned answer to one method and path: a forge's REST API, including its refusals. */
    private record Route(int status, String body, String[] headers) {}

    /** One request a {@link #respond} route answered, as the API saw it. */
    record ApiRequest(String method, String path, String authorization, String body) {}

    GitHttpFixture() throws IOException {
        this.root = Files.createTempDirectory(prepared(Path.of("target", "test-workdirs")), "forge");
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        this.server.createContext("/", this::handle);
        this.server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        this.server.start();
    }

    private static Path prepared(Path directory) throws IOException {
        Files.createDirectories(directory);
        return directory;
    }

    /** The base URL to point {@code github-base-url} at. Always loopback. */
    String baseUrl() {
        return "http://" + server.getAddress().getAddress().getHostAddress() + ":"
                + server.getAddress().getPort();
    }

    int port() {
        return server.getAddress().getPort();
    }

    /** Creates or updates {@code owner/repo} with the given files, and returns the shorthand. */
    String publish(String ownerRepo, Map<String, String> files) throws IOException, GitAPIException {
        Path directory = root.resolve(ownerRepo.replace('/', '-'));
        Repository existing = repositories.get(ownerRepo);
        if (existing == null) {
            Files.createDirectories(directory);
            try (Git git = Git.init()
                    .setDirectory(directory.toFile())
                    .setInitialBranch("main")
                    .call()) {
                repositories.put(ownerRepo, git.getRepository());
            }
        }
        for (Map.Entry<String, String> file : files.entrySet()) {
            Path path = directory.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
        try (Git git = Git.open(directory.toFile())) {
            git.add().addFilepattern(".").call();
            PersonIdent ident = new PersonIdent("Forge", "forge@example.com");
            git.commit()
                    .setMessage("publish " + ownerRepo + " " + System.nanoTime())
                    .setAuthor(ident)
                    .setCommitter(ident)
                    .setSign(false)
                    .call();
        }
        return ownerRepo;
    }

    /** One tree entry with an explicit mode: a file, a symbolic link (content is the target) or a gitlink. */
    record Entry(String path, org.eclipse.jgit.lib.FileMode mode, String content) {

        static Entry file(String path, String content) {
            return new Entry(path, org.eclipse.jgit.lib.FileMode.REGULAR_FILE, content);
        }

        static Entry symlink(String path, String target) {
            return new Entry(path, org.eclipse.jgit.lib.FileMode.SYMLINK, target);
        }

        /** A submodule entry; {@code commit} is the 40-hex commit it would point at. */
        static Entry gitlink(String path, String commit) {
            return new Entry(path, org.eclipse.jgit.lib.FileMode.GITLINK, commit);
        }
    }

    /**
     * Publishes exactly these entries as the next commit of {@code owner/repo}, with the modes given.
     * Built in memory with a {@link org.eclipse.jgit.dircache.DirCacheBuilder} rather than through
     * a work tree, because a work tree cannot hold a gitlink without a submodule and a symbolic link
     * depends on the file system the build runs on.
     */
    String publishEntries(String ownerRepo, List<Entry> entries) throws IOException, GitAPIException {
        if (!repositories.containsKey(ownerRepo)) {
            publish(ownerRepo, Map.of(".keep", ""));
        }
        Repository repository = repositories.get(ownerRepo);
        try (org.eclipse.jgit.lib.ObjectInserter inserter = repository.newObjectInserter()) {
            org.eclipse.jgit.dircache.DirCache cache = org.eclipse.jgit.dircache.DirCache.newInCore();
            org.eclipse.jgit.dircache.DirCacheBuilder builder = cache.builder();
            for (Entry entry : entries) {
                org.eclipse.jgit.dircache.DirCacheEntry dirEntry =
                        new org.eclipse.jgit.dircache.DirCacheEntry(entry.path());
                dirEntry.setFileMode(entry.mode());
                dirEntry.setObjectId(
                        entry.mode() == org.eclipse.jgit.lib.FileMode.GITLINK
                                ? org.eclipse.jgit.lib.ObjectId.fromString(entry.content())
                                : inserter.insert(
                                        org.eclipse.jgit.lib.Constants.OBJ_BLOB,
                                        entry.content().getBytes(StandardCharsets.UTF_8)));
                builder.add(dirEntry);
            }
            builder.finish();
            org.eclipse.jgit.lib.ObjectId tree = cache.writeTree(inserter);
            PersonIdent ident = new PersonIdent("Forge", "forge@example.com");
            org.eclipse.jgit.lib.CommitBuilder commit = new org.eclipse.jgit.lib.CommitBuilder();
            commit.setTreeId(tree);
            commit.setParentId(repository.resolve("refs/heads/main"));
            commit.setAuthor(ident);
            commit.setCommitter(ident);
            commit.setMessage("publish entries " + ownerRepo + " " + System.nanoTime());
            org.eclipse.jgit.lib.ObjectId id = inserter.insert(commit);
            inserter.flush();
            org.eclipse.jgit.lib.RefUpdate update = repository.updateRef("refs/heads/main");
            update.setNewObjectId(id);
            update.forceUpdate();
        }
        return ownerRepo;
    }

    /** The commit {@code owner/repo} currently serves as its head: what a resolver should pin. */
    String headSha(String ownerRepo) throws IOException {
        Repository repository = repositories.get(ownerRepo);
        if (repository == null) {
            throw new IllegalArgumentException("nothing published as " + ownerRepo);
        }
        return repository.resolve(org.eclipse.jgit.lib.Constants.HEAD).name();
    }

    /** Every request from now on answers 302 to {@code target}, {@code times} times over. */
    void redirectTo(String target, int times) {
        this.redirectTo = target;
        this.redirectsRemaining = times;
    }

    /** Requests whose path starts with this get a truncated response: a transfer that dies. */
    void truncate(String pathPrefix) {
        this.truncatePrefix = pathPrefix;
    }

    /** Requests whose path starts with this get more bytes than any budget permits. */
    void flood(String pathPrefix) {
        this.floodPrefix = pathPrefix;
    }

    /**
     * Requests whose path starts with this answer 401 with a Basic challenge — what a forge answers
     * for a private repository, and commonly for one that does not exist.
     */
    void unauthorized(String pathPrefix) {
        this.unauthorizedPrefix = pathPrefix;
    }

    /**
     * Requests whose path starts with this answer 401 with a Basic challenge unless they carry
     * exactly this Basic credential: a forge's private repository.
     */
    void requireBasic(String pathPrefix, String username, String token) {
        this.basicExpected = "Basic "
                + java.util.Base64.getEncoder()
                        .encodeToString((username + ":" + token).getBytes(StandardCharsets.UTF_8));
        this.basicPrefix = pathPrefix;
    }

    /** The {@code Authorization} header of every request, by path, in order; empty when none was sent. */
    List<String[]> authorizations() {
        return List.copyOf(authorizations);
    }

    /**
     * Answers {@code method path} with this status and JSON body, and records every such request
     * with its {@code Authorization} and body. {@code headers} are name/value pairs, e.g. a
     * {@code Location}. Replaces any earlier answer for the same route.
     */
    void respond(String method, String path, int status, String body, String... headers) {
        routes.put(method + " " + path, new Route(status, body, headers));
    }

    /** Every request a {@link #respond} route answered, in order. */
    List<ApiRequest> apiRequests() {
        return List.copyOf(apiRequests);
    }

    /** Answers {@code path} with this JSON body: a forge's REST API beside its git service. */
    void respondJson(String path, String body) {
        json.put(path, body);
    }

    /** Requests whose path starts with this wait until {@code release} opens: an upstream slow enough to watch. */
    void hold(String pathPrefix, java.util.concurrent.CountDownLatch release) {
        this.holdRelease = release;
        this.holdPrefix = pathPrefix;
    }

    void reset() {
        if (holdRelease != null) {
            holdRelease.countDown();
        }
        holdPrefix = null;
        holdRelease = null;
        unauthorizedPrefix = null;
        basicPrefix = null;
        basicExpected = null;
        authorizations.clear();
        routes.clear();
        apiRequests.clear();
        redirectTo = null;
        redirectsRemaining = 0;
        truncatePrefix = null;
        floodPrefix = null;
        requested.clear();
    }

    /** Every path this server was asked for, in order. */
    List<String> requestedPaths() {
        return List.copyOf(requested);
    }

    boolean wasRequested(String path) {
        return requested.stream().anyMatch(seen -> seen.equals(path));
    }

    @Override
    public void close() {
        repositories.values().forEach(Repository::close);
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        requested.add(path);
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        authorizations.add(new String[] {path, authorization == null ? "" : authorization});
        try {
            java.util.concurrent.CountDownLatch release = holdRelease;
            if (holdPrefix != null && release != null && path.startsWith(holdPrefix)) {
                try {
                    release.await(60, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            // Before the redirect, so a redirect is answered only to a request that authenticated:
            // what a forge does for a renamed private repository.
            if (basicPrefix != null && path.startsWith(basicPrefix) && !basicExpected.equals(authorization)) {
                exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"forge\"");
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            if (redirectsRemaining > 0 && redirectTo != null) {
                redirectsRemaining--;
                exchange.getResponseHeaders().add("Location", redirectTo);
                exchange.sendResponseHeaders(302, -1);
                return;
            }
            if (unauthorizedPrefix != null && path.startsWith(unauthorizedPrefix)) {
                exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"forge\"");
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            if (floodPrefix != null && path.startsWith(floodPrefix)) {
                flood(exchange);
                return;
            }
            if (truncatePrefix != null && path.startsWith(truncatePrefix)) {
                truncated(exchange);
                return;
            }
            Route route = routes.get(exchange.getRequestMethod() + " " + path);
            if (route != null) {
                String sent = new String(requestBody(exchange), StandardCharsets.UTF_8);
                apiRequests.add(new ApiRequest(
                        exchange.getRequestMethod(), path, authorization == null ? "" : authorization, sent));
                for (int i = 0; i + 1 < route.headers().length; i += 2) {
                    exchange.getResponseHeaders().add(route.headers()[i], route.headers()[i + 1]);
                }
                byte[] bytes = route.body() == null ? new byte[0] : route.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(route.status(), bytes.length == 0 ? -1 : bytes.length);
                if (bytes.length > 0) {
                    exchange.getResponseBody().write(bytes);
                }
                return;
            }
            String body = json.get(path);
            if (body != null) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                return;
            }
            Repository repository = repositoryFor(path);
            if (repository == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            if (path.endsWith("/info/refs")) {
                advertise(exchange, repository);
            } else if (path.endsWith("/git-upload-pack")) {
                uploadPack(exchange, repository);
            } else {
                exchange.sendResponseHeaders(404, -1);
            }
        } catch (RuntimeException | IOException e) {
            try {
                exchange.sendResponseHeaders(500, -1);
            } catch (IOException ignored) {
                // The client has already gone; there is nothing to tell it.
            }
        } finally {
            exchange.close();
        }
    }

    private Repository repositoryFor(String path) {
        String trimmed = path.startsWith("/") ? path.substring(1) : path;
        for (String suffix : new String[] {"/info/refs", "/git-upload-pack"}) {
            if (trimmed.endsWith(suffix)) {
                trimmed = trimmed.substring(0, trimmed.length() - suffix.length());
            }
        }
        // A clone URL commonly ends in .git or a slash; the forge serves the same repository either way.
        if (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.endsWith(".git")) {
            trimmed = trimmed.substring(0, trimmed.length() - ".git".length());
        }
        return repositories.get(trimmed);
    }

    private void advertise(HttpExchange exchange, Repository repository) throws IOException {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        PacketLineOut packets = new PacketLineOut(buffer);
        packets.writeString("# service=git-upload-pack\n");
        packets.end();
        try (UploadPack upload = new UploadPack(repository)) {
            upload.setBiDirectionalPipe(false);
            upload.sendAdvertisedRefs(new RefAdvertiser.PacketLineOutRefAdvertiser(packets));
        }
        byte[] body = buffer.toByteArray();
        exchange.getResponseHeaders().add("Content-Type", "application/x-git-upload-pack-advertisement");
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }

    private void uploadPack(HttpExchange exchange, Repository repository) throws IOException {
        byte[] request = requestBody(exchange);
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        try (UploadPack upload = new UploadPack(repository)) {
            upload.setBiDirectionalPipe(false);
            upload.upload(new java.io.ByteArrayInputStream(request), buffer, null);
        }
        byte[] body = buffer.toByteArray();
        exchange.getResponseHeaders().add("Content-Type", "application/x-git-upload-pack-result");
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }

    /**
     * A protocol-correct reference advertisement that simply never stops — megabytes of valid
     * pkt-lines. Deliberately valid rather than junk: junk makes the client fail on a parse error,
     * which proves nothing about a byte budget. This is the shape the received-byte budget exists
     * to cut off, and the only thing wrong with it is its size.
     */
    private static void flood(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/x-git-upload-pack-advertisement");
        exchange.sendResponseHeaders(200, 0);
        String sha = "1".repeat(40);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(packet("# service=git-upload-pack\n"));
            out.write("0000".getBytes(StandardCharsets.UTF_8));
            out.write(packet(sha + " refs/heads/main side-band-64k\n"));
            for (int line = 0; line < 60_000; line++) {
                out.write(packet(sha + " refs/heads/flood-" + line + "\n"));
                if (line % 256 == 0) {
                    out.flush();
                }
            }
            out.write("0000".getBytes(StandardCharsets.UTF_8));
        } catch (IOException expected) {
            // The gateway cut the transfer off, which is the point of the test.
        }
    }

    private static byte[] packet(String payload) {
        byte[] body = payload.getBytes(StandardCharsets.UTF_8);
        return ("%04x".formatted(body.length + 4) + payload).getBytes(StandardCharsets.UTF_8);
    }

    /** A response that starts and then stops: a transfer that dies part-way through. */
    private static void truncated(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/x-git-upload-pack-advertisement");
        exchange.sendResponseHeaders(200, 0);
        OutputStream out = exchange.getResponseBody();
        out.write("001e# service=git-upload-pack\n0000".getBytes(StandardCharsets.UTF_8));
        out.flush();
        out.close();
    }

    private static byte[] requestBody(HttpExchange exchange) throws IOException {
        InputStream in = exchange.getRequestBody();
        if ("gzip".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("Content-Encoding"))) {
            in = new GZIPInputStream(in);
        }
        return in.readAllBytes();
    }
}
