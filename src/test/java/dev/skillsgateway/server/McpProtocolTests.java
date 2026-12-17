package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The protocol's edges on the MCP surface: paging, cursors, malformed parameters, the plain resource
 * listings and routes that name nothing (GW_FACADE_0037 — Skills over MCP serving surface; GW_FACADE_0038
 * — Global and per-marketplace MCP endpoints).
 */
class McpProtocolTests extends AbstractGatewayTest {

    private McpTestClient mcp;
    private String pat;

    @BeforeEach
    void client() {
        mcp = new McpTestClient(port);
        pat = McpTestClient.bearer(newPat());
    }

    @Test
    void listings_longer_than_a_page_are_paged_with_a_cursor_that_round_trips() throws Exception {
        Path upstream = createUpstream(DEFAULT_MANIFEST);
        Map<String, byte[]> files = new LinkedHashMap<>();
        List<String> expected = new ArrayList<>();
        expected.add("skill://hello/hello/SKILL.md");
        for (int i = 0; i < 120; i++) {
            String skill = "s%03d".formatted(i);
            files.put(
                    "plugins/hello/skills/" + skill + "/SKILL.md",
                    McpFixtures.skill(skill, "", "Paged.").getBytes(StandardCharsets.UTF_8));
            expected.add("skill://hello/" + skill + "/SKILL.md");
        }
        files.put(
                "plugins/hello/skills/wide/SKILL.md",
                McpFixtures.skill("wide", "", "Wide.").getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 500; i++) {
            files.put(
                    "plugins/hello/skills/wide/f%03d.txt".formatted(i),
                    ("f" + i + "\n").getBytes(StandardCharsets.UTF_8));
        }
        expected.add("skill://hello/wide/SKILL.md");
        McpFixtures.commit(upstream, files);
        String name = uniqueName("mcppaged");
        approve(registerAndIngest(name, upstream).snapshot().id());
        String route = "/mcp/" + name;

        JsonNode first = mcp.list(route, pat, null).result();
        assertThat(first.get("skills").size()).isEqualTo(100);
        String cursor = first.get("nextCursor").asString();
        JsonNode second = mcp.list(route, pat, cursor).result();
        assertThat(second.has("nextCursor")).as("the last page has no cursor").isFalse();
        List<String> listed = new ArrayList<>();
        first.get("skills")
                .values()
                .forEach(skill -> listed.add(skill.get("uri").asString()));
        second.get("skills")
                .values()
                .forEach(skill -> listed.add(skill.get("uri").asString()));
        assertThat(listed).containsExactlyInAnyOrderElementsOf(expected).doesNotHaveDuplicates();
        assertThat(mcp.listedUris("/mcp", pat))
                .filteredOn(uri -> uri.startsWith("skill://" + name + "/"))
                .hasSize(expected.size());

        JsonNode page = mcp.directory(route, pat, "skill://hello/wide").result();
        assertThat(page.get("resources").size()).isEqualTo(500);
        JsonNode rest = mcp.call(
                        route,
                        pat,
                        "resources/directory/read",
                        Map.of(
                                "uri",
                                "skill://hello/wide",
                                "cursor",
                                page.get("nextCursor").asString()))
                .result();
        assertThat(rest.get("resources").size()).isEqualTo(1);
        assertThat(rest.has("nextCursor")).isFalse();
    }

    @Test
    void a_cursor_this_server_did_not_write_is_refused() throws Exception {
        String name = uniqueName("mcpcursor");
        approve(registerAndIngest(name, createUpstream(DEFAULT_MANIFEST))
                .snapshot()
                .id());
        Base64.Encoder base64 = Base64.getUrlEncoder().withoutPadding();
        for (String cursor : List.of(
                "garbage!",
                base64.encodeToString("o:-1".getBytes(StandardCharsets.US_ASCII)),
                base64.encodeToString("x:1".getBytes(StandardCharsets.US_ASCII)),
                base64.encodeToString("o:many".getBytes(StandardCharsets.US_ASCII)))) {
            for (McpTestClient.Answer answer : List.of(
                    mcp.list("/mcp/" + name, pat, cursor),
                    mcp.call(
                            "/mcp/" + name,
                            pat,
                            "resources/directory/read",
                            Map.of("uri", "skill://hello/hello", "cursor", cursor)))) {
                assertThat(answer.error().get("code").asInt()).as(cursor).isEqualTo(-32602);
                assertThat(answer.error().get("message").asString()).isEqualTo("Invalid cursor");
            }
        }
        String beyond = base64.encodeToString("o:9999".getBytes(StandardCharsets.US_ASCII));
        assertThat(mcp.list("/mcp/" + name, pat, beyond).result().get("skills").size())
                .isZero();
    }

