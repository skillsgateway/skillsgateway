package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import dev.skillsgateway.server.mcp.McpSetting;
import dev.skillsgateway.server.mcp.McpSettingsService;
import io.github.reqstool.annotations.SVCs;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** The global and per-marketplace routes (GW_FACADE_0038 — Global and per-marketplace MCP endpoints). */
class McpEndpointsTests extends AbstractGatewayTest {

    @Autowired
    private McpSettingsService settingsService;

    private McpTestClient mcp;
    private String pat;

    @BeforeEach
    void client() {
        mcp = new McpTestClient(port);
        pat = McpTestClient.bearer(newPat());
    }

    private String served(String prefix) throws Exception {
        String name = uniqueName(prefix);
        approve(registerAndIngest(name, createUpstream(DEFAULT_MANIFEST))
                .snapshot()
                .id());
        return name;
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0043"})
    void the_global_and_marketplace_endpoints_serve_the_same_skill_under_their_own_uris() throws Exception {
        String first = served("mcpfirst");
        String second = served("mcpsecond");

        for (String name : List.of(first, second)) {
            List<JsonNode> own = mcp.listAll("/mcp/" + name, pat);
            assertThat(own)
                    .extracting(skill -> skill.get("uri").asString())
                    .containsExactly("skill://hello/hello/SKILL.md");
        }
        List<JsonNode> global = mcp.listAll("/mcp", pat);
        List<String> globalUris =
                global.stream().map(skill -> skill.get("uri").asString()).toList();
        assertThat(globalUris)
                .as("the same-named skills are distinct URIs on the global endpoint")
                .contains("skill://" + first + "/hello/hello/SKILL.md", "skill://" + second + "/hello/hello/SKILL.md")
                .doesNotHaveDuplicates();

        for (JsonNode skill : global) {
            String uri = skill.get("uri").asString();
            String[] segments = uri.split("/");
            assertThat(segments[segments.length - 2])
                    .as("the last segment before SKILL.md of %s is the skill's name", uri)
                    .isEqualTo(skill.at("/frontmatter/name").asString());
        }

        for (String name : List.of(first, second)) {
            JsonNode own = mcp.get("/mcp/" + name, pat, "skill://hello/hello/SKILL.md")
                    .result()
                    .get("skill");
            JsonNode union = mcp.get("/mcp", pat, "skill://" + name + "/hello/hello/SKILL.md")
                    .result()
                    .get("skill");
            assertThat(union.get("frontmatter")).isEqualTo(own.get("frontmatter"));
            assertThat(own.get("resources").size())
                    .isEqualTo(union.get("resources").size());
            for (JsonNode resource : own.get("resources").values()) {
                String file = resource.get("uri").asString();
                String globalFile = file.replace("skill://", "skill://" + name + "/");
                byte[] viaOwn = McpTestClient.bytesOf(
                        mcp.read("/mcp/" + name, pat, file).result());
                byte[] viaGlobal =
                        McpTestClient.bytesOf(mcp.read("/mcp", pat, globalFile).result());
                assertThat(viaGlobal).as("%s on either endpoint", file).isEqualTo(viaOwn);
                assertThat(union.get("resources").values()).anySatisfy(entry -> {
                    assertThat(entry.get("uri").asString()).isEqualTo(globalFile);
                    assertThat(entry.get("digest")).isEqualTo(resource.get("digest"));
                });
            }
        }
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0044"})
    void a_marketplace_with_its_endpoint_or_global_setting_off_is_unknown_on_that_route() throws Exception {
        String endpointOff = served("mcpendoff");
        String globalOff = served("mcpgloboff");
        settingsService.set(McpSetting.ENDPOINT, false, endpointOff, "MCP suite", "root", null);
        settingsService.set(McpSetting.GLOBAL, false, globalOff, "MCP suite", "root", null);
        String nowhere = uniqueName("nosuch");
        String skill = "skill://hello/hello/SKILL.md";

        // The first through its own endpoint: exactly a marketplace that does not exist.
        for (Map.Entry<String, Map<String, Object>> call : Map.<String, Map<String, Object>>of(
                        "server/discover", Map.of(),
                        "skills/list", Map.of(),
                        "skills/get", Map.of("uri", skill),
                        "resources/read", Map.of("uri", skill),
                        "resources/directory/read", Map.of("uri", "skill://hello/hello"))
                .entrySet()) {
            McpTestClient.Answer off = mcp.call("/mcp/" + endpointOff, pat, call.getKey(), call.getValue());
            McpTestClient.Answer unknown = mcp.call("/mcp/" + nowhere, pat, call.getKey(), call.getValue());
            assertThat(off.status()).as(call.getKey()).isEqualTo(unknown.status());
            assertThat(off.body()).as(call.getKey()).isEqualTo(unknown.body());
        }
        assertThat(mcp.listedUris("/mcp/" + endpointOff, pat)).isEmpty();

        // The second through the global endpoint: omitted, and unknown when named.
        List<String> global = mcp.listedUris("/mcp", pat);
        assertThat(global).noneMatch(uri -> uri.startsWith("skill://" + globalOff + "/"));
        for (Map.Entry<String, String> call : Map.of(
                        "skills/get", "/hello/hello/SKILL.md",
                        "resources/read", "/hello/hello/SKILL.md",
                        "resources/directory/read", "/hello/hello")
                .entrySet()) {
            McpTestClient.Answer off =
                    mcp.call("/mcp", pat, call.getKey(), Map.of("uri", "skill://" + globalOff + call.getValue()));
            McpTestClient.Answer unknown =
                    mcp.call("/mcp", pat, call.getKey(), Map.of("uri", "skill://" + nowhere + call.getValue()));
            assertThat(off.status()).as(call.getKey()).isEqualTo(unknown.status());
            assertThat(off.body().replace(globalOff, "<name>"))
                    .as(call.getKey())
                    .isEqualTo(unknown.body().replace(nowhere, "<name>"));
            assertThat(off.error().get("code").asInt()).isEqualTo(-32602);
        }

        // The routes still on serve both.
        assertThat(global).contains("skill://" + endpointOff + "/hello/hello/SKILL.md");
        assertThat(McpTestClient.bytesOf(mcp.read("/mcp", pat, "skill://" + endpointOff + "/hello/hello/SKILL.md")
                        .result()))
                .isEqualTo(CONFORMANT_SKILL.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(mcp.listedUris("/mcp/" + globalOff, pat)).containsExactly(skill);
        assertThat(McpTestClient.bytesOf(
                        mcp.read("/mcp/" + globalOff, pat, skill).result()))
                .isEqualTo(CONFORMANT_SKILL.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
