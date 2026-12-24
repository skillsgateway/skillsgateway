package dev.skillsgateway.server.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.skillsgateway.server.policy.CelPolicy;
import dev.skillsgateway.server.policy.SkillFrontmatter;
import io.github.reqstool.annotations.SVCs;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Sizes, not only counts, bound what hostile frontmatter and expressions make (GW_INGEST_0081). */
@SVCs({"SVC_GW_INGEST_0081"})
class FrontmatterJsonLimitTests {

    @Test
    void repeated_long_strings_and_collection_keys_have_no_json_form() {
        List<String> repeated = Collections.nCopies(100, "x".repeat(10_000));

        assertThat(McpFrontmatterJson.of(Map.of("a", repeated))).isEmpty();
        assertThat(McpFrontmatterJson.of(Map.of("a", Map.of(List.of("k"), 1)))).isEmpty();
        assertThat(McpFrontmatterJson.of(Map.of("a", "short"))).isPresent();
    }

    @Test
    void oversized_tool_lists_and_expressions_are_refused() {
        String markdown = "---\nt: &t " + "x".repeat(1_000) + "\nallowed-tools: [" + "*t,".repeat(40) + "*t]\n---\n";

        assertThatThrownBy(() -> SkillFrontmatter.tools(markdown)).hasMessageContaining("longer than");
        assertThatThrownBy(() -> CelPolicy.compile("true || ".repeat(1_000) + "true"))
                .hasMessageContaining("longer than");
    }
}