    @Test
    void parameters_that_do_not_decode_are_refused() throws Exception {
        String name = uniqueName("mcpparams");
        approve(registerAndIngest(name, createUpstream(DEFAULT_MANIFEST))
                .snapshot()
                .id());
        for (String method : List.of("skills/get", "resources/read", "resources/directory/read")) {
            McpTestClient.Answer missing = mcp.call("/mcp/" + name, pat, method, Map.of());
            assertThat(missing.error().get("code").asInt()).as(method).isEqualTo(-32602);
            McpTestClient.Answer malformed = mcp.call("/mcp/" + name, pat, method, Map.of("uri", Map.of("a", 1)));
            assertThat(malformed.error().get("code").asInt()).as(method).isEqualTo(-32602);
        }
    }

    @Test
    void the_plain_resource_listings_are_empty_pages() throws Exception {
        for (String method : List.of("resources/list", "resources/templates/list")) {
            JsonNode result = mcp.call("/mcp", pat, method, Map.of()).result();
            JsonNode items = result.has("resources") ? result.get("resources") : result.get("resourceTemplates");
            assertThat(items.size()).as(method).isZero();
            assertThat(result.get("ttlMs").asLong()).isPositive();
            assertThat(result.get("cacheScope").asString()).isEqualTo("private");
        }
    }

    @Test
    void a_file_that_is_not_utf8_text_is_served_as_its_exact_bytes() throws Exception {
        Path upstream = createUpstream(DEFAULT_MANIFEST);
        byte[] latin1 = {'c', 'a', 'f', (byte) 0xe9, '\n'};
        McpFixtures.commit(upstream, Map.of("plugins/hello/skills/hello/notes", latin1));
        String name = uniqueName("mcpbytes");
        approve(registerAndIngest(name, upstream).snapshot().id());
        JsonNode read =
                mcp.read("/mcp/" + name, pat, "skill://hello/hello/notes").result();
        assertThat(read.at("/contents/0/blob").isString())
                .as("a blob, not lossy text")
                .isTrue();
        assertThat(read.at("/contents/0/mimeType").asString()).isEqualTo("application/octet-stream");
        assertThat(McpTestClient.bytesOf(read)).isEqualTo(latin1);
    }

    @Test
    void a_path_that_names_no_route_is_not_found() {
        for (String path : List.of("/mcp/", "/mcp/a/b", "/mcp/Not_A_Name", "/mcp/" + "x".repeat(64))) {
            McpTestClient.Answer answer = mcp.discover(path, pat);
            assertThat(answer.status()).as(path).isEqualTo(404);
            assertThat(answer.body()).doesNotContain("io.modelcontextprotocol");
        }
    }

    @Test
    void the_transport_refuses_what_it_does_not_serve_with_its_own_status() {
        String authorization = pat;
        assertThat(mcp.get("/mcp", Map.of("Authorization", authorization)).status())
                .as("GET has no stream to open")
                .isEqualTo(405);
        assertThat(mcp.post("/mcp", Map.of("Authorization", authorization, "Content-Type", "text/plain"), "{}")
                        .status())
                .isIn(400, 415);
        assertThat(mcp.post("/mcp", Map.of("Authorization", authorization, "Origin", "https://evil.example"), "{}")
                        .status())
                .as("a cross-origin browser request")
                .isEqualTo(403);
    }
}
