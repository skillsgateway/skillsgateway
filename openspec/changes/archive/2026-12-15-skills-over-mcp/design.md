# Design: skills-over-mcp

## Context

ADR 0026 decides that MCP is a second read-only serving surface and that a load
is a usage figure the gateway may report. This document says how it is built.
The existing code it leans on:

- **Facade authentication.** `SecurityConfig.gitChain` (`@Order(1)`, `/git/**`)
  uses `PatAuthenticationProvider` (Basic, `TokenService.authenticate`, which
  produces a `UsernamePasswordAuthenticationToken` whose details are the
  `AccessToken`). Where ADR 0019 is enabled, `FacadeBearerAuthenticationFilter`
  and `IdpBearerConfiguration` validate an identity-provider JWT and produce an
  `IdpBearerAuthentication`. `AccessToken.permitsMarketplace(name)` is the scope
  rule.
- **Served content.** `ServedTip.of(marketplace)` gives the served SHA, and
  `GitStorage.publishedIfServing` opens the published repository. Quarantine is
  never opened. Revocation unpublishes, so the tip disappears.
- **Ledger.** `FetchAuditHook.record(source, principal, marketplace, event, ref, sha)`
  derives the token id, actor type and credential kind from the security
  context, and bumps `skills_gateway.facade.fetches{event}`.
- **Settings precedent.** `VettingChainSettingsService`,
  `VettingChainBulkService`, `VettingChainBulkController`, the
  `UNIQUE NULLS NOT DISTINCT (marketplace_id)` row-per-scope tables, and
  `AdminAuditLogger` with a ` bulk=<id>` detail suffix.
- **Estate precedent.** `DeclaredAutoApproval` and
  `EstateReconciler.reconcileAutoApproval`.
- **Skill discovery.** `SnapshotContentService` (marketplace manifest),
  `PluginComponents` (declared skill directories, hooks, MCP servers),
  `BoundedTree.files`, `SkillFrontmatter.parse`, and the LRU in
  `SnapshotContentResolver`.

## Goals / Non-Goals

**Goals:** the requirements listed in the proposal, nothing beyond them.

**Non-Goals:** any write over MCP, the sessionful transport, CIMD, short-lived
MCP credentials, serving anything but skill directories.

## Decisions

### 1. Protocol layer: the MCP Java SDK's stateless server, our own Skills feature

