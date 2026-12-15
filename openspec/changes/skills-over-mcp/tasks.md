# Tasks: skills-over-mcp

Implements issue #1061 under ADR 0026, in one PR. The sections run in order.
Section 3 is the trust boundary and follows the `old-coder` discipline: each SVC
test is shown failing before the code that makes it pass.

## 1. Requirements (SSOT first)

- [x] 1.1 Add GW_FACADE_0037–0042, GW_AUTH_0092–0093, GW_AUDIT_0011,
      GW_OBSERVABILITY_0009–0010, GW_ESTATE_0007 and GW_VETTING_0073 to
      `docs/reqstool/requirements.yml`
- [x] 1.2 Add their verification cases (SVC_GW_FACADE_0039–0049,
      SVC_GW_AUTH_0114–0116, SVC_GW_AUDIT_0011, SVC_GW_OBSERVABILITY_0009–0011,
      SVC_GW_ESTATE_0007, SVC_GW_VETTING_0081) to
      `docs/reqstool/software_verification_cases.yml`
- [x] 1.3 ADR 0026 in `docs/decisions/`

## 2. Settings, bulk edit and estate (GW_FACADE_0039, GW_FACADE_0040, GW_ESTATE_0007)

- [x] 2.1 `V4__mcp_settings.sql` (design 8); a migration test applying it to a
      database holding V3 rows
- [x] 2.2 `skills-gateway.mcp.enabled` and `estate.mcp.{endpoint,global}` in
      `SkillsGatewayProperties`; `DeclaredMcp` on `DeclaredMarketplace`;
      `ConfigSurfaceBudgetTests` 112 → 115 with its justification comment
- [x] 2.3 `McpSettingsService` + repository: resolution with source, set, clear,
      ledger events (design 8) — `@Requirements GW_FACADE_0039`
- [x] 2.4 `GET/PUT /api/v1/mcp/settings`, `GET/PUT /api/v1/marketplaces/{name}/mcp`
      (withheld list left empty until 3.4) — routes in `MachineApiRegistry`
- [x] 2.5 `McpBulkService` + `POST /api/v1/mcp/settings/bulk` (design 9) —
      `@Requirements GW_FACADE_0040`
- [x] 2.6 `EstateReconciler.reconcileMcp` and global defaults — `@Requirements GW_ESTATE_0007`
- [x] 2.7 Tests: SVC_GW_FACADE_0045, SVC_GW_FACADE_0046, SVC_GW_ESTATE_0007; role
      enforcement for every new route
- [x] 2.8 Regenerate `openapi.json` and `types.gen.ts`

## 3. The MCP surface (trust boundary; old-coder)

- [x] 3.1 Dependency: MCP Java SDK BOM + `mcp-core` + Jackson 3 JSON module,
      2.2.x (design 1)
- [x] 3.2 Write SVC_GW_FACADE_0039–0044, 0047, SVC_GW_AUTH_0114–0116 and
      SVC_GW_AUDIT_0011 tests first; record that each fails
- [x] 3.3 `McpBearerAuthenticationFilter` and the `@Order(2)` chain, all
      conditional on `skills-gateway.mcp.enabled` (design 3, 4) —
      `@Requirements GW_AUTH_0092`
- [x] 3.4 `McpSkillIndex` per `(marketplace, sha)` with LRU, digests, sizes,
      limits and withheld reasons; the withheld list on the marketplace MCP
      status (design 6) — `@Requirements GW_FACADE_0037, GW_FACADE_0041`
- [x] 3.5 `McpAccess` route and scope resolution (design 7) —
      `@Requirements GW_FACADE_0038, GW_AUTH_0092`
- [x] 3.6 Front servlet, transport, `McpServer`, `SkillsFeature`,
      `SkillResourcesFeature`, strict URI parsing (design 1, 2, 6)
- [x] 3.7 Ledger entries for reads (design 10) — `@Requirements GW_AUDIT_0011`
- [x] 3.8 Protected Resource Metadata endpoints (design 5) —
      `@Requirements GW_AUTH_0093`
- [x] 3.9 Load counter in `GatewayMetrics`, tagged by route kind only
      (design 12) — `@Requirements GW_OBSERVABILITY_0009`;
      SVC_GW_OBSERVABILITY_0009
- [x] 3.10 Conformance suite devDependency, script and `McpConformanceTests`
      (design 11) — SVC_GW_FACADE_0049
- [x] 3.11 MCP enabled in the shared test context; the disabled posture test
      SVC_GW_FACADE_0040; `ContextBudgetTests` by at most one
- [x] 3.12 Gauntlet for the package: mutation testing (PIT, if the build has
      it) or a recorded reason it was skipped; the old-coder evidence lines in
      `evidence.md`

## 4. Loads and vetting

