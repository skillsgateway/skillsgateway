package dev.skillsgateway.server.mcp;

import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Frontmatter as YAML gave it, with the few values JSON has no type for written as a host's YAML parser
 * writes them: a timestamp as ISO-8601, binary as base64, a set as a list.
 *
 * <p>YAML anchors can make a list or a map contain itself, which the safe loader returns as a cyclic
 * graph. JSON has no way to write that, so such a frontmatter, or one nested deeper than
 * {@link #MAX_DEPTH}, has no JSON form at all.
 */
final class McpFrontmatterJson {

    /** Deeper than any real frontmatter and than the YAML loader's own nesting limit. */
    static final int MAX_DEPTH = 64;

    private McpFrontmatterJson() {}

    /** The JSON form of {@code fields}, or empty when it is cyclic or nested deeper than {@link #MAX_DEPTH}. */
    static Optional<Map<String, Object>> of(Map<String, Object> fields) {
        try {
            Set<Object> path = Collections.newSetFromMap(new IdentityHashMap<>());
            return Optional.of(map(fields, path, 0));
        } catch (Unwritable e) {
            return Optional.empty();
        }
    }

    private static Map<String, Object> map(Map<?, ?> map, Set<Object> path, int depth) {
        enter(map, path, depth);
        Map<String, Object> converted = new LinkedHashMap<>();
        map.forEach((key, item) -> converted.put(String.valueOf(key), value(item, path, depth + 1)));
        path.remove(map);
        return Collections.unmodifiableMap(converted);
    }

    private static Object value(Object value, Set<Object> path, int depth) {
        return switch (value) {
            case null -> null;
            case Map<?, ?> map -> map(map, path, depth);
            case Collection<?> items -> {
                enter(items, path, depth);
                var converted =
                        items.stream().map(item -> value(item, path, depth + 1)).toList();
                path.remove(items);
                yield converted;
            }
            case Date date -> date.toInstant().atOffset(ZoneOffset.UTC).toString();
            case byte[] binary -> Base64.getEncoder().encodeToString(binary);
            default -> value;
        };
    }

    /** Marks a container as being written, refusing one already on the path or one too deep. */
    private static void enter(Object container, Set<Object> path, int depth) {
        if (depth > MAX_DEPTH || !path.add(container)) {
            throw new Unwritable();
        }
    }

    /** Thrown inside the walk only, and turned into an empty answer by {@link #of}. */
    private static final class Unwritable extends RuntimeException {
        private Unwritable() {
            super(null, null, false, false);
        }
    }
}
