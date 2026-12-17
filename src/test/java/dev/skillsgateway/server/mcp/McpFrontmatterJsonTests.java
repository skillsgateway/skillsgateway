package dev.skillsgateway.server.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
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

        Map<String, Object> json = McpFrontmatterJson.of(fields).orElseThrow();

        assertThat(json)
                .containsEntry("name", "x")
                .containsEntry("released", "2026-12-15T09:30Z")
                .containsEntry("blob", "aGk=")
                .containsEntry("tags", List.of("only"))
                .containsEntry("nothing", null);
        assertThat(json.get("nested")).isEqualTo(Map.of("1", List.of("1970-01-01T00:00Z"), "none", Map.of()));
        assertThat(json.keySet()).as("in the order YAML gave").containsExactlyElementsOf(fields.keySet());
    }

    @Test
    void a_list_or_map_that_contains_itself_has_no_json_form() {
        List<Object> list = new ArrayList<>();
        list.add(list);
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("k", map);
        Map<String, Object> indirect = new LinkedHashMap<>();
        indirect.put("down", List.of(Map.of("up", indirect)));

        for (Object cycle : List.of(list, map, indirect)) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("name", "x");
            fields.put("loop", cycle);
            assertThat(McpFrontmatterJson.of(fields)).as("%s", cycle.getClass()).isEmpty();
        }
    }

    @Test
    void a_value_repeated_without_a_cycle_is_written_each_time() {
        List<Object> shared = List.of(1, 2);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("one", shared);
        fields.put("two", shared);
        fields.put("both", List.of(shared, shared));

        assertThat(McpFrontmatterJson.of(fields).orElseThrow())
                .containsEntry("one", List.of(1, 2))
                .containsEntry("two", List.of(1, 2))
                .containsEntry("both", List.of(List.of(1, 2), List.of(1, 2)));
    }

    @Test
    void a_value_repeated_into_more_than_the_budget_has_no_json_form() {
        // An acyclic, shallow alias chain where each level repeats the one below twice: 2^20 values.
        Object level = "x";
        for (int i = 0; i < 20; i++) {
            level = List.of(level, level);
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("name", "x");
        fields.put("laughs", level);

        long started = System.nanoTime();
        assertThat(McpFrontmatterJson.of(fields)).isEmpty();
        assertThat(System.nanoTime() - started)
                .as("refused as soon as the budget is spent, not after writing it all out")
                .isLessThan(1_000_000_000L);

        Object small = "x";
        for (int i = 0; i < 10; i++) {
            small = List.of(small, small);
        }
        assertThat(McpFrontmatterJson.of(Map.of("within", small)))
                .as("2^10 values fit")
                .isPresent();
    }

    @Test
    void nesting_deeper_than_the_limit_has_no_json_form() {
        Object deepest = "bottom";
        for (int depth = 0; depth < McpFrontmatterJson.MAX_DEPTH; depth++) {
            deepest = List.of(deepest);
        }
        assertThat(McpFrontmatterJson.of(Map.of("deep", deepest)))
                .as("at the limit")
                .isPresent();
        assertThat(McpFrontmatterJson.of(Map.of("deep", List.of(deepest))))
                .as("one past it")
                .isEmpty();
    }
}
