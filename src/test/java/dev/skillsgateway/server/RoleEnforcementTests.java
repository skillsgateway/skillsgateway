package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.skillsgateway.server.vetting.Waiver;
import dev.skillsgateway.server.vetting.WaiverScope;
import dev.skillsgateway.server.vetting.WaiverService;
import io.github.reqstool.annotations.SVCs;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Role enforcement (GW_AUTH_0010–GW_AUTH_0013, GW_AUTH_0025): its own context — and therefore its own database —
 * with one configuration-bootstrapped admin, so no grant here can leak into another suite and vice
 * versa. It names its own admin rather than inheriting the base class's, which is also what keeps
 * the deny-by-default walk below honest: the principal it drives is not an admin here.
 */
@TestPropertySource(properties = {"skills-gateway.roles.admins=root"})
class RoleEnforcementTests extends AbstractGatewayTest {

    private static final ObjectMapper MAPPER = new JsonMapper();

    @Autowired
    private WaiverService waiverService;

    /**
     * Every REST API mutation route there is, by classification. The deny-by-default walk below
     * asserts this list equals the running application's own route table, so an endpoint added
     * without a deliberate entry here — and a matching {@code require*} call — fails the suite
     * rather than shipping unprotected.
     */
    private static final Set<String> ROLE_GATED_MUTATIONS = Set.of(
            "POST /api/v1/marketplaces",
            "DELETE /api/v1/marketplaces/{name}",
            "PUT /api/v1/marketplaces/{name}/url",
            "PUT /api/v1/marketplaces/{name}/sync",
            "POST /api/v1/catalog/rebuild",
            "DELETE /api/v1/snapshots/{id}",
            "POST /api/v1/snapshots/{id}/restore",
            "POST /api/v1/retention/evaluate",
            "POST /api/v1/retention/compact",
            "POST /api/v1/webhooks",
            "DELETE /api/v1/webhooks/{id}",
            "POST /api/v1/audit/sinks",
            "DELETE /api/v1/audit/sinks/{id}",
            "PUT /api/v1/audit/sinks/{id}/cursor",
            "POST /api/v1/roles",
            "DELETE /api/v1/roles/{id}",
            "POST /api/v1/estate/reconcile",
            "POST /api/v1/marketplaces/{name}/ingest",
            "POST /api/v1/snapshots/{id}/approve",
            "POST /api/v1/snapshots/{id}/reject",
            "POST /api/v1/snapshots/{id}/revoke",
            "POST /api/v1/snapshots/{id}/revet",
            "POST /api/v1/marketplaces/{name}/revet",
            "POST /api/v1/snapshots/{id}/waivers",
            "DELETE /api/v1/waivers/{id}",
            "POST /api/v1/policy/rules",
            "PUT /api/v1/policy/rules/{name}",
            "DELETE /api/v1/policy/rules/{name}",
            // The administrative vetter on/off switch (GW_VETTING_0029): admin-only, so it walks with
            // the role-gated mutations and is denied to every non-admin.
            "PUT /api/v1/vetting/vetters/{name}/toggle",
            // A marketplace's automatic approval and its exemption (GW_APPROVAL_0044.1, GW_APPROVAL_0044.3):
            // the switch that publishes with no person, so administrator-only.
            "PUT /api/v1/marketplaces/{name}/auto-approval",
            "DELETE /api/v1/marketplaces/{name}/auto-approval/exemption",
            // Withdrawing every automatic approval since a time (GW_APPROVAL_0044.14), as revoke is.
            "POST /api/v1/auto-approval/withdraw",
            "PUT /api/v1/vetting/chain-mode",
            "PUT /api/v1/vetting/chain-order",
            // The estate-wide form of the same three settings (GW_VETTING_0037), and the only way to
            // remove an override (GW_VETTING_0036): the sharpest form of an admin-only control.
            "POST /api/v1/vetting/chain-settings/bulk",
            // The MCP settings and their bulk edit (GW_FACADE_0039, GW_FACADE_0040): which marketplaces a
            // second serving surface exposes is administrator judgement.
            "PUT /api/v1/mcp/settings",
            "POST /api/v1/mcp/settings/bulk",
            "PUT /api/v1/marketplaces/{name}/mcp",
            // Reconciling the read-only forge mirror (GW_FACADE_0027): admin-only for the same reason its
            // drift report is, and the route that actually exercises the push credential — if the
            // report is reserved, the button that acts on it cannot be less so.
            "POST /api/v1/mirror/reconcile",
            // Read-only by contract, but a POST and approver-gated: it walks as a mutation.
            "POST /api/v1/policy/playground");

