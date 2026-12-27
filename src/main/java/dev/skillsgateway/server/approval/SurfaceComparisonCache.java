package dev.skillsgateway.server.approval;

import dev.skillsgateway.server.vetting.SurfaceComparison;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Both commits of a comparison are immutable, so each pair is compared once. Failures are not kept. */
final class SurfaceComparisonCache {

    @FunctionalInterface
    interface Comparison {
        SurfaceComparison.Result run() throws IOException;
    }

    private static final int MAX_ENTRIES = 256;

    private final Map<String, SurfaceComparison.Result> results = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, SurfaceComparison.Result> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    private final Map<String, Object> running = new ConcurrentHashMap<>();

    SurfaceComparison.Result get(String key, Comparison comparison) throws IOException {
        synchronized (running.computeIfAbsent(key, k -> new Object())) {
            synchronized (results) {
                SurfaceComparison.Result known = results.get(key);
                if (known != null) {
                    return known;
                }
            }
            SurfaceComparison.Result result = comparison.run();
            synchronized (results) {
                results.put(key, result);
            }
            return result;
        }
    }
}
