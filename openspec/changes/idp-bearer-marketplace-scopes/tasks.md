# Tasks: idp-bearer-marketplace-scopes

Implements issue #1069 in one PR. Section 3 is the trust boundary and follows
the `old-coder` discipline: each SVC test is shown failing before the code that
makes it pass.

## 1. Requirements and decision (SSOT first)

- [ ] 1.1 Add GW_AUTH_0094 to `docs/reqstool/requirements.yml`, referencing
      GW_AUTH_0006, GW_AUTH_0040, GW_AUTH_0061 and GW_AUTH_0092; verify
      `reqstool status local -p docs/reqstool` lists it
- [ ] 1.2 Add SVC_GW_AUTH_0117–0120 to
      `docs/reqstool/software_verification_cases.yml`; verify the same command
      lists them as unimplemented
- [ ] 1.3 ADR 0027 in `docs/decisions/`, amending ADR 0019's "authorization at
      the facade does not change" and ADR 0026's identity-provider consequence;
      add a superseded-in-part note to both; verify `mkdocs build --strict`

## 2. Configuration and the shared rule (GW_AUTH_0094)

- [ ] 2.1 `IdpBearer` gains `marketplaces` (`List<MarketplaceMapping>` of
      `claimValue`, `marketplace`), defaulting to empty;
      `ConfigSurfaceBudgetTests` 115 → 116 and `ContextBudgetTests` 28 → 29, each
      with its justification comment;
      verify `ConfigSurfaceBudgetTests` passes
- [ ] 2.2 Extract `ClaimValues` from `ClaimRoleMapper` (design D4); verify the
      existing role-mapping SVCs (GW_AUTH_0015.1, GW_AUTH_0016, GW_AUTH_0061)
      pass unchanged
- [ ] 2.3 Write `MarketplaceReachTests` (SVC_GW_AUTH_0120) first and record that
      it fails to compile/fails
- [ ] 2.4 `auth.MarketplaceReach` with construction-time validation and the
      startup log lines (design D2, D3, D5) — `@Requirements GW_AUTH_0094`;
      `@SVCs SVC_GW_AUTH_0120` on the test; verify it passes

## 3. Every read surface asks the rule (trust boundary; old-coder)

- [ ] 3.1 Write SVC_GW_AUTH_0117, 0118 and 0119 tests first (design, Testing);
      record that 0117 and 0118 fail and 0119 passes on current behavior
- [ ] 3.2 `GitFacadeConfiguration.resolvePublished` calls `MarketplaceReach`
      before any lookup — `@Requirements` gains GW_AUTH_0094
- [ ] 3.3 `HeldContentController.status` calls it per pair before the query —
      `@Requirements` gains GW_AUTH_0094
- [ ] 3.4 `McpAccess.permits` delegates to it and its own copy is removed —
      `@Requirements` gains GW_AUTH_0094
- [ ] 3.5 Pin that any authentication other than an access token or an
      identity-provider token reads nothing (design D3): `MarketplaceReachTests`
      covers a browser session, an anonymous and a plain authentication, and
      mutant 06 shows the refusal is asserted; that the chains authenticate
      nothing else stays pinned by SVC_GW_FACADE_0032 and SVC_GW_AUTH_0115
- [ ] 3.6 Verify SVC_GW_AUTH_0117–0120 pass, and the existing
      SVC_GW_AUTH_0040, SVC_GW_AUTH_0114–0116 and GW_AUTH_0006 SVCs pass
      unchanged
- [ ] 3.7 Mutation patches under `mutation/` (design, Testing); apply each,
      record that at least one SVC fails, revert

## 4. Documentation (same PR)

- [ ] 4.1 `reference/configuration.md`: the new leaf in the idp-bearer table
      and YAML block, with the default and the fail-closed cases
- [ ] 4.2 `reference/git-facade.md`, identity-provider section: authorization
      by table, the revocation check included
- [ ] 4.3 `reference/mcp-skills.md`: replace the "reach every opted-in
      marketplace" warning with how to scope by claim
- [ ] 4.4 `guides/identity-providers.md`: getting the group claim into access
      tokens (Entra, Keycloak, Okta), overage, and an example table
- [ ] 4.5 `architecture.md` wherever it says identity-provider tokens carry no
      scopes; verify `mkdocs build --strict`

## 5. Gates and evidence

- [ ] 5.1 One fresh run of every gate in AGENTS.md after the last code edit;
      `evidence.md` with the commands, result tails and the commit SHA
- [ ] 5.2 PR body carries an Evidence section and `Closes #1069`

## Workflow follow-up

- `/opsx:archive` as the final commit of the PR, after the gates.
