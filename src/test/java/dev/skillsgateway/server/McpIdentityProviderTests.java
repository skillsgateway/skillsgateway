package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import dev.skillsgateway.server.auth.TokenService;
import io.github.reqstool.annotations.SVCs;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The MCP surface where identity-provider bearer tokens are enabled (GW_AUTH_0092 — MCP
 * authentication and marketplace scope; GW_AUTH_0093 — MCP authorization discovery; GW_AUDIT_0011 —
 * MCP reads on the ledger).
 */
class McpIdentityProviderTests extends AbstractIdentityProviderTest {

    private static final String MANIFEST = """
            {
              "name": "mcp-idp",
              "owner": {"name": "Test"},
              "plugins": [
                {"name": "hello", "source": "./plugins/hello", "description": "test"}
              ]
            }
            """;

    private McpTestClient mcp;

    @BeforeEach
    void client() {
        mcp = new McpTestClient(port);
    }

    private String lastSha;

    private String served(String prefix) throws Exception {
        String name = uniqueName(prefix);
        lastSha = approve(registerAndIngest(
                                name,
                                createUpstream(
                                        MANIFEST,
                                        Map.of("plugins/hello/skills/hello/references/GUIDE.md", "# Guide\n")))
                        .snapshot()
                        .id())
                .sha();
        return name;
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0115"})
    void every_credential_the_facade_refuses_is_refused_and_no_session_or_header_stands_in_for_one() throws Exception {
        String name = served("mcprefuse");
        TokenService.IssuedToken revoked = tokenService.create("alice", "mcp-revoked");
        tokenService.revoke(revoked.id(), "alice");
        String expired = tokenService
                .create("alice", "mcp-expired", List.of(), Instant.now().plus(Duration.ofSeconds(1)))
                .token();
        String machine = tokenService
                .createMachineCredential(
                        "mcp-machine",
                        "mcp-machine",
                        List.of("estate:read"),
                        Instant.now().plus(30, ChronoUnit.DAYS),
                        "admin@example.invalid")
                .token();
        String valid = newPat();
        String session = signIn();
        Thread.sleep(1200);

        Map<String, Map<String, String>> refused = new LinkedHashMap<>();
        refused.put("revoked token", Map.of("Authorization", McpTestClient.bearer(revoked.token())));
        refused.put("expired token", Map.of("Authorization", McpTestClient.bearer(expired)));
        refused.put("malformed gateway token", Map.of("Authorization", McpTestClient.bearer("sgw_not-a-token")));
        refused.put("malformed token", Map.of("Authorization", McpTestClient.bearer("garbage")));
        refused.put("empty bearer", Map.of("Authorization", "Bearer "));
        refused.put("machine credential", Map.of("Authorization", McpTestClient.bearer(machine)));
        refused.put(
                "token sent as Basic",
                Map.of(
                        "Authorization",
                        "Basic "
                                + Base64.getEncoder()
                                        .encodeToString(("token:" + valid).getBytes(StandardCharsets.UTF_8))));
        refused.put("portal session cookie", Map.of("Cookie", "SESSION=" + session));
        refused.put(
                "identity-provider token for another audience",
                Map.of(
                        "Authorization",
                        McpTestClient.bearer(
                                IdpBearerFixture.token("sso-alice", claims -> claims.audience("some-other-app")))));
        refused.put(
                "identity-provider token from another issuer",
                Map.of(
                        "Authorization",
                        McpTestClient.bearer(IdpBearerFixture.token(
                                "sso-alice", claims -> claims.issuer(IdpBearerFixture.FOREIGN_ISSUER)))));
        refused.put(
                "identity-provider token signed by a foreign key",
                Map.of("Authorization", McpTestClient.bearer(IdpBearerFixture.tokenSignedByAnUnknownKey("sso-alice"))));
        refused.put(
                "expired identity-provider token",
                Map.of(
                        "Authorization",
                        McpTestClient.bearer(IdpBearerFixture.token(
                                "sso-alice",
                                claims -> claims.expirationTime(
                                        java.util.Date.from(Instant.now().minusSeconds(3600)))))));
        refused.put("forwarded user with no credential", Map.of("X-Forwarded-User", "root", "X-Remote-User", "root"));

        for (String route : List.of("/mcp", "/mcp/" + name)) {
            McpTestClient.Answer none = mcp.call(route, Map.of(), "skills/list", Map.of());
            assertThat(none.status()).isEqualTo(401);
            assertThat(none.header("WWW-Authenticate")).startsWith("Bearer resource_metadata=");
            for (Map.Entry<String, Map<String, String>> credential : refused.entrySet()) {
                McpTestClient.Answer answer = mcp.call(route, credential.getValue(), "skills/list", Map.of());
                assertThat(answer.status())
                        .as("%s on %s", credential.getKey(), route)
                        .isEqualTo(none.status());
                assertThat(answer.header("WWW-Authenticate"))
                        .as("%s on %s", credential.getKey(), route)
                        .isEqualTo(none.header("WWW-Authenticate"));
                assertThat(answer.body())
                        .as("%s on %s", credential.getKey(), route)
                        .isEqualTo(none.body());
                assertThat(answer.header("Set-Cookie"))
                        .as("no session is created")
                        .isNull();
            }
        }

        // The session is real: the portal honours it where MCP does not.
        assertThat(cookieGet("/api/v1/me", session).statusCode()).isEqualTo(200);

        // A valid token with a forwarded-user header naming someone else is its own principal.
        McpTestClient.Answer forwarded = mcp.call(
                "/mcp/" + name,
                Map.of(
                        "Authorization", McpTestClient.bearer(valid),
                        "X-Forwarded-User", "mallory",
                        "X-Remote-User", "mallory",
                        "X-Auth-Request-User", "mallory"),
                "resources/read",
                Map.of("uri", "skill://hello/hello/SKILL.md"));
        assertThat(forwarded.status()).as(forwarded.body()).isEqualTo(200);
        List<Map<String, Object>> entries = ledger(name);
        assertThat(entries).extracting(entry -> entry.get("event")).containsExactly("mcp-load");
        assertThat(entries.getFirst().get("principal")).isEqualTo("alice");
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0116"})
    void with_an_identity_provider_the_metadata_names_it_as_the_authorization_server() throws Exception {
        String name = served("mcpprmidp");
        for (String route : List.of("/mcp", "/mcp/" + name)) {
            String metadataPath = "/.well-known/oauth-protected-resource" + route;
            McpTestClient.Answer challenged = mcp.discover(route, null);
            assertThat(challenged.status()).isEqualTo(401);
            assertThat(challenged.header("WWW-Authenticate"))
                    .isEqualTo("Bearer resource_metadata=\"" + mcp.base() + metadataPath + "\"");
            JsonNode document = mcp.get(metadataPath, Map.of()).json();
            assertThat(document.get("resource").asString()).isEqualTo(mcp.base() + route);
            assertThat(document.get("authorization_servers").values())
                    .extracting(JsonNode::asString)
                    .containsExactly(IdpBearerFixture.ISSUER);
            assertThat(document.get("bearer_methods_supported").values())
                    .extracting(JsonNode::asString)
                    .containsExactly("header");
            assertThat(document.get("scopes_supported").values())
                    .extracting(JsonNode::asString)
                    .contains("openid");
        }
    }

    @Test
    @SVCs({"SVC_GW_AUDIT_0011"})
    void every_read_is_on_the_ledger_attributed_with_loads_distinguished() throws Exception {
        String name = served("mcpledger");
        String sha = lastSha;
        TokenService.IssuedToken pat = tokenService.create("alice", "mcp-ledger");
        String route = "/mcp/" + name;
        Map<String, String> credentials = new LinkedHashMap<>();
        credentials.put("pat", McpTestClient.bearer(pat.token()));
        credentials.put("idp", McpTestClient.bearer(IdpBearerFixture.validToken("sso-bob")));

        for (String authorization : credentials.values()) {
            mcp.list(route, authorization, null).result();
            mcp.get(route, authorization, "skill://hello/hello/SKILL.md").result();
            mcp.read(route, authorization, "skill://hello/hello/SKILL.md").result();
            mcp.read(route, authorization, "skill://hello/hello/references/GUIDE.md")
                    .result();
            mcp.directory(route, authorization, "skill://hello/hello").result();
        }

        List<Map<String, Object>> entries = ledger(name);
        assertThat(entries).hasSize(10);
        int i = 0;
        for (Map.Entry<String, String> credential : credentials.entrySet()) {
            String principal = credential.getKey().equals("pat") ? "alice" : "sso-bob";
            List<Map<String, Object>> own = entries.subList(i, i + 5);
            i += 5;
            assertThat(own)
                    .extracting(entry -> entry.get("event"))
                    .containsExactly("mcp-list", "mcp-get", "mcp-load", "mcp-read", "mcp-directory");
            for (Map<String, Object> entry : own) {
                assertThat(entry.get("principal")).isEqualTo(principal);
                assertThat(Objects.toString(entry.get("credential_kind"))).isEqualTo(credential.getKey());
                assertThat(entry.get("marketplace")).isEqualTo(name);
                assertThat(entry.get("sha")).isEqualTo(sha);
                assertThat(entry.get("ref")).isEqualTo(route);
                if (credential.getKey().equals("pat")) {
                    assertThat(((Number) entry.get("token_id")).longValue()).isEqualTo(pat.id());
                } else {
                    assertThat(entry.get("token_id")).isNull();
                }
            }
            assertThat(own.get(1).get("detail")).isEqualTo("skill=hello/hello path=SKILL.md");
            assertThat(own.get(2).get("detail")).isEqualTo("skill=hello/hello path=SKILL.md");
            assertThat(own.get(3).get("detail")).isEqualTo("skill=hello/hello path=references/GUIDE.md");
            assertThat(own.get(4).get("detail")).isEqualTo("skill=hello/hello path=.");
        }

        // A request refused for scope records no read.
        String other = served("mcpledgerother");
        String scoped = McpTestClient.bearer(tokenService
                .create("carol", "mcp-elsewhere", List.of(other), null)
                .token());
        mcp.list(route, scoped, null);
        mcp.get(route, scoped, "skill://hello/hello/SKILL.md");
        mcp.read(route, scoped, "skill://hello/hello/SKILL.md");
        mcp.directory(route, scoped, "skill://hello/hello");
        mcp.read("/mcp", scoped, "skill://" + name + "/hello/hello/SKILL.md");
        assertThat(ledger(name)).hasSize(10);
    }

    @Test
    @SVCs({"SVC_GW_AUDIT_0011"})
    void a_global_listing_that_lists_nothing_is_on_the_ledger_too() throws Exception {
        String idle = uniqueName("mcpidle");
        marketplaceRepository.register(idle, "https://forge.invalid/" + idle + ".git", null, null);
        TokenService.IssuedToken scopedToNothingServed = tokenService.create("dave", "mcp-idle", List.of(idle), null);
        TokenService.IssuedToken pastTheEnd = tokenService.create("erin", "mcp-past-the-end");
        String beyond =
                Base64.getUrlEncoder().withoutPadding().encodeToString("o:1000000".getBytes(StandardCharsets.US_ASCII));

        assertThat(mcp.list("/mcp", McpTestClient.bearer(scopedToNothingServed.token()), null)
                        .result()
                        .get("skills")
                        .size())
                .isZero();
        assertThat(mcp.list("/mcp", McpTestClient.bearer(pastTheEnd.token()), beyond)
                        .result()
                        .get("skills")
                        .size())
                .isZero();

        for (TokenService.IssuedToken token : List.of(scopedToNothingServed, pastTheEnd)) {
            assertThat(fetchLogRepository.list().stream()
                            .filter(entry -> entry.get("token_id") instanceof Number id && id.longValue() == token.id())
                            .toList())
                    .as("one listing, one entry, though it named no marketplace")
                    .singleElement()
                    .satisfies(entry -> {
                        assertThat(entry.get("event")).isEqualTo("mcp-list");
                        assertThat(entry.get("marketplace")).isEqualTo("-");
                        assertThat(entry.get("ref")).isEqualTo("/mcp");
                        assertThat(entry.get("sha")).isNull();
                        assertThat(Objects.toString(entry.get("credential_kind")))
                                .isEqualTo("pat");
                    });
        }
    }

    private List<Map<String, Object>> ledger(String marketplace) {
        return fetchLogRepository.list().stream()
                .filter(entry -> marketplace.equals(entry.get("marketplace")))
                .filter(entry -> String.valueOf(entry.get("event")).startsWith("mcp-"))
                .toList();
    }

    /** A real portal session, through the stand-in provider's authorization-code flow. */
    private String signIn() throws Exception {
        Map<String, String> jar = new LinkedHashMap<>();
        HttpResponse<String> started = cookieGet("/oauth2/authorization/idp", jar);
        assertThat(started.statusCode()).isEqualTo(302);
        Map<String, String> query = Arrays.stream(
                        URI.create(started.headers().firstValue("location").orElseThrow())
                                .getRawQuery()
                                .split("&"))
                .map(pair -> pair.split("=", 2))
                .collect(Collectors.toMap(
                        pair -> pair[0],
                        pair -> URLDecoder.decode(pair.length > 1 ? pair[1] : "", StandardCharsets.UTF_8),
                        (x, y) -> x));
        HttpResponse<String> callback = cookieGet(
                "/login/oauth2/code/idp?code=" + URLEncoder.encode(query.get("nonce"), StandardCharsets.UTF_8)
                        + "&state=" + URLEncoder.encode(query.get("state"), StandardCharsets.UTF_8),
                jar);
        assertThat(callback.statusCode()).as(callback.body()).isEqualTo(302);
        return Objects.requireNonNull(jar.get("SESSION"), "a session cookie");
    }

    private HttpResponse<String> cookieGet(String path, String session) throws Exception {
        Map<String, String> jar = new LinkedHashMap<>();
        jar.put("SESSION", session);
        return cookieGet(path, jar);
    }

    private HttpResponse<String> cookieGet(String path, Map<String, String> jar) throws Exception {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(URI.create(mcp.base() + path)).GET();
        if (!jar.isEmpty()) {
            request.header(
                    "Cookie",
                    jar.entrySet().stream()
                            .map(cookie -> cookie.getKey() + "=" + cookie.getValue())
                            .collect(Collectors.joining("; ")));
        }
        HttpResponse<String> response;
        try (HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()) {
            response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
        for (String cookie : response.headers().allValues("set-cookie")) {
            String[] pair = cookie.split(";", 2)[0].split("=", 2);
            if (pair.length == 2 && !pair[1].isEmpty()) {
                jar.put(pair[0], pair[1]);
            } else {
                jar.remove(pair[0]);
            }
        }
        return response;
    }
}
