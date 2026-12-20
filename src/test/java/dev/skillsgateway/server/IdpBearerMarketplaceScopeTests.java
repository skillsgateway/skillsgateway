package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jwt.JWTClaimsSet;
import dev.skillsgateway.server.approval.RevocationService;
import dev.skillsgateway.server.catalog.CatalogService;
import dev.skillsgateway.server.facade.HeldContentController;
import dev.skillsgateway.server.persistence.Snapshot;
import io.github.reqstool.annotations.SVCs;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Identity-provider tokens scoped to marketplaces by a claim table (GW_AUTH_0094), on every read
 * surface: the facade, the revocation check and both MCP endpoints.
 *
 * <p>Its own context: whether the table is in force is a deployment decision with no per-request form,
 * and the one {@link AbstractIdentityProviderTest} context is the "no table" state every other
 * identity-provider suite relies on ({@link IdpBearerUnscopedReachTests} pins that state).
 *
 * <p>The table names {@link #A} and the catalog. {@code B} is any other served marketplace, and
 * every refusal is compared, status and body, with the same request about a marketplace that does
 * not exist: a refusal that differs is a directory of what the gateway governs.
 */
class IdpBearerMarketplaceScopeTests extends AbstractIdentityProviderTest {

    /** Fixed for the class, because the table is configuration; unique so no other suite's name collides. */
    static final String A = uniqueName("idpscopea");

    static final String GROUP_A = "grp-idpscope-a";
    static final String GROUP_CATALOG = "grp-idpscope-catalog";

    private static final String CATALOG = "catalog";
    private static final ObjectMapper MAPPER = new JsonMapper();
    private static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private static Snapshot servedA;

    @DynamicPropertySource
    static void table(DynamicPropertyRegistry registry) {
        registry.add("skills-gateway.facade.idp-bearer.marketplaces[0].claim-value", () -> GROUP_A);
        registry.add("skills-gateway.facade.idp-bearer.marketplaces[0].marketplace", () -> A);
        registry.add("skills-gateway.facade.idp-bearer.marketplaces[1].claim-value", () -> GROUP_CATALOG);
        registry.add("skills-gateway.facade.idp-bearer.marketplaces[1].marketplace", () -> CATALOG);
    }

    private McpTestClient mcp;

    @Autowired
    private CatalogService catalogService;

    @Autowired
    private RevocationService revocationService;

    @BeforeEach
    void serveA() throws Exception {
        mcp = new McpTestClient(port);
        synchronized (IdpBearerMarketplaceScopeTests.class) {
            if (servedA == null) {
                servedA = approve(registerAndIngest(A, createUpstream(DEFAULT_MANIFEST))
                        .snapshot()
                        .id());
            }
        }
    }

    private Snapshot served(String prefix, String[] name) throws Exception {
        name[0] = uniqueName(prefix);
        return approve(registerAndIngest(name[0], createUpstream(DEFAULT_MANIFEST))
                .snapshot()
                .id());
    }

    private static String withGroups(Object groups) {
        return IdpBearerFixture.token("sso-scoped", claims -> claims.claim("groups", groups));
    }

    private static String withClaims(Consumer<JWTClaimsSet.Builder> customize) {
        return IdpBearerFixture.token("sso-scoped", customize);
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0117"})
    void a_mapped_token_reads_only_its_marketplaces_on_the_facade_and_the_revocation_check() throws Exception {
        String[] b = new String[1];
        Snapshot servedB = served("idpscopeb", b);
        String nowhere = uniqueName("idpscopenone");

        String groupA = withGroups(List.of("unrelated", GROUP_A));
        String groupCatalog = withGroups(List.of(GROUP_CATALOG));

        // The facade: A for the first token, the catalog for the second, and nothing else for either.
        assertThat(advertisement(A, groupA).status()).isEqualTo(200);
        assertThat(advertisement(CATALOG, groupCatalog).status()).isEqualTo(200);
        Advertisement none = advertisement(nowhere, groupA);
        assertThat(none.status()).isEqualTo(404);
        for (Map.Entry<String, String> refused : Map.of(
                        "B for the A token", b[0] + "|" + groupA,
                        "the catalog for the A token", CATALOG + "|" + groupA,
                        "A for the catalog token", A + "|" + groupCatalog,
                        "B for the catalog token", b[0] + "|" + groupCatalog)
                .entrySet()) {
            String[] parts = refused.getValue().split("\\|", 2);
            assertThat(advertisement(parts[0], parts[1]).sameAs(none, parts[0], nowhere))
                    .as(refused.getKey())
                    .isTrue();
        }

        // Every token that carries no exact mapped value reads nothing, the catalog included.
        for (Map.Entry<String, String> unmatched : Map.of(
                        "no groups claim", IdpBearerFixture.validToken("sso-scoped"),
                        "a padded value", withGroups(GROUP_A + " "),
                        "a delimited string", withGroups(GROUP_A + "," + GROUP_CATALOG),
                        "the value in another claim", withClaims(claims -> claims.claim("roles", List.of(GROUP_A))))
                .entrySet()) {
            for (String marketplace : List.of(A, b[0], CATALOG)) {
                assertThat(advertisement(marketplace, unmatched.getValue()).sameAs(none, marketplace, nowhere))
                        .as("%s on %s", unmatched.getKey(), marketplace)
                        .isTrue();
            }
        }

        // The revocation check: only A's pair is answered for the A token, and B's pair is the
        // answer a marketplace that does not exist gets.
        JsonNode answers =
                check(groupA, List.of(pair(A, servedA.sha()), pair(b[0], servedB.sha()), pair(nowhere, servedB.sha())));
        assertThat(state(answers, 0)).isEqualTo(HeldContentController.APPROVED);
        assertThat(state(answers, 1)).isEqualTo(HeldContentController.UNKNOWN);
        assertThat(withoutIdentity(answers.get(1))).isEqualTo(withoutIdentity(answers.get(2)));

        JsonNode unmatched = check(
                IdpBearerFixture.validToken("sso-scoped"), List.of(pair(A, servedA.sha()), pair(b[0], servedB.sha())));
        assertThat(state(unmatched, 0)).isEqualTo(HeldContentController.UNKNOWN);
        assertThat(state(unmatched, 1)).isEqualTo(HeldContentController.UNKNOWN);
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0118"})
    void a_mapped_token_sees_only_its_marketplaces_over_mcp_and_the_metadata_names_none() throws Exception {
        String[] b = new String[1];
        served("idpscopemcpb", b);
        String nowhere = uniqueName("idpscopemcpnone");
        String groupA = McpTestClient.bearer(withGroups(List.of(GROUP_A)));

        List<String> global = mcp.listedUris("/mcp", groupA);
        assertThat(global).contains("skill://" + A + "/hello/hello/SKILL.md");
        assertThat(global).as("only A's skills").allMatch(uri -> uri.startsWith("skill://" + A + "/"));

        String skill = "skill://hello/hello/SKILL.md";
        for (Map.Entry<String, Map<String, Object>> call : Map.<String, Map<String, Object>>of(
                        "server/discover", Map.of(),
                        "skills/list", Map.of(),
                        "skills/get", Map.of("uri", skill),
                        "resources/read", Map.of("uri", skill))
                .entrySet()) {
            McpTestClient.Answer aboutB = mcp.call("/mcp/" + b[0], groupA, call.getKey(), call.getValue());
            McpTestClient.Answer aboutNothing = mcp.call("/mcp/" + nowhere, groupA, call.getKey(), call.getValue());
            assertThat(aboutB.status()).as(call.getKey()).isEqualTo(aboutNothing.status());
            assertThat(aboutB.body()).as(call.getKey()).isEqualTo(aboutNothing.body());
        }
        McpTestClient.Answer globalB = mcp.get("/mcp", groupA, "skill://" + b[0] + "/hello/hello/SKILL.md");
        McpTestClient.Answer globalNothing = mcp.get("/mcp", groupA, "skill://" + nowhere + "/hello/hello/SKILL.md");
        assertThat(globalB.status()).isEqualTo(globalNothing.status());
        assertThat(globalB.body().replace(b[0], "<name>"))
                .isEqualTo(globalNothing.body().replace(nowhere, "<name>"));

        // The control: A reads on its own route.
        assertThat(mcp.read("/mcp/" + A, groupA, skill).status()).isEqualTo(200);

        // A token carrying no mapped value lists nothing at all.
        assertThat(mcp.listedUris("/mcp", McpTestClient.bearer(withGroups(List.of("nobody")))))
                .isEmpty();

        // The metadata is public: it names the gateway, the provider and its login scopes, and no
        // marketplace or table entry.
        for (String route : List.of("/mcp", "/mcp/" + A)) {
            McpTestClient.Answer metadata = mcp.get("/.well-known/oauth-protected-resource" + route, Map.of());
            assertThat(metadata.status()).isEqualTo(200);
            String document = metadata.body();
            String withoutResource =
                    document.replace(metadata.json().get("resource").asString(), "");
            assertThat(withoutResource).doesNotContain(A, b[0], GROUP_A, GROUP_CATALOG);
        }
    }

    /**
     * An identity-provider token mapped only to the catalog is answered for a constituent as a
     * token scoped to that marketplace is (GW_FACADE_0043), and not for a marketplace that left the
     * catalog; the facade still refuses it the constituent.
     */
    @Test
    @SVCs({"SVC_GW_FACADE_0050", "SVC_GW_FACADE_0051"})
    void a_catalog_mapped_token_is_answered_for_the_catalogs_constituents_only() throws Exception {
        Path upstream = createUpstream(DEFAULT_MANIFEST);
        String name = uniqueName("idpcatc");
        Registered registered = registerAndIngest(name, upstream);
        Snapshot superseded = approve(registered.snapshot().id());
        addUpstreamCommit(upstream, "current");
        Snapshot current =
                approve(ingestionService.ingest(registered.marketplace(), null).id());
        addUpstreamCommit(upstream, "withdrawn");
        Snapshot revoked =
                approve(ingestionService.ingest(registered.marketplace(), null).id());
        revocationService.revoke(
                revoked.id(), "compromised dependency", RevocationService.ServeAfter.PREVIOUS_APPROVED, "root");
        String gone = uniqueName("idpcatgone");
        Snapshot withdrawn = approve(registerAndIngest(gone, createUpstream(DEFAULT_MANIFEST))
                .snapshot()
                .id());
        revocationService.revoke(withdrawn.id(), "withdrawn", RevocationService.ServeAfter.NOTHING, "root");
        catalogService.rebuild();

        List<String> pairs = List.of(
                pair(name, current.sha()),
                pair(name, superseded.sha()),
                pair(name, revoked.sha()),
                pair(gone, withdrawn.sha()),
                pair(uniqueName("idpcatnone"), current.sha()));
        String groupCatalog = withGroups(List.of(GROUP_CATALOG));
        JsonNode viaCatalog = check(groupCatalog, pairs);
        assertThat(state(viaCatalog, 0)).isEqualTo(HeldContentController.APPROVED);
        assertThat(state(viaCatalog, 1)).isEqualTo(HeldContentController.APPROVED);
        assertThat(state(viaCatalog, 2)).isEqualTo(HeldContentController.REVOKED);
        assertThat(viaCatalog.get(2).get("revokedAt").isNull())
                .as("a withdrawal carries its time")
                .isFalse();
        assertThat(viaCatalog.toString()).doesNotContain("compromised");
        assertThat(withoutIdentity(viaCatalog.get(3)))
                .as("a marketplace that left the catalog answers as one that does not exist")
                .isEqualTo(withoutIdentity(viaCatalog.get(4)));
        assertThat(state(viaCatalog, 4)).isEqualTo(HeldContentController.UNKNOWN);

        String marketplaceToken =
                tokenService.create("alice", "marketplace", List.of(name), null).token();
        JsonNode direct = MAPPER.readTree(mockMvc.perform(post("/status/v1/snapshots")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"holdings\":[" + String.join(",", pairs.subList(0, 3)) + "]}")
                                .header(
                                        HttpHeaders.AUTHORIZATION,
                                        "Basic "
                                                + Base64.getEncoder()
                                                        .encodeToString(("token:" + marketplaceToken)
                                                                .getBytes(StandardCharsets.UTF_8))))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("results");
        assertThat(viaCatalog.get(0)).isEqualTo(direct.get(0));
        assertThat(viaCatalog.get(1)).isEqualTo(direct.get(1));
        assertThat(viaCatalog.get(2)).isEqualTo(direct.get(2));

        assertThat(advertisement(name, groupCatalog).status())
                .as("the catalog token still cannot fetch the constituent itself")
                .isEqualTo(404);
    }

    private Advertisement advertisement(String marketplace, String bearer) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(facadeUrl(marketplace, null) + "/info/refs?service=git-upload-pack"))
                .header("Authorization", "Bearer " + bearer)
                .build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        return new Advertisement(response.statusCode(), response.body());
    }

    record Advertisement(int status, String body) {

        /** The same answer as {@code other}, once each names its own marketplace. */
        boolean sameAs(Advertisement other, String name, String otherName) {
            return status == other.status
                    && body.replace(name, "<name>").equals(other.body.replace(otherName, "<name>"));
        }
    }

    private JsonNode check(String bearer, List<String> pairs) throws Exception {
        String body = mockMvc.perform(post("/status/v1/snapshots")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"holdings\":[" + String.join(",", pairs) + "]}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return MAPPER.readTree(body).get("results");
    }

    private static String pair(String marketplace, String sha) {
        return "{\"marketplace\":\"" + marketplace + "\",\"sha\":\"" + sha + "\"}";
    }

    private static String state(JsonNode answers, int index) {
        return answers.get(index).get("state").asString();
    }

    private static JsonNode withoutIdentity(JsonNode answer) {
        return ((tools.jackson.databind.node.ObjectNode) answer.deepCopy()).remove(List.of("marketplace", "sha"));
    }
}
