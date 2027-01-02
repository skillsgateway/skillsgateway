# Design: resolve-git-subdir-plugin-sources

## Context

See proposal.md, "Why", for the defect and the motivation. The current shape
that this design works within:

- `PluginSource.parse` already yields `GitSubdir(url, path)`, and it refuses a
  declared `ref`/`sha` as `Unsupported` before the type is looked at.
- `ExternalSourceAdmission.decide` takes `GitSubdir` through `external(...)`,
  using `url` as the clone URL. It is pure and makes no request.
- `ExternalSourceResolver.resolve` fetches `HEAD` of each admitted clone URL into
  a scaffold ref. It deduplicates by clone URL, measures `commit.getTree()`, and
  returns `Resolved(..., tree = commit.getTree())`. **That is the defect:** the
  tree is always the root.
- `ManifestRewriter` grafts whatever tree `Graft.tree` names and does not look at
  the source type. It needs no change except its provenance message.
- `SnapshotClosure.Member` and `snapshot_closure_members` have no field for a
  subdirectory. `declared()` currently writes `"<url> <path>"` into
  `declared_source`.

## Goals / Non-Goals

**Goals:**

- Correct subtree grafting for `git-subdir`, with the path validated before any
  request is made.
- Every existing guard applies unchanged: scheme, host, address, redirect, the
  received-byte cut-off and the deadline.
- Composites and closure digests stay byte-identical for manifests that have no
  `git-subdir` source.

**Non-Goals:**

- A partial or sparse fetch. JGit can't fill in missing objects later, so the
  gateway fetches the whole commit and grafts part of it. The received-byte
  bound still caps the transfer.
- Interpreting the grafted subtree's own manifest. The closure stays depth 1.
- Any change to `github`, `git`, `npm` or `archive` handling.

## Decisions

### 1. Validate the path in `PluginSource`, refuse it in admission

