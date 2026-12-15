package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.storage.GitStorage;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.springframework.stereotype.Component;

/**
 * The skill index of each marketplace's served commit, cached per {@code (marketplace, SHA)}. A commit
 * never changes, so an entry never goes stale; the served SHA is read from the ref on every call, which
 * is how an approval or a revocation reaches the next request with nothing to invalidate.
 *
 * <p>Not conditional on {@code skills-gateway.mcp.enabled}: it serves nothing, and the marketplace's MCP
 * status reports withheld skills from it so they can be seen before MCP is turned on.
 */
@Component
public class McpSkillIndexes {

    static final int MAX_ENTRIES = 256;

    private final GitStorage storage;
    private final Map<String, McpSkillIndex> cache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, McpSkillIndex> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    public McpSkillIndexes(GitStorage storage) {
        this.storage = storage;
    }

    /** A marketplace's served commit and its index. */
    public record Served(String marketplace, String sha, McpSkillIndex index) {}

    /** The served commit of {@code marketplace} and its index, or empty when nothing is served. */
    @Requirements({"GW_FACADE_0037"})
    public Optional<Served> served(String marketplace) {
        try {
            Optional<Repository> serving = storage.publishedIfServing(marketplace);
            if (serving.isEmpty()) {
                return Optional.empty();
            }
            try (Repository repository = serving.get()) {
                ObjectId tip = repository.resolve(GitStorage.SERVED_REF);
                if (tip == null) {
                    return Optional.empty();
                }
                return Optional.of(new Served(marketplace, tip.name(), index(repository, marketplace, tip.name())));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private McpSkillIndex index(Repository repository, String marketplace, String sha) throws IOException {
        // NUL cannot occur in a marketplace name or a hex SHA.
        String key = marketplace + '\0' + sha;
        synchronized (cache) {
            McpSkillIndex cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
        }
        McpSkillIndex built = McpSkillIndex.build(repository, sha);
        synchronized (cache) {
            cache.put(key, built);
        }
        return built;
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
}
