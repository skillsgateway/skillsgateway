# Evidence: idp-bearer-marketplace-scopes

One final fresh run of the gates after the last code edit, on commit
`b5557fc9` (`test(auth): mutation patches for marketplace reach, all killed`). Run
2026-12-19 in a cloud container (JDK 25 Temurin, Docker). The later commits add only
this file and the archive move.

Tier: 3 of `.claude/skills/old-coder` (facade and MCP authentication are trust
boundaries). Spec approval: the owner approved the proposal (proposal, design, delta
spec, tasks at `33fbee4`) on the decision card "Approve the proposal in draft PR 1086
and start implementing?", choosing "Implement as proposed". After that approval the
design took three clarifications from automated review (public `ClaimValues`,
validation independent of `enabled`, the rollout and rollback contract, the
catalog-only revocation-check parity) and one simplification from mutation testing
(below). None changes a requirement or an SVC.

## Tests written first, and watched failing for the right reason

- `MarketplaceReachTests` (SVC_GW_AUTH_0120 — *The shared rule decides every credential
  kind, matches claim values exactly, and refuses a malformed table at startup*) against a
  stub that threw: `Tests run: 9, Failures: 2, Errors: 7` (7 `UnsupportedOperationException`,
  2 constructions that did not refuse a malformed entry).
- `IdpBearerMarketplaceScopeTests` against the unchanged surfaces: both failed.
  SVC_GW_AUTH_0117 at `[B for the catalog token] Expecting value to be true but was
  false` (the facade served B to a token mapped only to the catalog); SVC_GW_AUTH_0118 at
  `[only A's skills]` (the MCP global listing held other marketplaces).
- `IdpBearerUnscopedReachTests` (SVC_GW_AUTH_0119 — *With no mapping, an identity-provider
  token still reads every marketplace*) passed on the unchanged code, as it must: it pins
  today's behavior. Mutant 02 below shows it can fail.

## Mutation

`mutation/run.sh` applies each patch, runs `MarketplaceReachTests`,
`IdpBearerMarketplaceScopeTests` and `IdpBearerUnscopedReachTests`, reverts, and fails
closed on a patch that does not apply, a compile error, or a tree not restored. The
control (`00`, a comment) must survive. Full output: `mutation/RESULTS.txt`.

```
00-control-comment-only: SURVIVED (rc=0) | Tests run: 12, Failures: 0
01-idp-always-reads: KILLED (5 tests)
02-empty-table-denies: KILLED by IdpBearerUnscopedReachTests, MarketplaceReachTests
03-values-stripped: KILLED by IdpBearerMarketplaceScopeTests, MarketplaceReachTests
04-delimited-split: KILLED by IdpBearerMarketplaceScopeTests, MarketplaceReachTests
06-other-authentication-reads: KILLED by MarketplaceReachTests.everyOtherAuthenticationReadsNothing
07-facade-asks-only-access-tokens: KILLED by IdpBearerMarketplaceScopeTests (0117)
08-revocation-check-asks-only-access-tokens: KILLED by IdpBearerMarketplaceScopeTests (0117)
09-mcp-keeps-its-own-copy: KILLED by IdpBearerMarketplaceScopeTests (0118)
exit=0
```

The first run had two survivors. `03` was a weak mutant (its trimmed lookup sat behind
the exact one and could never fire) and was rewritten to strip the lookup key. `05`
removed the catalog-name exception from validation and survived because the exception
was unreachable: the catalog's name is itself a valid marketplace name, and every name
reach is asked about has passed `MarketplaceName` first. The exception was deleted
(`3899a03`) rather than kept as untestable code, and the mutant with it.

## Gates

```
$ ./mvnw clean verify
[INFO] Tests run: 1495, Failures: 0, Errors: 0, Skipped: 9
[INFO] BUILD SUCCESS
  ... MarketplaceReachTests             Tests run: 9, Failures: 0
  ... IdpBearerMarketplaceScopeTests    Tests run: 2, Failures: 0
  ... IdpBearerUnscopedReachTests       Tests run: 1, Failures: 0
  ... ConfigSurfaceBudgetTests (116)    Tests run: 1, Failures: 0
  ... ContextBudgetTests (29)           Tests run: 1, Failures: 0

$ (cd src/main/frontend && pnpm test:stories)
 Test Files  32 passed (32)
      Tests  170 passed (170)

$ (cd src/main/frontend && pnpm test:visual)
 Test Files  32 passed (32)
      Tests  170 passed (170)

$ openspec validate --all --strict
Totals: 31 passed, 0 failed (31 items)

$ mkdocs build --strict
INFO    -  Documentation built in 2.11 seconds
```

Both browser suites used the container's preinstalled Chromium through
`PLAYWRIGHT_BROWSERS_PATH`, since the project pins a newer Playwright build.

**Not run locally: `pnpm e2e`, and so a passing local reqstool.** The e2e compose
stack pulls its mock identity provider from ghcr.io, whose blob host
(`pkg-containers.githubusercontent.com`) this container's network refuses. Local
`reqstool status` therefore reports `391/436 complete · FAIL`, the 45 gaps being
requirements verified only by e2e tests, none of them this change's (GW_AUTH_0094 is
listed complete). CI ran both on the same commit `b5557fc9`:

- [Portal e2e](https://github.com/skillsgateway/skillsgateway/actions/runs/50510503318/job/155853510521): success
- [Traceability & spec gates](https://github.com/skillsgateway/skillsgateway/actions/runs/50510503318/job/155857084846):
  `436/436 complete · 0 incomplete · PASS`

## After review, on commit `65691924`

Automated review of the implementation found four real issues, fixed in `6569192`:
`ContextBudgetTests` keyed its report by a rendering that omits
`@DynamicPropertySource`, so the scoped and unscoped identity-provider contexts
collapsed and the suite measured 28 for 29 contexts (it now measures 29); the
identity-provider guide assumed clients send an access token and did not say how to
scope by app roles; and GW_AUTH_0094 forbade any marketplace name in the metadata,
although a marketplace endpoint's metadata names that endpoint as its resource.
SVC_GW_AUTH_0118's wording follows the requirement; its test already excluded the
resource. No production code changed.

Fresh run on `65691924`:

```
$ ./mvnw clean verify
[ERROR] Tests run: 1495, Failures: 1, Errors: 0, Skipped: 9
[ERROR]   FormerHostedRepositoriesTests.an_administrator_is_told_each_repository_its_location_and_last_commit:138 [listing writes nothing to the repository]
$ ./mvnw test -Dtest=FormerHostedRepositoriesTests
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS

$ ./mvnw test -Dtest='ContextBudgetTests,IdpBearerMarketplaceScopeTests'
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0
distinct application contexts: 29

$ openspec validate --all --strict
Totals: 30 passed, 0 failed (30 items)
$ mkdocs build --strict
INFO    -  Documentation built
```

The one failure is in the former-hosted-repositories listing, which this change does
not touch: it compares a digest of a repository directory before and after a listing,
and passed alone and in the first full run on `b5557fc9`. The frontend is unchanged
since the story, visual and CI e2e runs above.
