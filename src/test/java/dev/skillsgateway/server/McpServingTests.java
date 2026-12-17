package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.skillsgateway.server.approval.RevocationService;
import dev.skillsgateway.server.storage.GitStorage;
import io.github.reqstool.annotations.SVCs;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.eclipse.jgit.lib.Repository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * What the MCP surface serves, and what it never serves (GW_FACADE_0037 — Skills over MCP serving
 * surface; GW_FACADE_0041 — Skills MCP cannot carry as approved are withheld).
 */
class McpServingTests extends AbstractGatewayTest {

    private static final String MANIFEST = """
            {
              "name": "mcp-serving",
              "owner": {"name": "Test"},
              "plugins": [
                {"name": "hello", "source": "./plugins/hello", "description": "test"}
              ]
            }
            """;

    @Autowired
    private RevocationService revocationService;

    @Autowired
    private GitStorage storage;

    private McpTestClient mcp;
    private String pat;

    @BeforeEach
    void client() {
        mcp = new McpTestClient(port);
        pat = McpTestClient.bearer(newPat());
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0039"})
    void a_client_lists_gets_and_reads_an_approved_skill_and_its_digests_match_the_served_commit() throws Exception {
        Path upstream = createUpstream(
                MANIFEST,
                Map.of(
                        "plugins/hello/skills/hello/references/GUIDE.md", "# Guide\n\nA supporting file.\n",
                        "skills/plain/SKILL.md",
                                McpFixtures.skill(
                                        "plain",
                                        "license: Apache-2.0\nmetadata:\n  owner: platform\n  tier: 2\n",
                                        "Run `scripts/run.sh`."),
                        "skills/plain/scripts/run.sh", "#!/bin/sh\necho plain\n"));
        McpFixtures.commit(upstream, Map.of("skills/plain/assets/logo.bin", new byte[] {0, 1, 2, (byte) 0xff, 0, 7}));
        String name = uniqueName("mcpserve");
        String sha = approve(registerAndIngest(name, upstream).snapshot().id()).sha();
        String route = "/mcp/" + name;

        JsonNode discovered = mcp.discover(route, pat).result();
        assertThat(discovered
                        .at("/capabilities/extensions/io.modelcontextprotocol~1skills/directoryRead")
                        .asBoolean())
                .as("discovery advertises the Skills extension with directory reads: %s", discovered)
                .isTrue();
        assertThat(discovered.at("/capabilities/resources").isObject())
                .as("the resources capability the extension requires")
                .isTrue();

        JsonNode listing = mcp.list(route, pat, null).result();
        assertCacheable(listing);
        Map<String, JsonNode> skills = new TreeMap<>();
        listing.get("skills")
                .values()
                .forEach(skill -> skills.put(skill.get("uri").asString(), skill));
        assertThat(skills).containsOnlyKeys("skill://hello/hello/SKILL.md", "skill://plain/SKILL.md");

        Map<String, String> directories = Map.of(
                "skill://hello/hello/SKILL.md", "plugins/hello/skills/hello", "skill://plain/SKILL.md", "skills/plain");
        for (Map.Entry<String, JsonNode> listed : skills.entrySet()) {
            String uri = listed.getKey();
            JsonNode entry = listed.getValue();
            String root = uri.substring(0, uri.length() - "/SKILL.md".length());
            Map<String, byte[]> files = McpFixtures.filesUnder(upstream, sha, directories.get(uri));

            assertThat(entry.get("resources").isArray())
                    .as("never dynamic: %s", entry)
                    .isTrue();
            assertThat(McpTestClient.JSON.convertValue(entry.get("frontmatter"), Map.class))
                    .as("the frontmatter of %s, verbatim", uri)
                    .isEqualTo(McpFixtures.frontmatter(files.get("SKILL.md")));

            JsonNode got = mcp.get(route, pat, uri).result();
            assertCacheable(got);
            assertThat(got.get("skill"))
                    .as("skills/get answers as the listing does")
                    .isEqualTo(entry);

            Map<String, JsonNode> resources = new TreeMap<>();
            entry.get("resources")
                    .values()
                    .forEach(resource -> resources.put(resource.get("uri").asString(), resource));
            assertThat(resources.keySet())
                    .as("every file of the skill, each once")
                    .isEqualTo(files.keySet().stream()
                            .map(file -> root + "/" + file)
                            .collect(Collectors.toSet()));
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                JsonNode resource = resources.get(root + "/" + file.getKey());
                assertThat(resource.get("digest").asString())
                        .as("digest of %s", file.getKey())
                        .isEqualTo(McpFixtures.sha256(file.getValue()));
                assertThat(resource.get("size").asLong())
                        .as("size of %s", file.getKey())
                        .isEqualTo(file.getValue().length);
                JsonNode read = mcp.read(route, pat, root + "/" + file.getKey()).result();
                assertCacheable(read);
                assertThat(McpTestClient.bytesOf(read))
                        .as("the bytes of %s are the blob at the served SHA", file.getKey())
                        .isEqualTo(file.getValue());
            }
            assertDirectoriesMatch(route, root, files.keySet(), McpFixtures.frontmatter(files.get("SKILL.md")));
        }
    }

