# Declarative estate configuration

Define the whole estate — marketplaces, role grants, webhook subscribers,
audit sinks — in configuration, and let the gateway converge to it. This is
the GitOps deployment shape: the service, its policies **and its estate** live
in one repository; a fresh environment comes up fully formed, with nobody
clicking or curling anything into being.

What reconciliation guarantees:

- **The same trust boundary as the API.** Declared marketplaces pass the exact
  registration gate (`name` rules, the reserved catalog name, the URL scheme
  allowlist); there is no ref key to declare, so the gateway-pinned ref cannot
  be overridden; declared grants pass the exact grant validation.
- **Additive, never destructive.** Removing a line deregisters nothing. There
  is no prune mode: retracting content teams depend on is an explicit human
  action, never a side effect of a deploy. [Removing a
  marketplace](registering-a-marketplace.md#removing-a-marketplace) is such an
  act; remove its declaration first, or the next reconciliation registers the
  name again as a new marketplace. The portal does not offer the removal while
  the marketplace is declared.
- **Idempotent.** Only differences are applied. A converged estate reconciles
  with zero writes and zero ledger entries — booting twice writes nothing
  twice.
- **Audited.** Every applied change lands on the append-only ledger under the
  same event name as its API equivalent, attributed to `config-reconciler`, so
  the ledger always distinguishes declarative from interactive changes.
- **Failure-isolated.** A typo in one entry never prevents startup and never
  blocks the other entries; it is loud in the log, on the ledger, and in the
  [report](../reference/api/estate.md).

## 1. Declare the estate

The full key-by-key contract is in
[Configuration](../reference/configuration.md#declarative-estate); how the
declaration physically reaches a deployed gateway — the chart's `config` key,
rendered into a mounted ConfigMap — is in
[Deploying on Kubernetes](deploying-on-kubernetes.md#configuring-the-application).
A working deployment declaration:

```yaml
skills-gateway:
  roles:
    admins:
      - platform-team@example.com
  estate:
    marketplaces:
      - name: corp-marketplace
        url: https://github.com/acme/skills-marketplace.git
        sync-mode: scheduled
    grants:
      - principal: alice@example.com
        role: approver
        marketplace: corp-marketplace
      - principal: audit@example.com
        role: auditor
    webhooks:
      - name: ci-bot
        url: https://ci.example.com/hooks/skills-gateway
        events:
          - marketplace.snapshot.approved
          - marketplace.snapshot.rejected
        secret: ${SGW_ESTATE_CI_BOT_SECRET}
    audit-sinks:
      - name: siem
        url: https://siem.example.com/ingest/skills-gateway
        secret: ${SGW_ESTATE_SIEM_SECRET}
```

Grants may reference marketplaces declared in the same file (marketplaces
reconcile first) **or** marketplaces registered through the API earlier —
adoption can be incremental.

A declared `principal` meets the same rule as the grants API: no surrounding
whitespace, no control or invisible format characters, at most 255 characters
([Roles](../reference/api/roles.md#post-apiv1roles)). One that breaks it is a
failed entry, never trimmed, even when a grant row already carries it; the
entry and its ledger record show any invisible character escaped as `\uXXXX`.
YAML drops unquoted surrounding whitespace on its own, so this mostly catches a
value quoted with the padding inside it.

This schema is part of the [compatibility promise](../reference/compatibility.md#the-api-contract):
a key added later is additive, but renaming or removing one is a breaking
change like any other.

## Skills over MCP

Which marketplaces the gateway serves over [MCP](../reference/mcp-skills.md) is
API-managed runtime state, so it can be declared (GW_ESTATE_0007 — *Declarative
MCP settings*):

```yaml
skills-gateway:
  mcp:
    enabled: true            # the deployment switch, not an estate key
  estate:
    mcp:                     # the global defaults
      global: false          # opt-in: only marketplaces that say so are on /mcp
    marketplaces:
      - name: corp-marketplace
        url: https://github.com/acme/skills-marketplace.git
        mcp:
          endpoint: true     # /mcp/corp-marketplace exists
          global: true       # and /mcp lists it
```

- **`estate.mcp.endpoint` and `estate.mcp.global`** set the global defaults, which
  every marketplace without its own setting resolves from. A declared default is
  stored even when it equals the built-in one, so it does not depend on it.
- **`estate.marketplaces[].mcp.endpoint` and `.global`** set that marketplace's
  own override. A declared value pins the marketplace even when it equals the
  default, so a later change to the default does not reach it.
- **MCP is opt-in unless you declare otherwise.** The built-in default of both
  settings is off. Declaring `estate.mcp.endpoint: true` and
  `estate.mcp.global: true` serves every marketplace; if you do, declare the
  overrides of the marketplaces that must stay out, because a marketplace's
  override is deleted with it and a name registered again would otherwise be
  served. See [Settings](../reference/mcp-skills.md#settings).
- **A key you leave out is not managed.** It is never touched, and there is no way
  to *clear* an override by declaring: removing a key leaves the stored setting as
  it was. Clear it with the [bulk change](../reference/api/marketplaces.md#post-mcpsettingsbulk)
  or **Use the defaults** in the portal.
- **`skills-gateway.mcp.enabled` is not an estate key.** It is deployment
  configuration; the declared settings are stored whether or not MCP is on.

Changes land on the ledger under the API's own event names
(`mcp-endpoint-enabled`, `mcp-global-excluded` and so on), attributed to
`config-reconciler`. The key-by-key contract is in
[Configuration](../reference/configuration.md#declarative-estate).

## 2. Supply the secrets

The API generates receiver secrets and shows them once. The declarative form
inverts that: **you** supply the secret, by environment-variable reference
from your secret store, and the gateway treats it as write-only — it never
appears in the log, the ledger, the report, or any API response.

```console
$ export SGW_ESTATE_CI_BOT_SECRET="$(openssl rand -base64 32)"
$ export SGW_ESTATE_SIEM_SECRET="$(openssl rand -base64 32)"
```

Rotation is a config edit: change the referenced value, redeploy (or trigger a
reconcile). The stored secret converges idempotently — the ledger records
`webhook-subscriber-updated` / `changed=secret`, never the value.

!!! warning "Never inline a secret literal"

    The gateway keeps the value out of its own outputs, but it cannot control
    where your configuration lives. A literal in a committed values file is a
    leaked credential. Secrets shorter than 16 characters (including a blank
    from an unset `${VAR:}` default) are refused as reconciliation failures.

## 3. Deploy and verify

Reconciliation runs at startup — after schema migration, before the web
surface serves — so the declaration is in force from the first request. Verify
it from the report and the ledger:

```console
$ curl localhost:8080/api/v1/estate
$ curl localhost:8080/api/v1/audit | jq '.[] | select(.principal == "config-reconciler")'
```

To converge without a restart — after editing the declaration source the
running process reads, or rotating an environment secret:

```console
$ curl -X POST localhost:8080/api/v1/estate/reconcile
```

The report read is auditor-or-admin and the trigger is admin-only; the
trigger itself is always on the ledger as `estate-reconcile-triggered`.

## An unreachable upstream

A marketplace registered through the API is refused when its upstream cannot be
read. A declared one is **not** refused. At startup an upstream can be briefly
unreachable for reasons that have nothing to do with the declaration. So the
marketplace is registered, and the failure is reported:

- the entry's `detail` in [`GET /api/v1/estate`](../reference/api/estate.md)
  reads `upstream unreachable: <reason> (<root cause>). <next step>`, and its
  action stays `created`;
- `marketplace-upstream-unreachable` is recorded on the ledger by
  `config-reconciler`, with the same reason;
- a `WARN` line is logged, and startup continues.

The first ingest of that marketplace records the same failure on the marketplace
itself (see
[When an ingest fails](registering-a-marketplace.md#when-an-ingest-fails)).

## When an entry fails

The gateway starts and serves anyway — a broken declaration must never take a
working estate down — and the entry fails loudly, every run, until it
converges:

- `ERROR` in the application log,
- `estate-reconciliation-failed` on the ledger (with the reason, never a
  secret),
- an `"action": "failed"` entry in [`GET /api/v1/estate`](../reference/api/estate.md).

Two failures are policy, not typos:

- **A declared URL that differs from the registered one, once the marketplace
  has a snapshot.** That snapshot names the stored URL as its source, so
  changing it would swap the supply chain underneath it. Remove the marketplace
  and declare it again. Before the first snapshot the declared URL is applied,
  through the same [URL correction](../reference/api/marketplaces.md#put-marketplacesnameurl)
  the API offers, and the entry is reported `updated` with `url=<new>`; an
  upstream that cannot be read is reported in the entry, as for a declared
  registration.
- **`sync-mode: webhook`.** Enabling webhook sync generates the inbound HMAC
  secret and returns it exactly once, which has no declarative form. Set it
  through [`PUT /api/v1/marketplaces/{name}/sync`](../reference/api/marketplaces.md)
  like the [upstream sync guide](upstream-sync.md) describes.

## Declare converge-able state; call for acts and reads

This is where operators guess wrong, so the rule is worth stating as a rule:

- **Estate YAML** is for desired state the gateway re-converges on every boot —
  marketplaces, role grants, webhook subscribers, audit sinks. It is additive,
  idempotent, never prunes, applies the same trust boundary as the API, and, the
  decisive property, needs **no credential in the pipeline at all**. Where it
  covers the object it stays the recommendation, Terraform shops included: a
  provider converging the same objects is a second converger with a secret.
- **The API with a [machine credential](../reference/api/tokens.md#machine-api-credentials)**
  is for what has no declarative form — acts (trigger a reconcile, rebuild the
  catalog, run a re-vet), reads (the ledger, the estate report, adoption,
  drift), one-shot secrets, and objects that are not estate types, such as
  policy rules. It is also the answer where the gateway's configuration is
  genuinely not the deployer's to write, on a managed platform whose values file
  belongs to another team.

**Role grants are estate-only.** No machine credential can call `POST
/api/v1/roles`, whatever scopes it holds, because `estate.grants` already serves
the same need with the same validation and no credential to steal. This is the
sharpest case of the rule above rather than an exception to it.

!!! note "A provider cannot converge a marketplace's whole lifecycle"

    `DELETE /api/v1/marketplaces/{name}` exists, but no machine scope reaches it:
    it withdraws served content, and that takes a person with a reason. So
    `terraform destroy` still has nothing it may call, and a marketplace's URL
    can change only before its first snapshot.

## What stays interactive, and drift

Personal access tokens are user-owned credentials and stay API-only by
design, and **machine API credentials are API-only for exactly the same
reason**: a credential's secret has no declarative form, and inverting that —
the operator supplying the secret, as `estate.webhooks` does — would put a
control-plane credential in a values file.

Deregistration, snapshot approval, waivers — everything that retracts
or publishes content — stays interactive and audited, and is unreachable by a
machine credential holding every scope there is.

A marketplace's **automatic approval** is declarable, as
[`auto-approval.enabled`, `auto-approval.reason` and `auto-approval.expires-at`](../reference/configuration.md#declarative-estate)
on its entry: whether its clean updates are
[approved automatically](approving-snapshots.md#automatic-approval) is
standing configuration, and the review of the estate repository is its
separation of duties. The reconciler applies it with the same rules as the
API. It fails the entry when automatic approval is enabled for a marketplace
whose source is not internal, or with a missing or too-distant expiry.
Changing the reason or the date re-applies it, which is how declared automatic
approval is renewed; a declared date that passes leaves automatic approval off
until the declaration changes. The **administrator exemption** a marketplace
outside the internal prefixes needs is not declarable, for the
reason waivers are not: it is a dated judgement by a named person. Declaring
one fails the entry.

Identity-provider role mappings (`skills-gateway.roles.mappings`) are
deliberately **not** an estate object either, for the opposite reason: they are
already pure configuration. No endpoint creates or deletes them, there is no
row to converge, and removing one takes effect on the next request. They sit
next to `skills-gateway.roles.admins` — see
[Identity providers](identity-providers.md). `estate.grants` remains the way to
declare grant *rows*, and it keeps writing them even for a principal who
already holds the same role through a group.

Objects created through the API and absent from the declaration are legitimate
state, not drift to be corrected: reconciliation never touches them. The
ledger's actor column is the drift report — everything not from
`config-reconciler` was someone's interactive decision, and every entry now
carries an explicit actor type (`human`, `machine` or `system`) so a machine
credential's writes are separable from a person's without parsing names.


## Driving the gateway from CI or Terraform

Where the estate cannot reach — a pipeline that must *trigger* something, read
drift, or run in a shop whose values file belongs to another team — a
[machine API credential](../reference/api/tokens.md#machine-api-credentials) is
the answer.

### Provision one

An administrator does this once, from a browser session, naming only the scopes
the pipeline needs and an expiry:

```bash
curl -X POST https://gateway.example.com/api/v1/tokens/machine \
  -H 'Content-Type: application/json' \
  --data '{
    "principal": "platform-ci",
    "name": "estate-pipeline",
    "apiScopes": ["estate:read", "estate:reconcile", "marketplaces:register"],
    "expiresAt": "2026-11-26T00:00:00Z"
  }'
```

The response carries the cleartext exactly once. Put it in the pipeline's secret
store; the gateway keeps only a hash.

### Use it

```yaml title=".github/workflows/estate.yml (excerpt)"
- name: Reconcile the declared estate
  env:
    SKILLS_GATEWAY_TOKEN: ${{ secrets.SKILLS_GATEWAY_TOKEN }}
  run: |
    curl -sSf -X POST "$GATEWAY/api/v1/estate/reconcile" \
      -H "Authorization: Bearer $SKILLS_GATEWAY_TOKEN"

- name: Fail the build on unreconciled entries
  run: |
    curl -sSf "$GATEWAY/api/v1/estate" \
      -H "Authorization: Bearer $SKILLS_GATEWAY_TOKEN" \
      | jq -e '.entries | map(select(.outcome == "failed")) | length == 0'
```

A Terraform provider follows the same shape: the credential in the provider
block, `POST /api/v1/marketplaces` to register, `GET /api/v1/estate` to read back.

### What this credential cannot do, by design

State it plainly, because a pipeline author will otherwise try:

- **It cannot approve or reject a snapshot**, and cannot create or delete a
  waiver. Publishing content is a human decision, and no scope reaches it.
- **It cannot retract content** — no snapshot delete, no restore, no retention
  evaluate or compact. It can read `GET /api/v1/retention/candidates` and stop
  there.
- **It cannot grant a role**, to anyone, including itself. Declare grants in
  `estate.grants` instead; `roles:read` lets the pipeline *detect* a grant made
  by hand, which the estate cannot discover on its own.
- **It cannot mint another credential**, including a replacement for itself, so
  a compromised one cannot outrun its own revocation.
- **It cannot clone a marketplace.** A machine credential reaches no repository
  through the git facade, including the ones an empty fetch scope would grant
  any other token. If the pipeline also needs content, that is a separate
  personal access token.

- **It must not send a cookie.** A request carrying both a bearer credential and
  a `Cookie` header is refused with a bare 401 — including a session-affinity
  cookie injected by a load balancer.

### Rotate it

```bash
curl -X POST "$GATEWAY/api/v1/tokens/machine/$ID/rotate"
```

The same principal, name, expiry deadline and every one of the same scopes, with
a new secret; the old one is dead before the new one is returned. The expiry is
a **deadline**, not a duration, so rotation does not extend the credential's
life — that is what makes the cap meaningful.