- [x] 4.1 `LoadsService` and `GET /api/v1/adoption/loads` (design 12) —
      `@Requirements GW_OBSERVABILITY_0010`; SVC_GW_OBSERVABILITY_0010;
      `MachineApiRegistry` if adoption routes are listed there
- [x] 4.2 `mcp-degraded` in `SkillConformanceVetter`, `version()` bump
      (design 15) — `@Requirements GW_VETTING_0073`; SVC_GW_VETTING_0081
- [x] 4.3 Regenerate `openapi.json` and `types.gen.ts`

- [x] 4.4 The ledger trim admits the five MCP read events, so MCP reads are kept
      only as long as git reads (ADR 0026, Decision 2). GW_RETENTION_0009 is
      revised and SVC_GW_RETENTION_0013 added; the test was shown failing
      without the change. This was added after review found that the reads were
      never trimmed.

## 5. Portal (GW_FACADE_0042, GW_OBSERVABILITY_0010)

- [x] 5.1 Hooks in `queries.ts`, MSW fixtures and handlers
- [x] 5.2 Generalise the vetting bulk-edit primitives for reuse; vetting
      stories and tests stay green
- [x] 5.3 `/configuration/mcp` page, nav entry gated on admin and `enabled`;
      route literal in `routes.tsx`
- [x] 5.4 `McpSettingsCard` on the marketplace settings tab
- [x] 5.5 MCP option in `SetupWizard`
- [x] 5.6 Loads card on the adoption page with the API's caveats
- [x] 5.7 Stories, unit tests carrying `@SVCs SVC_GW_FACADE_0048` /
      `SVC_GW_OBSERVABILITY_0011`, visual baselines, an e2e step where the
      harness can enable MCP
- [x] 5.8 Before/after screenshots for the PR body (`.claude/skills/ui-screenshots`).
      Satisfied by the 52 new visual baselines, which GitHub shows under Files
      changed. Nothing was uploaded, because uploads are permanent.

## 6. Documentation (same PR)

- [x] 6.1 New `docs/manual/reference/mcp-skills.md`: endpoints, URIs,
      authentication, discovery, what is served and withheld, ledger events,
      git-vs-MCP gains and losses table, client compatibility; nav in
      `mkdocs.yml` (and `mkdocs-print.yml` if it has a nav)
- [x] 6.2 `reference/configuration.md` (MCP section, estate keys),
      `reference/api/marketplaces.md` (settings, bulk), `reference/api/adoption.md`
      (loads), `reference/portal.md`, `guides/consuming-skills.md` (MCP tab,
      approval friction, managed allow rule), `guides/declarative-estate.md`
- [x] 6.3 `architecture.md` (second serving surface, invariant 3, §9 loads),
      `capability-map.md` (new row, admin-portal page count), the vetting docs
      for `mcp-degraded`

## 8. Review follow-ups (PR #1062)

Each item names the review comments it answers. The commits are recorded in the
replies on the PR.

- [x] 8.1 The CodeQL alerts. The bearer filter now returns early when no
      credential is sent. The MCP chain uses `csrf.ignoringRequestMatchers`
      instead of `disable()`.
- [x] 8.2 Settings and estate (`34be1ffd`):
      - declared MCP values are pinned as overrides, and the estate defaults
        are reconciled first;
      - revocation's affected consumers now include MCP readers;
      - a reason-only change is stored;
      - the leaked test row is cleaned up;
      - the bulk and settings helpers are shared with vetting;
      - the compatibility constructors are removed;
      - `severityOf` has its Javadoc again.
- [x] 8.3 The serving core (`782ccf95`, `9052198e`, `b6aefeed`, `f8998df9`):
      - reads are pinned to the served SHA;
      - `skills/list` works without params;
      - one marketplace's failure is isolated;
      - `endpointUrl` is null while the endpoint is off;
      - an empty global listing is on the ledger;
      - a URI collision is withheld as `uri-collision`;
      - each index is built once, with a bounded cache;
      - files are hashed as streams;
      - the manifest is capped and concurrent reads are bounded;
      - the skill layout is shared with the vetter;
      - the index is split into smaller classes;
      - symlinks and gitlinks are tested.
- [x] 8.4 Portal and docs (`038df21d`, `9fa57918`, `628f7626`, `b588ecba`,
      `be0cba52`):
      - the wizard and card follow `endpointUrl`;
      - `uri-collision` and unreadable withheld lists have labels;
      - the MCP query is guarded;
      - unused exports are removed and the bulk planning is shared;
      - `pages/mcp.tsx` is split;
      - the re-registration fail-open is documented;
      - the mutation patches are described as frozen evidence.

## 7. Gates, evidence and archive

- [x] 7.1 One fresh run of every gate after the last code edit; `evidence.md`
      with commands, result tails and the commit SHA
- [ ] 7.2 `openspec archive skills-over-mcp` through the archive skill, as the
      PR's final commit
