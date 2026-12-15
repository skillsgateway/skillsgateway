package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import dev.skillsgateway.server.auth.TokenService;
import dev.skillsgateway.server.persistence.FetchLogRepository;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import io.github.reqstool.annotations.SVCs;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * With MCP off, the default, the MCP paths are not there at all (GW_FACADE_0037 — Skills over MCP
 * serving surface).
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        // Kept in lock-step with SessionCookieTests and AbstractForwardedHeadersTest so the three share
        // one application context (ContextBudgetTests): a context that leaves MCP at its default.
        properties = {
            "spring.security.oauth2.client.registration.idp.client-id=test",
            "spring.security.oauth2.client.registration.idp.client-secret=test",
            "spring.security.oauth2.client.provider.idp.authorization-uri=https://idp.invalid/authorize",
            "spring.security.oauth2.client.provider.idp.token-uri=https://idp.invalid/token",
            "spring.security.oauth2.client.provider.idp.jwk-set-uri=https://idp.invalid/jwks",
            "skills-gateway.oidc.issuer=https://idp.invalid",
            "skills-gateway.data-dir=target/test-git-data",
            "skills-gateway.roles.admins=user",
            "spring.main.cloud-platform=none"
        })
class McpDisabledTests {

    @LocalServerPort
    private int port;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private MarketplaceRepository marketplaceRepository;

    @Autowired
    private FetchLogRepository fetchLogRepository;

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Test
    @SVCs({"SVC_GW_FACADE_0040"})
    void with_mcp_disabled_the_mcp_path_answers_as_unknown_and_nothing_is_advertised() throws Exception {
        McpTestClient client = new McpTestClient(port);
        String name = "mcpoff" + Long.toString(System.nanoTime(), 36);
        marketplaceRepository.register(name, "https://git.example.invalid/" + name + ".git", null, null);
        String token =
                McpTestClient.bearer(tokenService.create("user", "mcp-off").token());

        Map<String, String> paths = Map.of(
                "/mcp", "/mcq", "/mcp/" + name, "/mcq/" + name, "/mcp/" + name + "/deeper", "/mcq/" + name + "/deeper");
        for (Map.Entry<String, String> path : paths.entrySet()) {
            for (Map.Entry<String, Map<String, Object>> call : List.of(
                    Map.entry("server/discover", Map.<String, Object>of()),
                    Map.entry("skills/list", Map.<String, Object>of()),
                    Map.entry("resources/read", Map.<String, Object>of("uri", "skill://hello/hello/SKILL.md")))) {
                McpTestClient.Answer mcp = client.call(path.getKey(), token, call.getKey(), call.getValue());
                McpTestClient.Answer unknown = client.call(path.getValue(), token, call.getKey(), call.getValue());
                assertSameAsUnknown(mcp, unknown, path.getKey(), path.getValue());
            }
        }
        for (String route : List.of("/mcp", "/mcp/" + name)) {
            McpTestClient.Answer metadata =
                    client.get("/.well-known/oauth-protected-resource" + route, Map.of("Authorization", token));
            McpTestClient.Answer unknown = client.get(
                    "/.well-known/oauth-protected-resource" + route.replace("/mcp", "/mcq"),
                    Map.of("Authorization", token));
            assertSameAsUnknown(metadata, unknown, route, route.replace("/mcp", "/mcq"));
        }

        // A signed-in portal user is past the web chain, so only the endpoint's own absence answers as unknown.
        MockMvc portal = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(SecurityMockMvcConfigurers.springSecurity())
                .build();
        for (String route : List.of("/mcp", "/mcp/" + name)) {
            String path = "/.well-known/oauth-protected-resource" + route;
            String unknownPath = path.replace("/mcp", "/mcq");
            MockHttpServletResponse metadata = portal.perform(
                            MockMvcRequestBuilders.get(path).with(SecurityMockMvcRequestPostProcessors.oidcLogin()))
                    .andReturn()
                    .getResponse();
            MockHttpServletResponse unknown = portal.perform(MockMvcRequestBuilders.get(unknownPath)
                            .with(SecurityMockMvcRequestPostProcessors.oidcLogin()))
                    .andReturn()
                    .getResponse();
            assertThat(metadata.getStatus()).as("a session reading %s", path).isEqualTo(unknown.getStatus());
            assertThat(normalise(metadata.getContentAsString(), path))
                    .as("a session reading %s", path)
                    .isEqualTo(normalise(unknown.getContentAsString(), unknownPath))
                    .doesNotContain("bearer_methods_supported");
        }

        assertThat(fetchLogRepository.list())
                .as("the ledger records no MCP entry")
                .noneMatch(entry -> String.valueOf(entry.get("event")).startsWith("mcp-"));
    }

    private static void assertSameAsUnknown(
            McpTestClient.Answer mcp, McpTestClient.Answer unknown, String mcpPath, String unknownPath) {
        assertThat(mcp.status()).as(mcpPath).isEqualTo(unknown.status());
        assertThat(normalise(mcp.body(), mcpPath)).as(mcpPath).isEqualTo(normalise(unknown.body(), unknownPath));
        assertThat(mcp.header("WWW-Authenticate")).as(mcpPath).isEqualTo(unknown.header("WWW-Authenticate"));
        assertThat(mcp.header("Location") == null ? null : normalise(mcp.header("Location"), mcpPath))
                .as(mcpPath)
                .isEqualTo(
                        unknown.header("Location") == null ? null : normalise(unknown.header("Location"), unknownPath));
        assertThat(mcp.body())
                .as("no MCP capability or metadata")
                .doesNotContain("io.modelcontextprotocol")
                .doesNotContain("resource_metadata")
                .doesNotContain("bearer_methods_supported");
    }

    /** The error page names the requested path and the time; neither is the answer's shape. */
    private static String normalise(String body, String path) {
        return body.replace(path, "<path>")
                .replace(path.substring(1), "<path>")
                .replaceAll("\"timestamp\":\"[^\"]*\"", "\"timestamp\":\"<t>\"");
    }
}