`GitSubdir` gets an `isPlainRelativePath()` predicate, alongside
`Local.isRepositoryRelative()`, and `ExternalSourceAdmission` refuses a
`GitSubdir` that fails it. The check runs after the enabled and allowlist checks
but before any URL work, so the refusal reads as "non-local source: …" like
every other admission refusal (GW_INGEST_0003's phrase).

The rule is strict and accepts only canonical form. The path must be non-empty
and must not start with `/`. It must contain no `\` and no control character:
nothing below `0x20`, `0x7F`, or the C1 range `0x80`–`0x9F`
(`Character.isISOControl`). Split on `/`, no segment may be empty, `.` or `..`.
That last rule refuses `a//b`, `./a` and a trailing `/`.

*Alternative: normalise leniently* (strip `./`, collapse `//`). Rejected because
the canonical form is what the manifest format documents and what Claude Code
writes, and normalising would mean the gateway resolves a path other than the
one written. A refusal names the defect, so the fix is a one-character edit.

*Alternative: validate in the resolver.* Rejected because admission is the
layer that is guaranteed to make no request. Putting the check there keeps
GW_INGEST_0077.1 — A git-subdir path is validated before anything is fetched
true by construction.

### 2. Select the subtree by walking segments, refusing anything but a tree

After the fetch, the resolver walks the resolved commit's tree one segment at a
time with `TreeWalk`. It does not use `TreeWalk.forPath` over the whole path,
because each step has to check what it reached:

- the segment is missing: "path '<p>' does not exist at <sha>";
- the entry is a symbolic link (`FileMode.SYMLINK`): "path '<p>' is reached
  through a symbolic link at '<prefix>'";
- the entry is a gitlink (`FileMode.GITLINK`): "… a submodule at '<prefix>'";
- the final entry is a regular or executable file: "path '<p>' is a file, not
  a directory".

Only a `FileMode.TREE` at every step gives a subtree id. A symlink is refused
rather than followed, because following it would let the repository's content
choose the plugin root instead of the manifest (GW_INGEST_0077.3 — A git-subdir
path that is absent, not a directory, or reached through a link rejects the
snapshot). Symlinks *inside* the selected subtree are handled exactly as
symlinks inside a `github` source are today.

### 3. Fetch per URL, select and measure per (URL, path)

`byUrl` keeps deduplicating fetches. A new map keyed by (clone URL, path) caches
the selected and measured `Resolved`, so:

- two `github` plugins on one URL behave as today: one fetch, and the second
  plugin reuses the result without a second `budget.accept`;
- two `git-subdir` plugins on one URL with different paths cause one fetch, two
  selections and two `budget.accept` calls, one per contributed subtree, both
  of which count towards the closure bound;
- a `github` and a `git-subdir` plugin on one URL share the fetch and are
  measured separately, because a `github` source's tree is the root.

`measure()` takes the selected tree instead of `commit.getTree()`.
`receivedBytes` stays the fetch's figure and is passed with **each** subtree
from that fetch, so the received-byte check sees the same per-fetch value it
always has. The expansion ratio is then the subtree's inflated size over the
whole fetch's received bytes, so for a small subtree in a large repository it
will rarely trip. That is deliberate rather than a gap closed: the ratio guards
what the gateway materialises, and only the subtree is walked, vetted and
served. Content outside the grafted tree is bounded by `max-received-bytes` and
the deadline alone, which is already true of every `github` source's history
today (see Risks). That is the measurement GW_INGEST_0077.2 —
Only the named subdirectory is grafted and measured and GW_INGEST_0026.2 — A
bound on one source's decompressed size ("measured over the tree that would be
grafted") already describe.

`Resolved` gains `declaredPath` (null for `github`), and `declared()` returns
the URL alone for `git-subdir`.

### 4. Record the path apart from the URL, and leave everything else byte-identical

- **Closure.** `SnapshotClosure.Member` gains `declaredPath` (nullable, with
  `@Schema`). `canonical()` frames it **only when non-null**, so a `github`-only
  member's canonical form, and therefore every existing closure's digest, is
  unchanged. Unconditional framing would add a `-\n` to every member. That would
  change the digest of every closure from now on compared with the identical
  closures recorded before, and break the "same resolution, one lookup by
  digest" property noted on `snapshot_closures.digest`.
- **Schema.** `V5__closure_member_declared_path.sql` adds
  `declared_path TEXT NULL`. There's no backfill and no constraint, so every
  existing row is valid as it stands. A row written by the pre-fix `git-subdir`
  path keeps `declared_source = "<url> <path>"` and `declared_path = NULL`. It
  is left as is, because its snapshot really did graft the whole repository and
  the record should say what happened.
- **Composite message.** A `git-subdir` graft's `Resolved-Source:` line gains a
  fourth token, `path=<path>`. `github` lines are unchanged, so composites with
  no `git-subdir` source come out byte-identical. `Graft` gains a nullable
  `path`.
- **`TRANSFORMER_VERSION` is not bumped.** It identifies the rewrite, which
  stays the same for every input it handled correctly before. Bumping it would
  re-snapshot every marketplace that has external sources, for no change in its
  content. A `git-subdir` composite already differs from the defective one
  because its tree differs.

*Alternative: put the path in `declared_source`* (keep `"<url> <path>"`, or JSON).
Rejected because the blast-radius query and the policy facts key on
`clone_url`, and a reader of `declared_source` should not have to parse a
compound value. A separate column is also how `declared_ref` and `declared_sha`
were modelled.

### 5. No credential on external fetches, `allowed-hosts` is the control

The `git-subdir` fetch runs with no credentials provider, as `github` does. See
proposal.md, "Out of scope", for why credentials would be a confused deputy.
Unlike `github`, a `git-subdir` URL comes from the manifest, so the docs
recommend that an operator enabling `git-subdir` set
`external-sources.allowed-hosts`. Address policy already refuses link-local
and metadata addresses under every configuration, and private ranges unless
`allow-private-networks` is set.

## Risks / Trade-offs

- [Content outside the subtree is still downloaded and inflated once, while JGit
  verifies the pack (`setCheckFetchedObjects(true)`), and no per-source bound
  but the received bytes sees it: the expansion ratio and `max-inflated-bytes`
  are judged over the subtree] → It is bounded by `max-received-bytes`, which
  cuts the transfer, and by the deadline, exactly as a `github` source's
  history is today. It is
  never written out inflated, walked, vetted or served. The adversarial suite
  includes a repository whose out-of-subtree content would breach
  `max-objects`, and checks that it is accepted (GW_INGEST_0077.2).
- [A manifest-supplied URL with `allowed-hosts` empty may name any public host]
  → This is existing semantics for `git`-family types, and the operator opts in
  by listing `git-subdir`. Docs recommend `allowed-hosts`, and the address
  policy is unchanged. Making `allowed-hosts` mandatory for URL-bearing types
  would be a behaviour change for `git` too, so it's left out.
- [Strict path form refuses a hand-written `./plugin`] → The violation names the
  defect. Lenient normalisation is a later, additive relaxation if users ask.
- [`canonical()` with conditional framing is an encoding with two shapes] → It
  stays unambiguous, because the type field precedes the path and only
  `git-subdir` members carry one. SVC_GW_INGEST_0077.4 pins both a fixed
  `github`-only digest and a path-sensitive digest.

## Migration Plan

`V5` is additive and nullable, so it applies to any V4 database with live rows
and needs no repair. Rollback is redeploying the previous version: the extra
column is ignored, and `git-subdir` again grafts the root if an operator has it
enabled. That is the pre-change behaviour, so the release notes say not to roll
back with `git-subdir` enabled.

## Verification approach (old-coder)

Ingestion is a trust boundary, so the change is held to the old-coder skill's
evidence-first discipline:

- the red test already on the branch, plus the inverse probe that showed the
  whole-repository graft, are recorded in `evidence.md` as the "fails before"
  half;
- adversarial cases: each malformed path (with the forge's request log empty as
  proof that nothing was fetched), absent path, file path, symlink as the final
  segment, symlink on the way, gitlink, two paths into one repository, and an
  out-of-subtree budget breach that must *not* refuse;
- digest stability: a `github`-only closure digest is pinned as a literal
  computed before the change;
- mutation testing over `PluginSource`'s path predicate and the segment walk,
  with surviving mutants either killed or argued in `evidence.md`.
