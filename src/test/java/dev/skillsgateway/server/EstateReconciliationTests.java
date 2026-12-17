package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import dev.skillsgateway.server.admin.MarketplaceRegistrationService;
import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredAuditSink;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredGrant;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredMarketplace;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredMcp;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredPolicyRule;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredWebhook;
import dev.skillsgateway.server.config.SkillsGatewayProperties.Estate;
import dev.skillsgateway.server.estate.EstateReconciler;
import dev.skillsgateway.server.estate.EstateReconciliation;
import dev.skillsgateway.server.mcp.McpSetting;
import dev.skillsgateway.server.mcp.McpSettingSource;
import dev.skillsgateway.server.mcp.McpSettingsService;
import dev.skillsgateway.server.persistence.AuditSink;
import dev.skillsgateway.server.persistence.AuditSinkRepository;
import dev.skillsgateway.server.persistence.Marketplace;
import dev.skillsgateway.server.persistence.WebhookSubscriber;
import dev.skillsgateway.server.persistence.WebhookSubscriberRepository;
import dev.skillsgateway.server.policy.PolicyRule;
import dev.skillsgateway.server.policy.PolicyRuleService;
import dev.skillsgateway.server.roles.RoleGrant;
import dev.skillsgateway.server.roles.RoleGrantRepository;
import dev.skillsgateway.server.roles.RoleService;
import dev.skillsgateway.server.webhook.WebhookEvent;
import io.github.reqstool.annotations.SVCs;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/**
 * The declarative estate (GW_ESTATE_0001–GW_ESTATE_0005) in its own context — and therefore its own database —
 * with role enforcement enabled and an estate declared in configuration, so the startup
 * reconciliation itself is under test. The declared objects (estate-alpha, estate-hook,
 * estate-siem, the two grants) are never mutated by any test here: the converged-no-op test
 * depends on the declaration staying converged. Drift and rotation scenarios reconcile
 * programmatic estates under their own names instead.
 */
@TestPropertySource(
        properties = {
            "skills-gateway.roles.admins=root",
            // The declared webhook secret references this property: the operator's env-var
            // indirection, proven end to end through Spring's placeholder resolution.
            "test.estate.hook-secret=hook-secret-0123456789abcdef",
            "skills-gateway.estate.marketplaces[0].name=estate-alpha",
            "skills-gateway.estate.marketplaces[0].url=file:///tmp/estate-alpha-upstream",
            "skills-gateway.estate.marketplaces[0].sync-mode=scheduled",
            "skills-gateway.estate.grants[0].principal=estate-approver",
            "skills-gateway.estate.grants[0].role=approver",
            "skills-gateway.estate.grants[0].marketplace=estate-alpha",
            "skills-gateway.estate.grants[1].principal=estate-auditor",
            "skills-gateway.estate.grants[1].role=auditor",
            "skills-gateway.estate.webhooks[0].name=estate-hook",
            "skills-gateway.estate.webhooks[0].url=https://receiver.invalid/hook",
            "skills-gateway.estate.webhooks[0].events=marketplace.snapshot.approved",
            "skills-gateway.estate.webhooks[0].secret=${test.estate.hook-secret}",
            "skills-gateway.estate.audit-sinks[0].name=estate-siem",
            "skills-gateway.estate.audit-sinks[0].url=https://siem.invalid/ingest",
            "skills-gateway.estate.audit-sinks[0].secret=sink-secret-0123456789abcdef",
            "skills-gateway.estate.audit-sinks[0].batch-size=100",
            "skills-gateway.estate.policy-rules[0].name=estate-no-shell",
            "skills-gateway.estate.policy-rules[0].description=deny skills declaring shell tools",
            "skills-gateway.estate.policy-rules[0].expression=skills.exists(s, s.tools.exists(t,"
                    + " t.startsWith(\"Bash\"))) && snapshot.marketplace == \"estate-alpha\""
        })
class EstateReconciliationTests extends AbstractGatewayTest {

    private static final String HOOK_SECRET = "hook-secret-0123456789abcdef";
    private static final String SINK_SECRET = "sink-secret-0123456789abcdef";

    @Autowired
    private EstateReconciler reconciler;

    @Autowired
    private McpSettingsService mcpSettingsService;

    @Autowired
    private SkillsGatewayProperties properties;

    @Autowired
    private MarketplaceRegistrationService registrationService;

    @Autowired
    private RoleService roleService;

    @Autowired
    private RoleGrantRepository roleGrantRepository;

    @Autowired
    private WebhookSubscriberRepository subscriberRepository;

    @Autowired
    private AuditSinkRepository sinkRepository;

