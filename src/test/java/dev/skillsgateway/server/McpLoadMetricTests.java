package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import dev.skillsgateway.server.observability.GatewayMetrics;
import io.github.reqstool.annotations.SVCs;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The load counter (GW_OBSERVABILITY_0009 — Identity-free skill load metric). */
class McpLoadMetricTests extends AbstractGatewayTest {

    @Autowired
    private MeterRegistry meterRegistry;

    private double loads(String route) {
        Counter counter =
                meterRegistry.find(GatewayMetrics.MCP_LOADS).tag("route", route).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    @SVCs({"SVC_GW_OBSERVABILITY_0009"})
    void loads_are_counted_with_closed_vocabulary_tags_only() throws Exception {
        String name = uniqueName("mcpmetric");
        approve(registerAndIngest(
                        name,
                        createUpstream(
                                DEFAULT_MANIFEST,
                                Map.of(
                                        "plugins/hello/skills/second/SKILL.md",
                                        McpFixtures.skill("second", "", "Second."),
                                        "plugins/hello/skills/second/notes.md",
                                        "notes\n")))
                .snapshot()
                .id());
        McpTestClient mcp = new McpTestClient(port);
        String alice =
                McpTestClient.bearer(tokenService.create("alice", "metric").token());
        String bob = McpTestClient.bearer(tokenService.create("bob", "metric").token());
        double marketplaceBefore = loads("marketplace");
        double globalBefore = loads("global");

        mcp.read("/mcp/" + name, alice, "skill://hello/hello/SKILL.md").result();
        mcp.read("/mcp/" + name, bob, "skill://hello/second/SKILL.md").result();
        mcp.read("/mcp", alice, "skill://" + name + "/hello/second/SKILL.md").result();
        mcp.read("/mcp/" + name, bob, "skill://hello/second/notes.md").result();

        assertThat(loads("marketplace") - marketplaceBefore).isEqualTo(2.0);
        assertThat(loads("global") - globalBefore).isEqualTo(1.0);
        for (Meter meter : meterRegistry.find(GatewayMetrics.MCP_LOADS).meters()) {
            assertThat(meter.getId().getTags())
                    .as("only the route kind, from a closed vocabulary")
                    .extracting(Tag::getKey)
                    .containsExactly("route");
            assertThat(meter.getId().getTag("route")).isIn(Set.of("global", "marketplace"));
        }
    }
}
