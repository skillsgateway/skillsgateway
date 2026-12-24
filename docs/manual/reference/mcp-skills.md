# Skills over MCP

The gateway can serve the skills of every approved snapshot over the Model
Context Protocol, using the Skills extension (`io.modelcontextprotocol/skills`,
SEP-2640) on stateless Streamable HTTP. It is a second read-only door beside the
[git facade](git-facade.md), decided in
[ADR 0026 — Skills over MCP is a second read-only serving surface, and a load is the gateway's own observation](https://github.com/skillsgateway/skillsgateway/blob/main/docs/decisions/0026-skills-over-mcp-is-a-second-read-only-surface.md).
It is specified by GW_FACADE_0037 — *Skills over MCP serving surface* and
GW_FACADE_0038 — *Global and per-marketplace MCP endpoints*.

## What it is, and what it is not

- **Beside git, not instead of it.** Git stays the canonical surface. It is the
  only one that carries everything a marketplace holds, and the only one
  headless consumers and CI can use. See
  [what you gain and lose](#git-facade-or-mcp).
- **Skills only.** Skill directories, file by file. No plugins, commands,
  agents, hooks, bundled MCP or LSP servers, `plugin.json` or `marketplace.json`.
- **Read-only.** The surface has no method that writes, registers, approves or
  publishes. It serves approved, SHA-pinned snapshots only, never quarantine;
  `ApprovalService` remains the only publisher.
- **Observed by the gateway.** Every read is on the [ledger](#ledger-events),
  attributed to the identity the gateway authenticated. That is what makes a
  skill [load](#loads) a figure the gateway may report.
- **Off by default.** Nothing below exists until a deployment sets
  [`skills-gateway.mcp.enabled`](configuration.md#skills-over-mcp).

## Enabling

```yaml
skills-gateway:
  mcp:
    enabled: true
```

With it off, `/mcp/**` and the metadata paths are answered as any unknown path
is, and no MCP capability is advertised. The [settings API](api/marketplaces.md#skills-over-mcp-settings)
stays available while MCP is off, so an administrator can prepare settings
first; its responses then carry `enabled: false`.

**Turning it on serves nothing yet.** Both [settings](#settings) are off by
default, so no marketplace is listed or readable over MCP until an administrator
opts it in: one marketplace at a time, or every marketplace at once by turning
the global defaults on.

## Endpoints

| Endpoint | Serves | When to use it |
| --- | --- | --- |
| `/mcp` (global) | Every marketplace included in the global endpoint, filtered to what the credential may read. | One MCP server to add, and every approved skill the user is entitled to appears. |
| `/mcp/{marketplace}` | That marketplace's served snapshot. | Clear names (`/<marketplace>:<skill>` in Claude Code), client rules per marketplace (`Skill(mcp__<marketplace>__*)`), and a way around a client's per-server skill limit (Claude Code lists at most 100 skills per server). |

The global endpoint is independent of the [virtual catalog](../guides/virtual-catalog.md):
either can be on without the other, and the catalog is not served over MCP.

A path deeper than `/mcp/{marketplace}`, or a name no marketplace could have,
is answered `404`.

## Skill URIs

| Endpoint | Plugin skill | Plain skill directory |
| --- | --- | --- |
| `/mcp/{marketplace}` | `skill://<plugin>/<skill>/SKILL.md` | `skill://<skill>/SKILL.md` |
| `/mcp` | `skill://<marketplace>/<plugin>/<skill>/SKILL.md` | `skill://<marketplace>/<skill>/SKILL.md` |

The last segment before `SKILL.md` is always the skill's `name`. A **plain skill
directory** is any `…/skills/<name>/SKILL.md` that no plugin in the manifest
claims. Supporting files sit beneath the skill's URI, for example
`skill://acme-tools/review/references/checklist.md`. A skill nested inside
another skill's directory is served only as a supporting file of the skill that
encloses it.

URIs are parsed strictly and nothing is decoded: a URI containing `%`, a
backslash, a query or fragment, an empty segment, `.` or `..` names nothing, and
only files the skill's index listed can be read.

## Methods served

| Method | Answer |
| --- | --- |
| `server/discover` | The server's capabilities, including the Skills extension with `directoryRead: true`. |
| `skills/list` | Every skill the request may see, 100 per page, with an opaque cursor. A request without params is the first page. |
| `skills/get` | One skill's entry, by its `SKILL.md` URI. |
| `resources/read` | One file's bytes (text, or base64 for anything that is not well-formed UTF-8). |
| `resources/directory/read` | A directory's children, from the same tree. `SKILL.md` is named and described from its frontmatter. |
| `resources/list`, `resources/templates/list` | An empty page: skills are discovered through `skills/list`, not through resources. |

Transport is the stateless Streamable HTTP of protocol revision `2026-07-28`
only; the earlier sessionful transport is not served. No other method exists, so
a report-shaped method (usage, telemetry) is unknown over MCP, in keeping with
GW_OBSERVABILITY_0008 — *No client-reported usage telemetry is ingested or reported*.

## Authentication

Specified by GW_AUTH_0092 — *MCP authentication and marketplace scope*. The
gateway validates every credential itself; there is no session and no cookie.

| Credential | Accepted | Notes |
| --- | --- | --- |
| Access token as `Authorization: Bearer sgw_…` | Yes | A static header every MCP client can send. Marketplace scopes apply as they do on the facade ([access tokens](api/tokens.md)). |
| Identity-provider bearer token | Only where [`skills-gateway.facade.idp-bearer.enabled`](configuration.md#identity-provider-bearer-tokens-on-the-facade) is set | Validated as the facade validates it, audience included ([ADR 0019 — The facade accepts identity-provider bearer tokens](https://github.com/skillsgateway/skillsgateway/blob/main/docs/decisions/0019-facade-accepts-idp-bearer-tokens.md)). No token passthrough. |
| Basic authentication | No | MCP clients send bearer headers; a second scheme would only widen the surface. |
| Machine API credential | No | It reads nothing over MCP, so it is refused exactly as no credential is. |
| Session cookie | No | |

Every refusal is the same `401` with
`WWW-Authenticate: Bearer resource_metadata="…"` and no body, whether the
credential was revoked, expired, malformed, foreign, a machine credential or
absent.

**Scopes filter, and out of scope is unknown.** A token scoped to marketplace A
lists nothing of marketplace B and cannot get or read it. The answer is a
`-32602` invalid-params error identical to the one for a skill that does not
exist, so scope cannot be probed. The same answer covers a marketplace whose
endpoint setting is off, one that is not served, and a skill that is withheld. An
identity-provider token is held to the same rule as on the facade: every
marketplace the settings allow while
[`skills-gateway.facade.idp-bearer.marketplaces`](configuration.md#scoping-identity-provider-tokens-to-marketplaces)
is empty, and only the marketplaces its group claim maps to once it is not.

!!! warning "Scope identity-provider tokens before relying on MCP sign-in"
    With `skills-gateway.facade.idp-bearer.enabled` set and no marketplace table,
    anyone who can get a token from the identity provider can list and read every
    marketplace that is opted in to MCP. MCP makes that easy to reach: a client
    discovers the identity provider from the metadata below and signs the user
    in, with no token an administrator minted. If some marketplaces must stay
    with some users, write a
    [marketplace table](configuration.md#scoping-identity-provider-tokens-to-marketplaces)
    mapping your directory's groups to the marketplaces each may read. One entry
    is enough to make a token with no matching group read nothing.

Behind an MCP gateway the end user's token must still reach this one, and the
gateway records that identity. A header an intermediary asserts is never an
identity. Digests are not a trust anchor through an intermediary; approval is.

### Authorization discovery

Specified by GW_AUTH_0093 — *MCP authorization discovery*. OAuth Protected
Resource Metadata (RFC 9728) is published, without authentication and only while
MCP is enabled, at the resource's path appended to the well-known prefix:

| Resource | Metadata |
| --- | --- |
| `/mcp` | `/.well-known/oauth-protected-resource/mcp` |
| `/mcp/{marketplace}` | `/.well-known/oauth-protected-resource/mcp/{marketplace}` (answered for any valid name, so it does not reveal which exist) |

The document names the `resource` and `bearer_methods_supported: ["header"]`.
Where identity-provider tokens are accepted it also names the configured issuer
as `authorization_servers`, and the client's scopes as `scopes_supported`.
Without an identity provider it says nothing about where a token comes from:
gateway access tokens are documented, not discovered. Client ID Metadata
Documents are not advertised; clients use a pre-registered client at the
identity provider.

The metadata's `resource`, and the `resource_metadata` address in every `401`
challenge, are built from the request, as the portal's sign-in redirect is.
Behind a reverse proxy or load balancer they are right only when the gateway is
told to trust its forwarded headers (`server.request.header.forwarded.strategy`,
see [Forwarded headers](configuration.md#forwarded-headers)); otherwise a client is sent to the
gateway's internal address.

## What is served

For each skill directory in the served snapshot, `skills/list` and `skills/get`
return an entry with the frontmatter exactly as written and a complete
`resources` array, one element per file, each with its `sha256` digest and size.
The content is SHA-pinned, so the gateway never answers `"dynamic"`. Every
result carries `ttlMs: 60000` and `cacheScope: private`, because listings differ
per credential; neither is configurable.

A newly approved snapshot appears on the next request, and a withdrawn one
disappears on the next, with no cache to invalidate: each request resolves the
served commit afresh, and an index per commit is immutable. Every answer is
checked against the served commit once more just before it is given, so a
revocation or an approval that lands while a request is in flight is never
answered from the superseded commit: a listing or an entry is answered from the
commit served now, and a file read locates the file again in that commit, or
answers unknown if it no longer serves it.

The gateway keeps one index per serving marketplace, built once per served
commit however many requests ask for it at the same time; a request waits at
most 30 seconds for another's build. A build that fails is remembered for a
minute, so a commit that cannot be indexed is not rebuilt by every request, and
tried again after it. Reads share a budget of 192 MiB of heap, each weighted at
three times its file's size for the copies a read holds, and one identity may
hold at most a quarter of it, so one client reading large files cannot starve
the rest; a read that cannot get its share within 10 seconds answers a `-32603`
internal error and can be retried. None of these bounds is configurable.

### What is withheld

A skill that cannot be served faithfully is withheld, never truncated or
repaired. It is not listed and not readable, and it is reported on the
[marketplace's MCP settings](api/marketplaces.md#get-marketplacesnamemcp), so an
administrator sees it before turning MCP on (GW_FACADE_0041 — *Skills MCP cannot carry as
approved are withheld*).

| Reason | Cause |
| --- | --- |
| `too-many-files` | More than 512 files. |
| `too-large` | More than 16 MiB. |
| `name-mismatch` | The frontmatter `name` differs from the directory or breaks the Agent Skills naming rule. |
| `invalid-frontmatter` | No `name`, or no `description`, or a frontmatter with no JSON form: YAML anchors that make a value contain itself, or nesting deeper than 64 levels. |
| `uri-collision` | Its URI would equal another served skill's, or be a directory of one, for example a plain skill `foo` beside plugin `foo`'s skills. |
| `index-limit` | The skill is past one commit's limit of 1000 skills or 256 MiB of distinct files. |
| `invalid-path` | A file whose name no skill URI can carry: a space, `%`, `?`, `#`, a backslash, or a character outside printable ASCII. URIs are never encoded, so such a file could be listed but never read. |

A marketplace whose index cannot be built at all, for example because an object
its served commit names cannot be read, or a `plugin.json` cannot be parsed,
withholds nothing skill by skill: the settings report `withheld: null` (the
portal says *could not be read*). Its own route fails closed with a `-32603`
internal error; the global listing skips it, logs why, and lists the other
marketplaces. A `marketplace.json` larger than 1 MiB is not such a failure: it is
not read, so no plugin is named and the marketplace's skills are served as plain
skills, at `skill://<skill>/…`.

## Settings

Two runtime settings per marketplace, independent of each other
(GW_FACADE_0039 — *MCP endpoint settings resolution*):

| Setting | Meaning | Built-in default |
| --- | --- | --- |
| `endpoint` | `/mcp/{marketplace}` exists for it. | off |
| `global` | It is included in `/mcp`. | off |

Both off keeps a marketplace git-only. Only `endpoint` off leaves it reachable
through the global endpoint alone, and only `global` off the reverse. A
marketplace that is switched off on a route answers as unknown on it.

**Resolution** follows the [vetting chain's settings](../concepts/vetting.md):
the built-in default, then a global default an administrator can change, then the
marketplace's own override. Each setting reports where it came from, as `source`:

| `source` | Meaning |
| --- | --- |
| `default` | No setting at all: the built-in default, which is off. |
| `global` | The global default, there being no override. |
| `marketplace` | The marketplace's own override. |

- **One change reaches every marketplace without an override.** To serve every
  marketplace, turn the global defaults on once, and turn off the few that
  should stay git-only.
- **A new reason is a change.** A settings request that repeats a setting's
  value with a different reason stores the reason and writes a
  `mcp-setting-reason-updated` ledger entry, so the note an administrator gives
  is never silently dropped. A request must still name a setting: one that
  carries only a `reason` is refused with 422.
- **A bulk change sets values only.** A marketplace that already holds the
  value is reported `unchanged` and nothing is written, whatever note it
  carries, so the portal's review can promise exactly that.
- **An override pins.** An override that equals the default still pins the
  marketplace, so a later change to the global default does not reach it. Only
  *clearing* the override returns the marketplace to the global default.

!!! warning "Settings do not outlive their marketplace"
    A marketplace's own override is deleted with the marketplace. One removed
    and registered again under the same name resolves from the defaults: off
    while the global defaults are unset, but **on** if an administrator turned
    them on, in which case its first approved snapshot is served on both
    endpoints. A deployment that serves everything by default and keeps some
    marketplaces out should [declare](../guides/declarative-estate.md#skills-over-mcp)
    those overrides, so a re-registered name gets them back on the next
    reconcile.

Change them in the portal ([Skills over MCP](portal.md#skills-over-mcp)), in the
[settings API](api/marketplaces.md#skills-over-mcp-settings), across many
marketplaces at once with the [bulk change](api/marketplaces.md#post-mcpsettingsbulk)
(GW_FACADE_0040 — *Bulk change of MCP settings*), or declare them in the
[estate](../guides/declarative-estate.md#skills-over-mcp)
(GW_ESTATE_0007 — *Declarative MCP settings*).

## Ledger events

Every read is appended to the [audit ledger](../concepts/snapshots-and-ledger.md)
before the answer leaves (GW_AUDIT_0011 — *MCP reads on the ledger*), beside
`info-refs` and `upload-pack`, with the principal, the credential kind, the
marketplace and the served SHA.

| Event | Method | `ref` | `detail` |
| --- | --- | --- | --- |
| `mcp-list` | `skills/list` | The route, `/mcp` or `/mcp/{marketplace}` | None. One entry per marketplace that contributed to the page; on a marketplace route, one even for an empty listing; on `/mcp`, one with marketplace `-` for a page that lists nothing. |
| `mcp-get` | `skills/get` | The route | `skill=<plugin>/<skill> path=SKILL.md` |
| `mcp-load` | `resources/read` of a skill's `SKILL.md` | The route | `skill=<plugin>/<skill> path=SKILL.md` |
| `mcp-read` | `resources/read` of any other file | The route | `skill=… path=<file>` |
| `mcp-directory` | `resources/directory/read` | The route | `skill=… path=<directory>`, `.` for the skill's root |

`skill` is `<skill>` alone for a plain skill directory. A refused or unknown
read writes nothing. The administrative changes to the settings are ledger
entries too: `mcp-endpoint-enabled`, `mcp-endpoint-disabled`,
`mcp-global-included`, `mcp-global-excluded`, `mcp-setting-cleared` and
`mcp-setting-reason-updated`, each carrying ` bulk=<id>` when it came from a
bulk change.

**Volume.** Clients list at the start of every session, so listings dominate:
a global `skills/list` writes one `mcp-list` per marketplace on the page (at
most one per marketplace, 100 skills a page). As a rough guide, 500 users each
starting four sessions a day against a global endpoint spanning 20
marketplaces write about 40,000 `mcp-list` rows a day before anyone loads a
skill; per-marketplace endpoints write one per listing. MCP reads are read
entries, trimmed like facade reads only behind every enabled sink's export
position (GW_RETENTION_0009 — *Audit ledger read entries are trimmed only behind
every sink's export position*), so while one sink is stalled none of them is
trimmed and the ledger grows; the sink's lag is the thing to alert on.

## Loads

A **load** is a `SKILL.md` read, an `mcp-load` entry. Two figures count them:

- **The metric** `skills_gateway.mcp.loads`, tagged only with `route`
  (`global` or `marketplace`), carries no marketplace, skill or identity
  (GW_OBSERVABILITY_0009 — *Identity-free skill load metric*). See
  [Observability](observability.md).
- **The adoption report**, [`GET /api/v1/adoption/loads`](api/adoption.md#get-apiv1adoptionloads),
  counts loads per marketplace and skill in a window, never per person, with
  its caveats on its face (GW_OBSERVABILITY_0010 — *Skill loads in adoption
  reporting*).

The number is a **lower bound** (clients cache what they loaded), can
**over-count** (some hosts read every skill when they import a server),
measures **retrieval, not adherence**, **does not see git consumers**, and
counts only the loads the ledger still holds, so a window longer than the
ledger trim's maximum age counts only its recent part.
Who loaded a skill is answerable from the ledger only. The
[ledger trim](../guides/snapshot-retention.md#7-bound-the-audit-ledger) removes
MCP read entries under the same rules as git reads, once they are older than the
configured maximum age and every enabled audit sink has exported them
(GW_RETENTION_0009 — *Audit ledger read entries are trimmed only behind every
sink's export position*), except each identity's latest delivery of each
commit, which a revocation names it from
(GW_RETENTION_0012 — *The ledger trim keeps each identity's latest delivery*).
MCP settings changes are administrative entries and are never trimmed.

## Git facade or MCP

The extension serves skill directories and nothing else, and clients must refuse
anything that lets served content execute code without per-skill approval.

| Aspect | Git facade | Skills over MCP | For MCP |
| --- | --- | --- | --- |
| Content types | Skills, commands, agents, hooks, `.mcp.json`, `.lsp.json`, `plugin.json`, `marketplace.json` | Skills only (`SKILL.md` and supporting files) | Lose |
| Plugin install semantics | Full plugin install, enable and disable per plugin | No plugins; each skill is listed individually | Lose |
| Hooks | Run automatically | Not delivered; clients must ignore them | Lose the feature, gain safety |
| Bundled MCP and LSP servers | Start with the plugin | Not delivered | Lose |
| `allowed-tools` and other permission frontmatter | Honoured | Ignored unless the user approves the grant for that skill | Lose the feature, gain safety |
| `!` commands, `@` references, `${CLAUDE_PROJECT_DIR}`, `model`, `agent`, `context` frontmatter | Work | Ignored by Claude Code | Lose |
| Scripts in a skill | On disk, runnable | Readable as resources; running one needs user approval | Partly lose |
| Executable-surface risk (threat T2) | Hooks and servers auto-run | Nothing auto-runs | Gain |
| Unit of transfer | The whole marketplace snapshot | One skill, file by file, only when the model loads it | Gain |
| Usage visibility | Who *holds* a skill (presence) | Who *loaded* a skill, observed by the gateway | Gain, the main one |
| Freshness | The client must pull; staleness is a reported metric | The next listing picks it up | Gain |
| Revocation | Races local clones | The gateway stops serving an unlisted skill at once; a client that cached it can still use its copy | Gain |
| Version pinning by the consumer | Possible (pin a SHA) | Not possible; you always get the served version | Lose |
| Integrity checks | Git object hashes | SHA-256 digest and size per file, checked by the client | Equal |
| Client approval | Install a plugin once | Claude Code asks for each new skill version, unless an administrator allow rule exists | Lose (friction) |
| Offline use | Full local clone | Clients cache what has been loaded; otherwise they need the server | Lose |
| Headless, CI, Agent SDK | Works | Not supported by Claude Code (`claude -p`, GitHub Actions, Agent SDK) | Lose |
| Behind an LLM proxy or custom model endpoint | Unaffected | Claude Code turns MCP skills off | Lose |
| Client coverage | Any git-capable agent tool | Claude Code, VS Code Copilot and claude.ai today (beta); Codex planned | Lose, for now |
| Size limits | None | 512 files and 16 MiB per skill (specification); Claude Code shows 100 skills per server | Lose |
| Per-credential view | Out-of-scope marketplaces are refused | The listing is filtered per credential, which also works on the one global endpoint | Gain |
| Authorization | Access token over Basic, or identity-provider bearer | The same credentials as bearer tokens, plus standard MCP OAuth discovery | Gain |
| Behind an MCP gateway | Not applicable | Supported; such gateways pass the extension through | Gain |

MCP gains usage visibility, freshness, revocation and safety. It gives up
everything beyond plain skills, consumer pinning, headless and CI use, and broad
client support, which is why it sits beside the facade.

**Executable surface is lower over MCP than over git.** Nothing auto-runs. The
gateway does not imply that the content is safe: approval still decides that.

**A skill that relies on its plugin's hooks or bundled servers arrives
degraded.** The `skill-conformance` vetter raises an informational
[`mcp-degraded`](../concepts/vetting.md#skill-conformance) finding when a skill's
frontmatter sets fields MCP clients ignore (`allowed-tools`, `model`, `agent`,
`context`, `hooks`) or its plugin ships hooks or MCP servers
(GW_VETTING_0073 — *Skills degraded over MCP are reported*). Reviewers see it;
it never blocks.

## Client compatibility

As of December 2026:

| Client | Status |
| --- | --- |
| Claude Code 2.1.331 or later | Public beta. Skills run as `/<server>:<skill>`, with approval per skill version. Off for Team and Enterprise sign-ins until `disableDirectMcpSkills: false` is set in managed settings. Not available in `claude -p`, GitHub Actions, the Agent SDK, with a custom `ANTHROPIC_BASE_URL`, `apiKeyHelper` or `ANTHROPIC_AUTH_TOKEN`, or behind an LLM proxy in front of the model API. |
| VS Code (GitHub Copilot) 1.147 or later | On by default, with consent per server. |
| claude.ai connectors | Public beta. |
| ChatGPT and Codex | Planned. |
| Others | See the [implementations list](https://github.com/modelcontextprotocol/ext-skills/blob/main/docs/implementations.md). |

Headless and CI consumers stay on git.

### Approval friction

Claude Code asks again whenever a skill's files change, so every newly approved
snapshot prompts every user of the changed skills. An administrator removes the
prompt with an allow rule for a server delivered through managed settings,
`Skill(mcp__<server>__*)`. See
[Consuming approved skills](../guides/consuming-skills.md#4-point-your-agent-at-it).
