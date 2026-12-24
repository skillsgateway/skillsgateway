package dev.skillsgateway.server.adoption;

import dev.skillsgateway.server.ingestion.SnapshotContentService;
import dev.skillsgateway.server.ingestion.SnapshotContentService.PluginContent;
import dev.skillsgateway.server.storage.GitStorage;
import io.github.reqstool.annotations.Requirements;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * What a served commit contains, by {@code (marketplace, sha)}, for the presence report
 * (GW_OBSERVABILITY_0006). A pinned commit's content is immutable, so a resolved answer is cached
 * for the life of the process and evicted only by size. An unresolvable answer is not cached: a
 * storage outage must not pin "unknown" onto a commit that is still there.
 */
@Component
public class SnapshotContentResolver {

    /** Counter of cache lookups, tagged {@code result=hit|miss}. */
    public static final String CACHE = "skills_gateway.adoption.presence_cache";

    /** Above the SHAs an estate delivers in years: a report pass larger than the cap misses on every entry. */
    static final int MAX_ENTRIES = 8192;

    /** Plugins and skills held across all entries, so large marketplaces cannot fill the heap. */
    private static final int MAX_WEIGHT = 200_000;

    private final SnapshotContentService contentService;
    private final Counter hits;
    private final Counter misses;
    private final Map<String, List<PluginContent>> cache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, List<PluginContent>> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    private static long weight(List<PluginContent> plugins) {
        return plugins.stream().mapToLong(plugin -> 1 + plugin.skills().size()).sum();
    }

    public SnapshotContentResolver(SnapshotContentService contentService, MeterRegistry meters) {
        this.contentService = contentService;
        this.hits = Counter.builder(CACHE).tag("result", "hit").register(meters);
        this.misses = Counter.builder(CACHE).tag("result", "miss").register(meters);
    }

    /** A resolver for one report pass. */
    public Pass pass() {
        return new Pass();
    }

    /** One report pass, which lists the stored marketplaces at most once, on its first cache miss. */
    public final class Pass {

        private Map<GitStorage.Role, Set<String>> stored;

        private Pass() {}

        /** The commit's plugins and skills, or empty when its content cannot be resolved. */
        @Requirements({"GW_OBSERVABILITY_0006"})
        public Optional<List<PluginContent>> resolve(String marketplace, String sha) {
            // NUL cannot occur in a marketplace name or a hex SHA.
            String key = marketplace + '\0' + sha;
            synchronized (cache) {
                List<PluginContent> cached = cache.get(key);
                if (cached != null) {
                    hits.increment();
                    return Optional.of(cached);
                }
            }
            misses.increment();
            if (stored == null) {
                stored = contentService.storedMarketplaces();
            }
            Optional<List<PluginContent>> resolved = contentService.skillsAt(stored, marketplace, sha);
            resolved.ifPresent(plugins -> {
                synchronized (cache) {
                    cache.put(key, plugins);
                    long weight = cache.values().stream()
                            .mapToLong(SnapshotContentResolver::weight)
                            .sum();
                    var eldest = cache.values().iterator();
                    while (weight > MAX_WEIGHT && eldest.hasNext()) {
                        weight -= weight(eldest.next());
                        eldest.remove();
                    }
                }
            });
            return resolved;
        }
    }
}
