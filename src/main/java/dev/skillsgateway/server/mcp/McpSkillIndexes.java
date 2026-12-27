package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.storage.GitStorage;
import dev.skillsgateway.server.storage.ServedCommits;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The skill index of each marketplace's served commit. A commit never changes, so an index never goes
 * stale; the served SHA is read from the ref on every call, which is how an approval or a revocation
 * reaches the next request with nothing to invalidate.
 *
 * <p>One entry per marketplace, replaced when its served commit changes and dropped when it serves
 * nothing, so the cache holds at most one index per serving marketplace and a superseded commit's index
 * is never kept: a request still on the previous commit builds that index for itself without caching it.
 * An index is built once however many requests ask for it at the same time, and a request waits at most
 * {@link #BUILD_WAIT} for another's build. A build that failed is remembered for {@link #RETRY_AFTER},
 * so a commit that cannot be indexed is not re-walked by every request, and retried after it, so a
 * transient storage failure heals.
 *
 * <p>Not conditional on {@code skills-gateway.mcp.enabled}: it serves nothing, and the marketplace's MCP
 * status reports withheld skills from it so they can be seen before MCP is turned on.
 */
@Component
public class McpSkillIndexes {

    /** Builds the index of one commit; {@link McpSkillIndex#build} outside tests. */
    @FunctionalInterface
    interface Builder {
        McpSkillIndex build(Repository repository, String sha) throws IOException;
    }

    static final Duration BUILD_WAIT = Duration.ofSeconds(30);
    static final Duration RETRY_AFTER = Duration.ofMinutes(1);

    /** How often {@link #served} re-reads a ref that moved while its index was being built. */
    private static final int ATTEMPTS = 3;

    /**
     * A marketplace's cached index: the commit it is of, complete once built, and when its build failed
     * ({@code 0} while it has not).
     */
    private record Entry(String sha, CompletableFuture<McpSkillIndex> index, long failedAt) {}

    private final GitStorage storage;
    private final Builder builder;
    private final Duration buildWait;
    private final Duration retryAfter;
    private final ConcurrentHashMap<String, Entry> cache = new ConcurrentHashMap<>();

    @Autowired
    public McpSkillIndexes(GitStorage storage) {
        this(storage, McpSkillIndex::build);
    }

    McpSkillIndexes(GitStorage storage, Builder builder) {
        this(storage, builder, BUILD_WAIT, RETRY_AFTER);
    }

    McpSkillIndexes(GitStorage storage, Builder builder, Duration buildWait, Duration retryAfter) {
        this.storage = storage;
        this.builder = builder;
        this.buildWait = buildWait;
        this.retryAfter = retryAfter;
    }

    /** A marketplace's served commit and its index. */
    public record Served(String marketplace, String sha, String upstream, McpSkillIndex index) {}

    /**
     * The served commit of {@code marketplace} and its index, or empty when nothing is served. The ref
     * is read again once the index is ready, and the answer given only if it has not moved: a revocation
     * or an approval during a slow build must not let the superseded commit's skills be listed. A ref
     * that keeps moving is answered as serving nothing.
     */
    @Requirements({"GW_FACADE_0037"})
    public Optional<Served> served(String marketplace) {
        try {
            Optional<Repository> serving = storage.publishedIfServing(marketplace);
            if (serving.isEmpty()) {
                cache.remove(marketplace);
                return Optional.empty();
            }
            try (Repository repository = serving.get()) {
                String sha = tip(repository);
                for (int attempt = 0; attempt < ATTEMPTS && sha != null; attempt++) {
                    McpSkillIndex index = index(repository, marketplace, sha);
                    String now = tip(repository);
                    if (sha.equals(now)) {
                        String upstream = ServedCommits.upstreamOf(repository, ObjectId.fromString(sha));
                        return Optional.of(new Served(marketplace, sha, upstream, index));
                    }
                    sha = now;
                }
                if (sha == null) {
                    cache.remove(marketplace);
                }
                return Optional.empty();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String tip(Repository repository) throws IOException {
        ObjectId tip = repository.resolve(GitStorage.SERVED_REF);
        return tip == null ? null : tip.name();
    }

    /**
     * The index of {@code sha}: built by the first request to ask and awaited by any that ask meanwhile,
     * or, for a request still on a commit the ref has moved past, built for that request alone.
     */
    McpSkillIndex index(Repository repository, String marketplace, String sha) throws IOException {
        boolean servedNow = sha.equals(tip(repository));
        CompletableFuture<McpSkillIndex> mine = new CompletableFuture<>();
        Entry ours = new Entry(sha, mine, 0);
        long now = System.nanoTime();
        Entry entry = cache.compute(marketplace, (name, current) -> {
            if (current == null) {
                return servedNow ? ours : null;
            }
            if (current.sha().equals(sha)) {
                return retryDue(current, now) ? ours : current;
            }
            return servedNow ? ours : current;
        });
        if (entry == ours) {
            return build(repository, marketplace, ours);
        }
        if (entry == null || !entry.sha().equals(sha)) {
            return buildUncached(repository, marketplace, sha);
        }
        return await(entry, marketplace);
    }

    private boolean retryDue(Entry entry, long now) {
        return entry.failedAt() != 0 && now - entry.failedAt() >= retryAfter.toNanos();
    }

    private McpSkillIndex build(Repository repository, String marketplace, Entry ours) throws IOException {
        try {
            McpSkillIndex built = buildUncached(repository, marketplace, ours.sha());
            ours.index().complete(built);
            return built;
        } catch (IOException | RuntimeException | Error e) {
            // Whatever failed, the waiters are released and the failure is remembered, never left pending.
            cache.replace(marketplace, ours, new Entry(ours.sha(), ours.index(), System.nanoTime()));
            ours.index().completeExceptionally(e);
            throw e;
        }
    }

    /**
     * Builds one index. A frontmatter deep enough to overflow the stack is a property of the commit, not
     * of the gateway's health, so it fails the build like any other unreadable commit does.
     */
    private McpSkillIndex buildUncached(Repository repository, String marketplace, String sha) throws IOException {
        try {
            return builder.build(repository, sha);
        } catch (StackOverflowError e) {
            throw new IOException("the index of " + marketplace + " at " + sha + " could not be built", e);
        }
    }

    private McpSkillIndex await(Entry entry, String marketplace) throws IOException {
        try {
            return entry.index().get(buildWait.toNanos(), TimeUnit.NANOSECONDS);
        } catch (ExecutionException e) {
            throw new IOException(
                    "the index of " + marketplace + " at " + entry.sha() + " could not be built", e.getCause());
        } catch (TimeoutException e) {
            throw new IOException("the index of " + marketplace + " at " + entry.sha() + " is still being built", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted waiting for the index of " + marketplace, e);
        }
    }

    /**
     * A file's bytes, from the published repository and only while the commit it was located in is still
     * the served one. Empty when the marketplace stopped being served, or now serves another commit,
     * since its index was read: a revocation or an approval between locating a URI and reading it must
     * not let the superseded commit's blob through (GW_FACADE_0037).
     */
    @Requirements({"GW_FACADE_0037"})
    public Optional<byte[]> read(Served served, McpSkillIndex.SkillFile file) {
        try {
            Optional<Repository> serving = storage.publishedIfServing(served.marketplace());
            if (serving.isEmpty()) {
                return Optional.empty();
            }
            try (Repository repository = serving.get()) {
                ObjectId tip = repository.resolve(GitStorage.SERVED_REF);
                if (tip == null || !tip.name().equals(served.sha())) {
                    return Optional.empty();
                }
                return Optional.of(
                        repository.open(file.blob(), Constants.OBJ_BLOB).getCachedBytes(Integer.MAX_VALUE));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The skills of a marketplace's served commit that MCP withholds, and why (GW_FACADE_0041). */
    @Requirements({"GW_FACADE_0041"})
    public List<McpWithheldSkill> withheld(String marketplace) {
        return served(marketplace).map(served -> served.index().withheld()).orElse(List.of());
    }

    /** How many indexes the cache holds. */
    int cached() {
        return cache.size();
    }
}
