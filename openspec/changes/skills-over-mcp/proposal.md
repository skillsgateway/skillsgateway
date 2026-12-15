# Proposal: skills-over-mcp

## Why

Issue [#1061](https://github.com/skillsgateway/skillsgateway/issues/1061). The
Skills extension for MCP (`io.modelcontextprotocol/skills`, SEP-2640) lets a
client list skills and read a skill's files only when its model loads that
skill. Serving approved snapshots that way gives the gateway two things git
cannot:

- **A usage signal the gateway observes itself.** Each `SKILL.md` read is served
  by the gateway, to an identity it authenticated, from an approved snapshot.
  GW_OBSERVABILITY_0006 — *Skill-level presence inventory from the fetch ledger and the served commit trees* can only say who *holds*
  a skill.
- **Per-skill, always-current delivery.** The next listing shows a newly approved
  snapshot. A withdrawn skill is unlisted and cannot be loaded, so revocation does
  not race local clones.

[ADR 0026](../../../docs/decisions/0026-skills-over-mcp-is-a-second-read-only-surface.md)
makes the architectural call. It amends ADR 0008 (a second read-only door with
the facade's invariants) and partly supersedes ADR 0016 (a load is the gateway's
own observation, reported without identity).

## What Changes

- **A read-only MCP surface** at `/mcp` (global) and `/mcp/{marketplace}`,
  stateless Streamable HTTP for protocol revision `2026-07-28`. It implements
  `server/discover`, `skills/list`, `skills/get`, `resources/read` and
  `resources/directory/read` over the served SHA of each marketplace, with a
  `sha256` digest and size per file. It is off unless
  `skills-gateway.mcp.enabled` is set; while off, `/mcp/**` answers as an
  unknown path.
- **Authentication as the facade does it.** `Authorization: Bearer sgw_…`
  access tokens, plus identity-provider bearer tokens where ADR 0019 enables
  them. Marketplace scopes filter listings and gate reads, and an out-of-scope
  skill answers exactly as an unknown one. Protected Resource Metadata
  (RFC 9728) names the identity provider.
- **Two per-marketplace settings,** `endpoint` and `global`, resolved built-in
  default → global default → marketplace override, with the source reported.
  There is a single-marketplace `PUT`, a global-defaults `PUT`, and a bulk
  endpoint modelled on the vetting chain's: validated whole, applied per
  marketplace, `207` on partial failure, one ledger entry per marketplace
  sharing a correlation id.
- **Declarative estate:** `estate.marketplaces[].mcp.{endpoint,global}` and
  `estate.mcp.{endpoint,global}`, reconciled through the same audited service.
- **Ledger and usage.** Every MCP read lands on the fetch ledger, and a
  `SKILL.md` read is distinguished as a load. A load counter tagged only by
  route kind is added. A *loads* figure per skill and window joins the adoption API and page,
  with its caveats in the payload.
- **Vetting:** a non-blocking `mcp-degraded` finding when a skill would arrive
  degraded over MCP.
- **Portal:** a *Skills over MCP* configuration page with bulk edit, an MCP card
  on the marketplace settings tab, an MCP option in the set-up wizard, and loads
  on the adoption page.
- **Docs:** a new reference page `reference/mcp-skills.md`. Configuration, the
  adoption and marketplaces API pages, the consuming-skills guide, the portal
  reference, `architecture.md` and the capability map are updated.

## Capabilities

### New Capabilities

- `mcp-skills`: the MCP serving surface, its authentication and discovery, its
  settings and their bulk edit, and its ledger entries.

### Modified Capabilities

- `adoption-reporting`: gains the loads figure with its stated caveats.
- `observability`: gains the identity-free load counter.
- `declarative-estate`: reconciles the MCP settings.
- `snapshot-vetting`: gains the `mcp-degraded` finding.
- `admin-portal`: gains the Skills over MCP page, marketplace card and wizard
  option.
- `snapshot-retention`: the ledger trim admits MCP read entries beside the
  facade reads (GW_RETENTION_0009 — *Audit ledger read entries are trimmed only
  behind every sink's export position*, revised; SVC_GW_RETENTION_0013).

## Requirement ids

Minted per ADR 0018, written into `docs/reqstool/` by task 1 of this change:

| Id | Title |
| --- | --- |
| GW_FACADE_0037 | Skills over MCP serving surface |
| GW_FACADE_0038 | Global and per-marketplace MCP endpoints |
| GW_FACADE_0039 | MCP endpoint settings resolution |
| GW_FACADE_0040 | Bulk change of MCP settings |
| GW_FACADE_0041 | Skills beyond the extension's limits are withheld |
| GW_FACADE_0042 | Skills over MCP in the admin portal |
| GW_AUTH_0092 | MCP authentication and marketplace scope |
| GW_AUTH_0093 | MCP authorization discovery |
| GW_AUDIT_0011 | MCP reads on the ledger |
| GW_OBSERVABILITY_0009 | Identity-free skill load metric |
| GW_OBSERVABILITY_0010 | Skill loads in adoption reporting |
| GW_ESTATE_0007 | Declarative MCP settings |
| GW_VETTING_0073 | Skills degraded over MCP are reported |

## Why the capability map cannot absorb this (stop rule)

This change adds a backend package (`mcp`), three configuration leaves
(`skills-gateway.mcp.enabled`, `skills-gateway.estate.mcp.endpoint`,
`skills-gateway.estate.mcp.global`), two per-marketplace settings in the
declarative estate, and a row in the capability map.

- The *Git facade* row cannot absorb it. It is a different protocol with
  different clients.
- *Adoption reporting* cannot absorb the usage signal without this surface,
  because over git the signal does not exist.

The alternatives are in ADR 0026: do nothing, push skills into teams' own MCP
servers, or translate in an MCP gateway. `ConfigSurfaceBudgetTests` rises by
three, which is justified by the request itself: per-marketplace control with
bulk editing makes the global endpoint usable without forcing an all-or-nothing
choice.

## Out of scope

- Any write over MCP (tools that register, approve or publish).
- Exposing the REST API as MCP tools.
- Serving plugins, hooks, bundled MCP servers or commands; the extension does
  not define them.
- Per-team visibility beyond token scopes (ADR 0017).
- Client-reported telemetry; ADR 0016's boundary
  (GW_OBSERVABILITY_0008 — *No client-reported usage telemetry is ingested or reported*) holds.
- The 2025 sessionful transport, Client ID Metadata Documents, and short-lived
  credentials for MCP. ADR 0026 decides each and names what would reopen it.

## Impact

- **Backend:** new package `dev.skillsgateway.server.mcp`; `SecurityConfig` (a new
  `/mcp/**` chain); `FetchAuditHook`/`GatewayMetrics` (new events and counter);
  `AdoptionService`/`AdoptionController` (loads); `SkillConformanceVetter`;
  `EstateReconciler` and `SkillsGatewayProperties`; `MachineApiRegistry` (new
  routes); Flyway `V4__mcp_settings.sql`.
- **Dependency:** `io.modelcontextprotocol.sdk:mcp-core` (and the matching JSON
  module) 2.2.x, for the stateless `2026-07-28` server.
- **API:** additive endpoints under `/api/v1/mcp/**` and
  `/api/v1/marketplaces/{name}/mcp`; an additive `loads` part in adoption
  responses. `openapi.json` and `types.gen.ts` are regenerated.
- **Portal:** a new route and page, a marketplace card, wizard and adoption
  changes, with stories and visual baselines.
- **Budgets:** `ConfigSurfaceBudgetTests` rises from 112 to 115.
  `ContextBudgetTests` rises by at most one, for an MCP-enabled context.
