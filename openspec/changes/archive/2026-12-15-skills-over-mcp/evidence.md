# Evidence: skills-over-mcp

Implements issue #1061 under ADR 0026, in one PR.

**Commit under test:** `94062e0c`, the last commit that changes code or
baselines. It, `71bcce70`, `e9aff8e9` and `07349664` act on CodeRabbit's
reviews of the review-only PRs (see "CodeRabbit review"), and `f7377861` merges
`main` again (Renovate's vite update; the lockfile is main's with the
conformance suite added back). Before them, `80a4e7c0` and `12ab0fc4` act on an external review (built-in default off, the read budget's
share map, docs, ADR 0026's acceptance note; see "External review"), and
`ef5306bb` merges `main` (Renovate dependency updates; the lockfile is main's
with the conformance suite added back). Those follow the second full review's
fixes (`6ce340a2`, formatted in `b8b71739`), the first review's follow-ups, the
CodeQL fixes ending at `8ae684e2`, and the rebase onto `main` at `f40f1121`.
Later commits change only this file.

## Gates, one fresh run after the last code edit

| Gate | Result |
| --- | --- |
| `./mvnw clean verify` | BUILD SUCCESS. Java: `Tests run: 1483, Failures: 0, Errors: 0, Skipped: 9`. 0 Checkstyle violations. Frontend unit: 48 files, 376 tests pass. Jar `skills-gateway-server-0.11.0-89-SNAPSHOT.jar` packaged |
| `pnpm test:stories` | 32 files, 170 tests pass |
| `pnpm test:visual` | 32 files, 170 tests pass against the baselines committed in `94062e0c`. The first run lost its browser connection to the container mid-run (`VITEST_BROWSER_CONNECTION_CLOSED` in `tokens.stories.tsx`, no story mismatched); the rerun passed whole |
| `pnpm e2e` | 35 passed (2.8m), including `an_admin_puts_a_marketplace_in_the_global_mcp_endpoint_and_returns_it_to_the_default` against a gateway with `skills-gateway.mcp.enabled=true` |
| `reqstool status local -p docs/reqstool` (reqstool 1.0.1, after the runs above) | `435/435 complete · 0 incomplete · PASS`; exit 0 |
| `openspec validate --all --strict` | 30 passed, 0 failed |
| `mkdocs build --strict` | exit 0 |

Every other gate passed on its first run in this pass. The containers ran on Podman.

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
- **`RevetEnforceTests.aViolationNamesTheIdentitiesThatReadTheSnapshotOverMcp`**
  (SVC_GW_VETTING_0016) now expects an identity that only listed or got a skill
  to be named, by the owner's decision in the second review. It names more
  identities, never fewer, and gains `mcp-directory` and `info-refs` cases that
  must stay unnamed.
- **`McpServingTests.a_skill_over_the_per_skill_limits_is_withheld_whole_and_reported`**
  (SVC_GW_FACADE_0047) asserted a `marketplace` field on each withheld skill.
  The field is gone, so the test asserts the report names its marketplace once,
  as `name`, and that no skill repeats it.
- **`McpReadBudgetTests`** is rewritten for the weighted, per-identity budget;
  each old case (budget spent, a file heavier than the budget, an interrupted
  wait) has a counterpart, and the interrupted case now also checks that the
  share was given back.

## Review follow-up: MCP reads were never trimmed

ADR 0026 keeps per-identity MCP reads only under the existing retention of read
entries, but the trim allowlist held only `info-refs` and `upload-pack`.
GW_RETENTION_0009 — *Audit ledger read entries are trimmed only behind every
sink's export position* is revised to name MCP reads, and SVC_GW_RETENTION_0013
is added. The owner approved this on 2026-12-15 ("yes just continue").

The new test was run against the old allowlist and failed, as expected:
`LedgerTrimTests.mcp_reads_are_trimmed_like_facade_reads_and_mcp_settings_changes_are_not:226 [MCP read 1]`.
With the fix restored it passes, and all 11 `LedgerTrimTests` pass.


## Review follow-up: PR #1062 second review

Twenty-eight comments from the second full review, at `98d83ef8`, fixed in
`6ce340a2` (fix) and `b8b71739` (formatting only). Three decisions came from
the owner on 2026-12-16: a bulk change sets values only; the revocation report
names MCP clients that listed or got a skill; GW_FACADE_0041 reports the reason
a skill is withheld. Two requirements and two SVCs changed wording:
GW_VETTING_0016 — *Re-vetting violations are announced with their affected
consumers* (0.6.0), GW_FACADE_0041, renamed *Skills MCP cannot carry as
approved are withheld*, SVC_GW_VETTING_0016 and SVC_GW_FACADE_0047.

**RED was not observed for these tests.** They were written with their fixes,
and most use types the fixes introduced (`McpSkillFiles`, the sealed
`Verdict`, the per-identity budget), so they do not compile against the code
before the fixes. The gate run above is the evidence that they pass.

| Finding | Change | Test |
| --- | --- | --- |
| A self-referencing YAML anchor overflows the stack | `McpFrontmatterJson` refuses a cycle or nesting over 64; such a skill is withheld as `invalid-frontmatter`; a stack overflow fails one build | `McpFrontmatterJsonTests` (three cycles, a repeated alias, the depth limit); `McpSkillIndexBuildTests.a_frontmatter_whose_anchors_make_it_contain_itself_is_withheld_and_the_rest_are_served` |
| Failed builds were rebuilt by every request | A failed build is remembered for a minute, then retried | `McpSkillIndexesTests.a_failed_build_is_remembered_for_a_while_and_then_tried_again` |
| Listings, entries and directory reads were not re-pinned | `served()` re-reads the ref once the index is ready | `McpSkillIndexesTests.a_listing_is_never_answered_from_a_commit_the_ref_moved_past_while_it_was_indexed` |
| A stale request evicted the current index | A request on a superseded commit builds without caching | `McpSkillIndexesTests.a_request_still_on_a_superseded_commit_does_not_evict_the_current_index` |
| Waiting on a build had no bound | A waiter gives up after 30 s | `McpSkillIndexesTests.a_request_waits_a_bounded_time_for_another_requests_build` |
| One credential could hold the whole read budget | Heap-weighted budget, a quarter per identity, non-fair, released before the ledger write | `McpReadBudgetTests` |
| The bulk preview's "writes nothing" was untrue | `McpSettingsService.setValue` for bulk; a new reason alone is `mcp-setting-reason-updated` | `McpSettingsTests.a_bulk_change_never_rewrites_a_marketplace_that_already_holds_the_value_whatever_its_note`, `a_reason_only_change_is_stored_and_audited_but_a_repeat_is_not` |
| Listing clients were not named on revocation | `fetchersOf` counts `mcp-list` and `mcp-get` | `RevetEnforceTests.aViolationNamesTheIdentitiesThatReadTheSnapshotOverMcp` |
| A read that raced an approval was refused | The read locates the URI again in the commit served now | **No dedicated test**: the race needs an approval between locate and read inside one request. The refusal it builds on is covered by `McpSkillIndexesTests.a_file_is_read_only_while_the_commit_it_was_located_in_is_the_one_served` |
| No assertion for a manifest-less plugin-shaped skill | — | `SkillConformanceVetterTests.withoutAManifestAPluginShapedSkillIsNamedBySkillAloneAndItsPluginsHooksStillCount` |

The other findings were documentation (the "index cannot be built" paragraph,
the reason-only request, the reconcile Javadoc) and structure, refactored
under green: `McpTarget` delegation, `McpSkillFiles`, the sealed `Verdict` and
reason constants, one withheld type, `qualifiedPath` and `Skill.plain`, the
`directoryOf` wrapper, `LedgerScope.require`, the shared withheld schema text,
the logarithmic collision scan, one MCP setting toggle, `lib/on-off.ts`, the
unused `repositoryPath`, and the MSW exports. The symlink end-to-end comment
needed no code: ingestion refuses a tree holding a symbolic link or a
submodule (`NonRegularEntryTests`), so no approved snapshot can carry one to
the MCP endpoints. CodeQL alert #23 was dismissed as a false positive.

The mutation patches under `mutation/` are frozen evidence of the first round
and were not rerun here; several no longer apply to this code.

## External review

An external review of the trust boundary at `85cf106c` (the auth chain,
`McpAccess`, the reader, the index cache, the read budget, the migration and
ADR 0026), on 2026-12-16, found nothing blocking. Acted on in `12ab0fc4` and
`80a4e7c0`, with the owner's decisions:

| Point | Outcome |
| --- | --- |
| Enabling the flag exposed every marketplace | The built-in default of both settings is off; GW_FACADE_0039 — *MCP endpoint settings resolution* says so. A declared global default is now stored even when it equals the built-in one, so it does not rest on it. `McpSettingsTests` and `EstateReconciliationTests` test the built-in default; the test base turns the global defaults on before each test so the serving suites read as before |
| Identity-provider tokens read every marketplace | Documented on the reference page and in ADR 0026's consequences; scoping by claim is #1069 |
| ADR 0026 accepted in the implementing PR | No second reader is available. ADR 0026 states that it was accepted by the owner without an independent human review |
| The per-identity share map never shrank | An identity's entry is removed when its last read is done; `McpReadBudgetTests.an_identity_is_held_only_while_it_has_a_read_waiting_or_in_flight` |
| Metadata URLs come from the request | Documented: they need the forwarded-header strategy behind a proxy, as the portal's sign-in redirect does |
| Ledger rows per listing | Documented, with a rough volume and what a stalled sink does to trimming |
| Pre-release protocol dependencies | #1068 tracks replacing `SkillsFeature` and `SkillResourcesFeature`; both link it |
| The client allowlist blocks other servers | The warning now precedes the example |

**The portal stories now show the built-in default as off.** Writing any new
or changed baseline used to fail with "Couldn't write file to fs", locally and
in CI's failure artifact. The cause was Vitest, not the container runtime:
it takes a browser server driven by a remote browser for one exposed to the
network and turns file writes off (`Cannot modify file … File writing is
disabled because the server is exposed to the internet`). `94062e0c` allows
writes, not exec, on the visual project's pinned local port, which the
container reaches only through Playwright's tunnel. The Defaults and Nothing
Withheld stories were then corrected and their baselines regenerated in the
pinned container; CI's Storybook job passes against them.

## CodeRabbit review

CodeRabbit skips a pull request of more than 100 files, so the serving
surface, the settings and the tests were opened as review-only PRs #1072,
#1073 and #1074, which are closed unmerged after review. Twelve comments on
#1072 (the serving surface): eight fixed in `07349664`, four declined. Every
thread was answered on #1072.

### #1072, the serving surface

**RED was not observed for these tests.** They were written with their fixes;
the gate run above is the evidence that they pass.

| Finding | Change | Test |
| --- | --- | --- |
| Repeated YAML aliases expand a small frontmatter into millions of values | Conversion counts every value it writes and refuses past 10,000; such a skill is withheld as `invalid-frontmatter` | `McpFrontmatterJsonTests.a_value_repeated_into_more_than_the_budget_has_no_json_form`; `McpSkillIndexBuildTests.a_frontmatter_whose_aliases_expand_past_the_budget_is_withheld` |
| A URI of many segments costs a lookup per prefix | `locate` tries only prefixes as deep as the deepest skill path | `McpSkillIndexBuildTests.a_uri_of_many_segments_is_located_as_cheaply_as_a_short_one` |
| A file whose name no URI can carry was listed but unreadable | The skill is withheld with a new reason, `invalid-path`, decided by the URI parser's own rule | `McpSkillIndexBuildTests.a_skill_with_a_file_no_uri_can_name_is_withheld_and_the_rest_are_served` |
| A concurrent value change could be recorded as a reason update | The decision reads its row `FOR UPDATE` | — (covered by the existing `McpSettingsTests`) |
| A settings change and its ledger entry could commit apart | `set`, `setValue` and `clear` are `@Transactional` | — (covered by the existing `McpSettingsTests`) |
| The 401 challenge routed on the encoded path | It routes on the decoded path, as the front servlet does | `McpAuthenticationTests.a_percent_encoded_marketplace_path_is_challenged_with_that_marketplaces_metadata` |
| The conformance test's wait could hang | Output goes to the report file; a run still alive is destroyed | the test itself |
| The migration test could leave `search_path` changed | `RESET search_path` in a `finally` | the test itself |

Declined: the read budget's lease is released before the response is
serialized, which is the recorded known limit below (moving the ledger write
back inside the lease would hold budget during a slow ledger); and three
requests to put `@SVCs` on unit tests of internals (`McpFrontServletTests`,
`McpReadBudgetTests`, `McpIndexTests`), which the repository reserves for
tests that verify a verification case end to end.

### #1073, the settings and server side

Six findings, all acted on in `e9aff8e9`, two of them with the owner's
decisions of 2026-12-17 (keep each identity's latest MCP delivery per commit;
state the loads window's limit as a caveat). GW_RETENTION_0012 — *The ledger
trim keeps each identity's latest delivery* is revised to cover MCP and
SVC_GW_RETENTION_0014 is added; the owner approved that direction when choosing
it. Each behaviour test was run against the code before the fix (the fix's
`src/main` stashed) and observed failing:

| Finding | Change | Test, and the failure before the fix |
| --- | --- | --- |
| The trim could remove an MCP-only client's last record, so a revocation no longer named it | The trim keeps each identity's latest `mcp-list`, `mcp-get`, `mcp-load` or `mcp-read` per marketplace and commit; `V4` adds the partial index its test uses | `LedgerTrimTests.each_identitys_latest_mcp_delivery_of_each_commit_survives_and_still_names_it_on_revocation`: `Expecting value to be true but was false` |
| An estate default could widen before a marketplace's declared exclusion, and a refused URL correction stopped the exclusion | An existing marketplace's MCP settings are applied first | `EstateReconciliationTests.a_declared_exclusion_holds_when_the_same_entry_is_refused_and_the_default_is_widened`: `Expecting value to be false but was true` |
| One skill's frontmatter hooks degraded its plugin's other skills | Only hooks the plugin declares, and hook modules, count | `SkillConformanceVetterTests.hooksOneSkillDeclaresDegradeThatSkillAloneNotItsPluginsOthers`: `Expected size: 1 but was: 2` |
| The loads report did not say a window can be longer than the ledger holds | A fifth caveat in the response and the docs | `LoadsTests.the_loads_report_counts_the_window_states_its_caveats_and_names_no_identity`: `Expected size: 5 but was: 4` |
| The MCP trim test's settings rows sat above the watermark, so it could not catch a settings event admitted to the allowlist | The watermark is the last settings row | Test-only. Proven by a mutant admitting `mcp-setting-cleared` to `TRIMMABLE_EVENTS`: `[MCP settings entry 10] Expecting value to be true but was false`; restored and checked with `git diff` |
| The declarative-estate guide's CI check filtered on `.outcome`, which the report does not have | It filters on `.action`; the estate reference lists every entry kind | Docs |

The loads caveat changes the operation's description, so `openapi.json` and
`types.gen.ts` were regenerated from the served document. The portal renders
the caveats the API sends, and the stories' fixtures are unchanged, so no
visual baseline moved.

### #1074, the portal, docs and requirements

Twenty findings: seventeen inline, two in the review body, one nitpick. Acted
on in `71bcce70` (code, docs, requirements) and `94062e0c` (baselines), with
the owner's decisions of 2026-12-17: name readers of a skill's root directory;
read the token at a prompt in the MCP command; decline binding a bulk change to
marketplace ids; fix the two stale stories. Each behaviour test was run against
the code before its fix and observed failing:

| Finding | Change | Test, and the failure before the fix |
| --- | --- | --- |
| A skill-root directory listing delivers `SKILL.md`'s description, but its reader was not named on revocation | The revocation report and the trim count it as a delivery; other directory reads stay unnamed. GW_VETTING_0016 and its verification case revised; the `V4` index covers it | `RevetEnforceTests.aViolationNamesTheIdentitiesThatReadTheSnapshotOverMcp` (`could not find the following elements`); `LedgerTrimTests.each_identitys_latest_mcp_delivery_of_each_commit_survives_and_still_names_it_on_revocation` (`Expecting value to be true but was false`) |
| The MCP command asked the user to paste a token into the shell | It reads the token at a prompt that does not echo it, as the git step does | `marketplace-detail.test.tsx` asserts the composed command; baselines regenerated |
| A failed MCP lookup hid MCP as if the deployment had none | The wizard says so, with Try again | `a_failed_mcp_lookup_is_shown_with_a_retry_and_not_hidden_as_no_endpoint` (failed: no `wizard-mcp-error`) |
| A changed selection left the review open, so Apply could send an empty request | Changing the selection closes the review | `changing_the_selection_closes_the_review_so_nothing_unreviewed_can_be_applied` (failed) |
| On and Off stayed pressable during a save | `SegmentedGroup` takes `disabled` | `a_default_being_saved_leaves_no_on_or_off_pressable` (failed) |
| A row's clear replaced Apply's callbacks | Its own observer, and a per-call promise | `clearing_a_row_while_a_bulk_change_is_in_flight_keeps_the_bulk_result` (failed) |
| The conformance proxy sent the token over plain HTTP to an HTTPS endpoint; a server without the Skills extension could pass | `https.request` for HTTPS; the run requires `server/discover` to declare `io.modelcontextprotocol/skills` | `McpConformanceTests`: 32/32, 4/4, 7/7 after the check |
| Requirements | GW_RETENTION_0010 names MCP reads in the trimmable set; GW_AUDIT_0011 records a listing once per marketplace with no skill or file; SVC_GW_FACADE_0043 turns both settings on | Text only; the tests already asserted this behaviour |
| Docs | The claude.ai connector exception, MCP loads trimmed, settings examples under the off default, lowercase bulk statuses, MCP in the fetchers description, the configuration default, revocation versus a client's cache | Docs |

Declined: binding a bulk change to marketplace ids (recorded in the design as a
known limit: a marketplace replaced under the same name between review and
Apply gets the setting and serves nothing until its own snapshot is approved);
splitting GW_FACADE_0037, 0039, 0042 and GW_AUTH_0092 into child requirements
(their verification cases already trace each behaviour); and the review-only
PR's description check.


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
- The read budget weights a read at three times its file and holds its share
  while the bytes are read and encoded; the SDK's serialization of the response
  happens after the share is returned, so the heap bound is the budget plus the
  responses in flight. An identity's share is removed when its last read
  is done.
- A failed index build is remembered for a minute, so a transient storage
  failure keeps a marketplace unreadable over MCP for up to that long.
- A frontmatter timestamp is served as an ISO-8601 string; a host's YAML parser
  may give a date, so a skill with one can fail the host's frontmatter
  comparison.
- The extension's two SHOULD checks on SKILL.md resource metadata are not
  testable by the suite, because skills are not listed as plain resources.
