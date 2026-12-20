# Design: catalog-holder-revocation-check

## Context

- `HeldContentController.status` (`POST /status/v1/snapshots`) asks
  `MarketplaceReach.permits(authentication, marketplace)` per pair before a
  single `SnapshotRepository.heldContent` query; pairs not in reach are never
  queried and answer `unknown` (GW_FACADE_0032).
- `MarketplaceReach` (#1086) treats the catalog's name as one more marketplace
  name: a catalog-scoped access token or an identity-provider token mapped to the
  catalog reaches the catalog and nothing else.
- `CatalogService.rebuild` vendors the `refs/heads/main` tip of every
  marketplace that is serving, and writes one `<marketplace> <sha>` line per
  constituent into the parentless catalog commit. `CatalogService.served()`
  parses those lines back from the revision the facade serves now. The catalog
  is enabled by default.
- A catalog clone therefore holds, and names, exactly the constituent pairs of
  the revision it cloned. A clone made earlier names pairs that may since have
  been superseded.

## Goals / Non-Goals

**Goals:**
- A catalog holder gets the same answer for a constituent marketplace's commits
  as a holder scoped to that marketplace, for both credential kinds.
- No answer about a marketplace the served catalog does not vendor.

**Non-Goals:**
- Direct fetch or MCP access to constituents with a catalog credential.
- Catalog revision history.

## Decisions

### D1. Reach for the check = direct reach, or catalog reach plus current constituent

A pair `(m, sha)` is askable when `reach.permits(auth, m)`, or when the catalog
is enabled, `reach.permits(auth, catalogName)`, and `m` is a constituent of
`CatalogService.served()`. Granularity is the marketplace, as for a scoped
token: any commit of a constituent is answered, so a clone from last week whose
constituent commit has since been superseded still answers `approved`, and one
since revoked answers `revoked` while its marketplace still serves something.

**Why marketplace granularity is within GW_FACADE_0032.** The requirement scopes
by marketplace ("a marketplace outside a scoped token's list"), and a token
scoped to one marketplace is already answered for every commit of it, including
ones approved before the token existed or superseded since. The catalog matches
that closely: it is rebuilt on every approval and revocation (GW_FACADE_0004),
so every commit of a constituent that was ever approved was vendored into a
catalog revision, unless the catalog was disabled or a rebuild failed at that
moment. Never-ingested, never-approved and no-longer-recorded commits still
collapse into `unknown`, so no ingestion or retention history is exposed. The
residual gap (commits approved only while the catalog was off or a rebuild
failed) needs catalog revision provenance to close, which is the parked
`virtual-catalogs` work; see Alternatives.

### D2. The extension lives in the revocation check, not in `MarketplaceReach`

`MarketplaceReach` is asked by the facade and MCP too, where a catalog
credential must not reach constituents. Widening the shared rule would give a
catalog token direct clone access. The check composes the rule with the
constituent set instead, and `MarketplaceReach` stays the single rule for "may
read".

### D3. Order and cost

The constituent set is read once per request, and only when some pair is not in
direct reach and the credential reaches the catalog. Whether a pair is in direct
reach depends only on the caller's own scopes, which it knows. The set comes from
the served catalog revision's root tree, not from any snapshot lookup, and is the
same whatever the unsettled pairs name, so an outside pair still costs the same as
a nonexistent marketplace before the single snapshot query (GW_FACADE_0032).

It is read from the tree, never from the commit message. The message carries the
constituent lines, but also collision lines whose names are plugin names from
publishers' manifests, and a name with line breaks can forge a
`<marketplace> <sha>` line there (found in review). The root's subdirectories are
named only by the rebuild, from marketplace names. The message reader used by the
catalog's read endpoint (GW_FACADE_0005) is left as it is: there a forged line is a
display defect, not an authorization, and fixing it belongs to its own change. A
missing or unreadable catalog revision means no extension (fail closed), never
an error to the client.

### D4. No new answer state

Constituent pairs go through the same `answer()` mapping. No field says "answered
via the catalog", which would tell a caller which marketplaces are constituents
beyond what the clone states.

## Alternatives

- **Every marketplace while the catalog is enabled.** Would answer `revoked` for
  a marketplace that has since dropped out of the catalog, but also answers
  about marketplaces the holder can no longer fetch and never could while the
  catalog was disabled. Rejected as wider than GW_FACADE_0032 allows.
- **Exact pairs ever vendored.** Most precise, but needs catalog revision
  provenance (a migration and a repository), parked in `virtual-catalogs`.
- **Widen `MarketplaceReach`.** Rejected by D2.

## Risks / Trade-offs

- **Fully withdrawn marketplace answers `unknown`, not `revoked`.** Fails safe;
  documented on the git facade page.
- **Stale catalog.** If a rebuild failed, `served()` still reports what the
  facade serves, which is what the holder could fetch, so the answer matches the
  fetchable content.
- **Requirement id collision** with a parallel PR minting GW_FACADE_0043; the
  second to merge renumbers.

## Testing

Access-token cases in `HeldContentStatusTests` (base context, catalog enabled);
identity-provider cases in `IdpBearerMarketplaceScopeTests`, whose context
already enables identity-provider tokens and maps a claim value to the catalog
(the base context has them disabled). No new context:

- SVC_GW_FACADE_0050: a catalog-scoped access token and an identity-provider
  token mapped only to the catalog each ask about a constituent's current
  commit (`approved`), its superseded commit (`approved`) and a revoked commit
  of a still-serving constituent (`revoked`, no reason), and get the same
  answers as a token scoped to that marketplace.
- SVC_GW_FACADE_0051: with the same credentials, a registered marketplace that
  serves nothing, a fully revoked one, a nonexistent one and the catalog's own
  name and commit all answer identically to a nonexistent marketplace; with the
  catalog disabled (`MarketplaceReach`/`CatalogService` unit level, no new
  Spring context) no constituent is answered.

Mutation patches: treat catalog reach as direct reach for every marketplace;
skip the constituent check; consult constituents for a credential that does not
reach the catalog; ignore `enabled()`.