    @Autowired
    private PolicyRuleService policyRuleService;

    @Autowired
    private JdbcClient jdbc;

    /**
     * The global MCP defaults are shared by every test in the context: these tests reconcile from none,
     * including the ones the shared base turns on, and leave none behind.
     */
    @BeforeEach
    @AfterEach
    void noGlobalMcpDefaults() {
        jdbc.sql("DELETE FROM mcp_settings WHERE marketplace_id IS NULL").update();
    }

    @Test
    @SVCs({"SVC_GW_ESTATE_0001"})
    void startup_reconciliation_applies_the_declared_estate_through_the_audited_paths() {
        Marketplace alpha = marketplaceRepository.findByName("estate-alpha").orElseThrow();
        assertThat(alpha.url()).isEqualTo("file:///tmp/estate-alpha-upstream");
        assertThat(alpha.syncMode()).isEqualTo("scheduled");

        assertThat(roleService.rolesOf("estate-approver"))
                .contains(new RoleService.EffectiveRole("approver", "estate-alpha", RoleService.EffectiveRole.GRANT));
        assertThat(roleService.rolesOf("estate-auditor"))
                .contains(new RoleService.EffectiveRole("auditor", null, RoleService.EffectiveRole.GRANT));

        WebhookSubscriber hook = subscriberRepository.findByName("estate-hook").orElseThrow();
        assertThat(hook.url()).isEqualTo("https://receiver.invalid/hook");
        assertThat(hook.events()).containsExactly("marketplace.snapshot.approved");
        // The declared ${test.estate.hook-secret} placeholder resolved to the operator's value.
        assertThat(hook.secret()).isEqualTo(HOOK_SECRET);

        AuditSink siem = sinkRepository.findByName("estate-siem").orElseThrow();
        assertThat(siem.batchSize()).isEqualTo(100);
        assertThat(siem.cursorPosition()).isZero();
        assertThat(subscriberRepository
                        .findById(siem.subscriberId())
                        .orElseThrow()
                        .secret())
                .isEqualTo(SINK_SECRET);

        // Every applied change is on the ledger under its API event name with the reconciler actor.
        assertThat(ledger("marketplace-registered", EstateReconciler.ACTOR))
                .anySatisfy(entry -> assertThat(entry.get("marketplace")).isEqualTo("estate-alpha"));
        assertThat(ledger("sync-mode-changed", EstateReconciler.ACTOR))
                .anySatisfy(entry -> assertThat(entry.get("detail")).isEqualTo("scheduled"));
        assertThat(ledger("role-granted", EstateReconciler.ACTOR))
                .anySatisfy(entry -> assertThat(String.valueOf(entry.get("detail")))
                        .isEqualTo("principal=estate-approver role=approver"));
        assertThat(ledger("webhook-subscriber-created", EstateReconciler.ACTOR)).isNotEmpty();
        assertThat(ledger("audit-sink-created", EstateReconciler.ACTOR)).isNotEmpty();

        // The declared policy rule was created through the compiled, audited path and is enabled.
        PolicyRule declaredRule = policyRuleService.find("estate-no-shell").orElseThrow();
        assertThat(declaredRule.enabled()).isTrue();
        assertThat(declaredRule.createdBy()).isEqualTo(EstateReconciler.ACTOR);
        assertThat(ledger("policy-rule-created", EstateReconciler.ACTOR))
                .anySatisfy(
                        entry -> assertThat(String.valueOf(entry.get("detail"))).contains("rule=estate-no-shell"));
        // (The startup run's own report — trigger and counts — is asserted in
        // EstateStartupFailureTests, whose context runs nothing after startup; here later tests
        // legitimately overwrite the in-memory last run.)
    }