Add `io.modelcontextprotocol.sdk:mcp-core` with the Jackson 3 JSON module,
version 2.2.x, managed through the SDK BOM. Use
`io.modelcontextprotocol.modern.server.McpServer` (stateless, `2026-07-28`) and
its servlet transport `HttpServletMcpTransport`. The SDK has no Skills
feature yet (java-sdk#1214 is open and unreviewed). So the package registers its
own `McpFeature` implementations:

- `SkillsFeature` serves `skills/list`, `skills/get` and
  `resources/directory/read`. Through `capabilities(...)` it contributes
  `extension("io.modelcontextprotocol/skills", {"directoryRead": true})`.
- `SkillResourcesFeature` serves `resources/read`, and `resources/list` as an
  empty page, because skills are not listed as plain resources. It advertises
  the `resources` capability, which the extension requires.

The wire types are records in our package and follow the extension
specification text. When the SDK ships its feature, these two classes are
replaced by it, and the conformance suite (decision 11) is the check that
nothing changed.

*Alternative rejected:* JSON-RPC by hand on Spring MVC. It would duplicate the
SDK's framing, header validation (`MCP-Protocol-Version`, `Mcp-Method`),
`server/discover` and error mapping, which already pass the required conformance
scenarios.

### 2. One server, two kinds of route

There is one `McpServer` and one transport. A small front servlet is mapped to
`/mcp` and `/mcp/*`. It does three things:

1. It resolves the route: global, or marketplace `{name}` (`MarketplaceName.isValid`).
   Any deeper path answers 404.
2. It stores the route, the authenticated principal and the token in a request
   attribute.
3. It forwards to the transport through an `HttpServletRequestWrapper` whose
   request URI is `/mcp`. This is needed because the transport's endpoint check is
   `endsWith(endpoint)`.

The transport's `contextExtractor` copies the attribute into the
`McpTransportContext`. Features read the route and the credential from there,
never from a header.

### 3. Off means absent

The security chain, the servlets, the metadata endpoint and every MCP bean are
`@ConditionalOnProperty(skills-gateway.mcp.enabled=true)`. While MCP is off,
`/mcp/**` falls through to the web chain exactly as any unknown path does. That
is the literal requirement, and it needs no code path of its own. The REST
settings endpoints stay available while MCP is off, so an administrator can
prepare settings before enabling it. Their responses carry `enabled: false`.

### 4. Authentication: a dedicated chain, the facade's validators

A new `@Order(2)` chain matches `/mcp` and `/mcp/**`. It is stateless, with no
CSRF, no session and no `httpBasic`. A new `McpBearerAuthenticationFilter` handles
the `Authorization: Bearer` header:

- **`sgw_…`.** The filter calls `TokenService.authenticate` and builds the same
  authentication the PAT provider builds, with the `AccessToken` as details. It
  calls `recordUse`, as the facade does. A machine credential is refused here,
  because it can read nothing anyway, and refusing it keeps the answer identical
  to no credential.
- **Anything else, where `idp-bearer` is enabled.** The filter delegates to the
  existing `idpBearerAuthenticationProvider`, so the issuer, audience and time
  validators are the same.
- **Every refusal.** It answers `401` with
  `WWW-Authenticate: Bearer resource_metadata="<base>/.well-known/oauth-protected-resource/mcp"`.
  The marketplace endpoint uses its own path-inserted metadata URL.

Basic is not accepted on `/mcp`. MCP clients send bearer headers, and taking a
second scheme would only widen the surface. No header other than
`Authorization` is read for identity. `X-Forwarded-*` affects only the base URL,
through Spring's existing forwarded-header handling.

### 5. Authorization discovery (RFC 9728)

`GET /.well-known/oauth-protected-resource/mcp` and
`.../mcp/{marketplace}` are permitted without authentication and exist only
while MCP is enabled. Each returns the `resource` (the endpoint URL) and
`bearer_methods_supported: ["header"]`. Only where `idp-bearer` is enabled do
they also return `authorization_servers: [<skills-gateway.oidc.issuer>]` and
`scopes_supported` from the configured client's scopes. Without an identity
provider, the metadata still names the resource and says nothing about where a
token comes from. Gateway access tokens are documented, not discovered.

### 6. What is served: a per-SHA skill index

`McpSkillIndex` is built per `(marketplace, sha)` and cached in an access-ordered
LRU, modelled on `SnapshotContentResolver`. That is safe because a commit never
changes. Each request resolves the served SHA with `ServedTip.of`, which is a ref
read, so a newly approved or revoked snapshot is seen by the next request without
any invalidation.

The index finds skills in two ways:

- **Plugin skills.** It reads every plugin in `marketplace.json`, including the
  skill directories that `plugin.json` declares (the `PluginComponents` reader,
  not just the default `skills/`). The URI prefix is `<plugin>`.
- **Plain skill directories.** It takes every `…/skills/<name>/SKILL.md` that no
  plugin claims, which is the same shape test as `SkillConformanceVetter.skillDefinition`.
  The URI prefix is the skill name alone, so the URI is `skill://<skill>/SKILL.md`.

Per skill, the index holds:

- the directory;
- the frontmatter as written, for verbatim return;
- every file under the directory from one `BoundedTree.files` walk, each with its
  size (blob size) and SHA-256, hashed once per SHA.

A skill is **withheld**, with a reason, in three cases:

- `too-many-files` when it has more than 512 files;
- `too-large` when it holds more than 16 MiB;
- `name-mismatch` when the frontmatter `name` is not equal to the directory name,
  because the extension requires the last URI segment to be the name.

Withheld skills are never listed and never readable, and they are reported on the
marketplace's MCP status (`GET /api/v1/marketplaces/{name}/mcp`).

**URI resolution never touches the tree.** A URI is parsed strictly:

1. The scheme must be `skill://`.
2. The URI is refused if it contains `%`, a backslash, an empty segment, `.` or
   `..`.
3. It is matched by exact prefix against the index's skills, and the remainder is
   looked up as a key in that skill's file map.

Only files that the index put there can be read, so an escape is impossible by
construction and not by sanitising. The adversarial test (SVC_GW_FACADE_0042)
still proves it.

Results carry `_meta` / cache hints `ttlMs: 60000` and `cacheScope: "private"`
(a constant, not configuration).

On the **global endpoint**, the prefix gains `<marketplace>/`. The listing is the
union, over the marketplaces the credential may read, whose `global` setting
resolves on and that are served. A listing is paged with an opaque cursor over
the sorted union.

### 7. Scope and settings checks: one resolver, unknown on every refusal

`McpAccess.resolve(route, credential)` returns the set of marketplaces a request
may see:

- **On a marketplace route:** the marketplace, if it is live, served, its
  `endpoint` setting resolves on, and `permitsMarketplace` allows it.
- **On the global route:** every marketplace that is live, served, has `global`
  on and is permitted.

Each feature uses only this set. Anything outside it gets the same error as a
URI that names nothing: `-32602` with the same message. A marketplace route
outside the set answers `server/discover` normally, but with an empty listing
and unknown on every read. The transport has already answered by then, so a
404 there would differ from an unknown marketplace, which also answers that way.
The test asserts that the answers are byte-equal.

The virtual catalog is not served over MCP. The global endpoint is its own
union, independent of `skills-gateway.catalog.*` (issue #1061).

### 8. Settings storage and service

Flyway `V4__mcp_settings.sql` adds:

```sql
CREATE TYPE mcp_setting AS ENUM ('endpoint', 'global');
CREATE TABLE mcp_settings (
  id BIGSERIAL PRIMARY KEY,
  marketplace_id BIGINT NULL REFERENCES marketplaces(id) ON DELETE CASCADE,
  setting mcp_setting NOT NULL,
  enabled BOOLEAN NOT NULL,
  reason TEXT NULL,
  updated_by TEXT NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE NULLS NOT DISTINCT (marketplace_id, setting)
);
```

The migration is additive and creates no rows. Every existing marketplace
resolves to `DEFAULT`, which is on, so behaviour is unchanged until
`skills-gateway.mcp.enabled` is set.

`McpSettingsService` mirrors `VettingChainSettingsService`:

- `resolve(marketplaceId)` returns `{endpoint, global}`, each as
  `(value, source, reason, updatedBy, updatedAt)`.
- `set(setting, value, marketplace|null, reason, principal, correlationId)`
- `clear(setting, marketplace, ...)` returns a boolean. Global scope is refused
  with 422.
- Ledger events, through `AdminAuditLogger`: `mcp-endpoint-enabled`,
  `mcp-endpoint-disabled`, `mcp-global-included`, `mcp-global-excluded`,
  `mcp-setting-cleared`. The detail is `setting=<s> scope=<global|marketplace(n)>`,
  then ` reason=…` and ` bulk=…` when present.

The source enum is `McpSettingSource {MARKETPLACE, GLOBAL, DEFAULT}`, serialised
lower-case like `ChainSource`.

### 9. REST API (administrators unless stated; all added to `MachineApiRegistry`)

| Method and path | Body / answer |
| --- | --- |
| `GET /api/v1/mcp/settings` | `{enabled, globalEndpoint, defaults{endpoint,global}, marketplaces[{name, endpoint, global, withheld[]}]}` |
| `PUT /api/v1/mcp/settings` | `{endpoint?, global?, reason?}` sets global defaults |
| `POST /api/v1/mcp/settings/bulk` | `{marketplaces[], action: set-endpoint\|set-global\|clear, value?, settings?[], reason?}`. `200` or `207` with `{correlationId, applied, unchanged, failed, results[{marketplace,status,detail}]}`. `clear` clears the named `settings`, or both when omitted |
| `GET /api/v1/marketplaces/{name}/mcp` | Any portal role that can read the marketplace. `{enabled, endpointUrl\|null, endpoint, global, withheld[]}` |
| `PUT /api/v1/marketplaces/{name}/mcp` | `{endpoint?, global?, reason?}` |
| `GET /api/v1/adoption/loads?days=N` | Auditor. See decision 12 |

Request parsing for `action` follows the chain's `lookup`, so an unknown action
is 422, not 400. Every response is additive to the API contract, and
`openapi.json` and `types.gen.ts` are regenerated.

### 10. Ledger entries for reads

Through `FetchAuditHook.record`. The source is the remote address, and the event
is one of:

| Event | When |
| --- | --- |
| `mcp-list` | Per marketplace included in a `skills/list` answer |
| `mcp-get` | `skills/get` |
| `mcp-load` | `resources/read` of a skill's `SKILL.md` |
| `mcp-read` | `resources/read` of any other file |
| `mcp-directory` | `resources/directory/read` |

Each entry has `ref` = the route (`/mcp` or `/mcp/<name>`), `sha` = the served
SHA, and `detail` = `skill=<prefix>/<skill> path=<relative path>`. The entry is
appended before the response is written, as the facade appends before sending a
pack. A refused or unknown request records nothing, the same as a facade 404.
The retention trim treats these like any other read: GW_RETENTION_0012 keeps
only `upload-pack`, so MCP entries age out normally.

### 11. Conformance suite

`@modelcontextprotocol/conformance` is pinned as a devDependency of
`src/main/frontend/package.json`, so Renovate tracks it, and gets a
`conformance:mcp` script. `McpConformanceTests`, in the MCP-enabled context,
runs it through the build's Node toolchain against the running test server's
marketplace endpoint. It runs the Skills extension server scenarios
(`sep-2640-*`) with a valid token header, and asserts exit code 0 with the
report attached. The test fails rather than skips when Node is missing, because
the build always has it.

### 12. Loads: metric and report

- **Metric.** `GatewayMetrics.mcpLoad(route)` increments
  `skills_gateway.mcp.loads{route=global|marketplace}`, recorded at the same
  point as the `mcp-load` entry. It keeps `GatewayMetrics`' rule: tags are closed
  vocabularies only. A per-skill figure lives in the report below, where its
  caveats travel with it. A per-skill tag would need a new decision.
- **Report.** A new `LoadsService`, kept separate from `AdoptionService` so that
  `ClientTelemetryBoundaryTests`' pin on `AdoptionService` is not loosened,
  aggregates `fetch_log` rows with `event='mcp-load'` in the window by
  marketplace and skill. It never selects `principal`. The answer is
  `LoadsReport{measure:"loads", statement, caveats[4], days, skills[{marketplace, skill, loads, lastLoad}]}`.
  `days` is clamped to 1..365 as the adoption report clamps it. The caveat
  strings are constants, shared with the portal through the API rather than
  duplicated in the portal.

### 13. Declarative estate

- `DeclaredMarketplace` gains `DeclaredMcp mcp(Boolean endpoint, Boolean global)`.
  It sits inside a list element, so it costs no budget.
- `Estate` gains `Mcp mcp(Boolean endpoint, Boolean global)` for the global
  defaults, which adds two leaves.
- `EstateReconciler.reconcileMarketplace` gains `reconcileMcp`, which compares
  the resolution against the declared value and calls `McpSettingsService.set`.
  The global defaults are reconciled once per run. A `null` value means
  undeclared and is never touched. There is no clear, matching the estate's
  no-prune rule.

### 14. Configuration surface

`skills-gateway.mcp.enabled` (default `false`) is one leaf, plus the two estate
global defaults. `ConfigSurfaceBudgetTests` goes from 112 to 115, with the
justification comment. There is deliberately no TTL, limit or path setting.

### 15. The `mcp-degraded` finding

`SkillConformanceVetter` emits `Finding("mcp-degraded", INFO, <SKILL.md path>, …)`
in two cases:

- the frontmatter has `allowed-tools`, `model`, `agent`, `context` or `hooks`;
- the skill's plugin declares hooks or MCP servers (read with
  `PluginComponents.read`).

The message names what will not arrive. INFO keeps the verdict unchanged, and
the finding bypasses `conformanceSeverity()` so that enforce mode cannot raise
it. `version()` gains `+mcp1`, so re-vetting records the new vetter version.
That is the honest effect, and it is noted in the docs.

### 16. Portal

- **Route** `/configuration/mcp`: the *Skills over MCP* page, in the
  Configuration group, `needs: "admin"`. It is shown only while
  `GET /api/v1/mcp/settings` says `enabled`. The page has:
  - the global endpoint and copy button;
  - a defaults card with two switches;
  - a marketplaces table with each setting's value and source badge, and *Use
    the defaults*, which is a bulk `clear` of one marketplace;
  - a **Bulk edit** card.
- **Bulk edit** reuses the vetting page's flow and primitives: select,
  *All marketplaces*, one change, Now/After review, result, and an alert with
  the correlation id on `207`. The shared parts of `BulkEditor`, `BulkResult` and
  `plannedChanges` are generalised rather than copied.
- **Marketplace settings tab**: an `McpSettingsCard` with the endpoint, the two
  settings with source, a client snippet, and withheld skills.
- **Set-up wizard**: an *MCP* option with
  `claude mcp add --transport http <name> <url> --header "Authorization: Bearer <token>"`,
  plus the approval note from the issue.
- **Adoption page**: a *Skill loads over MCP* card beside presence, with the four
  caveats from the API.

Every new component gets a story, an axe check, visual baselines at
phone/desktop × light/dark, and MSW fixtures.

### 17. Tests and context budget

The shared `GatewayContext` gains `skills-gateway.mcp.enabled=true`, so most MCP
tests extend `AbstractGatewayTest` at no context cost. The disabled posture
(SVC_GW_FACADE_0040) runs in an existing context that does not enable MCP.
Identity-provider-token MCP tests run in `AbstractIdentityProviderTest`'s
context, which gains `skills-gateway.mcp.enabled=true`. `ContextBudgetTests`
rises by at most one. Each SVC maps to one test method that carries its
`@SVCs`.

## Risks / Trade-offs

- **The SDK's modern API may change before 3.0.** Mitigations: it is pinned,
  Renovate raises the upgrade, and the conformance test plus our own SVC tests
  catch drift.
- **Approval friction.** Claude Code asks again whenever a skill's files change.
  The consuming-skills guide documents the managed-settings allow rule.
- **Ledger volume.** Listings write one entry per marketplace listed. They are
  bounded by client connections, not by model activity, and loads are
  first-read-per-version. Retention trims them like reads.

## Migration Plan

Additive. `V4` creates an empty table, and MCP is off by default. Rollback means
setting `skills-gateway.mcp.enabled=false`; the table can stay.

## Open Questions

None. ADR 0026 decided issue #1061's five open questions.

## Where the implementation departs from the text above

- **Withheld reasons** gain `invalid-frontmatter` (no `name` or no
  `description`) and `uri-collision` (a URI equal to, or a directory of, another
  served skill's). `name-mismatch` also covers a name that breaks the Agent
  Skills naming rule.
- **Every answer is pinned to the served commit.** `resources/read` re-resolves
  the served ref and reads only while it still names the commit the URI was
  located in; if it moved, the read locates the URI again in the commit served
  now, once, and answers unknown if that commit does not serve it. Listings,
  entries and directory reads re-read the ref once their index is ready and
  answer from the commit served then, so a revocation during a slow build cannot
  list the superseded commit's frontmatter.
- **An empty global listing is on the ledger** as one `mcp-list` entry with
  marketplace `-`, so every listing served is recorded.
- **One marketplace's unreadable storage** leaves it out of the global listing
  (logged) and reports its `withheld` as `null` on the settings reads; its own
  route still fails closed.
- **`endpointUrl` is `null`** while the marketplace's own endpoint setting is off.
- **One skill layout.** `SkillLayout` (ingestion) holds the
  `…/skills/<name>/SKILL.md` shape and the enumeration of plugin and plain
  skills. The index, `SkillConformanceVetter` and `McpDegradation` all use it,
  so `mcp-degraded` covers every skill MCP serves and names it as MCP does.
- **The index cache** holds one entry per serving marketplace, replaced when its
  served commit changes, and builds each index once per commit however many
  requests ask at once (no LRU of 256). A request still on a commit the ref has
  moved past builds that index for itself without caching it, so it cannot evict
  the current one. A waiter gives up after 30 s. A failed build is remembered for
  a minute, then tried again, so an unindexable commit is not rebuilt by every
  request and a transient storage failure heals. Files are hashed as streams and
  `SKILL.md` is read once. `marketplace.json` is read only up to the 1 MiB
  declaration cap ingestion uses.
- **Reads share a budget** of 192 MiB of heap, each weighted at three times its
  file for the copies a read holds, of which one identity may hold a quarter.
  Admission is not fair, so small reads do not queue behind a large one. A read
  waits up to 10 s for its share before answering `-32603`, and its ledger entry
  is written after the share is given back.
- **Nested skills** are served only as supporting files of the skill that
  encloses them.
- **The skill index is not conditional on MCP being enabled**, so the marketplace
  MCP status lists withheld skills before an administrator turns MCP on.
- **`resources/templates/list`** answers an empty page, like `resources/list`.
- **Directory listings** name and describe `SKILL.md` from its frontmatter.
- **Conformance suite** is `@modelcontextprotocol/conformance` 0.2.0-alpha.12,
  because 0.1.16 has no Skills scenarios. The suite cannot send a header, so it
  runs through a loopback proxy that adds the bearer token. Two SHOULD checks
  in its manifest scenario are untestable, because `resources/list` is empty by
  decision 1.
- **`ClientTelemetryBoundaryTests`** (GW_OBSERVABILITY_0008 — *No
  client-reported usage telemetry is ingested or reported*) admits exactly the
  `/mcp` and `/mcp/*` servlet mappings. It gains an assertion that
  report-shaped methods are unknown over MCP.
- **Error dispatch.** A `sendError` from the front servlet or the SDK transport
  used to be re-authenticated by the web chain and answered as `401`. MCP
  refusals now stay on the MCP chain.
- **The metadata endpoint** is mounted only while MCP is enabled. The first
  mutation run showed that a portal session could read it otherwise.
- **A frontmatter with no JSON form is withheld** as `invalid-frontmatter`:
  YAML anchors can make a value contain itself, which the safe loader returns as
  a cyclic graph, and vetting passes it because an unknown key is informational.
  Conversion refuses a cycle or nesting deeper than 64, and a stack overflow in a
  build fails that build like any unreadable commit. GW_FACADE_0041 is renamed
  *Skills MCP cannot carry as approved are withheld* and reports the reason, not
  only a limit.
- **A bulk change sets values only.** A marketplace already holding the value is
  `unchanged` whatever note it carries, which is what the portal's review
  promises. A single-marketplace change that repeats the value with a new reason
  replaces the reason as `mcp-setting-reason-updated`.
- **The revocation report names MCP clients that listed or got a skill**, as well
  as those that loaded or read one (GW_VETTING_0016 — *Re-vetting violations are
  announced with their affected consumers*, revised): a listing carries the
  frontmatter a host puts into the model's context.
- **The built-in default of both settings is off** (owner's decision on an
  external review, 2026-12-16), not on as decision 3 of issue #1061 had it:
  enabling MCP serves no marketplace until an administrator opts it in, one at
  a time or through the global defaults. GW_FACADE_0039 — *MCP endpoint settings
  resolution* says so. The test base turns the global defaults on before each
  test, so the serving suites read as before; `McpSettingsTests` and
  `EstateReconciliationTests` remove them to test the built-in default itself.
- **Bounds from CodeRabbit's review of the serving surface** (review-only PR
  #1072): a frontmatter that writes out to more than 10,000 values, through
  repeated YAML aliases, has no JSON form and is withheld as
  `invalid-frontmatter`; a skill holding a file whose name no skill URI can
  carry is withheld with a new reason, `invalid-path`, instead of being listed
  with a file no read can verify; `locate` tries only prefixes as deep as the
  deepest skill path; each settings change commits with its ledger entry under
  a row lock; and the `401` challenge routes on the decoded path, as the front
  servlet does.
- **From CodeRabbit's review of the settings and server side** (review-only PR
  #1073), with the owner's decisions of 2026-12-17: the ledger trim keeps each
  identity's latest MCP delivery of each commit, so a revocation still names an
  MCP-only client after its older reads are trimmed (GW_RETENTION_0012 — *The
  ledger trim keeps each identity's latest delivery*, revised, with
  SVC_GW_RETENTION_0014 and a partial index in `V4`); the loads report carries a
  fifth caveat, that it counts only what the ledger still holds; the estate
  applies an existing marketplace's MCP settings before its URL correction, so a
  refused correction cannot leave it under a default the same run widened; and
  `mcp-degraded` names a plugin's hooks only for hooks the plugin declares, not
  those one skill or agent declares in its frontmatter.
- **From CodeRabbit's review of the portal, docs and requirements** (review-only
  PR #1074), with the owner's decisions of 2026-12-17: a listing of a skill's
  root directory describes its `SKILL.md` from the frontmatter, so the
  revocation report names its reader and the trim keeps it like the other
  deliveries (GW_VETTING_0016 — *Re-vetting violations are announced with their
  affected consumers*, revised); the portal's MCP command reads the token at a
  prompt that does not echo it, as the git step does; the wizard says when the
  MCP lookup failed instead of hiding MCP; and a bulk change still names
  marketplaces, not ids, a known limit: a marketplace replaced under the same
  name between review and Apply gets the setting, and serves nothing until its
  own snapshot is approved.
