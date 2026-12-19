# Design: idp-bearer-marketplace-scopes

## Context

See proposal.md for why. The state this change starts from:

- **Three call sites decide reach, two ways.** `GitFacadeConfiguration.resolvePublished`
  and `HeldContentController.status` read the access token from
  `FetchAuditHook.currentToken()` and permit everything when there is none, which
  is how an identity-provider token reads every marketplace today: it is the
  `null`. `McpAccess.permits` has its own copy: access token by scopes,
  `IdpBearerAuthentication` always, anything else never.
- **Claims are already read once, for roles.** `ClaimRoleMapper` reads
  `skills-gateway.roles.claim` (default `groups`, dotted path), takes a list or a
  lone string, never trims or splits (GW_AUTH_0061 — *Claim values are matched as
  the identity provider delivers them*), and validates its table at construction. It reads only from an
  `OidcUser`; a bearer token's claims are in the validated `Jwt` that
  `IdpBearerAuthentication.token()` already keeps.
- **ADR 0019 said the facade's authorization does not change** for an
  identity-provider token, and ADR 0017 that roles give the facade nothing. This
  change keeps the second and amends the first.

## Goals / Non-Goals

**Goals:** one rule, in one class, that every read surface asks; the same exact
match role mapping uses; no change at all for a deployment that writes no table.

**Non-Goals:** caching per token, a portal view of the table, changing what the
ledger records, and anything about access tokens or `/api/**`.

## Decisions

### D1. A table from claim values to marketplaces, not a claim that names them

```yaml
skills-gateway:
  roles:
    claim: groups            # existing; also the claim read here
  facade:
    idp-bearer:
      enabled: true
      marketplaces:          # new
        - claim-value: 6f1c…-platform-eng
          marketplace: platform-skills
        - claim-value: 6f1c…-everyone
          marketplace: catalog   # the virtual catalog's name is valid
```

A claim that names marketplaces directly (`skills_marketplaces: [a, b]`) needs
the identity provider to know gateway marketplace names, and on a shared app
registration that means a directory administrator edits a token claim each time
a marketplace is registered. Directories already emit group membership; the
gateway already maps it to roles. The table keeps the organisation's values on
the left and the gateway's names on the right, as role mapping does.

Entries are not merged with `roles.mappings`: an approver of a marketplace is
not thereby a reader (ADR 0017), and adding a `reader` role is a grantable role
(proposal, stop rule).

**The claim is `roles.claim`.** A second leaf would let one deployment read
groups from `groups` for roles and from `roles` for reach, with nothing gained.
If a provider puts groups in the ID token but not in access tokens, that is a
provider setting, documented in the guide.

### D2. The table's presence is the switch; no table keeps today's behavior

- **No entries:** an identity-provider token reads every marketplace, as today.
  Startup logs `identity-provider bearer tokens read every marketplace; set
  skills-gateway.facade.idp-bearer.marketplaces to scope them` once, at INFO,
  when `idp-bearer.enabled` is true.
- **One or more entries:** a token reads the union of the marketplaces its claim
  values map to. No match, a missing claim, a claim of another type, a
  distributed or overage claim (`_claim_names`, `hasgroups`): nothing.

Refusing by default would lock out every deployment that enabled
identity-provider tokens before this change, on upgrade, with no change on their
side. The issue lists that as the risk to avoid, and GW_AUTH_0006 made the same
call for unscoped access tokens. A deployment that wants deny-by-default writes
a table; one entry is enough to flip it.

An explicit `scoped: true` leaf was considered and rejected: it is a second
switch for a state the table already expresses, and the one combination it adds
(`scoped: true` with no entries) is "identity-provider tokens read nothing",
which `enabled: false` already says.

### D3. One component decides: `auth.MarketplaceReach`

```java
@Component
public class MarketplaceReach {
    /** Whether this authentication may read this marketplace or the catalog. */
    public boolean permits(Authentication authentication, String marketplace);
}
```

- `details instanceof AccessToken` → `token.permitsMarketplace(name)`, unchanged
  (scopes, unscoped, machine credential).
- `IdpBearerAuthentication` → D2.
- Anything else, or `null` → `false`.

`resolvePublished`, `HeldContentController.status` and `McpAccess` call it with
the current authentication. Today the facade and the revocation check permit
"no access token"; on those chains only the PAT and identity-provider providers
authenticate, so "anything else" never reaches them, and the change from
permit to refuse is a tightening with no caller. A test pins that the chains
authenticate nothing else, so the refusal is not load-bearing by accident.

The scope check stays where it is in each caller: before any lookup, so an out
of scope marketplace takes the same path as one that does not exist
(GW_AUTH_0006, GW_AUTH_0092).

### D4. One claim reader for roles and reach

The value extraction in `ClaimRoleMapper` (dotted path walk, list or lone
string, no trim, no split) moves to a public final `ClaimValues` in `roles`
with one static method, `ClaimValues.of(Map<String, Object> claims, String claim)`,
so `MarketplaceReach` in `auth` calls the same code `ClaimRoleMapper` does. `ClaimRoleMapper` keeps reading an `OidcUser`'s claims;
`MarketplaceReach` passes the `Jwt`'s. The behavior of role mapping does not
change; its existing SVCs are the regression net. Two readers would be two
answers to "is ` admins` the same as `admins`?", which GW_AUTH_0061 settles once.