    /** Every directory level lists exactly its direct children, subdirectories as directory resources. */
    private void assertDirectoriesMatch(String route, String root, Set<String> files, Map<String, Object> frontmatter) {
        Map<String, Set<String>> expected = new TreeMap<>();
        for (String file : files) {
            String parent = "";
            for (String segment : file.split("/")) {
                String child = parent.isEmpty() ? segment : parent + "/" + segment;
                expected.computeIfAbsent(parent, key -> new HashSet<>()).add(child);
                parent = child;
            }
        }
        expected.keySet().removeIf(directory -> files.contains(directory));
        for (Map.Entry<String, Set<String>> directory : expected.entrySet()) {
            String uri = directory.getKey().isEmpty() ? root : root + "/" + directory.getKey();
            JsonNode result = mcp.directory(route, pat, uri).result();
            assertCacheable(result);
            Map<String, String> children = new TreeMap<>();
            result.get("resources")
                    .values()
                    .forEach(child -> children.put(
                            child.get("uri").asString(), child.get("mimeType").asString()));
            Map<String, String> want = new TreeMap<>();
            for (String child : directory.getValue()) {
                want.put(
                        root + "/" + child,
                        files.contains(child) ? children.get(root + "/" + child) : "inode/directory");
            }
            assertThat(children).as("the children of %s", uri).isEqualTo(want);
            children.forEach((child, mime) ->
                    assertThat(mime).as("mimeType of %s", child).isNotBlank());
            if (directory.getKey().isEmpty()) {
                JsonNode skillMd = result.get("resources").values().stream()
                        .filter(child -> child.get("uri").asString().equals(root + "/SKILL.md"))
                        .findFirst()
                        .orElseThrow();
                assertThat(skillMd.get("name").asString())
                        .as("the SKILL.md resource is named by its frontmatter")
                        .isEqualTo(frontmatter.get("name"));
                assertThat(skillMd.get("description").asString()).isEqualTo(frontmatter.get("description"));
                assertThat(skillMd.get("mimeType").asString()).isEqualTo("text/markdown");
            }
        }
    }

