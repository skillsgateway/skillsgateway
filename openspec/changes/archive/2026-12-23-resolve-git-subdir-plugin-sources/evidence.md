# Evidence: resolve-git-subdir-plugin-sources

One final fresh run of the gates after the last code edit, on commit `5e60b524`
(`test(ingestion): split mutation-run errors per test and fix case order`), on
main `d58be8a5`. Run 2026-12-23 in a cloud container (JDK 25 Temurin, Maven
3.10.3, Docker). The later commit adds only this file's update.

That commit changed only a test (`GitSubdirResolutionTests` walks its cases in
written order) and the mutation runner, so this third run repeats `mvn clean
verify` (1523 tests, 0 failures, 0 errors, 9 skipped), reqstool, `openspec
validate` and `mkdocs build`, all with the results below; the Storybook and
visual suites, untouched by it, keep the second run's 170/170 on `a16b78b2`.

This is the second run. Automated review of the first (`f33d6255`) found that
the control-character check let the C1 range (U+0080 to U+009F, NEL among
them) through to the fetch; it now uses `Character.isISOControl`, and
`PluginSourceTests` refuses U+0085 and U+009F while still accepting ordinary
non-ASCII names. Review also tightened the mutation runner (apply and revert
are checked, logs go to a directory of the run's own, and a kill needs a failed
assertion, so an infrastructure error stops the run) and made the docs separate
the whole-repository fetch and its limits from the subtree measurements.

Tier: `.claude/skills/old-coder` applies. Ingestion is a trust boundary: this
change makes the gateway choose which part of a repository it did not write
becomes a served plugin, from a manifest-supplied URL and path.

Spec approval: the owner reviewed draft PR 1077 and asked for the
implementation to continue (2026-12-23). Review before implementation moved the
migration to `V5` (main already had `V4__mcp_settings.sql`), set the
requirements' revision to 0.6.0, and corrected two claims in the design: the
expansion ratio is judged over the subtree and so rarely trips for a small
subtree (content outside it is bounded by `max-received-bytes` and the
deadline, as every `github` source's history already is), and `git` already
fetches a manifest-supplied URL, so `git-subdir` is not the first.

## Fails before

`GitSubdirResolutionTests.a_git_subdir_source_grafts_only_the_subdirectory_it_names`
and an inverse probe asserting the whole-repository layout, with
`allowed-types=github,git-subdir`, run against unmodified main (`23b30ea9`, the
fixture's `publishEntries` copied in):

```
GitSubdirRedProbeTests.a_git_subdir_source_grafts_only_the_subdirectory_it_names <<< FAILURE!
  [path _plugins/tools/skills/tool/SKILL.md in 95467400…] Expecting actual not to be null
GitSubdirRedProbeTests.inverse_probe_the_whole_repository_is_grafted_today   passed
  (_plugins/tools/.mcp.json and _plugins/tools/plugin/skills/tool/SKILL.md both present)
Tests run: 2, Failures: 1, Errors: 0
```

The pinned github-only closure digest
(`SnapshotClosureDigestTests.GITHUB_ONLY_DIGEST`, `7700e21f…`) was printed by the
unmodified `SnapshotClosure` in the same run and matches an independent
recomputation of the framing. The github-only composite message is pinned as a
literal of the pre-change format; a composite SHA cannot be pinned because the
upstream fixture commits with the current time.

## Mutation

`mutation/run.sh` applies each patch, runs `PluginSourceTests`,
`ExternalSourceAdmissionTests`, `SnapshotClosureDigestTests`,
`ManifestRewriterTests` and `GitSubdirResolutionTests`, reverts, and fails closed
(hardened after review, see above; `grep -a` because a refused path's control
character reaches the test log). Full output: `mutation/RESULTS.txt`, rerun
after the C1 fix with patch 04 regenerated against the new check, and again
after a second review round made the runner check every errored test against
`mutation/expected-errors.tsv`. Only mutant 04 errors, and only as it should:
without the control-character check a NUL path reaches the fetch, and its
violation fails the PostgreSQL insert (`invalid byte sequence for encoding
"UTF8": 0x00`), the hazard the check exists for. Any other error stops the run:
a third review round made the runner split the log into one record per errored
test and require as many records as the reported `Errors` count, and it now
begins with a self-test whose negative controls (an expected error beside an
unexpected `IOException`, a record count short of the total, an unlisted
mutant) must each fail. That stricter rerun also showed
that the malformed-path cases walked a `Map.of`, whose order differs per JVM, so
mutants 01 and 05 (every path plain; admission skips the path check) sometimes
errored and sometimes failed. Those tests now walk their cases in written order.
`/plugin` comes first, and with admission bypassed its empty leading segment
reaches JGit, which throws `IllegalArgumentException: Empty path not permitted`.
Both mutants are killed either way. Admission is the only way into resolution,
so the tsv lists this error as expected and the resolver does not repeat the check.

```
00-control-comment-only: SURVIVED (rc=0) | Tests run: 63, Failures: 0
01-every-path-is-plain: KILLED
02-dot-dot-segment-allowed: KILLED
03-trailing-slash-allowed: KILLED
04-control-character-allowed: KILLED
05-admission-skips-the-path: KILLED
06-symlink-followed-as-a-tree: KILLED
07-gitlink-not-named: KILLED
08-cache-keyed-by-url-alone: KILLED
09-root-measured-not-subtree: KILLED
10-root-grafted-not-subtree: KILLED
11-path-always-framed: KILLED (the pinned github-only digest)
12-path-never-framed: KILLED
13-path-folded-into-declared-source: KILLED
14-path-not-in-the-message: KILLED
exit=0
```

## Gates

```
$ mvn clean verify            # the wrapper's distribution host is unreachable here; same Maven 3.10.3
[INFO] Tests run: 1523, Failures: 0, Errors: 0, Skipped: 9
[INFO] BUILD SUCCESS
[INFO] Total time:  09:38 min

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
GW_INGEST_0077, GW_INGEST_0077.1 – GW_INGEST_0077.4 complete
397/442 complete · 45 incomplete · FAIL
The 45 are the e2e-only requirements, unverified locally because pnpm e2e cannot
run here; CI's Traceability job on the PR head carries the full PASS.

CI on the first head (`acf239d4`): `Build & gates` failed once in
`UpstreamGitHubAppIntegrationTests.each_api_refusal_is_reported_with_its_own_reason`
(the closed-port GitHub App case answered "refused the App's key"), a suite and
code path this change does not touch; it passed locally in both runs here and
on the job's one re-run.

$ openspec validate --all --strict
Totals: 30 passed, 0 failed (30 items)

$ mkdocs build --strict
INFO    -  Documentation built in 1.72 seconds
```

Budgets: `ConfigSurfaceBudgetTests` and `ContextBudgetTests` unchanged and
passing (no configuration leaf; the git-subdir suite shares the existing
external-source context, whose `allowed-types` gained `git-subdir`).

API: one additive nullable field, `SnapshotClosure.Member.declaredPath`;
`openapi.json` and `types.gen.ts` regenerated, and `OpenApiContractTests`
passes in the verify run.
