# ADR 0027 — Identity-provider tokens are scoped to marketplaces by a claim table

*Accepted, 2026-12-19. Amends [ADR 0019](0019-facade-accepts-idp-bearer-tokens.md)
("authorization at the facade does not change") and the identity-provider
consequence of [ADR 0026](0026-skills-over-mcp-is-a-second-read-only-surface.md).
Tracked in [#1069](https://github.com/skillsgateway/skillsgateway/issues/1069);
the OpenSpec change is `idp-bearer-marketplace-scopes`.*

## Context

ADR 0019 let the facade accept an identity-provider bearer token and decided
that it permits exactly what an unscoped personal access token permits: every
marketplace. That was right while the facade was the only surface and a token
had to be obtained deliberately. ADR 0026 added MCP, whose clients discover the
identity provider from the published metadata and sign the user in, so anyone
the provider admits reaches every MCP-enabled marketplace with no token an
administrator minted. ADR 0026 recorded that as a known consequence and pointed
here.

Directories already tell the gateway which groups a person is in: role mapping
(GW_AUTH_0015.1 — *Claim-derived roles are matched exactly and compose without ever widening privilege*) reads that claim.

## Decision

A deployment may configure `skills-gateway.facade.idp-bearer.marketplaces`, a
table of `{claim-value, marketplace}` entries read against the claim role
mapping reads (`skills-gateway.roles.claim`) and matched exactly as role mapping
matches (GW_AUTH_0094 — *Identity-provider tokens scoped to marketplaces by
claim*).

- **An empty table keeps ADR 0019's behavior:** every marketplace. One entry
  turns the table on, and a token whose claim matches nothing then reads
  nothing.
- **One rule for every read surface.** The facade, the revocation check and
  both MCP endpoints ask one component, for access tokens and identity-provider
  tokens alike.
- **The discovery metadata stays silent.** It is public; naming marketplaces
  there would disclose what the not-found answer withholds.

Rejected:

- **A claim that names marketplaces directly.** It makes the identity provider
  learn gateway marketplace names and change a token claim each time one is
  registered.
- **A `reader` role in role mapping.** A grantable role brings the grants API,
  the estate's grants and the portal's role screens with it, and an approver is
  still not thereby a reader (ADR 0017).
- **Refusing by default.** It would lock out every deployment that enabled
  identity-provider tokens before the table existed, on upgrade.

## Consequences

- ADR 0019's argument that an SSO token must not be *more* restricted than the
  PAT the portal mints for the same person no longer holds unconditionally: a
  deployment that writes a table chooses exactly that. The PAT remains
  self-service and scoped by its owner.
- Scoping holds only where every serving instance runs a version with the table
  and carries it. Rolling back, or removing the table, restores unscoped reach;
  a deployment that must not fall back also disables identity-provider tokens.
- A provider that does not put the group claim in access tokens, or that
  truncates it for a user in many groups, yields tokens that read nothing once a
  table exists. That fails closed and is documented in the identity-provider
  guide.
- A catalog-only entry clones the catalog but, like a catalog-scoped access
  token, gets unknown from the revocation check for the constituent
  marketplaces. Answering catalog holders for constituents is a separate change
  for both credential kinds.