    private static void assertCacheable(JsonNode result) {
        assertThat(result.get("ttlMs").asLong())
                .as("a time to live: %s", result)
                .isPositive();
        assertThat(result.get("cacheScope").asString())
                .as("private to the credential")
                .isEqualTo("private");
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0041"})
    void quarantined_held_and_withdrawn_content_is_unreachable() throws Exception {
        String unknown = "/mcp/" + uniqueName("nosuch");
        List<McpTestClient.Answer> everything = new ArrayList<>();

        // A marketplace whose only snapshot is held, never approved.
        String heldMarker = "QUARANTINE-" + uniqueName("held");
        Path heldUpstream = createUpstream(
                MANIFEST, Map.of("plugins/hello/skills/held/SKILL.md", McpFixtures.skill("held", "", heldMarker)));
        String held = uniqueName("mcpheld");
        registerAndIngest(held, heldUpstream);

        // A marketplace with an approved snapshot, then a newer one held on top of it.
        String newerMarker = "QUARANTINE-" + uniqueName("newer");
        Path servedUpstream = createUpstream(MANIFEST);
        String served = uniqueName("mcprevoke");
        long approvedId = approve(
                        registerAndIngest(served, servedUpstream).snapshot().id())
                .id();
        McpFixtures.commit(
                servedUpstream,
                Map.of(
                        "plugins/hello/skills/newer/SKILL.md",
                        McpFixtures.skill("newer", "", newerMarker).getBytes(StandardCharsets.UTF_8)));
        ingestionService.ingest(marketplaceRepository.findByName(served).orElseThrow(), null);

        List<String> heldUris = List.of("skill://hello/held/SKILL.md", "skill://hello/hello/SKILL.md");
        for (String uri : heldUris) {
            everything.addAll(assertUnknownOn("/mcp/" + held, unknown, uri));
        }
        assertThat(mcp.listedUris("/mcp/" + held, pat))
                .as("a held snapshot lists nothing")
                .isEmpty();
        everything.addAll(assertUnknownOn("/mcp/" + served, unknown, "skill://hello/newer/SKILL.md"));

        List<String> global = mcp.listedUris("/mcp", pat);
        assertThat(global).noneMatch(uri -> uri.startsWith("skill://" + held + "/"));
        assertThat(global).contains("skill://" + served + "/hello/hello/SKILL.md");
        assertThat(global).doesNotContain("skill://" + served + "/hello/newer/SKILL.md");
        assertThat(mcp.listedUris("/mcp/" + served, pat)).containsExactly("skill://hello/hello/SKILL.md");
        McpTestClient.Answer before = mcp.read("/mcp/" + served, pat, "skill://hello/hello/SKILL.md");
        assertThat(McpTestClient.bytesOf(before.result())).isEqualTo(CONFORMANT_SKILL.getBytes(StandardCharsets.UTF_8));

        revocationService.revoke(
                approvedId, "withdrawn for the MCP suite", RevocationService.ServeAfter.NOTHING, "root");

        assertThat(mcp.listedUris("/mcp/" + served, pat))
                .as("a revoked snapshot lists nothing")
                .isEmpty();
        assertThat(mcp.listedUris("/mcp", pat)).noneMatch(uri -> uri.startsWith("skill://" + served + "/"));
        everything.addAll(assertUnknownOn("/mcp/" + served, unknown, "skill://hello/hello/SKILL.md"));
        McpTestClient.Answer globalRead = mcp.read("/mcp", pat, "skill://" + served + "/hello/hello/SKILL.md");
        assertThat(globalRead.error().get("code").asInt()).isEqualTo(-32602);
        everything.add(globalRead);

        for (McpTestClient.Answer answer : everything) {
            assertThat(answer.body()).doesNotContain(heldMarker).doesNotContain(newerMarker);
        }
    }

    /** Get, read and directory read of {@code uri} on {@code route} answer exactly as on an unknown route. */
    private List<McpTestClient.Answer> assertUnknownOn(String route, String unknownRoute, String uri) {
        String directory = uri.endsWith("/SKILL.md") ? uri.substring(0, uri.length() - "/SKILL.md".length()) : uri;
        List<McpTestClient.Answer> answers = new ArrayList<>();
        for (String[] call :
                List.of(new String[] {"skills/get", uri}, new String[] {"resources/read", uri}, new String[] {
                    "resources/directory/read", directory
                })) {
            McpTestClient.Answer answer = mcp.call(route, pat, call[0], Map.of("uri", call[1]));
            McpTestClient.Answer reference = mcp.call(unknownRoute, pat, call[0], Map.of("uri", call[1]));
            assertThat(answer.error().get("code").asInt())
                    .as("%s %s", call[0], call[1])
                    .isEqualTo(-32602);
            assertThat(answer.status()).isEqualTo(reference.status());
            assertThat(answer.body()).as("%s %s on %s", call[0], call[1], route).isEqualTo(reference.body());
            answers.add(answer);
        }
        return answers;
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0042"})
    void a_uri_escaping_its_skill_directory_is_refused_as_unknown() throws Exception {
        String marker = "OUTSIDE-" + uniqueName("marker");
        Path upstream = createUpstream(
                MANIFEST,
                Map.of(
                        "plugins/hello/OUTSIDE.md", marker + "\n",
                        "OUTSIDE.md", marker + "\n",
                        "skills/plain/SKILL.md", McpFixtures.skill("plain", "", "plain")));
        String name = uniqueName("mcpescape");
        approve(registerAndIngest(name, upstream).snapshot().id());
        String route = "/mcp/" + name;
        String unknown = "/mcp/" + uniqueName("nosuch");
        assertThat(mcp.listedUris(route, pat)).contains("skill://hello/hello/SKILL.md", "skill://plain/SKILL.md");

        List<String> escapes = List.of(
                "skill://hello/hello/../OUTSIDE.md",
                "skill://hello/hello/../../OUTSIDE.md",
                "skill://hello/hello/../../../OUTSIDE.md",
                "skill://hello/hello/./../../OUTSIDE.md",
                "skill://hello/hello/%2e%2e/%2e%2e/OUTSIDE.md",
                "skill://hello/hello/%2E%2E%2F%2E%2E%2FOUTSIDE.md",
                "skill://hello/hello/..%2f..%2fOUTSIDE.md",
                "skill://hello/hello/..%5c..%5cOUTSIDE.md",
                "skill://hello/hello/..\\..\\OUTSIDE.md",
                "skill://hello/hello//OUTSIDE.md",
                "skill://hello//hello/../OUTSIDE.md",
                "skill:///OUTSIDE.md",
                "skill:///plugins/hello/OUTSIDE.md",
                "skill://plugins/hello/OUTSIDE.md",
                "file:///OUTSIDE.md",
                "skill://plain/../hello/OUTSIDE.md",
                "skill://plain/../plugins/hello/OUTSIDE.md",
                "skill://hello/hello/plain/../../OUTSIDE.md",
                "skill://plain/hello/../../OUTSIDE.md");
        List<McpTestClient.Answer> answers = new ArrayList<>();
        for (String escape : escapes) {
            for (String method : List.of("resources/read", "skills/get", "resources/directory/read")) {
                McpTestClient.Answer answer = mcp.call(route, pat, method, Map.of("uri", escape));
                McpTestClient.Answer reference = mcp.call(unknown, pat, method, Map.of("uri", escape));
                assertThat(answer.status()).as("%s %s", method, escape).isEqualTo(reference.status());
                assertThat(answer.body()).as("%s %s", method, escape).isEqualTo(reference.body());
                assertThat(answer.error().get("code").asInt()).isEqualTo(-32602);
                answers.add(answer);
                McpTestClient.Answer global = mcp.call(
                        "/mcp", pat, method, Map.of("uri", escape.replace("skill://", "skill://" + name + "/")));
                assertThat(global.error().get("code").asInt())
                        .as("global %s %s", method, escape)
                        .isEqualTo(-32602);
                answers.add(global);
            }
        }
        assertThat(answers).allSatisfy(answer -> assertThat(answer.body()).doesNotContain(marker));
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0047"})
    void a_skill_over_the_per_skill_limits_is_withheld_whole_and_reported() throws Exception {
        Path upstream = createUpstream(MANIFEST);
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(
                "plugins/hello/skills/many/SKILL.md",
                McpFixtures.skill("many", "", "Many files.").getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 512; i++) {
            files.put(
                    "plugins/hello/skills/many/parts/part-%03d.md".formatted(i),
                    ("part " + i + "\n").getBytes(StandardCharsets.UTF_8));
        }
        files.put(
                "plugins/hello/skills/big/SKILL.md",
                McpFixtures.skill("big", "", "Large data.").getBytes(StandardCharsets.UTF_8));
        Random random = new Random(1061);
        for (int i = 0; i < 2; i++) {
            byte[] data = new byte[8 * 1024 * 1024 + 512 * 1024];
            random.nextBytes(data);
            files.put("plugins/hello/skills/big/data/blob-" + i + ".bin", data);
        }
        McpFixtures.commit(upstream, files);
        String name = uniqueName("mcplimits");
        approve(registerAndIngest(name, upstream).snapshot().id());
        String route = "/mcp/" + name;
        String unknown = "/mcp/" + uniqueName("nosuch");

        assertThat(mcp.listedUris(route, pat)).containsExactly("skill://hello/hello/SKILL.md");
        assertThat(mcp.listedUris("/mcp", pat))
                .filteredOn(uri -> uri.startsWith("skill://" + name + "/"))
                .containsExactly("skill://" + name + "/hello/hello/SKILL.md");
        assertUnknownOn(route, unknown, "skill://hello/many/SKILL.md");
        assertUnknownOn(route, unknown, "skill://hello/big/SKILL.md");
        assertUnknownOn(route, unknown, "skill://hello/many/parts/part-000.md");

        String status = mockMvc.perform(get("/api/v1/marketplaces/{name}/mcp", name)
                        .with(oidcLogin().idToken(token -> token.subject("root"))))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        JsonNode report = McpTestClient.JSON.readTree(status);
        // The report names its marketplace once, beside the withheld skills it lists.
        assertThat(report.get("name").asString()).isEqualTo(name);
        Map<String, String> reasons = new TreeMap<>();
        report.get("withheld").values().forEach(skill -> {
            assertThat(skill.has("marketplace"))
                    .as("not repeated on each skill")
                    .isFalse();
            reasons.put(skill.get("skill").asString(), skill.get("reason").asString());
        });
        assertThat(reasons).isEqualTo(Map.of("many", "too-many-files", "big", "too-large"));
    }

    @Test
    void one_marketplace_whose_storage_fails_takes_down_neither_the_global_endpoint_nor_the_settings()
            throws Exception {
        String healthy = uniqueName("mcphealthy");
        approve(registerAndIngest(healthy, createUpstream(MANIFEST)).snapshot().id());
        String broken = uniqueName("mcpbroken");
        approve(registerAndIngest(broken, createUpstream(MANIFEST)).snapshot().id());
        String root = "/mcp/" + broken;
        assertThat(mcp.listedUris(root, pat)).containsExactly("skill://hello/hello/SKILL.md");

        Path ref;
        try (Repository repository = storage.published(broken)) {
            ref = repository.getDirectory().toPath().resolve("refs/heads/main");
        }
        String served = Files.exists(ref) ? Files.readString(ref) : null;
        // The served ref names a commit the repository does not hold: its index cannot be built.
        Files.writeString(ref, "0123456789abcdef0123456789abcdef01234567\n");
        try {
            List<String> global = mcp.listedUris("/mcp", pat);
            assertThat(global).contains("skill://" + healthy + "/hello/hello/SKILL.md");
            assertThat(global).noneMatch(uri -> uri.startsWith("skill://" + broken + "/"));
            McpTestClient.Answer own = mcp.list(root, pat, null);
            assertThat(own.error().get("code").asInt())
                    .as("the broken marketplace's own route fails closed, never an empty answer")
                    .isEqualTo(-32603);
            assertThat(own.body()).doesNotContain(ref.getParent().toString());

            var admin = oidcLogin().idToken(token -> token.subject("root"));
            JsonNode one = McpTestClient.JSON.readTree(mockMvc.perform(
                            get("/api/v1/marketplaces/{name}/mcp", broken).with(admin))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString());
            assertThat(one.get("withheld").isNull())
                    .as("unknown, not an empty list: %s", one)
                    .isTrue();
            JsonNode estate = McpTestClient.JSON.readTree(
                    mockMvc.perform(get("/api/v1/mcp/settings").with(admin))
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsString());
            Map<String, JsonNode> rows = new TreeMap<>();
            estate.get("marketplaces")
                    .values()
                    .forEach(row -> rows.put(row.get("name").asString(), row));
            assertThat(rows.get(broken).get("withheld").isNull()).isTrue();
            assertThat(rows.get(healthy).get("withheld").isArray()).isTrue();
        } finally {
            if (served == null) {
                Files.delete(ref);
            } else {
                Files.writeString(ref, served);
            }
        }
        assertThat(mcp.listedUris(root, pat)).containsExactly("skill://hello/hello/SKILL.md");
    }
}
