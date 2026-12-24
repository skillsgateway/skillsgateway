# Registering a marketplace

Registration tells the gateway which upstream repository it is willing to talk
to. It is the first trust boundary. It reads the upstream's list of references,
to confirm the gateway can read it and has a default branch to pin, and it
fetches no content.

If the skills are your organisation's own, keep them on a forge — GitHub, Gitea,
GitLab — and register that repository here; a private one works through an
[upstream credential](private-upstreams.md). The gateway does not host
marketplaces ([ADR 0024](https://github.com/skillsgateway/skillsgateway/blob/main/docs/decisions/0024-the-gateway-does-not-host-marketplaces.md));
if yours did, see [Removing hosted marketplaces](removing-hosted-marketplaces.md).

## In the portal

**Marketplaces** → **Register marketplace**. The dialog states the constraint up
front: "The gateway ingests the upstream default branch; the ref is not
selectable."

| Field | Rule |
| --- | --- |
| Name | `^[a-z0-9][a-z0-9_-]{0,62}$` — 1 to 63 lowercase letters, digits, `-` and `_`; must not start with `-` or `_`. |
| Clone URL | A valid URL whose scheme is on the allowlist. |

## Over the API

```console
$ curl -X POST localhost:8080/api/v1/marketplaces \
    -H 'Content-Type: application/json' \
    -d '{"name":"acme","url":"https://github.com/acme/skills.git"}'
```

```json
{"id":1,"name":"acme","url":"https://github.com/acme/skills.git","createdAt":"...","warnings":[]}
```

Responses:

| Status | Cause |
| --- | --- |
| 201 | Registered. `warnings` names any non-blocking issue with the registration (see below); empty when there is none. |
| 400 | URL scheme not allowlisted, a credential embedded in the URL, or a `ref` other than `main`. |
| 409 | A marketplace with that name already exists. |
| 422 | The name fails the pattern. |
| 502 | The upstream could not be read, or has no default branch. Nothing was registered; see below. |

## What is validated, and why

**The URL scheme** must be on `skills-gateway.allowed-url-schemes` (default
`http`, `https`). The check fails closed: a URL that does not parse, or carries
no scheme at all, is rejected rather than passed through. This is what keeps
`file:` and `ssh:` out of a component that will later clone the URL.

**The ref** must be absent or exactly `main`. You cannot register
`release/1.x`. Which ref is ingested is the gateway's decision — see
[Compatibility and allowlists](../reference/compatibility.md).

**No credential in the URL.** A URL with userinfo, such as
`https://user:token@host/…`, is refused with `400`. It would be stored with the
marketplace and shown wherever the URL is. A private upstream is read with an
[upstream credential](private-upstreams.md) from configuration instead.

**The name** doubles as a path segment on the facade (`/git/acme`), so it is
constrained to a character set that cannot traverse directories.

**The upstream must be readable.** Once every check above has passed, the
gateway lists the upstream's references and resolves its default branch. It uses
the same connection path that ingestion uses to fetch. A request refused by an
earlier check never contacts the upstream. If the upstream cannot be read, the
registration is refused with `502` and nothing is created. The problem says why,
in three properties:

```json
{"status":502,"title":"Upstream not readable",
 "detail":"the upstream could not be read, so nothing was registered: repository not found or requires authentication (…). Check the clone URL for typos; if the repository is private, configure an upstream credential for its URL prefix whose token can read it.",
 "reason":"repository not found or requires authentication",
 "rootCause":"https://github.com/acme/skils.git/info/refs?service=git-upload-pack not found: Not Found",
 "nextStep":"Check the clone URL for typos; if the repository is private, configure an upstream credential for its URL prefix whose token can read it."}
```

| `reason` | Typical cause |
| --- | --- |
| `repository not found or requires authentication` | A typo in the URL, a private repository with no [upstream credential](private-upstreams.md), or a credential whose token cannot read it. Forges answer all of these with 401 or 404, so the gateway does not guess which. |
| `the upstream host could not be resolved` | A typo in the host name, or DNS the gateway cannot use. |
| `the upstream could not be reached` | The host refused or did not answer: it is down, or a proxy or firewall blocks it. |
| `the TLS connection to the upstream failed` | The upstream's certificate is not trusted by the gateway's Java trust store. |
| `the upstream has no default branch` | An empty repository. Push a commit first. |
| `the upstream fetch failed` | Anything else. `rootCause` carries the detail. |

An upstream credential's token is never repeated in a response, the log or the
ledger. There is no separate "test connection" call: registering is the test.
For marketplaces declared in the estate, see
[Declaring the estate](declarative-estate.md#an-unreachable-upstream).

## Duplicate upstream URLs

Tracking one upstream repository under two marketplace names is legitimate —
it is how you test a marketplace before promoting it — so the gateway never
refuses a repeated URL. It does warn: registering a clone URL that matches
another registered upstream marketplace returns 201 with the new marketplace
in `warnings`, naming every existing marketplace with the same URL, for
example `"url already registered as acme"`.

The comparison normalizes both URLs first — lowercased scheme and host, no
trailing slash, and no `.git` suffix — so `https://github.com/acme/skills`,
`https://GitHub.com/acme/skills/` and `https://github.com/acme/skills.git` are
all the same registration as far as the warning is concerned. The repository
path itself keeps its case, since most forges treat it as case-sensitive. The
portal's own client-side check uses the identical rule and asks you to
acknowledge the collision before it will submit the form; the warning in the
response is what reaches every other caller, including a script calling the
API directly.

## Ingesting the first snapshot

Registration captures nothing. Press **Ingest** in the marketplace's header. The
header then shows the ingest's stages (queued, fetching, evaluating the manifest,
vetting) and how long it has been running. When it ends, the snapshot opens on
Review. From a script:

```console
$ curl -X POST localhost:8080/api/v1/marketplaces/acme/ingest
$ curl localhost:8080/api/v1/marketplaces/acme/ingest     # repeat until "running" is null
```

```json
{"marketplace":"acme","running":null,
 "last":{"at":"...","outcome":"succeeded","snapshotId":1,"snapshotState":"held",
         "reason":null,"failure":null}}
```

The gateway clones the upstream default branch into quarantine, pins the tip
commit as `refs/snapshots/{sha}`, and creates a snapshot in state `held`.
Nothing is served yet. A manifest that breaks policy still captures a snapshot,
in state `rejected`, and so does a tree holding a symbolic link, a file name ending in a colon and digits, or a submodule
entry, or one with more than 200,000 files and directories, or more than 32
directories deep. So does a manifest declaring more than 1,000 plugins. The vetters read files by path, while a git client checks a link out as
a link, so the gateway serves regular and executable files only. See [the endpoints](../reference/api/marketplaces.md#post-marketplacesnameingest)
for every field.

A path over 4,096 characters or a plugin name over 256 characters is refused the
same way. A snapshot is also bounded when its content is read: 100,000 plugin
components, 64 MiB of hook modules and their imports, and 256 KiB of strings in
one file's frontmatter hooks. Past a bound the content is reported as unreadable,
and approval does not proceed on it. Frontmatter that keys a mapping with a list
or a mapping is malformed.

Ingesting the same upstream commit twice does not create a second snapshot, and
pressing **Ingest** while an ingest is running follows that one rather than
starting another.

!!! note "A first ingest takes minutes"

    The first ingest downloads the upstream's whole history. For a repository
    with a long history that takes minutes, not seconds: one with 1,900 commits
    and a 370 MiB pack took about 100 seconds, nearly all of it the download
    (vetting took 6). A later ingest fetches only what changed and finishes in
    under a second. The request answers at once whatever the length, so no proxy
    timeout applies to it.

## When an ingest fails

Every ingest attempt is recorded, whether it was run by hand, by the
[sync sweep](upstream-sync.md), by a forge webhook or by a push:

- **On the marketplace:** `lastIngestAt`, `lastIngestOutcome` (`succeeded` or
  `failed`) and `lastIngestReason` on
  [`GET /api/v1/marketplaces`](../reference/api/marketplaces.md#representations).
  The portal states a failed last ingest in the marketplace's header, with when
  it happened and why.
- **On the ledger:** an `ingest-failed` entry, by whoever or whatever triggered
  the attempt, with the reason as its `detail`.
- **In the log:** a `WARN` line naming the marketplace and the reason.

The next successful ingest replaces the record. A script reads the same failure
from the ingest status, as `last.reason` and its parts under `last.failure`.

If the gateway instance running an ingest stops (a restart, a lost pod), the
ingest cannot finish. Its status reads `interrupted` within a minute, the portal
says so, and **Ingest** starts it again.

## Keeping it current

There is no upstream watcher. Something outside the gateway decides when to look
for new commits — a cron job, a CI schedule, or a forge webhook calling the
ingest endpoint:

```console
$ curl -X POST -u ... https://skills.corp.example/api/v1/marketplaces/acme/ingest
```

!!! info "Ingestion is always safe to run"

    A new upstream commit produces a new **held** snapshot and does not touch
    what clients receive. Ingesting frequently costs quarantine storage, never
    availability.

## Correcting a URL before the first snapshot

A URL with a typo can be corrected in place until something has been ingested
from the marketplace. Nothing was ever fetched from it, so nothing has it as a
source.

=== "Portal"

    On the marketplace's **Settings**, in **Upstream**, choose **Edit URL…**,
    enter the corrected URL and **Save URL**. See
    [Correct the URL](../reference/portal.md#correct-the-url-administrators).

=== "API"

    ```console
    $ curl -X PUT -u ... https://skills.corp.example/api/v1/marketplaces/acme/url \
        -H 'Content-Type: application/json' \
        -d '{"url":"https://github.com/acme/skills.git"}'
    ```

    See the [reference](../reference/api/marketplaces.md#put-marketplacesnameurl).

The corrected URL is validated exactly as at registration, upstream read
included, and you become the marketplace's registrant, so another reviewer
approves its first snapshot. The ledger records the previous and the new URL.
A marketplace in webhook sync mode keeps its inbound secret; move the forge's
webhook to the corrected repository yourself.

Once the marketplace has a snapshot, in any state, the URL is fixed: the
snapshot's provenance names it. Remove the marketplace and register it again.

## Removing a marketplace

A marketplace whose upstream is abandoned, one whose upstream moved, and one
registered with a typo that has already been ingested all end the same way:
remove it, and register again if there is anything to register.

=== "Portal"

    On the marketplace's **Settings**, choose **Remove _name_…**, write the
    reason, and confirm. The portal returns to **Marketplaces**. See
    [Remove marketplace](../reference/portal.md#remove-marketplace-administrators).

=== "API"

    ```console
    $ curl -X DELETE -u ... https://skills.corp.example/api/v1/marketplaces/acme \
        -H 'Content-Type: application/json' -d '{"reason":"upstream moved"}'
    ```

    See the [reference](../reference/api/marketplaces.md#delete-marketplacesname).

Removal withdraws everything the marketplace serves and stops it being synced or
fetched, but keeps its snapshots and their history. It needs an administrator,
and it states a reason, which the ledger records.

**An upstream that moved.** Once a snapshot exists the URL cannot be changed —
that would relabel the provenance of content already ingested from somewhere
else — so remove the
marketplace and register the same name against the new URL. Clients keep their
clone URL. They see nothing served until a snapshot of the new upstream is
approved: the old approvals were decisions about a different upstream and do not
carry over.

!!! warning "What carries over, and what does not"

    - **Fetch grants carry over.** A token scoped to fetch `acme` fetches
      whichever marketplace is called `acme` now. That is what keeps clients
      working; revoke a token that should not reach the new one.
    - **Approver grants do not, in either direction.** Grant again on the new
      marketplace. A grant on the new one does not reach the removed
      marketplace's snapshots or waivers, which only an administrator can open.
    - **The declarative estate does, unless you change it.** A marketplace still
      declared in `skills-gateway.estate.marketplaces` is registered again, as a
      new marketplace, on the next reconciliation. Remove the declaration first;
      until then the portal does not offer the removal.

    The removed marketplace's vetter toggles and chain settings are kept in the
    database but no longer listed; set them again on the new marketplace.

The ledger tells the two apart: every entry carries `marketplaceId` beside the
name. See [Audit ledger](../reference/api/audit.md#entry-fields).

## Forge metadata

Registration captures forge, project, description and last-upstream-update on a
best-effort basis. It is displayed on the marketplace's **Settings** and is
informational only; nothing depends on it.

## Approving its updates automatically

A marketplace your organisation owns can have its clean updates approved with
no person. Registration takes an optional `autoApproval`:

```console
$ curl -X POST localhost:8080/api/v1/marketplaces \
    -H 'Content-Type: application/json' \
    -d '{"name":"platform","url":"https://git.example.com/platform/skills.git",
         "autoApproval":{"enabled":true,"reason":"our own skills",
                         "expiresAt":"2027-01-30T00:00:00Z"}}'
```

This works only for a URL under a configured internal prefix; anything else is
refused with `409` before anything is registered. To opt in a marketplace outside the prefixes, register it, then
turn automatic approval on with an exemption on its Settings page. Nothing is published
automatically while the deployment's mode is `off`, which is the default. See
[Automatic approval](approving-snapshots.md#automatic-approval).

## Next

[Approving and rejecting snapshots](approving-snapshots.md).
