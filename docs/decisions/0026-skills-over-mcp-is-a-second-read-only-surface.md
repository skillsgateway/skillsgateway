# ADR 0026 — Skills over MCP is a second read-only serving surface, and a load is the gateway's own observation

*Accepted, 2026-12-15. Amends [ADR 0008](0008-serving-surface-stays-the-embedded-facade.md)
(one serving surface) and partly supersedes [ADR 0016](0016-client-invocation-telemetry-is-not-ingested.md)
(no usage figure). Tracked in [#1061](https://github.com/skillsgateway/skillsgateway/issues/1061).*

*Accepted by the project owner without an independent human review: the only
review before acceptance was two automated full-review rounds of the
implementing pull request, #1062. A later reader who disagrees should reopen
it as much as if it had been reviewed.*

## Context

The Skills extension for the Model Context Protocol (`io.modelcontextprotocol/skills`,
SEP-2640, specified against base protocol revision `2026-07-28`) lets an MCP
server list skills and serve each skill's files as resources. A conforming client
reads a skill's `SKILL.md` only when its model loads that skill, never ahead of
need. Claude Code, VS Code Copilot and claude.ai connectors consume it today.

Two earlier decisions stand in the way of serving approved skills that way.

- **ADR 0008** made the embedded git facade *the* serving surface, because
  enforcement (only `ApprovalService` publishes) and audit (every fetch on the
  ledger) are the product. A second door is an architecture change.
- **ADR 0016** refused client-reported invocation telemetry because a client can
  forge it and because clients redact third-party skill names. It chose
  presence, which says who *holds* a skill, and named what would reopen the
  question. A usage signal the gateway itself observes was not on that list,
  because over git there is none: a fetch is all or nothing.

Over MCP there is one. Each `SKILL.md` read is served by the gateway, to an
identity it authenticated, from an approved snapshot, and recorded before the
response leaves. That is the same kind of fact as a git fetch, not a client
assertion.

## Decision

**1. MCP is a second read-only serving surface, with the facade's invariants.**
It serves only approved, SHA-pinned snapshots, never quarantine. Every read
lands on the ledger, attributed to the identity the gateway authenticated.
`ApprovalService` remains the only publisher. The MCP surface has no write
method of any kind. The git facade stays the canonical surface: it is the only
one that carries everything a marketplace holds (hooks, commands, agents,
bundled servers, plugin manifests), and the only one headless consumers and CI
can use. MCP carries skills only.

It authenticates exactly as the facade does: gateway access tokens and, where
`skills-gateway.facade.idp-bearer.enabled` is set, identity-provider bearer
tokens validated as ADR 0019 requires, audience included. No session, no cookie,
no token passthrough, and no identity taken from a header an intermediary sets.
Marketplace scopes on a token filter listings and gate reads, and an
out-of-scope skill answers exactly as an unknown one does.

The surface is off unless a deployment enables it (`skills-gateway.mcp.enabled`).
Per marketplace, two runtime settings decide whether it has its own endpoint
(`/mcp/{marketplace}`) and whether the global endpoint (`/mcp`) includes it.
They resolve like the vetting chain's settings: built-in default, then a global
default, then the marketplace's own override. The built-in default is off, so
enabling the surface serves no marketplace until an administrator opts it in: a
second door opens on nothing.

**2. A skill load is a usage figure the gateway may report.** It is derived from
the gateway's own actions, so ADR 0016's forgeability argument does not apply to
it. ADR 0016's privacy half does, and is settled so:

- The **metric** counts loads and carries no marketplace, skill or identity.
- The **ledger** records each read with its identity, as it records each fetch,
  under the existing retention of read entries. Its purpose is recall ("who
  loaded skill X"), the same purpose per-identity fetch entries serve.
- The **adoption report** shows loads per skill and window, never per person,
  and says on its face what the number is: a lower bound (clients cache verified
  files), able to over-count (some hosts read every skill at import), retrieval
  and not adherence, and blind to git consumers.

ADR 0016's standing boundary holds unchanged: the gateway ingests nothing a
client reports.

**3. Protocol scope.** Stateless Streamable HTTP for revision `2026-07-28` only;
the 2025 sessionful transport is not served. The protocol layer is the MCP Java
SDK's stateless server (`io.modelcontextprotocol.modern`), with the extension's
methods registered as a feature of our own until the SDK ships one.

## Decided open questions

- **Client ID Metadata Documents.** Not advertised. Protected Resource Metadata
  (RFC 9728) names the configured identity provider, and the client set-up guide
  documents a pre-registered client per provider. Reopen when the supported
  identity providers accept CIMD.
- **Name collisions on `/mcp`.** No extra warning. Skill URIs on the global
  endpoint carry the marketplace, so they never collide, and the specification
  requires hosts to disambiguate equal names. Reopen if a client is found that
  does not.
- **Load metric cardinality.** The metric is tagged only by route kind
  (global or marketplace endpoint), keeping the gateway's rule that metric tags
  are closed vocabularies. Per-skill and per-marketplace loads are reported only
  by the adoption API, where the caveats travel with the number; a chart built
  from a per-skill metric would carry none of them. Reopen only with a use that
  the API cannot serve.
- **Short-lived credentials over MCP.** Out of scope. The wizard offers them for
  git only. Reopen when a client can refresh a static MCP header without the
  user editing configuration.

## Options considered

- **Do nothing.** Usage stays unobservable by the gateway, and MCP-only clients
  cannot consume a governed estate at all.
- **Push skills into teams' own MCP servers.** Content would bypass quarantine,
  approval and the ledger.
- **Rely on an MCP gateway to translate.** Such gateways pass the extension
  through; none generates it from approved git snapshots.
- **Hand-write the protocol on Spring MVC.** Smaller dependency, but the SDK's
  stateless server already passes the required `2026-07-28` conformance
  scenarios, and the extension's methods fit its public `McpFeature` extension
  point. Writing JSON-RPC framing, header validation and `server/discover`
  ourselves would duplicate that and drift from it.

## Consequences

- **Two doors, one gate.** Every invariant ADR 0008 relied on now has to hold on
  both surfaces, and the adversarial tests for MCP are the facade's tests
  restated: out-of-scope marketplace, quarantined SHA, revoked or expired token,
  wrong audience, a path escaping its skill directory, a withdrawn snapshot.
- **The executable surface over MCP is smaller than over git.** Nothing
  auto-runs: hooks and bundled servers are not delivered, and clients ignore
  permission frontmatter unless the user approves it. A skill that depends on
  them arrives degraded, and vetting reports it as a non-blocking finding.
- **The SDK's modern API may change in minor releases until 3.0.** The
  dependency is pinned and upgraded by Renovate like any other, and the
  conformance suite catches a behavioural change. When the SDK ships its own
  Skills feature, ours is replaced
  ([#1068](https://github.com/skillsgateway/skillsgateway/issues/1068)).
- **Identity-provider tokens reach every opted-in marketplace.** They carry no
  marketplace scopes, as on the facade, but over MCP a client discovers the
  identity provider from the published metadata and signs the user in with no
  token an administrator minted, so the reach is easier to use. A deployment
  that needs per-user marketplace scoping keeps them off and hands out scoped
  access tokens; mapping identity-provider claims to marketplaces is tracked in
  [#1069](https://github.com/skillsgateway/skillsgateway/issues/1069), and decided by
  [ADR 0027](0027-identity-provider-tokens-are-scoped-by-a-claim-table.md).
- **Architecture invariant 3 now reads "every fetch and every read".**
  [architecture.md](../manual/architecture.md) and the
  [capability map](../manual/capability-map.md) are updated with this ADR.

## What would reopen this

- A client that needs the sessionful transport and cannot be upgraded.
- A way for a client to sign a load report with a credential the gateway issued.
  That would be a different signal and would need its own decision; it does not
  extend this one.
- Evidence that load counts are being read as adherence despite the caveats. The
  remedy is to remove the figure, not to qualify it further.
