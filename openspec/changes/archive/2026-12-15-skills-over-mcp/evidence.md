# Evidence: skills-over-mcp

Implements issue #1061 under ADR 0026, in one PR.

**Commit under test:** `8ae684e2`, the last commit that changes code. It
narrows the MCP bearer filter's guard for CodeQL alert #23; see "CodeQL on the
pull request". It follows the PR review follow-ups (section 8 of `tasks.md`) and
the rebase onto `main` at `f40f1121`. Later commits change only this file,
`tasks.md`, and the archive move with its spec sync. `openspec validate --all
--strict` was rerun after them.

## Gates, one fresh run after the last code edit

| Gate | Result |
| --- | --- |
| `./mvnw clean verify` | BUILD SUCCESS. Java: `Tests run: 1462, Failures: 0, Errors: 0, Skipped: 9`. 0 Checkstyle violations. Frontend unit: 48 files, 372 tests pass. Jar `skills-gateway-server-0.11.0-65-SNAPSHOT.jar` packaged |
| `pnpm test:stories` | 32 files, 170 tests pass (second run; the first failed to import nine unchanged story files while Vite re-optimised dependencies after `clean`, and 103 of 103 tests that ran had passed) |
| `pnpm test:visual` | 32 files, 170 tests pass. Baselines: 60 new for the 15 new stories. The 4 `No-Endpoint-Of-Its-Own` baselines changed because that story now models a null `endpointUrl`. No other existing baseline changed |
| `pnpm e2e` | 35 passed (2.7m), including `an_admin_takes_a_marketplace_out_of_the_global_mcp_endpoint_and_returns_it_to_the_default` against a gateway with `skills-gateway.mcp.enabled=true` |
| `reqstool status local -p docs/reqstool` (after the runs above) | 1504 passed, 0 failed, 0 skipped; 0 SVCs missing tests, 0 missing MVRs; exit 0 |
| `openspec validate --all --strict` | 30 passed, 0 failed |
| `mkdocs build --strict` | exit 0, no warnings |

**An earlier gate pass, at `e7c4c047`, needed three story-test runs.** Two
runs failed before any assertion did:

