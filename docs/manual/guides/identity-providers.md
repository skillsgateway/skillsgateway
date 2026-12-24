# Identity providers

The gateway's web surface is OIDC-only ([ADR 0002 — Toolchain and product decisions](https://github.com/skillsgateway/skillsgateway/blob/main/docs/decisions/0002-toolchain-and-product-decisions.md)),
and it is its own BFF: the browser holds a session cookie, never a token. This
guide connects it to an enterprise identity provider and — the part that
removes most of the day-to-day administration — turns the provider's **groups**
into gateway roles, so nobody has to keep grant rows in step with who joined
which team.

## What the gateway needs from any provider

| Setting | Environment variable | What it is |
| --- | --- | --- |
| Client id | `SGW_OIDC_CLIENT_ID` | The application registration's id. |
| Client secret | `SGW_OIDC_CLIENT_SECRET` | Injected as a secret; never in configuration files. |
| Authorization endpoint | `SGW_OIDC_AUTHORIZATION_URI` | Where the browser is sent to log in. |
| Token endpoint | `SGW_OIDC_TOKEN_URI` | Where the gateway redeems the code. |
| JWKS endpoint | `SGW_OIDC_JWK_SET_URI` | Keys the ID token is verified with. |
| Principal claim | `SGW_OIDC_USER_NAME_ATTRIBUTE` | Which claim names the user. Default `sub`. |
| Scopes | `SGW_OIDC_SCOPE` | Default `openid`. Widen if a scope is needed for group claims. |
| Expected issuer | `SKILLSGATEWAY_OIDC_ISSUER` | The `iss` every ID token must carry. Required: the gateway refuses to start without it. |
| Redirect URI | `SGW_OIDC_REDIRECT_URI` | Optional. States the registered redirect URI outright instead of deriving it from the request. |

The redirect URI to register is:

```
https://<your-gateway-host>/login/oauth2/code/idp
```

