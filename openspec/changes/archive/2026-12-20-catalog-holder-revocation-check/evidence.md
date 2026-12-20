# Evidence: catalog-holder-revocation-check

One final fresh run of the gates after the last code edit, on commit `83a8cbc1`
(`docs: catalog holders on the revocation check, mutation evidence`). Run
2026-12-20 in a cloud container (JDK 25 Temurin, Maven 3.10.3, Docker). Later
commits add only this file and the archive move.

Tier: `.claude/skills/old-coder` applies (the revocation check's disclosure rule,
GW_FACADE_0032 — *The revocation check tells a caller nothing it could not already
fetch*). Spec approval: the owner approved the proposal in draft PR 1088 on the
decision card "Approve the proposal in PR 1088 and start implementing?", choosing
"Go ahead as proposed" (current constituents at marketplace granularity). Review
before approval renumbered the SVCs (SVC_GW_FACADE_0049 was taken) and moved the
identity-provider cases into the suite whose context enables them; neither changes
the requirement.

## Tests written first, and watched failing for the right reason

Against the unchanged `HeldContentController` (the unit suite set aside, since it
needs the new constructor):

```
HeldContentStatusTests.a_catalog_holder_is_answered_for_a_constituent_as_its_own_holder_is:98   expected: "approved" but was: "unknown"
HeldContentStatusTests.a_catalog_holder_learns_nothing_outside_the_served_catalog:154 [the control]   expected: "approved" but was: "unknown"
IdpBearerMarketplaceScopeTests.a_catalog_mapped_token_is_answered_for_the_catalogs_constituents_only:238   expected: "approved" but was: "unknown"
Tests run: 12, Failures: 3, Errors: 0
```

The negative assertions of SVC_GW_FACADE_0051 held on the old code, as they must
(it only answered less); the failure there is its positive control.

## Mutation

`mutation/run.sh` applies each patch, runs `HeldContentCatalogReachTests`,
`HeldContentStatusTests` and `IdpBearerMarketplaceScopeTests`, reverts, and fails
closed on a patch that does not apply, a compile error, or a tree not restored.
Full output: `mutation/RESULTS.txt`.

```
00-control-comment-only: SURVIVED (rc=0) | Tests run: 18, Failures: 0
01-catalog-reach-is-every-marketplace: KILLED (6 tests)
02-ignores-enabled: KILLED (1 test)
03-no-catalog-reach-needed: KILLED (4 tests, incl. the existing SVC_GW_FACADE_0032 and SVC_GW_AUTH_0117 tests)
04-no-extension: KILLED (4 tests)
05-unreadable-catalog-fails-the-request: KILLED (1 test)
exit=0
```

## Gates

```
$ mvn clean verify            # the wrapper's distribution host is unreachable here; same Maven 3.10.3
[INFO] Tests run: 1504, Failures: 0, Errors: 0, Skipped: 9
[INFO] BUILD SUCCESS
[INFO] Total time:  09:42 min

$ (cd src/main/frontend && pnpm test:stories)
 Test Files  32 passed (32)
      Tests  170 passed (170)

$ (cd src/main/frontend && pnpm test:visual)
 Test Files  32 passed (32)
      Tests  170 passed (170)

$ (cd src/main/frontend && pnpm e2e)
not run: the mock identity provider image's blob host is blocked in this container.
CI's Portal e2e job on the PR head is the evidence for this gate.

$ reqstool status local -p docs/reqstool
GW_FACADE_0043 complete (SVC_GW_FACADE_0050, SVC_GW_FACADE_0051 passing)
392/437 complete · 45 incomplete · FAIL
The 45 are the e2e-only requirements, unverified locally because pnpm e2e cannot
run here; CI's Traceability job on the PR head carries the full PASS.

$ openspec validate --all --strict
Totals: 31 passed, 0 failed (31 items)

$ mkdocs build --strict
INFO    -  Documentation built in 1.64 seconds
```

Budgets: `ConfigSurfaceBudgetTests` and `ContextBudgetTests` unchanged and passing
(no configuration leaf, no new Spring context).