    /**
     * Owner-scoped by design (GW_AUTH_0010): a session's own tokens need no role. A session-derived
     * credential (GW_AUTH_0018) is the same thing — it grants the session's own principal exactly what
     * that principal could already ask for, with a shorter life and no publication authority — so
     * it belongs here rather than behind a role.
     */
    private static final Set<String> OWNER_SCOPED_MUTATIONS = Set.of(
            "POST /api/v1/tokens",
            "POST /api/v1/tokens/session",
            "POST /api/v1/tokens/{id}/rotate",
            // Changing the marketplaces of your own live token (GW_AUTH_0083): no role, scoped to the owner.
            "PATCH /api/v1/tokens/{id}",
            "DELETE /api/v1/tokens/{id}");

    /**
     * Machine credential provisioning (GW_AUTH_0023): admin-only whether or not enforcement is enabled,
     * so it walks with the role-gated mutations here and is asserted separately, in
     * {@code MachineCredentialAdminTests}, with the flag off — which is the state the check
     * actually exists for.
     */
    private static final Set<String> ALWAYS_ADMIN_MUTATIONS = Set.of(
            "POST /api/v1/tokens/machine",
            "POST /api/v1/tokens/machine/{id}/rotate",
            // Changing a credential's API scopes (GW_AUTH_0084): admin-only like provisioning one.
            "PATCH /api/v1/tokens/machine/{id}",
            "DELETE /api/v1/tokens/machine/{id}",
            // Revoking another principal's personal tokens (GW_AUTH_0055), admin-only like the above.
            "DELETE /api/v1/tokens/principals/{principal}");

    /** The ledger and the operational listings: auditor-or-admin reads (GW_AUTH_0012). */
    private static final Set<String> PRIVILEGED_READS = Set.of(
            // Where the only copy of a former hosted marketplace's source sits on the gateway's disk
            // (GW_AUTH_0091): an administrator's notice, so admin-only and skipped by the auditor walk.
            // Temporary, removed with FormerHostedRepositories.
            "GET /api/v1/storage/former-hosted-repositories",
            // Admin-only rather than an auditor read: it lists control-plane credentials, and it
            // is admin-only whether or not enforcement is enabled (GW_AUTH_0023). The auditor walk
            // below skips it for the same reason it skips grant administration.
            "GET /api/v1/tokens/machine",
            // The scopes a machine credential may be given (GW_AUTH_0076): admin-only for the same
            // reason, and skipped by the auditor walk likewise.
            "GET /api/v1/tokens/machine/scopes",
            // Another principal's personal tokens (GW_AUTH_0055): admin-only, skipped by the auditor walk.
            "GET /api/v1/tokens/principals/{principal}",
            "GET /api/v1/audit",
            "GET /api/v1/audit/export",
            "GET /api/v1/audit/sinks",
            "GET /api/v1/adoption",
            "GET /api/v1/adoption/staleness",
            "GET /api/v1/adoption/presence",
            "GET /api/v1/adoption/loads",
            "GET /api/v1/webhooks",
            "GET /api/v1/webhooks/events",
            "GET /api/v1/webhooks/deliveries",
            "GET /api/v1/retention/candidates",
            "GET /api/v1/roles",
            "GET /api/v1/estate",
            "GET /api/v1/policy/rules",
            // The vetter settings are admin-only, not an auditor read (GW_VETTING_0029): the switch that
            // governs the vetting chain is not shown to marketplace-scoped approvers or auditors.
            "GET /api/v1/vetting/vetter-toggles",
            "GET /api/v1/vetting/chain-settings",
            "GET /api/v1/marketplaces/{name}/vetting-chain-settings",
            // A marketplace's effective chain is the same settings resolved (GW_VETTING_0029.5), so it
            // sits behind the same administrator check: reporting which vetters an approver's
            // own marketplace runs is reporting the settings themselves.
            "GET /api/v1/marketplaces/{name}/vetting-chain",
            // The same settings one resolution level up (GW_VETTING_0035): what a marketplace with no
            // override runs is the global setting itself, so it sits behind the same check.
            "GET /api/v1/vetting/global-chain",
            "GET /api/v1/vetting/global-chain-settings",
            // The estate-wide MCP settings (GW_FACADE_0039): administrator-only, like the writes.
            "GET /api/v1/mcp/settings",
            // The forge mirror's drift report (GW_FACADE_0023) is admin-only too: it names an outbound
            // integration target and the state of its credential's last use, which is deployment
            // infrastructure rather than a record of what the gateway served to whom.
            "GET /api/v1/mirror/drift");

