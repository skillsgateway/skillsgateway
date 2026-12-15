package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.storage.GitStorage;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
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
 * is never kept. An index is built once however many requests ask for it at the same time.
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

    /** A marketplace's cached index: the commit it is of, complete once built. */
    private record Entry(String sha, CompletableFuture<McpSkillIndex> index) {}

    private final GitStorage storage;
    private final Builder builder;
    private final ConcurrentHashMap<String, Entry> cache = new ConcurrentHashMap<>();

    @Autowired
    public McpSkillIndexes(GitStorage storage) {
        this(storage, McpSkillIndex::build);
    }

    McpSkillIndexes(GitStorage storage, Builder builder) {
        this.storage = storage;
        this.builder = builder;
    }

    /** A marketplace's served commit and its index. */
    public record Served(String marketplace, String sha, McpSkillIndex index) {}

    /** The served commit of {@code marketplace} and its index, or empty when nothing is served. */
    @Requirements({"GW_FACADE_0037"})
    public Optional<Served> served(String marketplace) {
        try {
            Optional<Repository> serving = storage.publishedIfServing(marketplace);
            if (serving.isEmpty()) {
                cache.remove(marketplace);
                return Optional.empty();
            }
            try (Repository repository = serving.get()) {
                ObjectId tip = repository.resolve(GitStorage.SERVED_REF);
                if (tip == null) {
                    cache.remove(marketplace);
                    return Optional.empty();
                }
                return Optional.of(new Served(marketplace, tip.name(), index(repository, marketplace, tip.name())));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The index of {@code sha}: built by the first request to ask, awaited by any that ask meanwhile. */
    private McpSkillIndex index(Repository repository, String marketplace, String sha) throws IOException {
        CompletableFuture<McpSkillIndex> mine = new CompletableFuture<>();
        Entry entry = cache.compute(
                marketplace,
                (name, current) -> current != null && current.sha().equals(sha) ? current : new Entry(sha, mine));
        if (entry.index() == mine) {
            McpSkillIndex built;
            try {
                built = builder.build(repository, sha);
            } catch (IOException | RuntimeException | Error e) {
                // Not cached: the next request tries again.
                cache.remove(marketplace, entry);
                mine.completeExceptionally(e);
                throw e;
            }
            mine.complete(built);
            return built;
        }
        try {
            return entry.index().join();
        } catch (CompletionException e) {
            throw new IOException("the index of " + marketplace + " at " + sha + " could not be built", e.getCause());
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
        return served(marketplace)
                .map(served -> served.index().withheld().stream()
                        .map(skill -> new McpWithheldSkill(marketplace, skill.skill(), skill.reason()))
                        .toList())
                .orElse(List.of());
    }

    /** How many indexes the cache holds. */
    int cached() {
        return cache.size();
    }
}
