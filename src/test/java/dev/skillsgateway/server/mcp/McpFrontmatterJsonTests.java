package dev.skillsgateway.server.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Frontmatter values JSON has no type for, written as a host's YAML parser writes them (GW_FACADE_0037). */
class McpFrontmatterJsonTests {

    @Test
    void timestamps_binary_sets_and_non_string_keys_become_json_values() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("name", "x");
        fields.put("released", Date.from(Instant.parse("2026-12-15T09:30:00Z")));
        fields.put("blob", "hi".getBytes(StandardCharsets.UTF_8));
        fields.put("tags", Set.of("only"));
        fields.put("nested", Map.of(1, List.of(Date.from(Instant.EPOCH)), "none", new LinkedHashMap<>()));
        fields.put("nothing", null);

        Map<String, Object> json = McpFrontmatterJson.of(fields);

        assertThat(json)
                .containsEntry("name", "x")
                .containsEntry("released", "2026-12-15T09:30Z")
                .containsEntry("blob", "aGk=")
                .containsEntry("tags", List.of("only"))
                .containsEntry("nothing", null);
        assertThat(json.get("nested")).isEqualTo(Map.of("1", List.of("1970-01-01T00:00Z"), "none", Map.of()));
        assertThat(json.keySet()).as("in the order YAML gave").containsExactlyElementsOf(fields.keySet());
    }
}
