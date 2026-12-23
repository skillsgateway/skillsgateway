# Tasks: catalog-holder-revocation-check

Implements issue #1087. Section 2 touches the revocation check's disclosure rule
and follows the `old-coder` discipline: each SVC test is shown failing before
the code that makes it pass.

## 1. Requirements (SSOT first)

- [x] 1.1 Add GW_FACADE_0043 to `docs/reqstool/requirements.yml`, referencing
      GW_FACADE_0031, GW_FACADE_0032, GW_FACADE_0003, GW_AUTH_0082 and
      GW_AUTH_0094; verify `reqstool status local -p docs/reqstool` lists it
- [x] 1.2 Add SVC_GW_FACADE_0050 and SVC_GW_FACADE_0051 to
      `docs/reqstool/software_verification_cases.yml`; verify they are listed
      as unimplemented

## 2. Revocation check (trust boundary; old-coder)

- [x] 2.1 Write the SVC_GW_FACADE_0050 and SVC_GW_FACADE_0051 tests in
      `HeldContentStatusTests` (access tokens) and
      `IdpBearerMarketplaceScopeTests` (identity-provider tokens) first (design,
      Testing), with `@SVCs`; record that 0050 fails and 0051 passes on current
      behavior; the disabled, unbuilt, unreadable and no-catalog-reach cases
      are unit tests in `HeldContentCatalogReachTests`
- [x] 2.2 `HeldContentController.status`: askable = direct reach, or catalog
      enabled + catalog reach + current constituent (design D1–D3);
      `@Requirements` gains GW_FACADE_0043
- [x] 2.3 Verify SVC_GW_FACADE_0050/0051 pass and SVC_GW_FACADE_0031,
      SVC_GW_FACADE_0032, SVC_GW_AUTH_0117 and SVC_GW_AUTH_0120 pass unchanged
- [x] 2.4 Mutation patches under `mutation/` (design, Testing) plus a
      comment-only control; record that each mutant is killed

## 3. Documentation (same PR)

- [x] 3.1 `reference/git-facade.md`, "Checking content you already hold": a
      catalog credential can ask about the catalog's constituents, and a
      marketplace that left the catalog answers `unknown`
- [x] 3.2 Operation description of `/status/v1/snapshots` mentions the catalog
      (`openapi.json` and `types.gen.ts` regenerated); `guides/virtual-catalog.md`
      and `guides/client-enforcement.md` point catalog holders at the check;
      verify `mkdocs build --strict`

## 4. Gates, evidence, archive

- [x] 4.1 Run all gates from AGENTS.md fresh after the last code edit; write
      `evidence.md` with commands, result tails and the commit SHA
- [x] 4.2 `/opsx:archive` as the final commit