    @Test
    @SVCs({"SVC_GW_ESTATE_0007"})
    void declared_mcp_settings_are_reconciled_through_the_audited_path_and_the_rest_is_left_alone() {
        String declared = uniqueName("estate-mcp-declared");
        String untouched = uniqueName("estate-mcp-untouched");
        marketplaceRepository.register(untouched, "https://example.invalid/" + untouched + ".git", null, null);
        McpSettingsService mcp = mcpSettingsService;
        mcp.set(McpSetting.ENDPOINT, false, untouched, "set through the API", "root", null);
        long ledgerBefore = fetchLogRepository.maxId();

        Estate estate = new Estate(
                List.of(new DeclaredMarketplace(
                        declared,
                        "https://example.invalid/" + declared + ".git",
                        null,
                        null,
                        null,
                        null,
                        new DeclaredMcp(false, null))),
                null,
                null,
                null,
                null,
                new DeclaredMcp(null, false));
        EstateReconciliation first = reconciler.reconcile(estate, "api");

        assertThat(first.failed()).isZero();
        long id = marketplaceRepository.findByName(declared).orElseThrow().id();
        McpSettingsService.Resolved resolved = mcp.resolve(id);
        assertThat(resolved.endpoint().enabled()).isFalse();
        assertThat(resolved.endpoint().source()).isEqualTo(McpSettingSource.MARKETPLACE);
        // The global default the estate declared decides the global setting of a marketplace with none.
        assertThat(resolved.global().enabled()).isFalse();
        assertThat(resolved.global().source()).isEqualTo(McpSettingSource.GLOBAL);
        assertThat(mcp.resolveDefaults().global().source()).isEqualTo(McpSettingSource.GLOBAL);
        // The default for the endpoint setting was not declared, so it is still the built-in one.
        assertThat(mcp.resolveDefaults().endpoint().source()).isEqualTo(McpSettingSource.DEFAULT);

        // One ledger entry per change, as the API writes them, attributed to the reconciler.
        List<Map<String, Object>> entries = fetchLogRepository.list().stream()
                .filter(entry -> ((Number) entry.get("id")).longValue() > ledgerBefore)
                .filter(entry -> String.valueOf(entry.get("event")).startsWith("mcp-"))
                .toList();
        assertThat(entries)
                .extracting(entry -> entry.get("event") + ":" + entry.get("marketplace"))
                .containsExactlyInAnyOrder(
                        McpSettingsService.EVENT_ENDPOINT_DISABLED + ":" + declared,
                        McpSettingsService.EVENT_GLOBAL_EXCLUDED + ":-");

        // The undeclared override is untouched.
        assertThat(mcp.resolve(marketplaceRepository
                                .findByName(untouched)
                                .orElseThrow()
                                .id())
                        .endpoint()
                        .reason())
                .isEqualTo("set through the API");

        long ledgerAfterFirst = fetchLogRepository.maxId();
        EstateReconciliation second = reconciler.reconcile(estate, "api");
        assertThat(second.failed()).isZero();
        assertThat(second.updated()).isZero();
        assertThat(fetchLogRepository.maxId()).isEqualTo(ledgerAfterFirst);
    }

    /** A declared value equal to the current default is still a pin, or a later default change moves it. */
    @Test
    @SVCs({"SVC_GW_ESTATE_0007"})
    void a_declared_mcp_value_equal_to_the_default_is_pinned_against_a_later_default_change() {
        String pinned = uniqueName("estate-mcp-pinned");
        Estate estate = new Estate(
                List.of(new DeclaredMarketplace(
                        pinned,
                        "https://example.invalid/" + pinned + ".git",
                        null,
                        null,
                        null,
                        null,
                        new DeclaredMcp(true, null))),
                null,
                null,
                null,
                null,
                null);

        // Declared on while the built-in default is also on: it must still be written as an override.
        assertThat(reconciler.reconcile(estate, "api").failed()).isZero();
        long id = marketplaceRepository.findByName(pinned).orElseThrow().id();
        assertThat(mcpSettingsService.resolve(id).endpoint().source()).isEqualTo(McpSettingSource.MARKETPLACE);

        mcpSettingsService.set(McpSetting.ENDPOINT, false, null, null, "root", null);

        assertThat(mcpSettingsService.resolve(id).endpoint().enabled()).isTrue();

        // And it converges: another pass writes nothing.
        long ledger = fetchLogRepository.maxId();
        assertThat(reconciler.reconcile(estate, "api").updated()).isZero();
        assertThat(fetchLogRepository.maxId()).isEqualTo(ledger);
    }

    /** A refused URL correction fails the entry, but not before its exclusion is in force. */
    @Test
    @SVCs({"SVC_GW_ESTATE_0007"})
    void a_declared_exclusion_holds_when_the_same_entry_is_refused_and_the_default_is_widened() throws Exception {
        String excluded = uniqueName("estate-mcp-excluded");
        ingestionService.ingest(
                registrationService
                        .register(excluded, readableUpstream(), "alice")
                        .marketplace(),
                null);
        Estate estate = new Estate(
                List.of(new DeclaredMarketplace(
                        excluded,
                        "https://example.invalid/" + excluded + ".git",
                        null,
                        null,
                        null,
                        null,
                        new DeclaredMcp(null, false))),
                null,
                null,
                null,
                null,
                new DeclaredMcp(null, true));

        EstateReconciliation report = reconciler.reconcile(estate, "api");

        assertThat(actionOf(report, excluded))
                .as("its URL correction is refused")
                .isEqualTo("failed");
        assertThat(mcpSettingsService.resolveDefaults().global().enabled()).isTrue();
        McpSettingsService.Resolved resolved = mcpSettingsService.resolve(
                marketplaceRepository.findByName(excluded).orElseThrow().id());
        assertThat(resolved.global().enabled()).isFalse();
        assertThat(resolved.global().source()).isEqualTo(McpSettingSource.MARKETPLACE);
    }

