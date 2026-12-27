package dev.skillsgateway.server.mcp;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Frontmatter as YAML gave it, with the few values JSON has no type for written as a host's YAML parser
 * writes them: a timestamp as ISO-8601, binary as base64, a set as a list.
 *
 * <p>YAML anchors can make a list or a map contain itself, which the safe loader returns as a cyclic
 * graph, or repeat one value under many aliases, so a few hundred bytes of frontmatter can stand for
 * millions of values once written out. JSON writes every repetition in full, so a frontmatter that is
 * cyclic, nested deeper than {@link #MAX_DEPTH} or that writes out to more than {@link #MAX_VALUES}
 * values has no JSON form to serve.
 */
final class McpFrontmatterJson {

    /** Deeper than any real frontmatter and than the YAML loader's own nesting limit. */
    static final int MAX_DEPTH = 64;

    /** Values written out, repetitions included: far more than any real frontmatter holds. */
    static final int MAX_VALUES = 10_000;

    /** Characters written out, keys and repetitions included. */
    static final int MAX_CHARACTERS = 128 * 1024;

    private McpFrontmatterJson() {}

    /** The JSON form of {@code fields}, or empty when it has none (see the class description). */
    static Optional<Map<String, Object>> of(Map<String, Object> fields) {
        try {
            return Optional.of(new Walk().map(fields, 0));
        } catch (Unwritable e) {
            return Optional.empty();
        }
    }

    /** One conversion: the containers on the current path, and how many values it has written. */
    private static final class Walk {

        private final Set<Object> path = Collections.newSetFromMap(new IdentityHashMap<>());
        private int values;
        private long characters;

        private Map<String, Object> map(Map<?, ?> map, int depth) {
            enter(map, depth);
            Map<String, Object> converted = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                // A collection key would be printed in full, outside every limit here (GW_INGEST_0081).
                if (key instanceof Map<?, ?> || key instanceof Collection<?> || key instanceof byte[]) {
                    throw new Unwritable();
                }
                String name = String.valueOf(key);
                count(name.length());
                converted.put(name, value(item, depth + 1));
            });
            path.remove(map);
            return Collections.unmodifiableMap(converted);
        }

        private Object value(Object value, int depth) {
            if (++values > MAX_VALUES) {
                throw new Unwritable();
            }
            return switch (value) {
                case null -> null;
                case Map<?, ?> map -> map(map, depth);
                case Collection<?> items -> {
                    enter(items, depth);
                    List<Object> converted = new ArrayList<>(items.size());
                    items.forEach(item -> converted.add(value(item, depth + 1)));
                    path.remove(items);
                    yield Collections.unmodifiableList(converted);
                }
                case Date date -> date.toInstant().atOffset(ZoneOffset.UTC).toString();
                case byte[] binary -> {
                    count(binary.length * 4L / 3);
                    yield Base64.getEncoder().encodeToString(binary);
                }
                case String text -> {
                    count(text.length());
                    yield text;
                }
                default -> value;
            };
        }

        private void count(long written) {
            characters += written;
            if (characters > MAX_CHARACTERS) {
                throw new Unwritable();
            }
        }

        /** Marks a container as being written, refusing one already on the path or one too deep. */
        private void enter(Object container, int depth) {
            if (depth > MAX_DEPTH || !path.add(container)) {
                throw new Unwritable();
            }
        }
    }

    /** Thrown inside the walk only, and turned into an empty answer by {@link #of}. */
    private static final class Unwritable extends RuntimeException {
        private Unwritable() {
            super(null, null, false, false);
        }
    }
}