- The first stopped on a browser-harness error ("Cannot connect to the
  iframe") in `edit-system-token-scopes-dialog.stories.tsx`, a story this
  change does not touch. 133 of 133 tests that ran had passed.
- The second failed to import Storybook's setup module ("Failed to fetch
  dynamically imported module") in eight unchanged story files while Vite
  re-optimised dependencies. 109 of 109 tests that ran had passed.

The third run, with dependencies already optimised, passed whole. The pass
recorded above passed on its first run.

**The first `clean verify` failed one existing test.**
`HostedRemovalMigrationTests.a_fresh_database_and_an_upgraded_one_have_the_same_schema`,
for SVC_GW_AUTH_0110, migrated its "fresh" schema to the hard-coded then-latest
`V3`. It then compared that schema with the application's own, which now
carries `V4__mcp_settings.sql`. The fix compares at `latest`, so the test also
covers upgrading from V1 and from V2 through V4. That makes it stronger, not
weaker. The fix is `e7c4c047`, and the run recorded above came after it.

## CodeQL on the pull request

CodeQL raised three alerts on the new code.

- **`java/user-controlled-bypass`** (#22). In `McpBearerAuthenticationFilter`,
  a ternary decided from the request's own header whether `authenticate` ran.
  Skipping it left the request unauthenticated, and the chain then answered
  401, so nothing was bypassed. `a1b94bf2` gives the filter the facade bearer
  filter's shape instead: return early when there is no credential, and
  authenticate every credential presented. Behaviour is unchanged. The MCP
  suites and the full gate pass above ran after it.
- **`java/spring-disabled-csrf-protection`** (#21), on the `/mcp` chain. It is
  the same false positive as alerts #4, #5, #9 and #12 on the other stateless
  chains:
  - the chain creates and honours no session or cookie;
  - the credential comes only from the `Authorization` header;
  - the gateway has no CORS configuration, so a cross-site page cannot send
    that header.

  `782ccf95` replaces `csrf.disable()` with
  `csrf.ignoringRequestMatchers(<the chain's matchers>)`, as the `/hooks`
  chain does. Behaviour is unchanged: `McpIdentityProviderTests`' session
  cookie case still gets `401` and no `Set-Cookie`.
- **`java/user-controlled-bypass` again** (#23). The early return from #22
  still tested `secret.isEmpty()`, and CodeQL read that as a user-controlled
  condition deciding whether `authenticate` runs. `8ae684e2` guards on a missing
  credential only, like the facade filter. An empty bearer reaches
  `authenticate()`, which refuses it like any credential it cannot verify. The
  "empty bearer" case in `McpIdentityProviderTests` still gets the anonymous
  answer. The three mutation patches that target this filter (02, 13 and 15)
  still apply.

## Changes to existing tests

None of these weakens an assertion:

- **`ClientTelemetryBoundaryTests`** (GW_OBSERVABILITY_0008 — *No
  client-reported usage telemetry is ingested or reported*) admits the `/mcp`
  and `/mcp/*` servlet mappings and nothing else. It gains a check that
  report-shaped JSON-RPC methods are unknown over MCP.
- **`SkillConformanceVetterTests`** keeps `allowed-tools` in its conformant
  fixture. It asserts conformance findings separately and pins the one
  `mcp-degraded` advisory that field now raises.
- **`HostedRemovalMigrationTests`** is described above.
- **`LedgerTrimTests`** gains SVC_GW_RETENTION_0013. Before the fix, the MCP
  read events were never trimmed (see the next section).

## Review follow-up: MCP reads were never trimmed

ADR 0026 keeps per-identity MCP reads only under the existing retention of read
entries, but the trim allowlist held only `info-refs` and `upload-pack`.
GW_RETENTION_0009 — *Audit ledger read entries are trimmed only behind every
sink's export position* is revised to name MCP reads, and SVC_GW_RETENTION_0013
is added. The owner approved this on 2026-12-15 ("yes just continue").

The new test was run against the old allowlist and failed, as expected:
`LedgerTrimTests.mcp_reads_are_trimmed_like_facade_reads_and_mcp_settings_changes_are_not:226 [MCP read 1]`.
With the fix restored it passes, and all 11 `LedgerTrimTests` pass.


## Section 3 — trust boundary evidence

Old-coder Tier 3 (authentication, scope, served-content invariants). Worked in
the `feat/1061-skills-over-mcp` worktree. Every command below exists in the
repository; the mutation runner and coverage gate are in
`openspec/changes/archive/2026-12-15-skills-over-mcp/mutation/`.

The `mutation/` patches are frozen evidence of the runs recorded here. They
target the `src/main` of those commits, are expected to stop applying as the
code drifts, and are not run in CI; do not maintain them. A later change that
wants mutation evidence writes its own.

### Spec approval

**Obtained.** The requirements and verification cases (`docs/reqstool/`,
GW_FACADE_0037/0038/0041, GW_AUTH_0092/0093, GW_AUDIT_0011,
GW_OBSERVABILITY_0009 and their SVCs) were approved by the owner on
2026-12-15. Their words: "yes", approving the spec with the load metric
tagged by route kind only. No requirement or SVC wording was changed by this
section.

### RED — each test observed failing before the code existed

Tests committed first in `14f6d6b8` (on top of the dependency in `72df9d47`),
then run with no MCP code in the tree:
`./mvnw test -Dtest='Mcp*Tests' -Dskip.pnpm -Dskip.installnodepnpm -Dskip.ui.verify=true`
→ `Tests run: 19, Failures: 13` (the other six were section 2's settings and
migration tests, and `McpDisabledTests`).

| SVC | Test | RED reason observed |
| --- | --- | --- |
| SVC_GW_FACADE_0039 | `McpServingTests.a_client_lists_gets_and_reads_an_approved_skill_and_its_digests_match_the_served_commit` | `server/discover` answered 401 by the web chain (no MCP surface) |
| SVC_GW_FACADE_0040 | `McpDisabledTests.with_mcp_disabled_the_mcp_path_answers_as_unknown_and_nothing_is_advertised` | **Passed** — absence is the pre-existing state. Proven non-vacuous by mutants 11 and 12 below, which register the chain or the metadata endpoint while MCP is off and are killed by this test |
| SVC_GW_FACADE_0041 | `McpServingTests.quarantined_held_and_withdrawn_content_is_unreachable` | the unknown-URI answer was not a JSON-RPC error |
| SVC_GW_FACADE_0042 | `McpServingTests.a_uri_escaping_its_skill_directory_is_refused_as_unknown` | 401, no surface |
| SVC_GW_FACADE_0043 | `McpEndpointsTests.the_global_and_marketplace_endpoints_serve_the_same_skill_under_their_own_uris` | 401, no surface |
| SVC_GW_FACADE_0044 | `McpEndpointsTests.a_marketplace_with_its_endpoint_or_global_setting_off_is_unknown_on_that_route` | 401, no surface |
| SVC_GW_FACADE_0047 | `McpServingTests.a_skill_over_the_per_skill_limits_is_withheld_whole_and_reported` | 401, no surface |
| SVC_GW_FACADE_0049 | `McpConformanceTests.the_skills_extension_server_scenarios_pass` | the suite got `HTTP 401` on `server/discover`; all three scenarios exit 1 |
| SVC_GW_AUTH_0114 | `McpAuthenticationTests.a_token_scoped_to_one_marketplace_cannot_see_another_on_either_endpoint` | 401, no surface |
| SVC_GW_AUTH_0115 | `McpIdentityProviderTests.every_credential_the_facade_refuses_is_refused_and_no_session_or_header_stands_in_for_one` | no `WWW-Authenticate` challenge on the refusal |
| SVC_GW_AUTH_0115 | `McpAuthenticationTests.with_identity_provider_tokens_disabled_a_signed_one_is_refused_as_no_credential` | 401 identical to no credential before the code — **passed**; the absence of identity-provider acceptance is the default posture. Kept as regression armour |
| SVC_GW_AUTH_0116 | `McpAuthenticationTests.without_an_identity_provider_the_metadata_names_the_gateway_and_no_authorization_server` | challenge `null`, expected `Bearer resource_metadata="…/.well-known/oauth-protected-resource/mcp"` |
| SVC_GW_AUTH_0116 | `McpIdentityProviderTests.with_an_identity_provider_the_metadata_names_it_as_the_authorization_server` | challenge `null` |
| SVC_GW_AUDIT_0011 | `McpIdentityProviderTests.every_read_is_on_the_ledger_attributed_with_loads_distinguished` | 401, no surface |
| SVC_GW_OBSERVABILITY_0009 | `McpLoadMetricTests.loads_are_counted_with_closed_vocabulary_tags_only` | 401, no surface |

One assertion was added after GREEN (the SKILL.md resource in a directory
listing is named and described by its frontmatter, the extension's Resource
Metadata clause). It was observed failing with that code reverted
(`expected: "hello" but was: "SKILL.md"`) before the code was restored.

SVC_GW_AUTH_0115 and SVC_GW_AUTH_0116 each need two contexts (identity-provider
tokens on and off), so each maps to two test methods rather than design 17's
one.

### GREEN

Implementation in `65a396b4` (index, withheld report), `5b922000` (chain,
metadata), `bf8f5740` (server, features, ledger, metric). On the first run
after it every test above passed: `Tests run: 19, Failures: 0`.

Two defects were then found by tests added for the coverage layer and fixed
RED→GREEN in `b4d6d96d`: a path naming no route answered 401 where 404 was
due (`McpProtocolTests.a_path_that_names_no_route_is_not_found`: `expected:
404 but was: 401`), and the transport's own refusals were rewritten the same
way (`…the_transport_refuses_what_it_does_not_serve_with_its_own_status`:
`expected: 405 but was: 401`). Both came from `sendError` leaving the MCP
chain through an error dispatch.

Final fresh run of the MCP suites, from the coverage gate below at
`93f29870`: `Tests run: 33, Failures: 0, Errors: 0, Skipped: 0`
(McpServingTests 4, McpEndpointsTests 2, McpAuthenticationTests 3,
McpIdentityProviderTests 3, McpDisabledTests 1, McpLoadMetricTests 1,
McpConformanceTests 1, McpProtocolTests 7, McpIndexTests 1, McpUrisTests 2,
McpFrontServletTests 2, McpSkillIndexesTests 2, and section 2's
McpSettingsTests 3 and McpSettingsMigrationTests 1).

### Gauntlet

| Layer | Command | Result |
| --- | --- | --- |
| MCP suites | `openspec/changes/archive/2026-12-15-skills-over-mcp/mutation/coverage.sh` (runs `-Dtest='Mcp*Tests'`) | 33 run, 0 failures |
| Regression, suites the change reaches | `./mvnw test -Dtest='ContextBudgetTests,ConfigSurfaceBudgetTests,OpenApiContractTests,OpenApiDocsTests,FacadeTests,IdpBearer*…,ClientTelemetryBoundaryTests,…'` (32 classes: security chains, facade, sessions, forwarded headers, roles, machine API, SPA routes, error contract, estate, adoption, ledger, API contract) | 128 run, 1 failure: `ClientTelemetryBoundaryTests` pinned the mounted servlets to `/` and `/git/*`. Admitted `/mcp` and `/mcp/*` only, with a new check that a report-carrying method is not found over MCP (`93f29870`); rerun green. The other 127 passed |
| Full suite | — | **Delegated**: the orchestrator runs `./mvnw clean verify` with all gates; this section ran targeted suites only, to keep the shared machine's memory free |
| Context budget | `ContextBudgetTests` (in the regression run) | 28 distinct contexts, unchanged: `McpDisabledTests` shares `SessionCookieTests`' context, `McpIdentityProviderTests` the identity-provider one |
| Format, lint | `./mvnw spotless:check checkstyle:check` | clean |
| Coverage, changed classes | `coverage.sh` (JaCoCo 0.8.15 from the command line, 90% line floor per new class, exits 1 below it) | at the time, all 15 classes (25 after the review follow-up, below) at or above the floor; lowest McpParams 90%, McpSkillIndex 95%; the filter, the chain, the URI parser, the front servlet and the features 100%. Negative control: its first run exited 1 with five classes below the floor, which is what led to the tests in `b4d6d96d` |
| Mutation | `openspec/changes/archive/2026-12-15-skills-over-mcp/mutation/run.sh` (no PIT in the build, so hand-written mutants; fails closed on a patch that does not apply, a build that never reaches a test, or a restore that leaves `src` changed) | fresh at `93f29870`: `mutants: 15, killed: 15, survived: 0`, runner exit 0; after the review follow-up, at `f8998df9`: `mutants: 22, killed: 22, survived: 0`. Negative control `controls.txt` (a comment-only change): `SURVIVED`, runner exit 1. The first run, before `79d7daac`, had one survivor (12, the metadata endpoint registered while MCP is off, reachable by a portal session); `McpDisabledTests` now probes as a session and kills it |
| Property | `McpUrisTests` (200,000 generated URIs biased to `.`, `%`, `\`, `/`; every accepted URI is exactly its segments rejoined and no segment is empty, `.`, `..` or holds an escape character) | passes; proven non-vacuous by letting dot segments through, which both tests caught (`Expecting an empty Optional but was containing value: ["a", "..", "b"]`) |
| Real execution | `McpConformanceTests` runs `@modelcontextprotocol/conformance` 0.2.0-alpha.12 from Node against the running gateway | `sep-2640-skills-enumeration` 32/32, `-manifest` 4/4 (two SHOULD checks untestable because `resources/list` is an empty page by design 1), `-directory` 7/7 |
| Supply chain | `pnpm audit`; licences from the POMs | MCP SDK 2.2.1 MIT, Reactor Apache-2.0, conformance MIT. The audit's two moderate findings are `glob` through `testcontainers`, present before this change; none comes from the conformance package |
| Secrets | diff review | no credential in the diff; tokens and keys in the tests are minted at run time |

Mutants, each named for the bug it plants: 01 scope ignored, 02 machine
credential accepted, 03 endpoint setting ignored, 04 global setting ignored,
05 load recorded as a plain read, 06 file limit off by one, 07 load counted
under the wrong route, 08 digest not SHA-256, 09 cache scope public, 10
quarantine served, 11 MCP chain registered while MCP is off, 12 metadata
endpoint registered while MCP is off, 13 forwarded-user header trusted as the
principal, 14 a server that resolves dot segments and reads the tree, 15 an
unvalidated bearer token accepted where identity-provider tokens are off.
Added with the review follow-up: 16 a read not pinned to the located commit,
17 an empty global listing left off the ledger, 18 an uncapped
`marketplace.json`, 19 symbolic links served, 20 a URI collision served,
21 an index built per request, 22 one marketplace's failure failing the global
listing. Mutants 04 to 08, 10, 13 and 14 were regenerated against the
refactored classes (13 had stopped applying already, after `a1b94bf2`); each
plants the same bug as before.

Not mutated, and why: the URI parser's dot-segment check alone (the index
lookup refuses the same URIs, so that mutant is equivalent at the surface; the
property test kills it directly), and `McpServerConfiguration`'s own
conditional alone (with the chain absent, the web chain refuses before the
servlet is reached; a session holder would reach discovery, but `McpAccess`
sees no marketplaces for a session credential).

### Review follow-up: PR #1062 review, serving core

Seventeen review comments on the serving core, fixed in `782ccf95` (fix),
`9052198e` (refactor), `b6aefeed` (perf) and `f8998df9` (refactor). Spec
approval for these: **not obtained** (autonomous run, on the owner's
instruction to fix every comment); no requirement or SVC wording changed.
Each behaviour test below was run before its fix and observed failing:

| Comment | Test | RED observed before the fix |
| --- | --- | --- |
| 4932633897 read not pinned to the served SHA | `McpSkillIndexesTests.a_file_is_read_only_while_the_commit_it_was_located_in_is_the_one_served` | `Expecting an empty Optional but was containing value: [45, 45, 45, …]`: the superseded commit's blob was read |
| 4932633910 `skills/list` without params | `McpParamsTests.params_are_optional_where_nothing_is_required_and_refused_where_a_uri_is` | `McpException: params.uri is required` on a list method |
| 4932634084 empty global listing unrecorded | `McpIdentityProviderTests.a_global_listing_that_lists_nothing_is_on_the_ledger_too` | `Expected size: 1 but was: 0` |
| 4932634127 URI collision reported as `name-mismatch` | `McpIndexTests.skills_the_extension_could_not_carry_as_written_are_withheld_with_their_reason` (expected reason changed to `uri-collision`) | `"hello"="name-mismatch"` where `uri-collision` was expected |
| 4932634101, 4932633931 one marketplace's storage failure | `McpServingTests.one_marketplace_whose_storage_fails_takes_down_neither_the_global_endpoint_nor_the_settings` | the global `skills/list` answered `{"code":-32603,"message":"Internal error"}` |
| 4932634050 `endpointUrl` while the endpoint is off | `McpSettingsTests.a_marketplace_whose_own_endpoint_is_off_offers_no_endpoint_address` | `JSON path "$.endpointUrl" Expected: null` |
| 4932633878 index build stampede | `McpSkillIndexesTests.concurrent_cold_requests_for_one_commit_build_its_index_once` | `expected: 1 but was: 8` builds |
| 4932633878 cache bound | `McpSkillIndexesTests.the_cache_holds_one_index_per_serving_marketplace_and_drops_a_superseded_one` | `expected: 1 but was: 2` entries |
| 4932633966 uncapped manifest | `McpSkillIndexBuildTests.a_manifest_over_the_declaration_cap_declares_no_plugin` | `["big/x"]` where `["x"]` was expected |
| 4932633978 unbounded reads | `McpReadBudgetTests.reads_are_admitted_while_their_files_fit_the_budget_and_refused_once_the_wait_runs_out` | against a stub that admits everything: `Expecting code to raise a throwable` |
| 4932634206 server and vetter disagree | `SkillConformanceVetterTests.theAdvisoryCoversEverySkillMcpServesUnderTheNameMcpServesItBy` | no finding for `plugins/hello/extra/deep/SKILL.md`; names `hello/hello` and `loose/loose` |
| 4932634034 symlink and gitlink | `McpSkillIndexBuildTests.a_symbolic_link_or_submodule_in_a_skill_is_neither_listed_nor_readable` | **passed**, as the exclusion already existed. Proven non-vacuous with a throwaway mutant admitting every mode but a gitlink: `Expecting empty but was: [Withheld[skill=y, reason=invalid-frontmatter]]`; restored and checked with `git diff`. Kept as regression armour (mutant 19) |

The `SkillConformanceVetterTests` fixture for degraded skills gained a
manifest naming its plugins, so its existing `<plugin>/<skill>` assertions
keep meaning what MCP serves; no assertion was changed. 4932634397 (CSRF) is
covered by the existing cookie case above. The structural comments
(4932634188, 4932634223, 4932634239) were refactors under green.

`skills/list` with no `params` cannot reach the feature in practice: SDK
2.2.1 refuses a request without `params._meta` first (`params is required`).
The fix is kept for a client or SDK that hands over `null`. The SDK answers
any exception other than `McpException` as `-32603 Internal error` with no
message, so storage errors do not leak paths (checked in the bytecode of
`McpServer.errorResponse`).

Fresh runs at `f8998df9`, after the last code edit:

| Layer | Command | Result |
| --- | --- | --- |
| Targeted suites | `./mvnw test -Dtest='Mcp*Tests,ClientTelemetryBoundaryTests,SkillConformanceVetterTests,McpDegradation*,OpenApiContractTests,ContextBudgetTests,ConfigSurfaceBudgetTests,PluginComponentsTests,ContentTests,ContentDiffTests,InventoryBoundTests,ExecutableSurfaceVetterTests,UnreadableComponentFileTests,HeldHookTextRedactionTests'` (Spotless and Checkstyle not skipped) | 228 run, 0 failures, exit 0 |
| Coverage | `coverage.sh`, now 25 classes (the split classes, `McpSettingsViews`, `McpReadBudget` and `SkillLayout` added) | exit 0, all at or above 90% lines; lowest `McpParams` 92%, `SkillLayout` 93% |
| Mutation | `run.sh` | `mutants: 22, killed: 22, survived: 0`, exit 0. Control `run.sh controls.txt`: `SURVIVED`, exit 1 |
| Full suite | — | Not run here (shared machine); delegated to the orchestrator's `clean verify` |

### Known limits

- Mutants are hand-written, not generated; twenty-two cannot show the suite
  catches every bug, only these.
- Uncovered lines left after the coverage layer are defensive: the SHA-256
  `NoSuchAlgorithmException`, an unparseable `marketplace.json`, and a feature
  reached without the front servlet's context. Symbolic links, submodules and
  frontmatter timestamps and binary are now tested directly.
- The index cache drops a marketplace's entry when it stops serving, but an
  entry for a marketplace that is deleted outright stays until restart: at
  most one index per marketplace ever served by the process.
- During an approval, requests that still see the old commit and requests
  that see the new one can each replace the other's cache entry, rebuilding
  until the old ones drain.
- The read budget holds a read's share while its bytes are read and encoded;
  the SDK's serialization of the response happens after the share is
  returned, so the heap bound is the budget plus the responses in flight.
- A frontmatter timestamp is served as an ISO-8601 string; a host's YAML parser
  may give a date, so a skill with one can fail the host's frontmatter
  comparison.
- The extension's two SHOULD checks on SKILL.md resource metadata are not
  testable by the suite, because skills are not listed as plain resources.