    @Test
    @SVCs({"SVC_GW_ESTATE_0001"})
    void a_converged_estate_reconciles_with_zero_writes_and_zero_ledger_entries() throws Exception {
        WebhookSubscriber hookBefore =
                subscriberRepository.findByName("estate-hook").orElseThrow();
        AuditSink siemBefore = sinkRepository.findByName("estate-siem").orElseThrow();
        long ledgerHead = fetchLogRepository.maxId();

        EstateReconciliation report = reconciler.reconcile(properties.estate(), "api");

        assertThat(report.created()).isZero();
        assertThat(report.updated()).isZero();
        assertThat(report.failed()).isZero();
        assertThat(report.unchanged()).isEqualTo(6);
        assertThat(fetchLogRepository.maxId())
                .as("a no-op reconcile appends nothing to the ledger")
                .isEqualTo(ledgerHead);
        assertThat(subscriberRepository.findByName("estate-hook").orElseThrow()).isEqualTo(hookBefore);
        assertThat(sinkRepository.findByName("estate-siem").orElseThrow()).isEqualTo(siemBefore);

        // The on-demand trigger is an admin action and is itself recorded — exactly one entry.
        var root = oidcLogin().idToken(token -> token.subject("root"));
        mockMvc.perform(post("/api/v1/estate/reconcile").with(root))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trigger").value("api"))
                .andExpect(jsonPath("$.failed").value(0));
        assertThat(fetchLogRepository.maxId()).isEqualTo(ledgerHead + 1);
        assertThat(ledger("estate-reconcile-triggered", "root")).isNotEmpty();
    }

    @Test
    @SVCs({"SVC_GW_ESTATE_0001"})
    void objects_absent_from_the_declaration_are_never_touched() throws Exception {
        String survivor = uniqueName("estate-survivor");
        registrationService.register(survivor, readableUpstream(), "alice");
        RoleGrant grant = roleService.grant("estate-survivor-user", "approver", survivor, "alice");

        EstateReconciliation report = reconciler.reconcile(properties.estate(), "api");

        assertThat(report.entries()).noneMatch(entry -> survivor.equals(entry.name()));
        assertThat(marketplaceRepository.findByName(survivor)).isPresent();
        assertThat(roleGrantRepository.findById(grant.id())).isPresent();
    }

