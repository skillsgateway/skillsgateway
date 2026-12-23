# Tasks: resolve-git-subdir-plugin-sources

## 1. Requirements (SSOT first)

- [x] 1.1 Add GW_INGEST_0077 and GW_INGEST_0077.1 – GW_INGEST_0077.4 to
      `docs/reqstool/requirements.yml`, and SVC_GW_INGEST_0077 and
      SVC_GW_INGEST_0077.1 – SVC_GW_INGEST_0077.4 to
      `docs/reqstool/software_verification_cases.yml`. Verify that
      `reqstool export --format json local -p docs/reqstool` lists all ten ids
- [x] 1.2 Leave GW_INGEST_0003, GW_INGEST_0019, GW_INGEST_0020, GW_INGEST_0021,
      GW_INGEST_0026.x and GW_INGEST_0030.1 untouched: their wording already
      covers a resolved `git-subdir` source (0026.2 measures "the tree that would
      be grafted", and 0030.1 records "the source exactly as the manifest
      declared it"). Verify by re-reading each against the design

## 2. Red first: record the defect

- [x] 2.1 Add `GitSubdirResolutionTests.a_git_subdir_source_grafts_only_the_subdirectory_it_names`
      (a suite of its own on the same `AbstractExternalSourceTest` context) and `allowed-types=github,git-subdir` in `AbstractExternalSourceTest`, keeping
      one Spring context. Verify that the test fails on unmodified main code and
      that its inverse probe (the whole-repository layout) passes
- [ ] 2.2 Copy the failing output and the passing inverse-probe output into
      `evidence.md` under "fails before", with the commit SHA they ran on

## 3. Path validation at admission (GW_INGEST_0077.1)

- [x] 3.1 `PluginSourceTests`: table cases for `GitSubdir.isPlainRelativePath()`,
      each false for `""`, `/a`, `a\b`, `a\u0000b`, `a\nb`, `a//b`, `./a`, `a/./b`,
      `a/..`, `../a`, `a/` and `.`, and true for `plugin`, `tools/claude-plugin`
      and `a.b/c-d_e`. Verify that they fail against a stub returning `true`
- [x] 3.2 Implement `GitSubdir.isPlainRelativePath()`. Verify that 3.1 passes
- [x] 3.3 `ExternalSourceAdmissionTests`: an enabled gateway with `git-subdir`
      allowed refuses each malformed path with "plugin 'x' has a non-local
      source: …" naming the defect, and admits a plain path with `url` as the
      clone URL. Disabled, or without `git-subdir` in the allowlist, still
      refuses as before. Verify red, then green
- [x] 3.4 Refuse a malformed `GitSubdir` path in `ExternalSourceAdmission.external`
      after the allowlist and max-sources checks, and add `GW_INGEST_0077.1` to
      `decide`'s `@Requirements`. Verify that 3.3 passes
- [x] 3.5 Integration test `a_malformed_git_subdir_path_is_refused_before_any_request`
      with `@SVCs({"SVC_GW_INGEST_0077.1"})`: each malformed path gives a rejected
      snapshot whose violation names the plugin and the defect, and
      `FORGE.requestedPaths()` is empty. Verify that it passes

## 4. Subtree selection and measurement (GW_INGEST_0077, GW_INGEST_0077.2, GW_INGEST_0077.3)

- [x] 4.1 Extend `GitHttpFixture` with a way to publish a symbolic link and a
      gitlink entry next to regular files, building the tree with
      `DirCacheEditor` and setting the mode explicitly. Verify with a fixture
      self-test that reads the modes back through `TreeWalk`. (Done as
      `GitHttpFixture.publishEntries`; the modes are read back through the
      resolver's own segment walk by the 4.2 cases, which each reach the
      symlink- or gitlink-specific refusal.)
- [x] 4.2 Integration tests with `@SVCs({"SVC_GW_INGEST_0077.3"})`: path absent, a
      file, a symlink as the final segment, a symlink on the way, and a gitlink.
      Each gives a rejected snapshot at the upstream commit with a reason-specific
      violation naming the plugin, no composite, and no `refs/plugin-sources/*`
      left. Verify red
- [x] 4.3 Integration tests with `@SVCs({"SVC_GW_INGEST_0077.2"})`: a repository
      whose content outside the plugin subdirectory exceeds `max-objects` is
      accepted. Two `git-subdir` plugins on one URL with different paths each
      get their own subtree, the forge log shows one `info/refs`, and the closure
      members' object counts and sizes are those of their subtrees. Verify red
- [x] 4.4 In `ExternalSourceResolver`, select the subtree by walking one segment
      at a time (`TREE` only; refuse `SYMLINK`, `GITLINK`, a file, or a missing
      segment, with the messages in design decision 2). Cache by (clone URL,
      path) on top of the per-URL fetch, and pass the fetch's received bytes
      with each subtree's measurement. Add `GW_INGEST_0077`,
      `GW_INGEST_0077.2` and `GW_INGEST_0077.3` to `resolve`'s `@Requirements`.
      Verify that 2.1, 4.2 and 4.3 pass
- [x] 4.5 Add `@SVCs({"SVC_GW_INGEST_0077"})` to 2.1 and extend it to assert that
      the rewritten manifest's source is `./_plugins/tools`. Verify that it
      passes
- [x] 4.6 Confirm that the existing `ExternalSourceResolutionTests`,
      `SnapshotClosureTests`, `ClosureCompletenessTests`, `AutoApprovalTests`
      and `UpstreamCredentials*IntegrationTests` pass **unmodified**. Verify with
      `./mvnw test -Dtest='*ExternalSource*,*Closure*,AutoApprovalTests,Upstream*IntegrationTests'`

## 5. Provenance: closure, schema, composite message (GW_INGEST_0077.4)

- [x] 5.1 `SnapshotClosure` unit tests with `@SVCs({"SVC_GW_INGEST_0077.4"})`:
      pin a `github`-only closure's digest as a literal computed on the
      unmodified code, and check that two closures differing only in a member's
      `declaredPath` have different digests. Verify that the literal test
      passes before the change and that the path test fails to compile or fails
- [x] 5.2 Add `declaredPath` (nullable, `@Schema`) to `SnapshotClosure.Member`,
      framed in `canonical()` only when non-null. Thread it through
      `ExternalSourceResolver.Resolved`, `IngestionService.closure` and
      `SnapshotClosureRepository` (insert and read), and make `declared()` return
      the URL alone for `git-subdir`. Add `GW_INGEST_0077.4` to the
      `@Requirements` of `digest()`. Verify that 5.1 passes
- [x] 5.3 Add `src/main/resources/db/migration/V5__closure_member_declared_path.sql`
      (`ALTER TABLE snapshot_closure_members ADD COLUMN declared_path TEXT`).
      Verify with a migration test that seeds a V4 database with a closure member
      row, migrates, reads the row back with `declared_path` null, and inserts a
      new `git-subdir` member
- [x] 5.4 Add a nullable `path` to `ManifestRewriter.Graft` and `path=<p>` as a
      fourth token on a `git-subdir` graft's `Resolved-Source:` line. Extend
      `ManifestRewriterTests` to show that a `github`-only composite's message
      equals, as a literal, the format written before the change (the upstream
      fixture commits with the current time, so a composite SHA literal cannot
      be pinned; the message is the only input the change touches) and that a
      `git-subdir` line carries the path. `TRANSFORMER_VERSION` stays `"1"`. Verify that both pass
- [x] 5.5 Integration test with `@SVCs({"SVC_GW_INGEST_0077.4"})`: after ingesting a
      `git-subdir` marketplace, the closure from the provenance API carries
      `declaredPath`, a `declaredSource` equal to the URL, and the composite
      commit message names the path. Verify that it passes
- [x] 5.6 Regenerate `src/main/frontend/openapi.json` and
      `src/main/frontend/src/api/types.gen.ts` for the additive `declaredPath`
      field. Verify that the API-compatibility check reports the change as
      additive

## 6. Documentation (same PR)

- [x] 6.1 `docs/manual/reference/compatibility.md`: move `git-subdir` from
      "Rejected fail-closed … nothing resolves them yet" to resolved when listed
      in `allowed-types`, describing subtree grafting and the path rules. `git`
      keeps its row, which is fixed in a follow-up
- [x] 6.2 `docs/manual/reference/configuration.md`: update the `allowed-types`
      description and the example comment, and recommend `allowed-hosts`
      whenever a URL-bearing type is enabled
- [x] 6.3 `docs/manual/architecture.md`, `docs/manual/concepts/snapshots-and-ledger.md`
      (closure member `declaredPath`), and the increment table in
      `docs/decisions/0011-external-plugin-sources.md` (split `git-subdir` off
      the "to be assigned" row)
- [ ] 6.4 Verify with `mkdocs build --strict`

## 7. Gates, evidence, mutation

- [x] 7.1 Mutation pass over `GitSubdir.isPlainRelativePath`, the segment walk,
      the (URL, path) cache key, and the conditional framing in `canonical()`.
      Every mutant is killed, or the survivor is argued in `evidence.md`
- [ ] 7.2 Run every gate from AGENTS.md fresh after the last code edit
      (`./mvnw clean verify`, `pnpm test:stories`, `pnpm test:visual`,
      `pnpm e2e`, `reqstool status local -p docs/reqstool` ending in PASS,
      `openspec validate --all --strict`, `mkdocs build --strict`) and paste the
      result tails and the commit SHA into `evidence.md`

## Workflow follow-up

- Open the PR with `Closes #1076`, an Evidence section summarising `evidence.md`,
  and the `no-screenshots` label (no portal change beyond regenerated types).
- Open a follow-up issue for `git`: either document it as resolved (whole
  repository) or refuse unresolvable types in `allowed-types`.
- Archive the change (`/opsx:archive`) as the final commit of the PR.
