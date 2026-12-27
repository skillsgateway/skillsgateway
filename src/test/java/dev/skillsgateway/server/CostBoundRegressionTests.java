package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.skillsgateway.server.policy.SnapshotFactsService;
import dev.skillsgateway.server.preview.SnapshotPreviewService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Work a publisher's content could multiply is bounded. */
class CostBoundRegressionTests extends AbstractGatewayTest {

    @Autowired
    private SnapshotPreviewService previewService;

    @Autowired
    private SnapshotFactsService factsService;

    /** A line diff is quadratic where lines interleave, so a very long file is one replacement. */
    @Test
    void a_very_long_file_is_diffed_as_one_replacement() throws Exception {
        int lines = 30_000;
        String before =
                IntStream.range(0, lines).mapToObj(i -> "line " + i).collect(Collectors.joining("\n", "", "\n"));
        Path upstream = createUpstream(DEFAULT_MANIFEST, Map.of("data/long.txt", before));
        Registered registered = registerAndIngest(uniqueName("longdiff"), upstream);
        approve(registered.snapshot().id());
        Files.writeString(
                upstream.resolve("data/long.txt"),
                "changed\n" + before.substring(before.indexOf('\n') + 1) + "changed\n");
        addUpstreamCommit(upstream, "both ends");
        long next = ingestionService.ingest(registered.marketplace(), "test").id();

        SnapshotPreviewService.SnapshotDiff diff = previewService.diff(next, "data/long.txt", 0);

        assertThat(diff.summary().linesAdded()).isGreaterThanOrEqualTo(lines);
    }

    /** Each tool list is bounded on its own; so is what they add up to. */
    @Test
    void tool_lists_that_add_up_past_the_bound_refuse_the_facts() throws Exception {
        String skill = "---\nname: s\ndescription: d\nallowed-tools: " + "a".repeat(15_000) + "\n---\n";
        Map<String, String> files = new HashMap<>();
        for (int i = 0; i < 300; i++) {
            files.put("plugins/hello/skills/s%d/SKILL.md".formatted(i), skill);
        }
        Registered registered = registerAndIngest(uniqueName("tools"), createUpstream(DEFAULT_MANIFEST, files));

        assertThatThrownBy(() -> factsService.build(registered.snapshot(), registered.marketplace()))
                .hasMessageContaining("add up to more than");
    }
}
