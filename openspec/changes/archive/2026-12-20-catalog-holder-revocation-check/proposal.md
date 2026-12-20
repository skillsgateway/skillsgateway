# Proposal: catalog-holder-revocation-check

Closes issue [#1087](https://github.com/skillsgateway/skillsgateway/issues/1087).
Builds on #1086 (GW_AUTH_0094 — *Identity-provider tokens scoped to marketplaces
by claim*), which this branch is based on.

## Why

A credential whose only reach is the virtual catalog can clone the catalog, and
that clone carries the served content of every constituent marketplace. The
catalog commit even names each constituent and its commit. The revocation check
(GW_FACADE_0031 — *A client can ask whether the content it already holds is still
approved*) is asked per constituent marketplace, though, and the shared reach
rule says a catalog-only credential may not read those marketplaces, so every
pair is answered `unknown`. A fleet check or CI gate that treats `unknown` as
"not approved", as the contract tells it to, fails for content the holder
legitimately received.

This holds for both credential kinds: a catalog-scoped access token (GW_AUTH_0082)
and an identity-provider token mapped only to the catalog (GW_AUTH_0094). #1086
kept the two identical on purpose, and this change fixes both together.

## What Changes

- **The revocation check answers a catalog holder for the catalog's
  constituents.** When the catalog is enabled and a credential may read the
  catalog, the check also answers pairs naming a marketplace that the
  **currently served catalog revision** vendors. Any commit of such a marketplace
  is answered exactly as for a credential scoped to that marketplace, so
  superseded content the holder cloned earlier still answers `approved`.
- **Nothing else widens.** A marketplace not in the served revision (never
  served, removed, or no longer serving anything) answers as today, exactly like
  one that does not exist. The catalog's own name and commit are still not
  snapshots and answer `unknown`. A disabled or not-yet-built catalog grants
  nothing.
- **The facade and MCP do not change.** A catalog holder still cannot clone or
  load a constituent marketplace directly; the extension is the revocation
  check's alone, because it answers about content the catalog already handed
  over.
- **Disclosure rule kept.** GW_FACADE_0032 — *The revocation check tells a caller
  nothing it could not already fetch* still holds: the constituent list is the one
  the catalog clone already states, the check happens before any snapshot
  lookup, and an out-of-reach pair still answers exactly as a nonexistent
  marketplace.
- **Docs.** `reference/git-facade.md` (revocation check section) and
  `reference/api/` page for `/status/v1/snapshots` if it lists who may ask.

### Decision taken here: current constituents, not "ever vendored"

A marketplace whose every approval was revoked drops out of the next catalog
revision, so a catalog holder asking about it gets `unknown` rather than
`revoked` with its time. Both fail a gate, so the safe direction holds, but the
holder loses the time. Answering it would need either the catalog's revision
history (not recorded; that is the parked `virtual-catalogs` provenance work)
or widening the reach to every marketplace while the catalog is enabled, which
answers about marketplaces the holder can no longer fetch. See design.md,
"Alternatives".

## Requirement ids

Minted per ADR 0018, written into `docs/reqstool/` by task 1:

| Id | Title |
| --- | --- |
| GW_FACADE_0043 | The revocation check answers a catalog holder for the catalog's constituents |
| SVC_GW_FACADE_0050 | A catalog holder gets the same answers for a constituent's commits as a holder scoped to that marketplace |
| SVC_GW_FACADE_0051 | A catalog holder learns nothing about marketplaces outside the served catalog revision |

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `git-facade`: gains GW_FACADE_0043.

## Stop rule

No configuration leaf, package, estate object type, grantable role or sweep.
`ConfigSurfaceBudgetTests` is unchanged; `ContextBudgetTests` is unchanged (the
tests reuse the catalog-enabled and identity-provider contexts that exist).
The capability map's *Git facade* and *Virtual catalog* rows already cover it.
Nothing is API-managed runtime state, so `estate.*` and group mapping (#65, #66)
are untouched.

## Out of scope

- Cloning or loading constituents directly with a catalog credential.
- `revoked` answers for marketplaces no longer in the catalog (see above).
- Catalog revision provenance (parked `virtual-catalogs` change).

## Impact

- **Backend:** `HeldContentController.status` consults the served catalog
  revision's constituents when a pair is not directly in reach and the
  credential reaches the catalog. `MarketplaceReach`, the facade and MCP are
  unchanged.
- **API:** no shape change. Some pairs that answered `unknown` now answer
  `approved` or `revoked`; additive under the API contract.
- **Portal:** none.
- **Trust boundary:** facade auth (the revocation check's disclosure rule).
  Old-coder discipline: tests seen failing first, adversarial cases, mutation
  patches under `mutation/`.
