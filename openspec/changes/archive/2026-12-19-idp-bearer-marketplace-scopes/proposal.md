# Proposal: idp-bearer-marketplace-scopes

Closes issue [#1069](https://github.com/skillsgateway/skillsgateway/issues/1069).

## Why

An identity-provider bearer token carries no marketplace scopes, so it reads
every marketplace: on the git facade (ADR 0019), on the revocation check, and,
since Skills over MCP (#1062), every marketplace opted in to MCP. Over MCP that
reach is easy to use, because a client discovers the identity provider from the
published Protected Resource Metadata and signs the user in with no token an
administrator minted. The only workaround today, documented in
`reference/mcp-skills.md` and ADR 0026, is to opt in only marketplaces everyone
may read, or to leave identity-provider tokens off.

A deployment that maps directory groups to roles already has the information it
needs to say which groups may read which marketplace. This change lets it say
so, the way access tokens are scoped today (GW_AUTH_0006 — *Marketplace-scoped
access tokens*).

## What Changes

- **A claim-to-marketplace table**, `skills-gateway.facade.idp-bearer.marketplaces`:
  a list of `{claim-value, marketplace}` entries. The claim is the one role
  mapping already reads (`skills-gateway.roles.claim`, default `groups`, dotted
  path allowed), and values are matched exactly as role mapping matches them
  (GW_AUTH_0061 — *Claim values are matched as the identity provider delivers
  them*: untrimmed, a list or a lone string, never split). A
  marketplace entry may be the virtual catalog's name, as a token scope may.
- **Scoped once configured.** With at least one entry, an identity-provider
  token reads exactly the marketplaces mapped from values its claim carries. A
  token whose claim matches nothing, or carries no claim, reads nothing. Every
  other marketplace answers exactly as one that does not exist, on every
  surface.
- **Unchanged when not configured.** With no entries, an identity-provider token
  reads every marketplace, as today, so no existing deployment loses access.
  The gateway logs at startup which of the two holds.
- **One rule for every read surface.** The git facade, the revocation check and
  both MCP endpoints ask one component whether a credential may read a
  marketplace. Today the facade and the revocation check ask the access token,
  and `McpAccess` asks its own copy; all three move to the shared rule, so they
  cannot drift.
- **Discovery stays silent.** Protected Resource Metadata names no marketplace,
  no mapping and no scope, as it already does for access tokens: the metadata is
  public, and naming marketplaces there would disclose what the not-found
  answers are built to hide.
- **Startup validation.** An entry with a blank or padded claim value, or a
  marketplace that is not a valid marketplace name, refuses startup and names
  the entry, whether or not identity-provider tokens are enabled. A named
  marketplace need not be registered yet, as for role
  mapping.
- **Docs and decisions.** ADR 0027 records the decision and amends ADR 0019
  ("authorization at the facade does not change") and ADR 0026's consequence.
  `reference/configuration.md`, `reference/git-facade.md`,
  `reference/mcp-skills.md` (the warning becomes a how-to) and
  `guides/identity-providers.md` are updated.

Answers to the issue's four questions, argued in the design:

1. **Mapping:** a table from claim values to marketplace names, beside the
   existing claim-to-role table. Not a claim that names marketplaces directly.
2. **Default:** no table means every marketplace, as today.
3. **One rule:** yes, shared by facade, revocation check and MCP.
4. **Discovery:** silent.

## Requirement ids

Minted per ADR 0018, written into `docs/reqstool/` by task 1:

| Id | Title |
| --- | --- |
| GW_AUTH_0094 | Identity-provider tokens scoped to marketplaces by claim |
| SVC_GW_AUTH_0117 | A mapped identity-provider token reads only its marketplaces on the facade and the revocation check |
| SVC_GW_AUTH_0118 | A mapped identity-provider token sees only its marketplaces over MCP, and the metadata names none |
| SVC_GW_AUTH_0119 | With no mapping, an identity-provider token still reads every marketplace |
| SVC_GW_AUTH_0120 | The shared rule decides every credential kind, matches claim values exactly, and refuses a malformed mapping at startup |

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `auth`: gains GW_AUTH_0094 — *Identity-provider tokens scoped to marketplaces
  by claim*.

## Stop rule

One configuration leaf is added, `facade.idp-bearer.marketplaces`, and
`ConfigSurfaceBudgetTests` rises from 115 to 116. No package, estate object
type, grantable role or sweep.

- **Why not a `reader` role in `roles.mappings`.** That is the cheapest-looking
  reuse and the most expensive one: it adds a grantable role, which the stop
  rule weighs heaviest, and drags in the grants API, the estate's grants, the
  portal's role screens and every role check that would have to learn that this
  role confers nothing on `/api/**`.
- **Why not reuse an existing leaf.** No leaf names marketplaces for a
  credential that has no database row; access-token scopes live on the token.
- **What did not cost a leaf.** The claim name is `roles.claim`, so a
  deployment cannot read group membership from one claim for roles and another
  for reach. No on/off switch: the presence of the table is the switch, and an
  absent table keeps today's behavior, so the boundary only narrows when an
  operator writes entries.
- **The capability map** already has the *Git facade* and *Skills over MCP*
  rows this narrows; nothing new is listed.
- **Estate and group mapping (#65, #66).** The table is configuration, not
  API-managed runtime state, so there is nothing for `estate.*` to reconcile; it
  *is* a group mapping and reads the same claim.

## Out of scope

- Access tokens, which are already scoped.
- The portal's OIDC session and `/api/**`, which never accept an
  identity-provider bearer token (GW_AUTH_0042).
- Wildcards or prefixes in the table, and a claim that names marketplaces
  directly. Either can be added later without breaking an entry written now.
- Roles at the facade. ADR 0017 holds: an approver is not thereby a reader.

## Impact

- **Backend:** new `auth/MarketplaceReach` (the shared rule) and a claim-value
  reader extracted from `ClaimRoleMapper` so both match identically;
  `SkillsGatewayProperties.IdpBearer` gains the table;
  `GitFacadeConfiguration.resolvePublished`, `HeldContentController.status` and
  `McpAccess.permits` call the shared rule.
- **API:** none. No endpoint, response or status changes.
- **Portal:** none.
- **Budgets:** `ConfigSurfaceBudgetTests` 115 → 116. `ContextBudgetTests` rises
  by at most one, for a context with the table configured, and is held at its
  current value if an existing identity-provider context can carry it.
- **Trust boundary:** facade auth and MCP auth. Old-coder discipline applies:
  adversarial tests and mutation patches under `mutation/`.