    /**
     * Reads scoped to the snapshot's own marketplace (GW_AUTH_0011): an approver of it, or an
     * admin. Not auditor reads — an auditor is refused these, which the auditor walk asserts.
     * These name identities or expose the pinned content itself, so they are the same judgement as
     * deciding on the snapshot rather than part of browsing it.
     */
    private static final Set<String> APPROVER_SCOPED_READS = Set.of(
            "GET /api/v1/snapshots/{id}/diff",
            "GET /api/v1/snapshots/{id}/file",
            "GET /api/v1/snapshots/{id}/files",
            "GET /api/v1/snapshots/{id}/tree",
            "GET /api/v1/snapshots/{id}/fetchers");

    /** A session's own things: open to any authenticated session, scoped to that session. */
    private static final Set<String> OWNER_SCOPED_READS = Set.of("GET /api/v1/me", "GET /api/v1/tokens");

    /** The browsing surface: what the portal is for, open to any authenticated session. */
    private static final Set<String> OPEN_READS = Set.of(
            "GET /api/v1/catalog",
            "GET /api/v1/marketplaces",
            // The ingest status is the last-ingest record the marketplace list already shows, plus the
            // stage of one in progress; it starts nothing.
            "GET /api/v1/marketplaces/{name}/ingest",
            "GET /api/v1/marketplaces/{name}/waivers",
            "GET /api/v1/snapshots/{id}/content",
            "GET /api/v1/snapshots/{id}/content-diff",
            "GET /api/v1/snapshots/{id}/licenses",
            "GET /api/v1/snapshots/{id}/provenance",
            "GET /api/v1/snapshots/{id}/vetting",
            // Eligibility is a read of the same browsing surface, not a step toward approving: it
            // reports whether the cooling-off window has passed, and approve itself stays
            // role-gated. Classified here so that stays a decision rather than an omission.
            "GET /api/v1/snapshots/{id}/release-age",
            "GET /api/v1/snapshots/{id}/four-eyes",
            // What an approval would meet from the name-collision rule; it decides nothing, and the
            // incumbents it names are marketplaces and plugin names the catalog already shows.
            "GET /api/v1/snapshots/{id}/name-collisions",
            // What an automatic approval would decide (GW_APPROVAL_0044.12): the vetting and release-age
            // reads' facts again, naming no identity; it writes nothing and approves nothing.
            "GET /api/v1/snapshots/{id}/auto-approval",
            // A marketplace's automatic approval (GW_APPROVAL_0044.15): shown on its Settings page to anyone
            // who can see it, so automatic approval is never invisible; setting it stays admin-only.
            "GET /api/v1/marketplaces/{name}/auto-approval",
            // A marketplace's MCP settings (GW_FACADE_0039): on its Settings page for anyone who can see it.
            "GET /api/v1/marketplaces/{name}/mcp");

