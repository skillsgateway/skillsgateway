package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.reqstool.annotations.SVCs;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Who may read over MCP, in the shared context where identity-provider bearer tokens are off
 * (GW_AUTH_0092 — MCP authentication and marketplace scope; GW_AUTH_0093 — MCP authorization
 * discovery). The identity-provider half is {@link McpIdentityProviderTests}.
 */
class McpAuthenticationTests extends AbstractGatewayTest {

    private McpTestClient mcp;

    @BeforeEach
    void client() {
        mcp = new McpTestClient(port);
    }

    private String served(String prefix) throws Exception {
        String name = uniqueName(prefix);
        approve(registerAndIngest(name, createUpstream(DEFAULT_MANIFEST))
                .snapshot()
                .id());
        return name;
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0114"})
    void a_token_scoped_to_one_marketplace_cannot_see_another_on_either_endpoint() throws Exception {
        String a = served("mcpscopea");
        String b = served("mcpscopeb");
        String nowhere = uniqueName("nosuch");
        String scoped = McpTestClient.bearer(
                tokenService.create("alice", "mcp-scoped", List.of(a), null).token());

        List<String> global = mcp.listedUris("/mcp", scoped);
        assertThat(global).contains("skill://" + a + "/hello/hello/SKILL.md");
        assertThat(global).as("only A's skills").allMatch(uri -> uri.startsWith("skill://" + a + "/"));

        String skill = "skill://hello/hello/SKILL.md";
        for (Map.Entry<String, Map<String, Object>> call : Map.<String, Map<String, Object>>of(
                        "server/discover", Map.of(),
                        "skills/list", Map.of(),
                        "skills/get", Map.of("uri", skill),
                        "resources/read", Map.of("uri", skill),
                        "resources/directory/read", Map.of("uri", "skill://hello/hello"))
                .entrySet()) {
            McpTestClient.Answer aboutB = mcp.call("/mcp/" + b, scoped, call.getKey(), call.getValue());
            McpTestClient.Answer aboutNothing = mcp.call("/mcp/" + nowhere, scoped, call.getKey(), call.getValue());
            assertThat(aboutB.status()).as(call.getKey()).isEqualTo(aboutNothing.status());
            assertThat(aboutB.body()).as(call.getKey()).isEqualTo(aboutNothing.body());
        }
        assertThat(mcp.listedUris("/mcp/" + b, scoped)).isEmpty();

        for (Map.Entry<String, String> call : Map.of(
                        "skills/get", "/hello/hello/SKILL.md",
                        "resources/read", "/hello/hello/SKILL.md",
                        "resources/directory/read", "/hello/hello")
                .entrySet()) {
            McpTestClient.Answer aboutB =
                    mcp.call("/mcp", scoped, call.getKey(), Map.of("uri", "skill://" + b + call.getValue()));
            McpTestClient.Answer aboutNothing =
                    mcp.call("/mcp", scoped, call.getKey(), Map.of("uri", "skill://" + nowhere + call.getValue()));
            assertThat(aboutB.status()).as(call.getKey()).isEqualTo(aboutNothing.status());
            assertThat(aboutB.body().replace(b, "<name>"))
                    .as(call.getKey())
                    .isEqualTo(aboutNothing.body().replace(nowhere, "<name>"));
            assertThat(aboutB.error().get("code").asInt()).isEqualTo(-32602);
        }

        // The control: the same token reads A on both routes.
        assertThat(mcp.read("/mcp/" + a, scoped, skill).status()).isEqualTo(200);
        assertThat(mcp.read("/mcp", scoped, "skill://" + a + "/hello/hello/SKILL.md")
                        .result())
                .isNotNull();
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0115"})
    void with_identity_provider_tokens_disabled_a_signed_one_is_refused_as_no_credential() throws Exception {
        String name = served("mcpnoidp");
        for (String route : List.of("/mcp", "/mcp/" + name)) {
            McpTestClient.Answer none = mcp.discover(route, null);
            assertThat(none.status()).isEqualTo(401);
            McpTestClient.Answer idp =
                    mcp.discover(route, McpTestClient.bearer(IdpBearerFixture.validToken("sso-alice")));
            assertThat(idp.status()).isEqualTo(none.status());
            assertThat(idp.header("WWW-Authenticate")).isEqualTo(none.header("WWW-Authenticate"));
            assertThat(idp.body()).isEqualTo(none.body());
        }
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0116"})
    void without_an_identity_provider_the_metadata_names_the_gateway_and_no_authorization_server() throws Exception {
        String name = served("mcpprm");
        for (String route : List.of("/mcp", "/mcp/" + name)) {
            String metadataPath = "/.well-known/oauth-protected-resource" + route;
            McpTestClient.Answer challenged = mcp.list(route, null, null);
            assertThat(challenged.status()).isEqualTo(401);
            assertThat(challenged.header("WWW-Authenticate"))
                    .isEqualTo("Bearer resource_metadata=\"" + mcp.base() + metadataPath + "\"");

            McpTestClient.Answer metadata = mcp.get(metadataPath, Map.of());
            assertThat(metadata.status()).as(metadata.body()).isEqualTo(200);
            JsonNode document = metadata.json();
            assertThat(document.get("resource").asString()).isEqualTo(mcp.base() + route);
            assertThat(document.get("bearer_methods_supported").values())
                    .extracting(JsonNode::asString)
                    .containsExactly("header");
            assertThat(document.has("authorization_servers"))
                    .as("no identity provider is named where none is enabled: %s", document)
                    .isFalse();
        }
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0116"})
    void a_percent_encoded_marketplace_path_is_challenged_with_that_marketplaces_metadata() throws Exception {
        String name = served("mcpenc");
        // The front servlet routes on the decoded path, so the challenge must name the same resource.
        String encoded = String.format("%%%02x", (int) name.charAt(0)) + name.substring(1);

        McpTestClient.Answer challenged = mcp.list("/mcp/" + encoded, null, null);

        assertThat(challenged.status()).isEqualTo(401);
        assertThat(challenged.header("WWW-Authenticate"))
                .isEqualTo("Bearer resource_metadata=\"" + mcp.base() + "/.well-known/oauth-protected-resource/mcp/"
                        + name + "\"");
    }
}
