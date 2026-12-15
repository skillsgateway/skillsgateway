package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Which skills of a served commit the index serves, and which it withholds with a reason, beyond the
 * extension's size limits (GW_FACADE_0037 — Skills over MCP serving surface; GW_FACADE_0041 — Skills
 * beyond the extension's limits are withheld).
 */
class McpIndexTests extends AbstractGatewayTest {

    private static final String MANIFEST = """
            {
              "name": "mcp-index",
              "owner": {"name": "Test"},
              "plugins": [
                {"name": "hello", "source": "./plugins/hello", "description": "test"},
                {"source": "./plugins/unnamed", "description": "no name, so no URI prefix"}
              ]
            }
            """;

    @Test
    void skills_the_extension_could_not_carry_as_written_are_withheld_with_their_reason() throws Exception {
        Path upstream = createUpstream(
                MANIFEST,
                Map.of(
                        "plugins/hello/skills/nofrontmatter/SKILL.md", "# No frontmatter\n",
                        "plugins/hello/skills/nodescription/SKILL.md", "---\nname: nodescription\n---\n# x\n",
                        "plugins/hello/skills/mismatch/SKILL.md", McpFixtures.skill("other", "", "x"),
                        "plugins/hello/skills/Bad_Name/SKILL.md", McpFixtures.skill("Bad_Name", "", "x"),
                        "plugins/hello/skills/outer/SKILL.md", McpFixtures.skill("outer", "", "x"),
                        "plugins/hello/skills/outer/inner/SKILL.md", McpFixtures.skill("inner", "", "x"),
                        "skills/hello/SKILL.md", McpFixtures.skill("hello", "", "Collides with hello/hello."),
                        "plugins/unnamed/skills/orphan/SKILL.md", McpFixtures.skill("orphan", "", "x"),
                        "plugins/hello/skills/typed/SKILL.md",
                                McpFixtures.skill(
                                        "typed",
                                        "version: 3\nexperimental: true\nreplaces: null\ntags: [a, b]\n"
                                                + "metadata:\n  owner: platform\n  levels: [1, 2]\n",
                                        "x")));
        String name = uniqueName("mcpindex");
        String sha = approve(registerAndIngest(name, upstream).snapshot().id()).sha();
        McpTestClient mcp = new McpTestClient(port);
        String pat = McpTestClient.bearer(newPat());

        Map<String, JsonNode> listed = new TreeMap<>();
        mcp.listAll("/mcp/" + name, pat)
                .forEach(skill -> listed.put(skill.get("uri").asString(), skill));
        assertThat(listed)
                .as("an unnamed plugin's skills are plain skills only if they sit under a skills/ directory")
                .containsOnlyKeys(
                        "skill://hello/hello/SKILL.md",
                        "skill://hello/outer/SKILL.md",
                        "skill://hello/typed/SKILL.md",
                        "skill://orphan/SKILL.md");
        assertThat(listed.get("skill://hello/outer/SKILL.md").get("resources").values())
                .extracting(resource -> resource.get("uri").asString())
                .as("a nested skill is supporting content of the one enclosing it")
                .containsExactlyInAnyOrder("skill://hello/outer/SKILL.md", "skill://hello/outer/inner/SKILL.md");
        assertThat(McpTestClient.JSON.convertValue(
                        listed.get("skill://hello/typed/SKILL.md").get("frontmatter"), Map.class))
                .isEqualTo(
                        McpFixtures.frontmatter(McpFixtures.blob(upstream, sha, "plugins/hello/skills/typed/SKILL.md")
                                .orElseThrow()));

        String status = mockMvc.perform(get("/api/v1/marketplaces/{name}/mcp", name)
                        .with(oidcLogin().idToken(token -> token.subject("root"))))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        Map<String, String> reasons = new TreeMap<>();
        McpTestClient.JSON
                .readTree(status)
                .get("withheld")
                .values()
                .forEach(skill -> reasons.put(
                        skill.get("skill").asString(), skill.get("reason").asString()));
        assertThat(reasons)
                .isEqualTo(Map.of(
                        "nofrontmatter", "invalid-frontmatter",
                        "nodescription", "invalid-frontmatter",
                        "mismatch", "name-mismatch",
                        "Bad_Name", "name-mismatch",
                        "hello", "name-mismatch"));
        for (String withheld : List.of("skill://hello/mismatch/SKILL.md", "skill://hello/nofrontmatter/SKILL.md")) {
            assertThat(mcp.get("/mcp/" + name, pat, withheld)
                            .error()
                            .get("code")
                            .asInt())
                    .isEqualTo(-32602);
        }
    }
}
