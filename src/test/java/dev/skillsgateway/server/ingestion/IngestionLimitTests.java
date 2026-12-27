package dev.skillsgateway.server.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.skillsgateway.server.policy.SkillFrontmatter;
import io.github.reqstool.annotations.SVCs;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** What a small hostile snapshot may not make the gateway hold or compute (GW_INGEST_0078 to 0080). */
class IngestionLimitTests {

    private static final class Tree implements PluginComponents.Files {
        private final Map<String, byte[]> files = new LinkedHashMap<>();

        Tree with(String path, String content) {
            files.put(path, content.getBytes(StandardCharsets.UTF_8));
            return this;
        }

        @Override
        public Collection<String> paths() {
            return files.keySet();
        }

        @Override
        public byte[] read(String path) {
            return files.get(path);
        }

        PluginComponents.Components read() {
            return PluginComponents.read(this, "", null, null);
        }
    }

    private static String repeat(String item, int times) {
        return IntStream.range(0, times).mapToObj(i -> item).collect(Collectors.joining(",", "[", "]"));
    }

    private static final String HOOKS =
            "{\"hooks\": {\"Stop\": [{\"hooks\": [{\"type\": \"command\", \"command\": \"echo\"}]}]}}";

    @Test
    @SVCs({"SVC_GW_INGEST_0078"})
    void a_path_or_file_declared_many_times_is_read_once() {
        Tree tree = new Tree()
                .with(
                        ".claude-plugin/plugin.json",
                        "{\"commands\": %s, \"hooks\": %s, \"mcpServers\": %s}"
                                .formatted(
                                        repeat("\"./\"", 10_000),
                                        repeat("\"h.json\"", 10_000),
                                        repeat("\"m.json\"", 10_000)))
                .with("h.json", HOOKS)
                .with("m.json", "{\"a\": {\"command\": \"x\"}}");
        for (int i = 0; i < 100; i++) {
            tree.with("c/" + i + ".md", "# c");
        }

        PluginComponents.Components components = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            return tree.read();
        });

        assertThat(components.commands()).hasSize(100);
        assertThat(components.hooks()).hasSize(1);
        assertThat(components.mcpServers()).hasSize(1);
    }

    @Test
    @SVCs({"SVC_GW_INGEST_0078"})
    void the_components_of_one_tree_are_bounded_across_all_its_plugins() {
        String servers =
                IntStream.range(0, 30_000).mapToObj(i -> "\"s" + i + "\":1").collect(Collectors.joining(",", "{", "}"));
        Tree tree = new Tree().with(".mcp.json", servers);
        PluginComponents.Cache cache = new PluginComponents.Cache();

        assertThatThrownBy(() -> {
                    for (int i = 0; i < 10; i++) {
                        PluginComponents.read(tree, "", null, null, cache);
                    }
                })
                .hasMessageContaining("components");
    }

    @Test
    @SVCs({"SVC_GW_INGEST_0078"})
    void hook_modules_sharing_a_large_import_are_bounded() {
        String modules =
                IntStream.range(0, 200).mapToObj(i -> "\"./m" + i + ".js\"").collect(Collectors.joining(",", "[", "]"));
        Tree tree = new Tree()
                .with("hooks/hooks.json", "{\"modules\": " + modules + "}")
                .with("hooks/shared.js", "// " + "x".repeat(1_000_000));
        for (int i = 0; i < 200; i++) {
            tree.with("hooks/m" + i + ".js", "import './shared.js';");
        }

        assertThatThrownBy(tree::read).hasMessageContaining("hook modules");
    }

    @Test
    @SVCs({"SVC_GW_INGEST_0078"})
    void a_document_whose_value_locations_dwarf_it_is_refused() {
        String key = "k".repeat(40_000);
        String json = ("{\"" + key + "\":").repeat(5) + repeat("1", 1_000) + "}".repeat(5);

        assertThatThrownBy(() -> PluginComponents.Manifest.parse("m.json", json.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IOException.class);
    }

    @Test
    @SVCs({"SVC_GW_INGEST_0078"})
    void frontmatter_hook_arguments_are_bounded_by_their_size_not_only_their_count() {
        String skill = "---\nbig: &a \"" + "x".repeat(100_000)
                + "\"\nhooks:\n  Stop:\n    - hooks:\n        - command: c\n          args: "
                + repeat("*a", 40) + "\n---\n";

        PluginComponents.Components components =
                new Tree().with("skills/s/SKILL.md", skill).read();

        assertThat(components.hooks()).isEmpty();
        assertThat(components.hookProblems())
                .singleElement()
                .satisfies(problem -> assertThat(problem.message()).contains("too large"));
    }

    @Test
    @SVCs({"SVC_GW_INGEST_0079"})
    void a_mapping_key_that_is_not_a_scalar_is_refused_without_expanding_it() {
        StringBuilder bomb = new StringBuilder("[&a0 [x, x]");
        for (int i = 1; i <= 45; i++) {
            bomb.append(", &a").append(i).append(" [*a").append(i - 1).append(", x]");
        }
        String nested = "---\nanchors: " + bomb + "]\nhooks:\n  ? *a45\n  : 1\n---\n";

        SkillFrontmatter.Parsed parsed =
                assertTimeoutPreemptively(Duration.ofSeconds(10), () -> SkillFrontmatter.parse(nested));

        assertThat(parsed.malformed()).isTrue();
        assertThat(SkillFrontmatter.parse("---\n? [a, b]\n: 1\n---\n").malformed())
                .isTrue();
        assertThat(SkillFrontmatter.parse("---\nname: s\n1: one\n---\n").malformed())
                .isFalse();
    }
}