    @Test
    @SVCs({"SVC_GW_ESTATE_0002"})
    void declared_marketplaces_face_the_same_registration_gate_as_the_api() throws Exception {
        String drift = uniqueName("estate-drift");
        String original = readableUpstream();
        // A snapshot makes the stored URL its source of record; before one, the URL may be corrected.
        ingestionService.ingest(
                registrationService.register(drift, original, "alice").marketplace(), null);
        String typo = uniqueName("estate-typo");
        String typoed = readableUpstream();
        registrationService.register(typo, typoed, "alice");
        long ledgerHead = fetchLogRepository.maxId();

        String fresh = uniqueName("estate-fresh");
        Estate estate = new Estate(
                List.of(
                        new DeclaredMarketplace(
                                "estate-evil", "ssh://evil.invalid/repo.git", null, null, null, null, null),
                        new DeclaredMarketplace(
                                "catalog", "https://example.invalid/catalog.git", null, null, null, null, null),
                        new DeclaredMarketplace(
                                drift, "https://example.invalid/other.git", null, null, null, null, null),
                        new DeclaredMarketplace(
                                typo, "https://example.invalid/corrected.git", null, null, null, null, null),
                        new DeclaredMarketplace(
                                "estate-webhookmode",
                                "https://example.invalid/wh.git",
                                "webhook",
                                null,
                                null,
                                null,
                                null),
                        new DeclaredMarketplace(
                                fresh, "https://example.invalid/fresh.git", "scheduled", null, null, null, null)),
                null,
                null,
                null,
                null,
                null);

        EstateReconciliation report = reconciler.reconcile(estate, "api");

        assertThat(actionOf(report, "estate-evil")).isEqualTo("failed");
        assertThat(actionOf(report, "catalog")).isEqualTo("failed");
        assertThat(actionOf(report, drift)).isEqualTo("failed");
        assertThat(actionOf(report, "estate-webhookmode")).isEqualTo("failed");
        assertThat(actionOf(report, fresh)).isEqualTo("created");

        assertThat(marketplaceRepository.findByName("estate-evil")).isEmpty();
        assertThat(marketplaceRepository.findByName("catalog")).isEmpty();
        assertThat(marketplaceRepository.findByName("estate-webhookmode")).isEmpty();
        assertThat(marketplaceRepository.findByName(drift).orElseThrow().url())
                .as("a declared URL never rewrites the upstream of a marketplace with a snapshot")
                .isEqualTo(original);
        // Before the first snapshot it is converged, an unreadable upstream reported as at registration.
        assertThat(actionOf(report, typo)).isEqualTo("updated");
        assertThat(entryOf(report, typo).detail())
                .contains("url=https://example.invalid/corrected.git")
                .contains("upstream unreachable");
        Marketplace corrected = marketplaceRepository.findByName(typo).orElseThrow();
        assertThat(corrected.url()).isEqualTo("https://example.invalid/corrected.git");
        assertThat(corrected.registeredBy()).isEqualTo(EstateReconciler.ACTOR);
        assertThat(ledger("marketplace-url-changed", EstateReconciler.ACTOR))
                .filteredOn(entry -> typo.equals(entry.get("marketplace")))
                .singleElement()
                .satisfies(
                        entry -> assertThat(String.valueOf(entry.get("detail"))).contains(typoed));
        Marketplace created = marketplaceRepository.findByName(fresh).orElseThrow();
        assertThat(created.syncMode()).isEqualTo("scheduled");

        // Each failure is loud on the ledger; none of them wrote anything else there.
        List<Map<String, Object>> failures = ledger("estate-reconciliation-failed", EstateReconciler.ACTOR);
        assertThat(failures)
                .anySatisfy(
                        entry -> assertThat(String.valueOf(entry.get("detail"))).contains("estate-evil"));
        assertThat(failures)
                .anySatisfy(
                        entry -> assertThat(String.valueOf(entry.get("detail"))).contains("estate-webhookmode"));
        assertThat(fetchLogRepository.list().stream()
                        .filter(entry -> ((Number) entry.get("id")).longValue() > ledgerHead)
                        .filter(entry -> "marketplace-registered".equals(entry.get("event"))))
                .hasSize(1);
    }

