package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.skillsgateway.server.mcp.McpSettingsService;
import io.github.reqstool.annotations.SVCs;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The MCP settings (GW_FACADE_0039) and their bulk edit (GW_FACADE_0040). The global defaults are
 * shared by every marketplace in the context, so each test removes them again.
 */
class McpSettingsTests extends AbstractGatewayTest {

    private static final Set<String> EVENTS = Set.of(
            McpSettingsService.EVENT_ENDPOINT_ENABLED,
            McpSettingsService.EVENT_ENDPOINT_DISABLED,
            McpSettingsService.EVENT_GLOBAL_INCLUDED,
            McpSettingsService.EVENT_GLOBAL_EXCLUDED,
            McpSettingsService.EVENT_CLEARED,
            McpSettingsService.EVENT_REASON_UPDATED);

    private final OidcLoginRequestPostProcessor root = oidcLogin().idToken(token -> token.subject("root"));
    private final OidcLoginRequestPostProcessor mallory = oidcLogin().idToken(token -> token.subject("mallory"));

    @Autowired
    private JdbcClient jdbc;

    @BeforeEach
    @AfterEach
    void noGlobalDefaults() {
        jdbc.sql("DELETE FROM mcp_settings WHERE marketplace_id IS NULL").update();
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0045"})
    void a_reason_only_change_is_stored_and_audited_but_a_repeat_is_not() throws Exception {
        String name = register("mcp-reason");
        putMarketplace(name, "{\"endpoint\": false, \"reason\": \"old\"}", root).andExpect(status().isOk());
        putMarketplace(name, "{\"endpoint\": false, \"reason\": \"new\"}", root).andExpect(status().isOk());
        putMarketplace(name, "{\"endpoint\": false, \"reason\": \"new\"}", root).andExpect(status().isOk());

        assertThat(entries(name)).hasSize(2);
        assertThat(entries(name).get(1)[0])
                .as("a new note on an unchanged value is its own event, not a second 'disabled'")
                .isEqualTo(McpSettingsService.EVENT_REASON_UPDATED);
        assertThat(entries(name).get(1)[1]).contains("setting=endpoint", "reason=new");
        mockMvc.perform(get("/api/v1/marketplaces/{name}/mcp", name).with(root))
                .andExpect(jsonPath("$.endpoint.reason").value("new"));
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0046"})
    void a_bulk_change_never_rewrites_a_marketplace_that_already_holds_the_value_whatever_its_note() throws Exception {
        String holding = register("mcp-bulk-holding");
        String other = register("mcp-bulk-other");
        putMarketplace(holding, "{\"endpoint\": false, \"reason\": \"set by hand\"}", root)
                .andExpect(status().isOk());
        int before = entries(holding).size();

        bulk(root, body(List.of(holding, other), "set-endpoint", "\"value\": false, \"reason\": \"estate opt-in\""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(1))
                .andExpect(jsonPath("$.unchanged").value(1))
                .andExpect(jsonPath("$.results[?(@.marketplace == '%s')].status".formatted(holding))
                        .value("unchanged"));

        // What the portal's review promised: already as asked, so nothing is written.
        assertThat(entries(holding)).hasSize(before);
        mockMvc.perform(get("/api/v1/marketplaces/{name}/mcp", holding).with(root))
                .andExpect(jsonPath("$.endpoint.reason").value("set by hand"));
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0045"})
    void settings_resolve_from_default_global_default_and_override_and_clearing_returns_to_the_global_default()
            throws Exception {
        String plain = register("mcp-plain");
        String same = register("mcp-same");
        String differs = register("mcp-differs");
        putMarketplace(same, "{\"endpoint\": true, \"reason\": \"pinned on\"}", root)
                .andExpect(status().isOk());
        putMarketplace(differs, "{\"endpoint\": false, \"reason\": \"pinned off\"}", root)
                .andExpect(status().isOk());

        // The built-in default is off: turning MCP on serves nothing until marketplaces are opted in.
        expectEndpoint(plain, false, "default");
        expectEndpoint(same, true, "marketplace");
        expectEndpoint(differs, false, "marketplace");
        // The two settings resolve independently: nothing set the global one for these.
        mockMvc.perform(get("/api/v1/marketplaces/{name}/mcp", plain).with(root))
                .andExpect(jsonPath("$.global.enabled").value(false))
                .andExpect(jsonPath("$.global.source").value("default"));

        mockMvc.perform(put("/api/v1/mcp/settings")
                        .with(root)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"endpoint\": true, \"reason\": \"opt everything in\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaults.endpoint.enabled").value(true))
                .andExpect(jsonPath("$.defaults.endpoint.source").value("global"))
                .andExpect(jsonPath("$.defaults.global.source").value("default"));

        expectEndpoint(plain, true, "global");
        // Overrides stay in force, the one equal to the new default and the one that differs alike.
        expectEndpoint(same, true, "marketplace");
        expectEndpoint(differs, false, "marketplace");

        MvcResult cleared = bulk(root, body(List.of(same), "clear", "\"settings\": [\"endpoint\"]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(1))
                .andReturn();
        // Cleared, it resolves from the global default again: the same value, but no longer its own.
        expectEndpoint(same, true, "global");
        assertThat(cleared.getResponse().getContentAsString()).contains("correlationId");

        // A non-administrator's change is refused and changes nothing.
        int before = entries(differs).size();
        putMarketplace(differs, "{\"endpoint\": true}", mallory).andExpect(status().isForbidden());
        mockMvc.perform(put("/api/v1/mcp/settings")
                        .with(mallory)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"endpoint\": true}"))
                .andExpect(status().isForbidden());
        expectEndpoint(differs, false, "marketplace");
        assertThat(entries(differs)).hasSize(before);

        // Each change and clear is one entry naming the setting, the value (in the event) and the reason.
        assertThat(entries(same)).hasSize(2);
        assertThat(entries(same).get(0)[0]).isEqualTo(McpSettingsService.EVENT_ENDPOINT_ENABLED);
        assertThat(entries(same).get(0)[1]).contains("setting=endpoint", "reason=pinned on");
        assertThat(entries(same).get(1)[0]).isEqualTo(McpSettingsService.EVENT_CLEARED);
        assertThat(entries(differs).get(0)[0]).isEqualTo(McpSettingsService.EVENT_ENDPOINT_DISABLED);
        List<String[]> global = entries("-");
        assertThat(global).anySatisfy(entry -> {
            assertThat(entry[0]).isEqualTo(McpSettingsService.EVENT_ENDPOINT_ENABLED);
            assertThat(entry[1]).contains("setting=endpoint scope=global", "reason=opt everything in");
        });

        // Unknown marketplaces and empty requests are refused.
        mockMvc.perform(get("/api/v1/marketplaces/{name}/mcp", "no-such-marketplace")
                        .with(root))
                .andExpect(status().isNotFound());
        putMarketplace(plain, "{}", root).andExpect(status().isUnprocessableContent());
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0046"})
    void a_bulk_change_is_validated_whole_applied_per_marketplace_and_audited_as_one_act() throws Exception {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            names.add(register("mcp-bulk-" + i));
        }
        List<String> preset = names.subList(0, 3);
        for (String name : preset) {
            putMarketplace(name, "{\"endpoint\": false, \"reason\": \"opt-in\"}", root)
                    .andExpect(status().isOk());
        }
        String missing = uniqueName("mcp-gone");
        List<String> requested = new ArrayList<>(names);
        requested.add(missing);

        // An invalid request is refused whole and changes nothing.
        int before = names.stream().mapToInt(n -> entries(n).size()).sum();
        bulk(root, body(names, "burn-it-down", null)).andExpect(status().isUnprocessableContent());
        bulk(root, body(names, "set-endpoint", null)).andExpect(status().isUnprocessableContent());
        bulk(root, body(names, "clear", "\"settings\": [\"nonsense\"]")).andExpect(status().isUnprocessableContent());
        bulk(root, "{\"marketplaces\": [], \"action\": \"set-endpoint\", \"value\": false}")
                .andExpect(status().isUnprocessableContent());
        assertThat(names.stream().mapToInt(n -> entries(n).size()).sum()).isEqualTo(before);

        MvcResult result = bulk(root, body(requested, "set-endpoint", "\"value\": false, \"reason\": \"opt-in\""))
                .andExpect(status().isMultiStatus())
                .andExpect(jsonPath("$.applied").value(27))
                .andExpect(jsonPath("$.unchanged").value(3))
                .andExpect(jsonPath("$.failed").value(1))
                .andExpect(jsonPath("$.results[?(@.marketplace == '%s')].status".formatted(missing))
                        .value("failed"))
                .andReturn();
        String correlationId =
                com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(), "$.correlationId");
        List<String> tagged = fetchLogRepository.list().stream()
                .filter(entry -> String.valueOf(entry.get("detail")).contains("bulk=" + correlationId))
                .map(entry -> String.valueOf(entry.get("marketplace")))
                .toList();
        assertThat(tagged).hasSize(27).doesNotContainAnyElementsOf(preset).doesNotContain(missing);

        // A clear reports one applied (it has an override) and one unchanged (it has none).
        String withOverride = preset.get(0);
        String without = register("mcp-bulk-none");
        bulk(root, body(List.of(withOverride, without), "clear", "\"settings\": [\"endpoint\"]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(1))
                .andExpect(jsonPath("$.unchanged").value(1))
                .andExpect(jsonPath("$.results[?(@.marketplace == '%s')].status".formatted(withOverride))
                        .value("applied"))
                .andExpect(jsonPath("$.results[?(@.marketplace == '%s')].status".formatted(without))
                        .value("unchanged"));
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0046"})
    void a_non_administrator_cannot_apply_a_bulk_change() throws Exception {
        String name = register("mcp-bulk-mallory");
        bulk(mallory, body(List.of(name), "set-endpoint", "\"value\": true")).andExpect(status().isForbidden());
        expectEndpoint(name, false, "default");
        assertThat(entries(name)).isEmpty();
    }

    @Test
    void a_marketplace_whose_own_endpoint_is_off_offers_no_endpoint_address() throws Exception {
        String name = register("mcpurl");
        // Off by default, so no address until the marketplace is opted in.
        mockMvc.perform(get("/api/v1/marketplaces/{name}/mcp", name).with(root))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.endpointUrl").value(Matchers.nullValue()));
        putMarketplace(name, "{\"endpoint\": true}", root)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.endpointUrl").value(Matchers.endsWith("/mcp/" + name)));

        putMarketplace(name, "{\"endpoint\": false}", root)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.endpointUrl").value(Matchers.nullValue()));
        mockMvc.perform(get("/api/v1/marketplaces/{name}/mcp", name).with(root))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.endpointUrl").value(Matchers.nullValue()));
    }

    // --- helpers -----------------------------------------------------------------------------

    private String register(String prefix) {
        String name = uniqueName(prefix);
        marketplaceRepository.register(name, "https://forge.invalid/" + name + ".git", null, null);
        return name;
    }

    private void expectEndpoint(String name, boolean enabled, String source) throws Exception {
        mockMvc.perform(get("/api/v1/marketplaces/{name}/mcp", name).with(root))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.endpoint.enabled").value(enabled))
                .andExpect(jsonPath("$.endpoint.source").value(source));
    }

    private ResultActions putMarketplace(String name, String body, OidcLoginRequestPostProcessor who) throws Exception {
        return mockMvc.perform(put("/api/v1/marketplaces/{name}/mcp", name)
                .with(who)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private ResultActions bulk(OidcLoginRequestPostProcessor who, String body) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/mcp/settings/bulk")
                .with(who)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        return mockMvc.perform(request);
    }

    private static String body(List<String> marketplaces, String action, String extra) {
        String array = marketplaces.stream().map(n -> "\"" + n + "\"").toList().toString();
        return "{\"marketplaces\": %s, \"action\": \"%s\"%s}"
                .formatted(array, action, extra == null ? "" : ", " + extra);
    }

    /** The MCP ledger entries of one marketplace (or "-" for the global scope), as event and detail. */
    private List<String[]> entries(String marketplace) {
        return fetchLogRepository.list().stream()
                .filter(entry -> marketplace.equals(entry.get("marketplace")))
                .filter(entry -> EVENTS.contains(String.valueOf(entry.get("event"))))
                .map(entry -> new String[] {String.valueOf(entry.get("event")), String.valueOf(entry.get("detail"))})
                .toList();
    }
}
