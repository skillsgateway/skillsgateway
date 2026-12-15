package dev.skillsgateway.server.mcp;

import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Frontmatter as YAML gave it, with the few values JSON has no type for written as a host's YAML parser
 * writes them: a timestamp as ISO-8601, binary as base64, a set as a list.
 */
final class McpFrontmatterJson {

    private McpFrontmatterJson() {}

    static Map<String, Object> of(Map<String, Object> fields) {
        Map<String, Object> safe = new LinkedHashMap<>();
        fields.forEach((key, value) -> safe.put(key, value(value)));
        return Collections.unmodifiableMap(safe);
    }

    private static Object value(Object value) {
        return switch (value) {
            case null -> null;
            case Map<?, ?> map -> {
                Map<String, Object> converted = new LinkedHashMap<>();
                map.forEach((key, item) -> converted.put(String.valueOf(key), value(item)));
                yield Collections.unmodifiableMap(converted);
            }
            case Collection<?> items ->
                items.stream().map(McpFrontmatterJson::value).toList();
            case Date date -> date.toInstant().atOffset(ZoneOffset.UTC).toString();
            case byte[] binary -> Base64.getEncoder().encodeToString(binary);
            default -> value;
        };
    }
}