The gateway derives that URI from the request, which behind a TLS-terminating
proxy is only right once it believes the scheme and host the proxy reports —
see [Running behind a proxy](deploying-without-kubernetes.md#running-behind-a-proxy).
A redirect-URI mismatch reported by the provider is almost always that, not the
registration.

!!! warning "The issuer is required"

    The gateway configures its endpoints explicitly rather than by issuer
    discovery, and Spring Security compares an ID token's `iss` only when an
    issuer is configured. Unchecked, on an authorization endpoint that serves
    many tenants, a token minted for another organisation verifies against the
    same keys and looks exactly like yours. So once a provider is configured,
    the gateway **refuses to start** without `skills-gateway.oidc.issuer`. Take
    the value from the `issuer` field of your provider's
    `/.well-known/openid-configuration`, exactly — a trailing slash or a
    different API version is a different issuer, and every login then fails.

## Groups instead of grants

Role enforcement (see [Delegated administration](delegated-administration.md))
knows three roles and, by default, two sources of them: the
`skills-gateway.roles.admins` list and rows in the grants API. A third source
is the provider's own claims:

```yaml
skills-gateway:
  roles:
    admins:
      - break-glass@example.com     # an individual, not a group; see below
    claim: groups
    mappings:
      - claim-value: 8f1c0a2e-0000-0000-0000-000000000000
        role: admin
      - claim-value: gateway-approvers-acme
        role: approver
        marketplace: acme
      - claim-value: security-auditors
        role: auditor
```

A session's effective roles are the **union** of all three sources. Everything
else about the role model is unchanged: enforcement is deny-by-default, an
approver is still confined to one marketplace including through bare snapshot
and waiver ids, and an auditor still cannot mutate anything.

Three properties of the matching are worth knowing before you write mappings:

- **`claim-value` is the provider's string, not a gateway role name.** On an
  app registration shared with other services the group ids and app-role values
  belong to the organisation, so there is no convention to lean on — you state
  the mapping.
- **The match is exact**, on the value as the provider delivers it. No
  trimming, no prefixes, no globs, no case folding: a looser match could only
  ever widen who is privileged.
- **A malformed mapping refuses startup.** An unknown role, a blank value, a
  value with surrounding whitespace or an invisible character inside quotes,
  an `approver` with no marketplace or an `admin`/`auditor` with one — the
  application does not come up. A typo that quietly grants nothing is exactly
  the failure this avoids. Naming a marketplace that does not exist *yet* is
  fine: the mapping matches nothing until it is registered.

`GET /api/v1/me` reports the source of every effective role — `config`, `grant` or
`claim` — so "why does this person have admin" is answerable from the session
endpoint.

!!! tip "Keep one configuration admin"

    `skills-gateway.roles.admins` needs no group, no token and no directory. It
    is what gets you back in when a group is renamed, a claim stops being
    emitted, or a mapping is wrong.

### Check the mapping before you rely on it

Enforcement is unconditional, so there is no unenforced window to rehearse in —
configure the mappings and the break-glass admin together, before the gateway's
first start. Then log in and read `GET /api/v1/me`: it reports every effective
role and its source, so a mapping that produces `claim` roles is confirmed
working, and one that produces none tells you the claim did not arrive or the
values do not match. The configuration admin is what keeps that a diagnosis
rather than a lockout.

### Nested claims

Some providers nest membership. A dotted `claim` walks the path:

```yaml
skills-gateway:
  roles:
    claim: realm_access.roles
```

The claim may be a list of strings or a single string; some providers emit a
single-valued claim as a plain string. A delimited string is treated as **one**
value and is never split — inventing a delimiter would be guessing at what the
provider meant. A claim of any other type (a number, an object) carries no value
and confers nothing.

### When the group claim goes missing

Providers cap how many groups a token may carry. Past the cap, some drop the
claim entirely and set a marker instead — leaving a user who can see their own
membership wondering why the gateway refuses them.

The gateway detects that: `GET /api/v1/me` reports `claimsTruncated: true`, and the
startup log says so too. It is deliberately distinguished from a session that
simply has no memberships. The fix is on the provider's side — emit application
roles instead of raw groups, or restrict the claim to the groups assigned to
this application — not on the gateway's.

### What claims never do

Roles are derived only from a browser session established through the identity
provider. A [personal access token](../reference/api/tokens.md) on the git
facade, the `dev-insecure-auth` principal, and the anonymous inbound webhook
carry no claims and derive no role, whatever authorities they hold. An
identity-provider bearer token on the facade or MCP derives no role either; its
claim is read for one thing only, the marketplace table below.

## Scoping SSO tokens to marketplaces

Where [identity-provider bearer tokens](../reference/git-facade.md#identity-provider-bearer-tokens)
are enabled, a token reads every marketplace until you write a table mapping the
same claim to marketplaces:

```yaml
skills-gateway:
  roles:
    claim: groups
  facade:
    idp-bearer:
      enabled: true
      marketplaces:
        - claim-value: 3f2c9a7e-platform-engineering
          marketplace: platform-skills
```

The full rules are in the
[configuration reference](../reference/configuration.md#scoping-identity-provider-tokens-to-marketplaces).
What usually goes wrong is the provider, not the table:

- **The claim must be in the token the client presents.** The facade and MCP
  accept an access token or an ID token, and clients differ in which one they
  send; some providers put groups in one and not the other. Decode the token
  your client actually sends. In Microsoft Entra ID set `groupMembershipClaims`
  and check the token for `groups`; in Keycloak add a group membership mapper
  with *Add to access token* and *Add to ID token* on; in Okta add a groups
  claim to the authorization server's tokens.
- **App roles live in another claim.** Entra app roles arrive in `roles`, not
  `groups`. To scope by them, set `skills-gateway.roles.claim: roles`; role
  mapping reads the same claim, so its `mappings` must then name app-role values
  too.
- **Overage reads nothing.** A user in more groups than a token carries gets the
  truncation marker instead of the claim, and once a table exists such a token
  reads no marketplace. App roles, or a claim filtered to the groups assigned to
  the application, avoid it.
- **Check the values before relying on them.** The claim and its values must be
  exactly what the table names.

## Microsoft Entra ID

A worked example. Substitute your tenant id for `<tenant>`.

### 1. The app registration

If your platform already has **one shared registration** for several services,
you are adding to it, not creating one:

1. Add the redirect URI `https://<gateway-host>/login/oauth2/code/idp` under
   **Web** — logins fail until this exists.
2. Mint a client secret scoped to this service. Put its value in your secret
   store and inject it as `SGW_OIDC_CLIENT_SECRET`; it never belongs in a
   values file or a repository.
3. Under **Token configuration**, add the **groups claim** — or, better, define
   **app roles** and assign groups to them, which is what avoids the overage
   problem below.

### 2. Endpoints

```yaml
SGW_OIDC_CLIENT_ID: <application (client) id>
SGW_OIDC_CLIENT_SECRET: <from your secret store>
SGW_OIDC_AUTHORIZATION_URI: https://login.microsoftonline.com/<tenant>/oauth2/v2.0/authorize
SGW_OIDC_TOKEN_URI: https://login.microsoftonline.com/<tenant>/oauth2/v2.0/token
SGW_OIDC_JWK_SET_URI: https://login.microsoftonline.com/<tenant>/discovery/v2.0/keys
SGW_OIDC_USER_NAME_ATTRIBUTE: preferred_username
SGW_OIDC_SCOPE: openid,profile,email
SKILLSGATEWAY_OIDC_ISSUER: https://login.microsoftonline.com/<tenant>/v2.0
```

The issuer is the tenant boundary here: the multi-tenant endpoints sign with
keys from a shared JWKS, so without it a token from another tenant verifies.

### 3. The principal claim

`sub` on a Microsoft Entra ID token is a **pairwise** identifier — unique per
user *per application* and meaningless to a human. Left at the default, every
grant, every `roles.admins` entry and every audit-ledger row would name an
opaque string. `preferred_username` is the readable choice, which is why the
scope set above includes `profile`.

Its cost, stated plainly: `preferred_username` is **mutable**. If someone's
sign-in name changes, grant rows and `roles.admins` entries keyed on the old
value stop matching, silently. That is an argument for mapping groups rather
than granting principals — group membership follows the person, not the
string.

It is also **reusable**: if your directory gives a released sign-in name to another
person, the gateway does not hand them the roles: it records the subject that first
used a name's grants and `roles.admins` entry at your issuer, and applies them to no
other subject until the name is granted a role again (GW_AUTH_0099 — Stored roles
do not follow a reassigned name). A name is recorded at its first sign-in after this
rule, so remove entries for names already released.

Where you need an identifier that never changes, `oid` is immutable and
unreadable; pick which cost you would rather pay, and be consistent.

### 4. Which claim to map

- **App roles** (recommended) arrive in the `roles` claim, carry the values you
  defined, and have no overage problem:

  ```yaml
  skills-gateway:
    roles:
      claim: roles
      mappings:
        - claim-value: SkillsGateway.Admin
          role: admin
  ```

- **Groups** arrive in the `groups` claim as **object ids**, not display names —
  copy the object id from the group's overview page. Above roughly 200
  memberships the claim is dropped and `hasgroups: true` appears instead; the
  gateway reports this as `claimsTruncated` on `/api/v1/me`. Restricting the groups
  claim to "groups assigned to the application" avoids it in most tenants; app
  roles avoid it entirely.

### 5. Verify

```console
$ curl -s -b session.txt https://<gateway-host>/api/v1/me | jq
{
  "username": "alice@example.com",
  "roles": [{"role": "admin", "marketplace": null, "source": "claim"}],
  "claimsTruncated": false
}
```

`source: claim` is the confirmation that the mapping — not a grant row — is
what made this session an admin.

## When sign-in fails

A failed sign-in gets a page that says which of three things happened, shows the
OAuth2 error code and links back to the start of the sign-in
(GW_AUTH_0054 — A failed browser sign-in is logged and names its reason). Every
failure is also logged at `WARN` with the registration and the code:

```text
WARN … SignInFailureHandler : browser sign-in failed: registration=idp error=access_denied description=…
```

| The page says | Error code | Where to look |
| --- | --- | --- |
| Sign-in could not be completed | `authorization_request_not_found` | The gateway no longer had the sign-in the provider answered: a stale tab, a sign-in left too long, or a restart in between. Starting again fixes it. If it happens on every attempt, the session cookie is not reaching the gateway on the redirect back. Check what sits between the browser and the gateway. Replicas share sessions through the database, so affinity is not the cause. |
| The identity provider declined the sign-in | a code the provider sent, e.g. `access_denied`, `consent_required` | The provider refused it. Its own sign-in logs, indexed by that code, say why. Typical causes are a user not assigned to the application and consent not granted. |
| The identity provider's answer could not be accepted | e.g. `invalid_token_response`, `invalid_id_token`, `invalid_nonce` | The gateway rejected what came back. The log line's description says why: a token endpoint it cannot reach, a client secret the provider refuses, an issuer that does not match, or a clock out of step. |

## Locked out?

Add yourself to `skills-gateway.roles.admins` and restart: that is configuration
rather than a stored grant, so it cannot be revoked through the API
and nothing is lost. Fix the mappings or the `admins` list, then re-enable.

A bearer token without an `exp` claim is refused.

## Tokens a person mints

With the marketplace table in force, a token that a signed-in person creates, rotates into a session
credential or rescopes can name only marketplaces their claims reach. A request that names none gets
exactly those.

Grants and `roles.admins` entries match the principal name. Keep the principal claim at `sub`, or at
another value the provider never gives to a second person.
