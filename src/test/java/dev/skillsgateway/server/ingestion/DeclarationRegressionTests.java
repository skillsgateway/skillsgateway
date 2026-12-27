package dev.skillsgateway.server.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Reading what a plugin declares: each case is content that was read slowly, or not at all. */
class DeclarationRegressionTests {

    private static final class Tree implements PluginComponents.Files {
        private final Map<String, String> files = new LinkedHashMap<>();

        Tree with(String path, String content) {
            files.put(path, content);
            return this;
        }

        @Override
        public Collection<String> paths() {
            return files.keySet();
        }

        @Override
        public byte[] read(String path) {
            String text = files.get(path);
            return text == null ? null : text.getBytes(StandardCharsets.UTF_8);
        }

        PluginComponents.Components read() {
            return PluginComponents.read(this, "", null, null);
        }
    }

    private static String repeated(String item, int times) {
        return IntStream.range(0, times).mapToObj(i -> item).collect(Collectors.joining(",", "[", "]"));
    }

    @Test
    void an_lsp_file_declared_many_times_is_read_once() {
        String servers = IntStream.range(0, 5_000)
                .mapToObj(i -> "\"s" + i + "\":{\"command\":\"x\"}")
                .collect(Collectors.joining(",", "{", "}"));
        Tree tree = new Tree()
                .with(".claude-plugin/plugin.json", "{\"lspServers\":" + repeated("\"l.json\"", 20_000) + "}")
                .with("l.json", servers);

        var components = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            return tree.read();
        });

        assertThat(components.lspServers()).hasSize(5_000);
    }

    @Test
    void many_declared_skill_directories_do_not_each_walk_the_tree() {
        String declared =
                IntStream.range(0, 80_000).mapToObj(i -> "\"d" + i + "\"").collect(Collectors.joining(",", "[", "]"));
        Tree tree = new Tree().with(".claude-plugin/plugin.json", "{\"skills\":" + declared + "}");
        for (int i = 0; i < 60_000; i++) {
            tree.with("f/" + i, "");
        }

        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            return tree.read();
        });
    }

    @Test
    void an_import_with_a_quoted_binding_name_is_followed() {
        Tree tree = new Tree()
                .with("hooks/hooks.json", "{\"modules\": [\"./m.js\"]}")
                .with("hooks/m.js", "import {\"a b\" as x} from \"./helper.js\";\n")
                .with("hooks/helper.js", "// helper\n");

        assertThat(tree.read().hookModules())
                .singleElement()
                .satisfies(module -> assertThat(module.files()).contains("hooks/helper.js"));
    }

    @Test
    void a_differently_cased_hook_file_and_a_missing_declared_path_are_reported() {
        Tree tree = new Tree()
                .with(".claude-plugin/plugin.json", "{\"commands\": \"./gone\"}")
                .with("hooks/Hooks.json", "{}");

        assertThat(tree.read().hookProblems())
                .extracting(PluginComponents.Problem::path)
                .contains("hooks/Hooks.json", "gone");
    }
}
