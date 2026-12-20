# Evidence: catalog-holder-revocation-check

One final fresh run of the gates after the last code edit, on commit `76708f31`
(`test(facade): mutation patches for the review fixes, script fails closed`). Run
2026-12-20 in a cloud container (JDK 25 Temurin, Maven 3.10.3, Docker). The later
commit adds only this file's update.

The run was repeated after automated review of the first implementation
(`83a8cbc1`) found that the constituent set was parsed from the catalog commit
message, where a publisher's plugin name with line breaks could forge a
constituent record. Constituents now come from the catalog tree, the catalog is
read only when direct reach leaves a pair unsettled, and a test plants exactly
that forgery (`a_constituent_record_forged_into_a_collision_name_authorizes_nothing`,
SVC_GW_FACADE_0051); mutant 06 shows it fails when the message is read instead.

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
closed on a patch that does not apply, a compile error, a run with no tests, a
nonzero exit that names no failed or erroring test, a failing control, or a tree
not restored, and reverts an active patch on interrupt. Full output:
`mutation/RESULTS.txt`, rerun after that last script change (test tooling only, no
production or test code changed) with the same verdicts.

```
00-control-comment-only: SURVIVED (rc=0) | Tests run: 20, Failures: 0
01-catalog-reach-is-every-marketplace: KILLED
02-ignores-enabled: KILLED
03-no-catalog-reach-needed: KILLED (incl. the existing SVC_GW_FACADE_0032 and SVC_GW_AUTH_0117 tests)
04-no-extension: KILLED
05-unreadable-catalog-fails-the-request: KILLED
06-constituents-from-the-message: KILLED (incl. the forged-collision test)
07-reads-the-catalog-for-settled-pairs: KILLED
exit=0
```

## Gates

```
$ mvn clean verify            # the wrapper's distribution host is unreachable here; same Maven 3.10.3
[INFO] Tests run: 1506, Failures: 0, Errors: 0, Skipped: 9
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
Totals: 30 passed, 0 failed (30 items)

$ mkdocs build --strict
INFO    -  Documentation built in 1.64 seconds
```

Budgets: `ConfigSurfaceBudgetTests` and `ContextBudgetTests` unchanged and passing
(no configuration leaf, no new Spring context).

After this run, one docs-only edit: `docs/manual/guides/client-enforcement.md` now
gives a catalog holder a script that reads as many constituent lines as the clone
has top-level directories and refuses a clone where names and directories differ
(a keyword stop would drop a marketplace named `collision`), reading the tree and
the message from one commit resolved once. `mkdocs build --strict` passes after it; no code changed.