    @Test
    @SVCs({"SVC_GW_AUTH_0010"})
    void a_no_role_session_is_refused_every_mutation_and_privileged_read_but_keeps_browsing_and_tokens()
            throws Exception {
        // Both walks are asserted complete against the application's own route table first: an
        // endpoint this test does not know about is a failure, not a blind spot. Reads are derived
        // as well as mutations (GW_AUTH_0010), so a new read cannot ship classified by silence —
        // which is how the blast-radius report came to be readable by anyone at all.
        assertThat(mutationRoutesFromTheRouteTable())
                .containsExactlyInAnyOrderElementsOf(
                        union(union(ROLE_GATED_MUTATIONS, OWNER_SCOPED_MUTATIONS), ALWAYS_ADMIN_MUTATIONS));
        assertThat(readRoutesFromTheRouteTable())
                .containsExactlyInAnyOrderElementsOf(
                        union(union(PRIVILEGED_READS, APPROVER_SCOPED_READS), union(OWNER_SCOPED_READS, OPEN_READS)));

        var mallory = oidcLogin().idToken(token -> token.subject("mallory"));
        for (String route : union(ROLE_GATED_MUTATIONS, ALWAYS_ADMIN_MUTATIONS)) {
            mockMvc.perform(request(route).with(mallory)).andExpect(status().isForbidden());
        }
        for (String route : PRIVILEGED_READS) {
            mockMvc.perform(request(route).with(mallory)).andExpect(status().isForbidden());
        }

        Registered fixture = registerAndIngest(uniqueName("rolewalk"), createUpstream(DEFAULT_MANIFEST));
        String snapshotId = Long.toString(fixture.snapshot().id());
        String marketplace = fixture.marketplace().name();

        // Against a real snapshot, so the refusal is the guard and not a 404 wearing its clothes.
        for (String route : APPROVER_SCOPED_READS) {
            mockMvc.perform(request(route, snapshotId, marketplace).with(mallory))
                    .andExpect(status().isForbidden());
        }

        // The browsing surface stays open: it is what the portal is for.
        for (String route : union(OPEN_READS, OWNER_SCOPED_READS)) {
            mockMvc.perform(request(route, snapshotId, marketplace).with(mallory))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(get("/api/v1/me").with(mallory))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles").isEmpty());

        // A session's own tokens keep working end to end.
        String tokenBody = mockMvc.perform(post("/api/v1/tokens")
                        .with(mallory)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"walk-token\"}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        long tokenId = MAPPER.readTree(tokenBody).get("id").asLong();
        // Rotation retires the old token and issues a new one; the delete targets the successor.
        String rotated = mockMvc.perform(
                        post("/api/v1/tokens/{id}/rotate", tokenId).with(mallory))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        mockMvc.perform(delete(
                                "/api/v1/tokens/{id}",
                                MAPPER.readTree(rotated).get("id").asLong())
                        .with(mallory))
                .andExpect(status().isNoContent());
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0011"})
    void an_approver_acts_on_its_marketplace_and_is_refused_every_other_including_by_id() throws Exception {
        var root = oidcLogin().idToken(token -> token.subject("root"));
        String bobName = "bob-" + uniqueName("p");
        var bob = oidcLogin().idToken(token -> token.subject(bobName));

        String nameA = uniqueName("scope-a");
        String nameB = uniqueName("scope-b");
        Path upstreamA = createUpstream(DEFAULT_MANIFEST);
        Registered a = registerAndIngest(nameA, upstreamA);
        Registered b = registerAndIngest(nameB, createUpstream(DEFAULT_MANIFEST));

        grant(root, bobName, "approver", nameA);

        // The whole approver surface works on A...
        mockMvc.perform(post("/api/v1/snapshots/{id}/approve", a.snapshot().id())
                        .with(bob))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/snapshots/{id}/waivers", a.snapshot().id())
                        .with(bob)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ruleId\": \"aws-access-key-id\", \"scope\": \"path\","
                                + " \"path\": \"plugins/hello\", \"justification\": \"scoping test\","
                                + " \"expiresAt\": \"" + java.time.Instant.now().plus(java.time.Duration.ofDays(30))
                                + "\"}"))
                .andExpect(status().isCreated());
        String waiversOfA = mockMvc.perform(
                        get("/api/v1/marketplaces/{name}/waivers", nameA).with(bob))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        long waiverOnA = MAPPER.readTree(waiversOfA).get(0).get("id").asLong();
        mockMvc.perform(delete("/api/v1/waivers/{id}", waiverOnA).with(bob)).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/snapshots/{id}/revet", a.snapshot().id()).with(bob))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/marketplaces/{name}/revet", nameA).with(bob))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/snapshots/{id}/fetchers", a.snapshot().id())
                        .with(bob))
                .andExpect(status().isOk());
        addUpstreamCommit(upstreamA, "reject-me");
        String heldOnA = ingestViaApi(nameA, bob);
        mockMvc.perform(post(
                                "/api/v1/snapshots/{id}/reject",
                                MAPPER.readTree(heldOnA).at("/last/snapshotId").asLong())
                        .with(bob))
                .andExpect(status().isOk());

        // ...and none of it works on B — not by name, and not through a bare id (no confused
        // deputy: the owning marketplace is resolved from the addressed resource, GW_AUTH_0011).
        long bSnapshot = b.snapshot().id();
        Waiver waiverOnB = waiverService.create(
                bSnapshot,
                "aws-access-key-id",
                WaiverScope.PATH,
                "plugins/hello",
                "arranged for the cross-marketplace denial",
                Instant.now().plus(java.time.Duration.ofDays(30)),
                "root");
        mockMvc.perform(post("/api/v1/marketplaces/{name}/ingest", nameB).with(bob))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/snapshots/{id}/approve", bSnapshot).with(bob))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/snapshots/{id}/reject", bSnapshot).with(bob))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/snapshots/{id}/revet", bSnapshot).with(bob))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/snapshots/{id}/fetchers", bSnapshot).with(bob))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/marketplaces/{name}/revet", nameB).with(bob))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/snapshots/{id}/waivers", bSnapshot)
                        .with(bob)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/v1/waivers/{id}", waiverOnB.id()).with(bob))
                .andExpect(status().isForbidden());
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0012"})
    void an_auditor_reads_the_ledger_and_listings_and_is_refused_every_mutation() throws Exception {
        var root = oidcLogin().idToken(token -> token.subject("root"));
        String carolName = "carol-" + uniqueName("p");
        var carol = oidcLogin().idToken(token -> token.subject(carolName));
        grant(root, carolName, "auditor", null);

        for (String route : PRIVILEGED_READS) {
            if (route.equals("GET /api/v1/roles")
                    || route.equals("GET /api/v1/tokens/machine")
                    || route.equals("GET /api/v1/tokens/machine/scopes")
                    || route.equals("GET /api/v1/tokens/principals/{principal}")
                    || route.equals("GET /api/v1/vetting/vetter-toggles")
                    || route.equals("GET /api/v1/vetting/chain-settings")
                    || route.equals("GET /api/v1/marketplaces/{name}/vetting-chain")
                    || route.equals("GET /api/v1/marketplaces/{name}/vetting-chain-settings")
                    || route.equals("GET /api/v1/vetting/global-chain")
                    || route.equals("GET /api/v1/vetting/global-chain-settings")
                    || route.equals("GET /api/v1/mcp/settings")
                    || route.equals("GET /api/v1/mirror/drift")
                    || route.equals("GET /api/v1/storage/former-hosted-repositories")) {
                // Grant administration (GW_AUTH_0013), the machine-credential listing (GW_AUTH_0023), the
                // vetter settings (GW_VETTING_0029), the chain mode and order (GW_VETTING_0032,
                // GW_VETTING_0033), the MCP settings (GW_FACADE_0039), the mirror's drift report (GW_FACADE_0023) and
                // the former hosted
                // repositories (GW_AUTH_0091) are admin-only, not auditor reads.
                continue;
            }
            mockMvc.perform(request(route).with(carol)).andExpect(status().isOk());
        }
        mockMvc.perform(get("/api/v1/roles").with(carol)).andExpect(status().isForbidden());

        // An auditor is not an approver, and the reads scoped to a marketplace stay shut to one
        // (GW_AUTH_0011). The blast-radius report is the case that matters: the same facts reach an
        // auditor through the ledger on /api/audit, which is the read this role exists for.
        for (String route : APPROVER_SCOPED_READS) {
            mockMvc.perform(request(route).with(carol)).andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/v1/tokens/machine").with(carol)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/tokens/principals/{principal}", carolName).with(carol))
                .andExpect(status().isForbidden());
        for (String route : union(ROLE_GATED_MUTATIONS, ALWAYS_ADMIN_MUTATIONS)) {
            mockMvc.perform(request(route).with(carol)).andExpect(status().isForbidden());
        }
    }

    /**
     * The snapshot preview reads return raw held quarantine content — a step beyond the open
     * metadata reads — so they are approver-scoped (GW_INGEST_0015): denied to a no-role session and to
     * an auditor, allowed to the owning approver and to an admin, and denied cross-marketplace
     * through a bare snapshot id exactly like the approver mutations (GW_AUTH_0011's resolver).
     */
    @Test
    @SVCs({"SVC_GW_INGEST_0015"})
    void preview_reads_are_denied_without_an_approver_grant_for_the_owning_marketplace() throws Exception {
        var root = oidcLogin().idToken(token -> token.subject("root"));
        var mallory = oidcLogin().idToken(token -> token.subject("mallory"));
        String frankName = "frank-" + uniqueName("p");
        var frank = oidcLogin().idToken(token -> token.subject(frankName));
        String graceName = "grace-" + uniqueName("p");
        var grace = oidcLogin().idToken(token -> token.subject(graceName));

        String nameA = uniqueName("preview-a");
        Registered a = registerAndIngest(nameA, createUpstream(DEFAULT_MANIFEST));
        Registered b = registerAndIngest(uniqueName("preview-b"), createUpstream(DEFAULT_MANIFEST));
        grant(root, frankName, "approver", nameA);
        grant(root, graceName, "auditor", null);

        long onA = a.snapshot().id();
        long onB = b.snapshot().id();
        // No role, and read-only auditor: refused — the auditor's charter is the ledger and the
        // listings (GW_AUTH_0012), not held content.
        for (var session : List.of(mallory, grace)) {
            mockMvc.perform(get("/api/v1/snapshots/{id}/files", onA).with(session))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/snapshots/{id}/file", onA)
                            .param("path", MANIFEST_PATH)
                            .with(session))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/snapshots/{id}/diff", onA).with(session))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/snapshots/{id}/tree", onA).with(session))
                    .andExpect(status().isForbidden());
        }
        // The owning approver and the admin read; the same approver is refused another
        // marketplace's snapshot through its bare id.
        for (var session : List.of(frank, root)) {
            mockMvc.perform(get("/api/v1/snapshots/{id}/files", onA).with(session))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/api/v1/snapshots/{id}/file", onA)
                            .param("path", MANIFEST_PATH)
                            .with(session))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/api/v1/snapshots/{id}/diff", onA).with(session))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/api/v1/snapshots/{id}/tree", onA).with(session))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(get("/api/v1/snapshots/{id}/files", onB).with(frank)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/snapshots/{id}/file", onB)
                        .param("path", MANIFEST_PATH)
                        .with(frank))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/snapshots/{id}/diff", onB).with(frank)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/snapshots/{id}/tree", onB).with(frank)).andExpect(status().isForbidden());
    }

    /**
     * The playground evaluates real quarantine-backed facts, so it is scoped exactly like the
     * approval it rehearses (GW_APPROVAL_0009): the owning approver and the admin may test expressions,
     * a foreign approver reached through the bare snapshot id is refused, and rule management
     * stays admin-only while the listing answers auditors (GW_APPROVAL_0006).
     */
    @Test
    @SVCs({"SVC_GW_APPROVAL_0006", "SVC_GW_APPROVAL_0009"})
    void the_playground_is_approver_scoped_and_rule_management_admin_only() throws Exception {
        var root = oidcLogin().idToken(token -> token.subject("root"));
        String henryName = "henry-" + uniqueName("p");
        var henry = oidcLogin().idToken(token -> token.subject(henryName));
        String ivyName = "ivy-" + uniqueName("p");
        var ivy = oidcLogin().idToken(token -> token.subject(ivyName));

        String nameA = uniqueName("policy-a");
        Registered a = registerAndIngest(nameA, createUpstream(DEFAULT_MANIFEST));
        Registered b = registerAndIngest(uniqueName("policy-b"), createUpstream(DEFAULT_MANIFEST));
        grant(root, henryName, "approver", nameA);
        grant(root, ivyName, "auditor", null);

        String playground = "{\"snapshotId\": %d, \"expression\": \"true\"}"
                .formatted(a.snapshot().id());
        mockMvc.perform(post("/api/v1/policy/playground")
                        .with(henry)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(playground))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(true));
        mockMvc.perform(post("/api/v1/policy/playground")
                        .with(root)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(playground))
                .andExpect(status().isOk());
        // The auditor reads listings, never quarantine-backed facts; the foreign snapshot is
        // refused through its bare id exactly like the approval it rehearses.
        mockMvc.perform(post("/api/v1/policy/playground")
                        .with(ivy)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(playground))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/policy/playground")
                        .with(henry)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"snapshotId\": %d, \"expression\": \"true\"}"
                                .formatted(b.snapshot().id())))
                .andExpect(status().isForbidden());

        // Rule management is admin-only; the listing answers the auditor.
        mockMvc.perform(post("/api/v1/policy/rules")
                        .with(henry)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"walk-rule\", \"expression\": \"true\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/policy/rules").with(ivy)).andExpect(status().isOk());
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0013"})
    void grants_are_admin_only_validated_audited_and_cannot_revoke_a_config_admin() throws Exception {
        var root = oidcLogin().idToken(token -> token.subject("root"));
        var dave = oidcLogin().idToken(token -> token.subject("dave-" + uniqueName("p")));
        String erin = "erin-" + uniqueName("p");
        String marketplace = uniqueName("grants");
        registerAndIngest(marketplace, createUpstream(DEFAULT_MANIFEST));

        // Not an admin: cannot grant, cannot read the grants.
        mockMvc.perform(post("/api/v1/roles")
                        .with(dave)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantJson(erin, "admin", null)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/roles").with(dave)).andExpect(status().isForbidden());

        // Malformed grants are refused with the exact reasons the API documents.
        postGrant(root, grantJson(erin, "owner", null)).andExpect(status().isUnprocessableContent());
        postGrant(root, grantJson(erin, "approver", null)).andExpect(status().isUnprocessableContent());
        postGrant(root, grantJson(erin, "auditor", marketplace)).andExpect(status().isUnprocessableContent());
        postGrant(root, grantJson(erin, "approver", "does-not-exist")).andExpect(status().isNotFound());
        postGrant(root, "{\"role\": \"auditor\"}").andExpect(status().isUnprocessableContent());

        // A grant lands on the ledger; the identical grant again is a conflict.
        String created = postGrant(root, grantJson(erin, "approver", marketplace))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        long grantId = MAPPER.readTree(created).get("id").asLong();
        postGrant(root, grantJson(erin, "approver", marketplace)).andExpect(status().isConflict());
        assertThat(ledgerEntries("role-granted", erin)).anySatisfy(entry -> {
            assertThat(entry.get("principal")).isEqualTo("root");
            assertThat(entry.get("marketplace")).isEqualTo(marketplace);
            assertThat(entry.get("detail")).isEqualTo("principal=%s role=approver".formatted(erin));
        });

        // The grant shows on erin's /api/me, and revocation lands on the ledger too.
        mockMvc.perform(get("/api/v1/me").with(oidcLogin().idToken(token -> token.subject(erin))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles[0].role").value("approver"))
                .andExpect(jsonPath("$.roles[0].marketplace").value(marketplace));
        mockMvc.perform(delete("/api/v1/roles/{id}", grantId).with(root)).andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/roles/{id}", grantId).with(root)).andExpect(status().isNotFound());
        assertThat(ledgerEntries("role-revoked", erin)).isNotEmpty();

        // The config-bootstrapped admin is effective but is not a grant row: there is nothing an
        // API call could revoke (GW_AUTH_0013) — its admin role comes from configuration alone.
        String meAsRoot = mockMvc.perform(get("/api/v1/me").with(root))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles[0].role").value("admin"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(MAPPER.readTree(meAsRoot)
                        .get("roles")
                        .get(0)
                        .get("marketplace")
                        .isNull())
                .isTrue();
        String allGrants = mockMvc.perform(get("/api/v1/roles").with(root))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        for (JsonNode grantRow : MAPPER.readTree(allGrants)) {
            assertThat(grantRow.get("principal").asString()).isNotEqualTo("root");
        }
    }

    // ---------------------------------------------------------------- helpers

    /** All non-GET routes under /api, read from the running application's own route table. */
    private Set<String> mutationRoutesFromTheRouteTable() {
        return routesFromTheRouteTable(method -> method != RequestMethod.GET);
    }

    /**
     * Every GET under /api, from the same table. Derived rather than hand-listed for the reason
     * mutations are: a privileged read that nobody classified is one that ships open, and the
     * blast-radius report did exactly that until it was caught by reading the code.
     */
    private Set<String> readRoutesFromTheRouteTable() {
        return routesFromTheRouteTable(method -> method == RequestMethod.GET);
    }

    private Set<String> routesFromTheRouteTable(Predicate<RequestMethod> wanted) {
        Set<String> routes = new TreeSet<>();
        for (RequestMappingHandlerMapping mapping : webApplicationContext
                .getBeansOfType(RequestMappingHandlerMapping.class)
                .values()) {
            for (RequestMappingInfo info : mapping.getHandlerMethods().keySet()) {
                for (RequestMethod method : info.getMethodsCondition().getMethods()) {
                    if (!wanted.test(method)) {
                        continue;
                    }
                    for (String pattern : info.getPathPatternsCondition().getPatternValues()) {
                        if (pattern.startsWith("/api/v1/")) {
                            routes.add(method.name() + " " + pattern);
                        }
                    }
                }
            }
        }
        return routes;
    }

    /** Builds the request for a "METHOD /path" walk entry, with placeholder ids and a JSON body. */
    private static MockHttpServletRequestBuilder request(String route) {
        return request(route, "999999", "no-such-marketplace");
    }

    /**
     * The same, addressing a snapshot and marketplace that exist. The read walks need it: a 404 and
     * a 403 are both refusals, and only a real resource tells them apart — while an open read
     * cannot answer 200 about a snapshot that is not there.
     */
    private static MockHttpServletRequestBuilder request(String route, String snapshotId, String marketplace) {
        String[] parts = route.split(" ", 2);
        String path = parts[1].replace("{id}", snapshotId)
                .replace("{name}", marketplace)
                .replace("{principal}", "no-such-principal");
        MockHttpServletRequestBuilder builder = switch (parts[0]) {
            case "POST" -> post(path);
            case "PUT" -> put(path);
            case "PATCH" -> patch(path);
            case "DELETE" -> delete(path);
            case "GET" -> get(path);
            default -> throw new IllegalArgumentException(route);
        };
        if (path.endsWith("/file")) {
            // Its blob path is a required parameter, and argument binding runs before the handler:
            // without one the walk would meet a 400 raised before any authorization check.
            builder.param("path", "plugins/hello/SKILL.md");
        }
        if (parts[0].equals("POST") || parts[0].equals("PUT") || parts[0].equals("PATCH")) {
            // A deserializable JSON body so @RequestBody binding succeeds and the request reaches
            // the authorization call — the walk must observe the require* denial, not a 400. The
            // cursor request is the one body with a primitive field, which cannot bind from {}.
            String body = path.endsWith("/cursor") ? "{\"after\": 0}" : "{}";
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return builder;
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0063"})
    void a_malformed_principal_is_refused_unrecorded_and_a_well_formed_one_is_granted_exactly() throws Exception {
        var root = oidcLogin().idToken(token -> token.subject("root"));
        String tag = uniqueName("pv");
        List<String> malformed = List.of(
                "  " + tag + "-padded ",
                tag + "-bidi\u202E",
                tag + "-zero\u200Bwidth",
                tag + "-bell\u0007",
                tag + "-line\u2028sep",
                tag + "-lone\uD800",
                "\u00a0" + tag + "-nbsp",
                tag + "-" + "x".repeat(256 - tag.length() - 1));
        long grantedBefore = ledgerCount("role-granted");
        for (String principal : malformed) {
            String body = postGrant(root, grantJsonEscaped(principal))
                    .andExpect(status().isUnprocessableContent())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            assertThat(body).as(principal).doesNotContain(tag);
            mockMvc.perform(get("/api/v1/me").with(oidcLogin().idToken(token -> token.subject(principal))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.roles").isEmpty());
        }
        assertThat(ledgerCount("role-granted")).isEqualTo(grantedBefore);
        String listed = mockMvc.perform(get("/api/v1/roles").with(root))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(listed).doesNotContain(tag);

        String astral = "\uD835\uDC9C";
        List<String> wellFormed = List.of(
                tag + "@example.com",
                "J\u00f6rg M\u00fcller " + tag,
                astral + tag,
                tag + "-" + "y".repeat(253 - tag.length()) + astral);
        for (String principal : wellFormed) {
            String created = postGrant(root, grantJsonEscaped(principal))
                    .andExpect(status().isCreated())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            assertThat(MAPPER.readTree(created).get("principal").asString()).isEqualTo(principal);
            mockMvc.perform(get("/api/v1/me").with(oidcLogin().idToken(token -> token.subject(principal))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.roles[0].role").value("auditor"));
        }
        assertThat(wellFormed.getLast().codePointCount(0, wellFormed.getLast().length()))
                .isEqualTo(255);
    }

    /** Every non-ASCII and control character as a JSON escape, so a lone surrogate survives transport. */
    private static String grantJsonEscaped(String principal) {
        StringBuilder escaped = new StringBuilder();
        principal
                .chars()
                .forEach(c -> escaped.append(
                        c < 0x20 || c > 0x7e || c == '"' || c == '\\'
                                ? "\\u%04x".formatted(c)
                                : String.valueOf((char) c)));
        return "{\"principal\": \"" + escaped + "\", \"role\": \"auditor\"}";
    }

    private void grant(OidcLoginRequestPostProcessor admin, String principal, String role, String marketplace)
            throws Exception {
        postGrant(admin, grantJson(principal, role, marketplace)).andExpect(status().isCreated());
    }

    private ResultActions postGrant(OidcLoginRequestPostProcessor caller, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/roles")
                .with(caller)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static String grantJson(String principal, String role, String marketplace) {
        StringBuilder json = new StringBuilder("{\"principal\": \"")
                .append(principal)
                .append("\", \"role\": \"")
                .append(role)
                .append("\"");
        if (marketplace != null) {
            json.append(", \"marketplace\": \"").append(marketplace).append("\"");
        }
        return json.append("}").toString();
    }

    private List<Map<String, Object>> ledgerEntries(String event, String targetPrincipal) {
        return fetchLogRepository.list().stream()
                .filter(entry -> event.equals(entry.get("event")))
                .filter(entry -> String.valueOf(entry.get("detail")).contains(targetPrincipal))
                .toList();
    }

    private static Set<String> union(Set<String> first, Set<String> second) {
        Set<String> union = new TreeSet<>(first);
        union.addAll(second);
        return union;
    }
}