    @Test
    @SVCs({"SVC_GW_ESTATE_0003"})
    void declared_grants_reconcile_through_the_audited_grant_path() throws Exception {
        // The startup grant took effect under enforcement: the approver reaches its marketplace's
        // ingest (which then fails upstream, 502 — authorization passed), a stranger gets 403.
        var approver = oidcLogin().idToken(token -> token.subject("estate-approver"));
        var mallory = oidcLogin().idToken(token -> token.subject("mallory"));
        mockMvc.perform(post("/api/v1/marketplaces/estate-alpha/ingest").with(mallory))
                .andExpect(status().isForbidden());
        assertThat((String) JsonPath.read(ingestViaApi("estate-alpha", approver), "$.last.outcome"))
                .isEqualTo("failed");

        // A grant may reference an API-registered marketplace; an unknown one fails in isolation.
        String apiSide = uniqueName("estate-apiside");
        registrationService.register(apiSide, readableUpstream(), "alice");
        Estate estate = new Estate(
                null,
                List.of(
                        new DeclaredGrant("estate-late", "approver", apiSide),
                        new DeclaredGrant("estate-orphan", "approver", "estate-no-such-marketplace")),
                null,
                null,
                null,
                null);

        EstateReconciliation report = reconciler.reconcile(estate, "api");
        assertThat(report.created()).isEqualTo(1);
        assertThat(report.failed()).isEqualTo(1);
        assertThat(roleService.rolesOf("estate-late"))
                .contains(new RoleService.EffectiveRole("approver", apiSide, RoleService.EffectiveRole.GRANT));
        assertThat(roleService.rolesOf("estate-orphan")).isEmpty();

        // Idempotent: the same declaration grants nothing twice.
        EstateReconciliation again = reconciler.reconcile(estate, "api");
        assertThat(again.created()).isZero();
        assertThat(roleService.rolesOf("estate-late")).hasSize(1);
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0064"})
    void a_declared_grant_with_a_malformed_principal_fails_in_isolation_even_over_a_stored_row() {
        String tag = uniqueName("estate-pv");
        String padded = " " + tag + "-padded";
        String bidi = tag + "-bidi\u202Exe.exe";
        String good = tag + "-good";
        // A row written before the rule existed: the declaration must still be reported, not "unchanged".
        roleGrantRepository.insert(padded, "auditor", null, "legacy").orElseThrow();
        long failedBefore = ledgerCount("estate-reconciliation-failed");

        EstateReconciliation report = reconciler.reconcile(
                new Estate(
                        null,
                        List.of(
                                new DeclaredGrant(padded, "auditor", null),
                                new DeclaredGrant(bidi, "auditor", null),
                                new DeclaredGrant(good, "auditor", null)),
                        null,
                        null,
                        null,
                        null),
                "api");

        assertThat(report.failed()).isEqualTo(2);
        assertThat(report.created()).isEqualTo(1);
        assertThat(report.unchanged()).isZero();
        assertThat(report.entries())
                .filteredOn(entry -> "failed".equals(entry.action()))
                .extracting(EstateReconciliation.Entry::name)
                .containsExactlyInAnyOrder(
                        " %s-padded/auditor/-".formatted(tag), "%s-bidi\\u202Exe.exe/auditor/-".formatted(tag));
        assertThat(roleService.rolesOf(bidi)).isEmpty();
        assertThat(roleService.rolesOf(good))
                .containsExactly(new RoleService.EffectiveRole("auditor", null, RoleService.EffectiveRole.GRANT));

        List<String> failures = fetchLogRepository.list().stream()
                .filter(entry -> "estate-reconciliation-failed".equals(entry.get("event")))
                .map(entry -> String.valueOf(entry.get("detail")))
                .filter(detail -> detail.contains(tag))
                .toList();
        assertThat(ledgerCount("estate-reconciliation-failed")).isEqualTo(failedBefore + 2);
        assertThat(failures).hasSize(2).noneMatch(detail -> detail.contains("\u202E"));
        assertThat(failures).anyMatch(detail -> detail.contains("\\u202E"));
    }

    @Test
    @SVCs({"SVC_GW_ESTATE_0004"})
    void declared_secrets_are_write_only_rotated_idempotently_and_floored() throws Exception {
        String first = "estate-rotate-secret-one-0123456789";
        String second = "estate-rotate-secret-two-0123456789";
        Estate v1 = new Estate(
                null,
                null,
                List.of(new DeclaredWebhook("estate-rotate", "https://rotate.invalid/hook", null, first)),
                List.of(new DeclaredAuditSink("estate-rotate-sink", "https://rotate.invalid/sink", first, 5L, 100)),
                null,
                null);
        reconciler.reconcile(v1, "api");
        WebhookSubscriber hook =
                subscriberRepository.findByName("estate-rotate").orElseThrow();
        assertThat(hook.secret()).isEqualTo(first);
        AuditSink sink = sinkRepository.findByName("estate-rotate-sink").orElseThrow();
        assertThat(sink.cursorPosition()).isEqualTo(5);

        // A changed referenced value rotates the stored secret; the ledger records it, valueless.
        Estate v2 = new Estate(
                null,
                null,
                List.of(new DeclaredWebhook("estate-rotate", "https://rotate.invalid/hook", null, second)),
                List.of(new DeclaredAuditSink("estate-rotate-sink", "https://rotate.invalid/sink", second, 999L, 200)),
                null,
                null);
        EstateReconciliation rotated = reconciler.reconcile(v2, "api");
        assertThat(rotated.updated()).isEqualTo(2);
        assertThat(subscriberRepository
                        .findByName("estate-rotate")
                        .orElseThrow()
                        .secret())
                .isEqualTo(second);
        AuditSink sinkAfter = sinkRepository.findByName("estate-rotate-sink").orElseThrow();
        assertThat(subscriberRepository
                        .findById(sinkAfter.subscriberId())
                        .orElseThrow()
                        .secret())
                .isEqualTo(second);
        assertThat(sinkAfter.batchSize()).isEqualTo(200);
        assertThat(sinkAfter.cursorPosition())
                .as("the cursor is runtime progress: set at creation, never reconciled")
                .isEqualTo(5);
        assertThat(ledger("webhook-subscriber-updated", EstateReconciler.ACTOR)).isNotEmpty();
        assertThat(ledger("audit-sink-updated", EstateReconciler.ACTOR)).isNotEmpty();

        // The same declaration again writes nothing.
        long ledgerHead = fetchLogRepository.maxId();
        EstateReconciliation converged = reconciler.reconcile(v2, "api");
        assertThat(converged.updated()).isZero();
        assertThat(fetchLogRepository.maxId()).isEqualTo(ledgerHead);

        // Blank and too-short secrets are refused before anything is written.
        Estate weak = new Estate(
                null,
                null,
                List.of(
                        new DeclaredWebhook("estate-weak", "https://rotate.invalid/hook", null, " "),
                        new DeclaredWebhook("estate-short", "https://rotate.invalid/hook", null, "tooshort")),
                List.of(new DeclaredAuditSink("estate-weak-sink", "https://rotate.invalid/sink", "short", null, null)),
                null,
                null);
        EstateReconciliation refused = reconciler.reconcile(weak, "api");
        assertThat(refused.failed()).isEqualTo(3);
        assertThat(subscriberRepository.findByName("estate-weak")).isEmpty();
        assertThat(subscriberRepository.findByName("estate-short")).isEmpty();
        assertThat(sinkRepository.findByName("estate-weak-sink")).isEmpty();

        // No secret value ever reaches the ledger or the report.
        assertThat(fetchLogRepository.list().toString()).doesNotContain(first).doesNotContain(second);
        assertThat(rotated.toString()).doesNotContain(first).doesNotContain(second);
        String reportJson = mockMvc.perform(
                        get("/api/v1/estate").with(oidcLogin().idToken(token -> token.subject("root"))))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(reportJson).doesNotContain(first).doesNotContain(second).doesNotContain(HOOK_SECRET);
    }

    /**
     * A new subscribable event is not a new estate object type: what an operator declares is a
     * subscriber, and its filter is validated against the same event registry the API uses
     * (GW_ESTATE_0004, GW_WEBHOOK_0006). So the day the event exists it is declarable — and a typo in it is still
     * a reconciliation failure rather than a filter that silently receives nothing.
     */
    @Test
    @SVCs({"SVC_GW_WEBHOOK_0006"})
    void a_declared_subscriber_may_filter_on_the_approval_pending_event() {
        String declared = uniqueName("estate-pending");
        String typo = uniqueName("estate-pending-typo");
        Estate estate = new Estate(
                null,
                null,
                List.of(
                        new DeclaredWebhook(
                                declared,
                                "https://pending.invalid/hook",
                                List.of(WebhookEvent.SNAPSHOT_APPROVAL_PENDING, "marketplace.snapshot.approved"),
                                "estate-pending-secret-0123456789"),
                        new DeclaredWebhook(
                                typo,
                                "https://pending.invalid/hook",
                                List.of("snapshot.approval-pending"),
                                "estate-pending-secret-0123456789")),
                null,
                null,
                null);

        EstateReconciliation report = reconciler.reconcile(estate, "api");

        assertThat(actionOf(report, declared)).isEqualTo("created");
        assertThat(subscriberRepository.findByName(declared).orElseThrow().events())
                .containsExactly(WebhookEvent.SNAPSHOT_APPROVAL_PENDING, "marketplace.snapshot.approved");
        assertThat(actionOf(report, typo)).isEqualTo("failed");
        assertThat(entryOf(report, typo).detail()).contains("unknown event");
        assertThat(subscriberRepository.findByName(typo)).isEmpty();
    }

    @Test
    @SVCs({"SVC_GW_ESTATE_0005"})
    void a_failing_entry_is_isolated_and_the_report_is_answerable_by_role() throws Exception {
        String good = uniqueName("estate-isolated");
        Estate estate = new Estate(
                List.of(
                        new DeclaredMarketplace(
                                "estate-broken", "ssh://evil.invalid/repo.git", null, null, null, null, null),
                        new DeclaredMarketplace(
                                good, "https://example.invalid/good.git", null, null, null, null, null)),
                null,
                null,
                null,
                null,
                null);
        EstateReconciliation report = reconciler.reconcile(estate, "api");
        assertThat(report.failed()).isEqualTo(1);
        assertThat(report.created()).isEqualTo(1);
        assertThat(marketplaceRepository.findByName(good)).isPresent();
        assertThat(entryOf(report, "estate-broken").detail()).contains("scheme");

        // The report endpoint answers auditors and admins and refuses roleless sessions; the
        // trigger endpoint refuses non-admins (the full walk lives in RoleEnforcementTests).
        var auditor = oidcLogin().idToken(token -> token.subject("estate-auditor"));
        var mallory = oidcLogin().idToken(token -> token.subject("mallory"));
        mockMvc.perform(get("/api/v1/estate").with(auditor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries").isArray());
        mockMvc.perform(get("/api/v1/estate").with(mallory)).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/estate/reconcile").with(auditor)).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/estate/reconcile").with(mallory)).andExpect(status().isForbidden());
    }

    @Test
    @SVCs({"SVC_GW_APPROVAL_0006"})
    void declared_policy_rules_reconcile_through_the_compiled_audited_path() {
        String fresh = uniqueName("estate-rule");
        String broken = uniqueName("estate-rule-broken");
        Estate estate = new Estate(
                null,
                null,
                null,
                null,
                List.of(
                        new DeclaredPolicyRule(fresh, "fixture", "snapshot.marketplace == \"nowhere\"", null),
                        new DeclaredPolicyRule(broken, "fixture", "skills.exists(s,", null)),
                null);

        EstateReconciliation report = reconciler.reconcile(estate, "api");
        assertThat(actionOf(report, fresh)).isEqualTo("created");
        assertThat(actionOf(report, broken)).isEqualTo("failed");
        assertThat(entryOf(report, broken).detail()).contains("compile");
        assertThat(policyRuleService.find(fresh)).isPresent();
        assertThat(policyRuleService.find(broken))
                .as("a non-compiling declared expression is never stored")
                .isEmpty();

        // Converged: the identical declaration writes nothing.
        Estate converged = new Estate(
                null,
                null,
                null,
                null,
                List.of(new DeclaredPolicyRule(fresh, "fixture", "snapshot.marketplace == \"nowhere\"", null)),
                null);
        EstateReconciliation again = reconciler.reconcile(converged, "api");
        assertThat(actionOf(again, fresh)).isEqualTo("unchanged");

        // Drift converges through the audited update path.
        Estate drifted = new Estate(
                null,
                null,
                null,
                null,
                List.of(new DeclaredPolicyRule(fresh, "fixture", "snapshot.marketplace == \"elsewhere\"", false)),
                null);
        EstateReconciliation updated = reconciler.reconcile(drifted, "api");
        assertThat(actionOf(updated, fresh)).isEqualTo("updated");
        PolicyRule stored = policyRuleService.find(fresh).orElseThrow();
        assertThat(stored.expression()).isEqualTo("snapshot.marketplace == \"elsewhere\"");
        assertThat(stored.enabled()).isFalse();
        assertThat(ledger("policy-rule-updated", EstateReconciler.ACTOR))
                .anySatisfy(
                        entry -> assertThat(String.valueOf(entry.get("detail"))).contains("rule=" + fresh));
    }

    // ---------------------------------------------------------------- helpers

    @Test
    @SVCs({"SVC_GW_INGEST_0041"})
    void a_declared_marketplace_with_an_unreachable_upstream_is_registered_and_reported() throws Exception {
        int closed;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            closed = socket.getLocalPort();
        }
        String unreachable = uniqueName("estate-down");
        String reachable = uniqueName("estate-up");
        Estate estate = new Estate(
                List.of(
                        new DeclaredMarketplace(
                                unreachable,
                                "http://127.0.0.1:%d/acme/skills.git".formatted(closed),
                                null,
                                null,
                                null,
                                null,
                                null),
                        new DeclaredMarketplace(reachable, readableUpstream(), null, null, null, null, null)),
                null,
                null,
                null,
                null,
                null);

        EstateReconciliation report = reconciler.reconcile(estate, "api");

        assertThat(actionOf(report, unreachable)).isEqualTo("created");
        assertThat(entryOf(report, unreachable).detail())
                .contains("upstream")
                .contains(dev.skillsgateway.server.ingestion.UpstreamFailure.UNREACHABLE);
        assertThat(actionOf(report, reachable)).isEqualTo("created");
        assertThat(marketplaceRepository.findByName(unreachable)).isPresent();
        assertThat(marketplaceRepository.findByName(reachable)).isPresent();
        assertThat(ledger("marketplace-upstream-unreachable", EstateReconciler.ACTOR))
                .anySatisfy(entry -> {
                    assertThat(entry.get("marketplace")).isEqualTo(unreachable);
                    assertThat(String.valueOf(entry.get("detail")))
                            .contains(dev.skillsgateway.server.ingestion.UpstreamFailure.UNREACHABLE);
                });
        assertThat(ledger("marketplace-upstream-unreachable", EstateReconciler.ACTOR))
                .noneMatch(entry -> reachable.equals(entry.get("marketplace")));
    }

    /** A clone URL registration can read: registration checks it (GW_INGEST_0040). */
    private static String readableUpstream() throws Exception {
        return createUpstream(DEFAULT_MANIFEST).toUri().toString();
    }

    private String actionOf(EstateReconciliation report, String name) {
        return entryOf(report, name).action();
    }

    private EstateReconciliation.Entry entryOf(EstateReconciliation report, String name) {
        return report.entries().stream()
                .filter(entry -> name.equals(entry.name()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no report entry named " + name));
    }

    private List<Map<String, Object>> ledger(String event, String actor) {
        return fetchLogRepository.list().stream()
                .filter(entry -> event.equals(entry.get("event")))
                .filter(entry -> actor.equals(entry.get("principal")))
                .toList();
    }
}
