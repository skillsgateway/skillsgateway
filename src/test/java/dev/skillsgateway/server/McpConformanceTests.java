package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.reqstool.annotations.SVCs;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The MCP conformance suite's Skills extension server scenarios against a marketplace endpoint
 * (GW_FACADE_0037 — Skills over MCP serving surface). Runs on the Node the build installs for the
 * portal, so a missing Node is a failure rather than a skip.
 */
class McpConformanceTests extends AbstractGatewayTest {

    private static final Path FRONTEND = Path.of("src", "main", "frontend");

    private static final Path NODE = FRONTEND.resolve(Path.of("node", "node"));

    private static final Path REPORT = Path.of("target", "mcp-conformance");

    @Test
    @SVCs({"SVC_GW_FACADE_0049"})
    void the_skills_extension_server_scenarios_pass() throws Exception {
        assertThat(NODE)
                .as("the build's Node, installed by the frontend plugin")
                .isExecutable();
        String name = uniqueName("mcpconform");
        approve(registerAndIngest(
                        name,
                        createUpstream(
                                DEFAULT_MANIFEST,
                                Map.of("plugins/hello/skills/hello/references/GUIDE.md", "# Guide\n")))
                .snapshot()
                .id());
        Files.createDirectories(REPORT);

        ProcessBuilder builder = new ProcessBuilder(List.of(
                        NODE.toAbsolutePath().toString(),
                        "scripts/mcp-conformance.mjs",
                        "http://127.0.0.1:" + port + "/mcp/" + name,
                        REPORT.toAbsolutePath().toString()))
                .directory(FRONTEND.toFile())
                .redirectErrorStream(true);
        builder.environment().put("SGW_MCP_TOKEN", newPat());
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(5, TimeUnit.MINUTES)).isTrue();
        Files.writeString(REPORT.resolve("output.txt"), output);

        assertThat(process.exitValue())
                .as("every Skills extension scenario passes; the report is in %s:%n%s", REPORT, output)
                .isZero();
    }
}
