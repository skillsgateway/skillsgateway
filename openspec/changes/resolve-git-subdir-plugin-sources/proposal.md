# Proposal: resolve-git-subdir-plugin-sources

## Why

Issue [#1076](https://github.com/skillsgateway/skillsgateway/issues/1076) asks
for `git-subdir` plugin sources, the manifest form for a plugin kept in a
subdirectory of a larger repository (an MCP server repository that also ships
the skills for its tools, say). The docs call the form "not resolved yet", but
the gateway does resolve it. It does it wrongly, and nothing warns about it.

`ExternalSourceAdmission` already admits a `git-subdir` source when an operator
adds it to `allowed-types`, and nothing checks that list against what the
resolver implements. `ExternalSourceResolver` then grafts the fetched commit's
**root** tree for every admitted source, so the declared `path` is ignored and
the whole repository becomes the plugin. A root `.mcp.json` meant for local
development is served to every installing client, along with the source tree,
and the snapshot is held and approvable. A local integration test against the
in-process forge (`a_git_subdir_source_grafts_only_the_subdirectory_it_names`,
which lands with the implementation as task 2.1) shows this: it fails when
asserting the subdirectory layout, and its inverse, asserting the
whole-repository layout, passes.

The external-source-resolution change kept `git-subdir` out of `allowed-types`
"so the allowlist never advertises a type nothing resolves". Only the shipped
default enforces that, so the honest fix is to make the form resolve correctly.

## What Changes

- **`git-subdir` resolves to its subdirectory (GW_INGEST_0077 — An admitted
  git-subdir source resolves to the subdirectory it names).** It is fetched like
  a `github` source, through the same scheme, host, address, redirect and budget
  guards, and only the tree at `path` in the resolved commit is grafted under
  `_plugins/<name>/`. The manifest is rewritten to `./_plugins/<name>` as today.
- **The path is validated before any fetch (GW_INGEST_0077.1 — A git-subdir path
  is validated before anything is fetched).** A path that is empty or absolute,
  contains a backslash or a control character, or has an empty, `.` or `..`
  segment is refused at admission.
- **Only the subtree counts (GW_INGEST_0077.2 — Only the named subdirectory is
  grafted and measured).** Every bound except `max-received-bytes` is measured
  over the grafted subtree. Two plugins naming one repository with different
  paths each get their own subtree, and the repository is still fetched once.
- **Bad paths reject (GW_INGEST_0077.3 — A git-subdir path that is absent, not a
  directory, or reached through a link rejects the snapshot).** A path that is
  missing, names a file, or crosses a symlink or submodule entry rejects the
  snapshot at the upstream commit, with nothing grafted.
- **The path is recorded (GW_INGEST_0077.4 — The subdirectory path is recorded
  with the resolved source).** It is a new nullable closure-member field,
  included in the digest only when present, and is added to the composite
  commit's `Resolved-Source` line for `git-subdir` only. Closures and composites
  that have no `git-subdir` source come out byte-identical, so re-ingesting an
  unchanged marketplace does not produce a new snapshot.
- **Unchanged:** the shipped default `allowed-types: [github]`, `enabled: false`,
  refusal of a declared `ref`/`sha`, and the existing graft refusals (GW_INGEST_0024.6
  — A reserved-directory collision, a malformed plugin name, or a duplicate
  plugin name is refused with no commit synthesised).

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `marketplace-ingestion`: adds GW_INGEST_0077 and its four children, which make
  the `git-subdir` form resolvable.

## Out of scope, named

- **Honouring `ref`/`sha` pins.** This changes the trust model (the gateway
  resolves at head and the approval gate decides what is served) and needs its
  own ADR, as the issue says.
- **Upstream credentials for external sources.** The issue assumes `git-subdir`
  would use them. It would not get parity by doing so, because no external
  source carries a credential today: GW_INGEST_0050 — A private upstream is read
  with the credential configured for its URL prefix covers the marketplace's own
  upstream only. Sending a gateway credential to a URL chosen by the manifest
  lets one marketplace graft another's private content into its own served
  snapshot, a confused deputy. If wanted, it needs a separate decision.
- **A configuration check that `allowed-types` names only resolvable types.**
  After this change `git` is the only type that resolves when configured while
  the docs say it does not. It grafts the whole repository, which is what `git`
  means, so the gap is in the documentation rather than the behaviour. It is left for a follow-up
  rather than widening this change.

## Stop rule

No new backend package, estate object type, grantable role, scheduled sweep, or
configuration leaf. `ConfigSurfaceBudgetTests` and `ContextBudgetTests` stay
where they are: the test posture adds `git-subdir` to the existing external-source
context instead of starting another.

## Impact

- **DB**: migration `V4__closure_member_declared_path.sql` adds a nullable
  `snapshot_closure_members.declared_path`. Existing rows stay `NULL`, which is
  correct for every `github` member. A member written by the pre-fix
  `git-subdir` path, which only exists where an operator had enabled the type,
  keeps its `"<url> <path>"` `declared_source` unrepaired. Its snapshot grafted
  the whole repository, so its record should not be rewritten to look correct.
- **Backend**: changes to `PluginSource`, `ExternalSourceAdmission`,
  `ExternalSourceResolver`, `ManifestRewriter` (message only), `SnapshotClosure`,
  `SnapshotClosureRepository`, and wherever resolved sources become closure
  members.
- **API**: additive. `SnapshotClosure.Member` gains `declaredPath` (nullable),
  and `openapi.json` and the generated frontend types are regenerated. No path
  or behaviour change for existing clients.
- **Trust boundary**: this is the first manifest-driven fetch whose URL is not
  derived from configuration (`github` derives it from `github-base-url`). The
  existing scheme, address and redirect policy applies, and `allowed-hosts` is
  the operator's control. The old-coder discipline and adversarial path and
  link tests are part of done.
- **Docs** (same PR): `reference/compatibility.md`, `reference/configuration.md`,
  `architecture.md`, `concepts/snapshots-and-ledger.md`, and ADR 0011's
  increment table.