### D5. Validation at startup

`MarketplaceReach` validates the table at construction, as `ClaimRoleMapper`
does, naming the entry `skills-gateway.facade.idp-bearer.marketplaces[i]`:

- `claim-value` blank, or failing `RolePrincipals.problem` (padded, control
  characters, over length) → refuse.
- `marketplace` blank, or neither `MarketplaceName.isValid` nor the catalog's
  name → refuse.
- A valid name that is not registered is accepted and matches nothing until it
  is, as for role mapping.

The table is built only from configuration and is immutable for the process.
`MarketplaceReach` is always registered, not conditional on `idp-bearer.enabled`,
because the facade and MCP need it for access tokens. The table is validated
whether or not identity-provider tokens are enabled, so a malformed entry
refuses startup either way and enabling the capability later cannot be the
moment a typo surfaces. A well-formed table with identity-provider tokens
disabled is inert and logged at WARN, so an operator learns it does nothing.

### D6. Discovery stays silent

The Protected Resource Metadata is unauthenticated. `scopes_supported` lists
OAuth scopes a client may request, and a marketplace reach here is decided from
a claim the client cannot request. Listing marketplace names would hand an
anonymous caller the directory that GW_AUTH_0006's not-found answer withholds.
The metadata is unchanged, and SVC_GW_AUTH_0118 pins that it names no
marketplace.

### D7. Ledger and metrics unchanged

A refused marketplace is answered as not found, as for a scoped access token;
the facade records nothing for a not-found and MCP records no read. The
credential kind on entries (GW_AUTH_0041) is still `idp`.

## Testing (old-coder)

Each SVC test is written first and shown failing on `main`'s behavior.

- **SVC_GW_AUTH_0117** (`IdpBearerMarketplaceScopeFacadeTests`, the identity
  provider test base with a table `g-a → A`, `g-cat → catalog`): token with
  `groups: [g-a]` clones A; clone of registered B answers exactly, status and
  body, as a clone of a nonexistent marketplace; the revocation check for a B
  pair answers as an unknown pair; token with `groups: [g-cat]` clones the
  catalog and not A; token with no `groups` claim, with `groups: "g-a "`, and
  with `groups: "g-a,g-b"` reads nothing.
- **SVC_GW_AUTH_0118** (MCP, same context): the global listing holds only A's
  skills; every B request on both endpoints answers exactly as for an unknown
  marketplace; the metadata names neither A nor B.
- **SVC_GW_AUTH_0119** (an identity-provider context with no table): the same
  token clones A and B and lists both over MCP.
- **SVC_GW_AUTH_0120** (unit, `MarketplaceReachTests`): every credential kind
  (scoped, unscoped and machine access tokens; mapped, unmapped, no-claim,
  overage identity-provider tokens; an OIDC session; anonymous; `null`); a
  dotted claim path; exact match; and each malformed entry refusing
  construction with its index in the message.

Mutation patches under `mutation/`, each expected to fail at least one of the
above: identity-provider branch returns `true`; table ignored when non-empty;
values trimmed before matching; delimited string split; facade still permits
a missing access token; revocation check not switched; MCP not switched;
catalog name refused in validation.

## Risks / Trade-offs

- **A provider that omits groups from access tokens** leaves every
  identity-provider token reading nothing once a table exists. → Fails closed;
  the guide names the provider settings (Entra `groupMembershipClaims`, Keycloak
  group mapper on the access token) and the INFO log at startup states the claim
  read.
- **Group overage** (a user in more groups than a token carries) reads nothing.
  → Fails closed, as role mapping does (GW_AUTH_0016 — *Truncated group claim made visible*); documented, with app
  roles as the provider-side fix.
- **The person's PAT may reach more than their SSO token.** ADR 0019 rejected
  that when the facade had no reason to scope; it now has one, and the
  deployment chooses it by writing a table. Recorded in ADR 0027.
- **A typo in a marketplace name** matches nothing and is not refused, because
  the marketplace may be registered later. → Same trade-off role mapping made;
  the startup INFO line lists the table's marketplace names so a typo is
  visible.

- **A catalog-only grant and the revocation check.** A token mapped only to the
  virtual catalog clones the catalog, but the revocation check is asked per
  constituent marketplace and answers those pairs as unknown. → This is the
  behavior a catalog-scoped access token has today; the shared rule keeps the
  two credential kinds identical rather than fixing one. Answering catalog
  holders for their constituents is a separate change for both kinds, filed as
  a follow-up issue.

## Migration Plan

No schema change and no API change, and a deployment without a table behaves
exactly as before.

- **Rollout.** The table is per process. Scoping holds only once every serving
  instance runs this version *and* carries the table; an older or table-less
  instance still reads every marketplace. The configuration reference says so,
  and says to verify on each instance (the startup INFO line names the
  table's marketplaces) before relying on it.
- **Rollback.** Removing the table, or rolling back the version, restores
  unscoped reach. A deployment that must not fall back sets
  `idp-bearer.enabled: false` in the same rollback, leaving scoped access
  tokens as the only credential.
