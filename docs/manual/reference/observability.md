# Observability

The gateway records its own metrics and observation-based spans
unconditionally, through the auto-configured Micrometer registries; whether
anything is **exported** is a deployment decision. There is no
`skills-gateway.*` property for this — there is nothing to configure on the
gateway's side.

!!! note "Metrics are pushed over OTLP, not scraped"

    The actuator exposes only `health` and `sbom`. There is no `/actuator/metrics`
    or `/actuator/prometheus` endpoint to scrape, so a deployment that has not
    [enabled export](#exporting) has no way to read the metrics below. Point the
    exporter at an OpenTelemetry collector; a collector can re-expose them for
    Prometheus if that is what you run.

## Metrics

All gateway metrics live under the `skills_gateway` prefix. Every tag is a
closed vocabulary: per-marketplace, per-SHA and per-identity dimensions are
deliberately **not** metric tags — they live in the
[adoption endpoints](api/adoption.md) and the
[audit ledger](api/audit.md), where cardinality is a query result rather than
a time series.

| Metric | Type | Tags | Recorded around |
| --- | --- | --- | --- |
| `skills_gateway.ingestion` | timer (observation) | `outcome=success\|error` | Each ingestion — upstream fetch, pin, snapshot record, vetting trigger. Which marketplace failed, and why, is not a tag: the marketplace read carries its last ingest (`lastIngestOutcome`, `lastIngestReason`) and the ledger an `ingest-failed` entry. |
| `skills_gateway.approval` | timer (observation) | `decision=approve\|reject`, `outcome=success\|error` | Each approval decision. A vetting-blocked approval lands on `outcome=error` and still surfaces its refusal unchanged. |
| `skills_gateway.facade.fetches` | counter | `event=info-refs\|upload-pack\|mcp-list\|mcp-get\|mcp-load\|mcp-read\|mcp-directory` | Every fetch entry as it is appended to the ledger: the git facade's two, and each of the [MCP read events](mcp-skills.md#ledger-events). |
| `skills_gateway.mcp.loads` | counter | `route=global\|marketplace` | Each skill load over [MCP](mcp-skills.md#loads): a read of a `SKILL.md`. It carries no marketplace, skill or identity; per-skill loads are in [`GET /api/v1/adoption/loads`](api/adoption.md#get-apiv1adoptionloads), where the figure's caveats travel with it (ADR 0026). |
| `skills_gateway.catalog.collisions` | counter | — | Each catalog name a rebuild withheld because more than one plugin claimed it. Untagged for the reason above: *which* name is a [ledger](api/audit.md) question. |
| `skills_gateway.ledger.entries` | gauge | — | Approximate rows in the audit ledger, from the planner's estimate rather than a count — reading it must not scan the table it exists to warn about. |
| `skills_gateway.ledger.export_lag_seconds` | gauge | — | Age of the oldest ledger entry no enabled export sink has taken. **Watch this**: with no sink registered the [ledger trim](../guides/snapshot-retention.md#7-bound-the-audit-ledger) removes nothing by design, and this is the line that climbs while it does. Zero when every entry has been exported. |
| `skills_gateway.adoption.presence_cache` | counter | `result=hit\|miss` | Each commit-tree lookup the [presence report](api/adoption.md#get-apiv1adoptionpresence) makes. A pinned commit never changes, so a hit is final; misses track how many new snapshots were delivered. |

The ingestion and approval instruments are Micrometer *observations*, so when
tracing is enabled they also produce spans with the same names and tags.
Facade requests already carry the standard HTTP server observation for
`/git/**`; the counter adds the event-kind dimension without a second span.

Standard JVM, HTTP server and datasource metrics come from Spring Boot actuator
as usual.

### Storage backend

These are recorded on both storage backends and move only on `object-store`
(see [Configuration](configuration.md)). They are how the compare-and-swap
design is checked against its own assumptions rather than trusted.

| Metric | Type | Tags | Recorded around |
| --- | --- | --- | --- |
| `skills_gateway.storage.conditional_write.conflicts` | counter | — | Conditional writes the store refused because another writer had moved the repository manifest on. |
| `skills_gateway.storage.conditional_write.retries` | counter | — | Transition attempts made after such a refusal. |
| `skills_gateway.storage.conditional_write.exhaustions` | counter | — | Transitions abandoned because the bounded retry ran out. **Alert on this**: it is a reference transition that did not happen. |
| `skills_gateway.storage.manifest.refreshes` | counter | — | Freshness checks that found the reference map had moved under a cached copy. |
| `skills_gateway.storage.wal.depth` | gauge | — | Write-ahead entries not yet folded into a manifest, summed across the repositories this replica has written to. Exact as of each maintenance pass. |
| `skills_gateway.storage.packs.live` | gauge | — | Packs the manifests this replica has read say are live, summed the same way. |
| `skills_gateway.storage.pack_cache.hits` | counter | — | Pack opens served from the local on-disk cache. |
| `skills_gateway.storage.pack_cache.downloads` | counter | — | Packs fetched from the store into that cache — the other half of the hit rate. |
| `skills_gateway.storage.requests` | timer | `operation=get\|conditional-get\|open\|stat\|put\|conditional-put\|create\|list\|delete\|probe`, `outcome=success\|error` | Every object-store request. A conditional write the store *refused* is `outcome=success` — the store answered correctly; the conflict counter above is where a refusal means something. |

Two of these are the ones to watch. `conditional_write.exhaustions` is a failed
reference transition and belongs on an alert. `wal.depth` and `packs.live`
climbing without falling back is compaction falling behind, which shows up as a
slow restore long before it shows up as anything else.

### Background passes

Recorded on every gateway, per replica. Each scheduled pass takes a lease before
it runs (GW_FACADE_0030 — A scheduled background pass runs on one replica at a
time), and this counts what each replica got.

| Metric | Type | Tags | Recorded around |
| --- | --- | --- | --- |
| `skills_gateway.sweep.lease` | counter | `pass` (the lease key), `outcome=taken\|skipped` | Every turn of a pass on this replica: `taken` when it held the lease and ran the pass, `skipped` when another replica held it. Both outcomes exist from a pass's first turn, so a replica that never loses still reports `skipped` as zero. |

This is how to confirm, after scaling out, that each pass runs once per interval
estate-wide rather than once per replica: summed across replicas, the rate of
`outcome="taken"` for a pass is one per interval. The lease keys are listed in
[What each pass leases](../guides/storage-backends.md#what-each-pass-leases).

### The read-only forge mirror

Recorded on every gateway. A deployment with no mirror configured publishes them
as zeros, which is what "nothing has diverged" looks like and is true. Turning
the mirror on is in
[The read-only forge mirror](../guides/read-only-forge-mirror.md).

| Metric | Type | Tags | Recorded around |
| --- | --- | --- | --- |
| `skills_gateway.mirror.stale_refs` | gauge | — | References the mirror still holds that the facade no longer serves. **Alert on this**: in the ordinary case they are a snapshot the gateway revoked, so a value above zero outstaying one `sweep-interval` means the mirror is showing content the gateway has withdrawn. The bound is the same on a scaled-out deployment — the reconciliation pass takes a lease and so runs once per interval across the estate, not once per replica — but the replica that ran it varies from tick to tick. |
| `skills_gateway.mirror.missing_refs` | gauge | — | Served references the mirror lacks or holds at another commit. A visibility gap rather than a security one. |
| `skills_gateway.mirror.reachable` | gauge | — | `1` when the last look at the mirror reached it, `0` when it did not. |
| `skills_gateway.mirror.seconds_since_success` | gauge | — | Seconds since a reconciliation last succeeded; `-1` when none has since startup. Climbing without bound is a code host the gateway cannot write to. |
| `skills_gateway.mirror.reconciliations.ok` | counter | — | Reconciliations that brought the mirror into line, or found it already there. |
| `skills_gateway.mirror.reconciliations.failed` | counter | — | Reconciliations that exhausted their retries, or that refused to act on a served reference set the gateway's own records contradicted. |

On a scaled-out deployment these gauges are written by whichever replica took
the reconciliation lease for that tick, and each replica reports what it last
wrote itself — so scrape every replica and read the freshest, rather than
picking one and trusting it. Which replica ran a given pass is reported by
`skills_gateway.sweep.lease{pass="mirror-drift", outcome="taken"}` on that
replica (see [Background passes](#background-passes)). See
[Running more than one replica](../guides/storage-backends.md#running-more-than-one-replica).

Read `stale_refs` and `seconds_since_success` together, always. The counts are
written by reconciliations and by the drift report, never computed when a
monitoring system scrapes — a gauge that contacted a code host on read would put
a third party on the scrape path. So a gateway that cannot reach the mirror does
not know what it holds, and `reachable` at `0` with `seconds_since_success`
climbing is what says the count beside them is old rather than low.

## Client telemetry is not ingested

The gateway has no endpoint that accepts usage telemetry from agent clients,
no OpenTelemetry receiver (`/v1/metrics`, `/v1/logs`, `/v1/traces` are not
mapped), and no adoption figure derived from anything a client reported. Every
number in the [adoption endpoints](api/adoption.md) comes from the gateway's own
ledger, its served references and the commit trees it stores. A test fails if
that changes.

Client telemetry goes to your own OpenTelemetry collector and metrics backend,
configured on the clients. To correlate it with what the gateway served, join it
there against the [presence report](api/adoption.md#get-apiv1adoptionpresence),
which carries the served marketplace, plugin and skill names. The reasons, and
what would reopen the decision, are in
[ADR 0016](https://github.com/skillsgateway/skillsgateway/blob/main/docs/decisions/0016-client-invocation-telemetry-is-not-ingested.md).

## Health

`/actuator/health` carries a `gitStorage` indicator on both backends. It names
the backend actually in use — which is the point, since a gateway serving from
local disk while the operator believes it is serving from a bucket looks healthy
from every other angle.

| Backend | Up when | Details |
| --- | --- | --- |
| `filesystem` | the data directory exists and is writable | `backend`, `dataDir` |
| `object-store` | the bucket answers a listing of the gateway's own prefix | `backend`, `bucket`, `region`, `conditionalWrites` |

The indicator **reads and never writes**. The conditional-write check that
decides whether a store can serialize reference transitions at all is a startup
gate — a gateway for which it failed never started — so its result is *reported*
here (`conditionalWrites: verified at startup`) rather than repeated on every
poll.

## Exporting

Export is opt-in and off by default: `arconia.otel.enabled=false` in the
shipped configuration, so builds, tests and default deployments never attempt
OTLP export. To publish telemetry, a deployment sets `arconia.otel.enabled=true`
(property or `ARCONIA_OTEL_ENABLED=true`) and points the standard OpenTelemetry
`OTEL_EXPORTER_OTLP_*` environment variables at its collector. The
`skills_gateway.*` instruments flow immediately — they were being recorded all
along.

### From the Helm chart

The chart had no values for this, so a default install recorded everything and
exported nothing — including the two metrics this page tells an operator to **alert
on**, which therefore reached nobody. One value is the switch:

```yaml
otel:
  enabled: true
  endpoint: http://otel-collector.observability:4318
  protocol: http/protobuf        # or grpc, matching the receiver
```

The chart sets `ARCONIA_OTEL_ENABLED`, the endpoint, the protocol and
`OTEL_SERVICE_NAME` from those, and passes `otel.extraEnv` through for anything else
the standard variables cover — headers for an authenticated collector, resource
attributes, sampling. Enabling it without an endpoint fails the render rather than
the interval: exporting to nowhere reports nothing and says nothing.

## Local stack

For local work the `observability` profile starts a Grafana LGTM dev container
(collector, Loki, Tempo, Prometheus, Grafana) and enables export to it:

```console
$ ./mvnw spring-boot:run -Dspring-boot.run.profiles=observability
```

The Grafana URL is logged at startup. The supporting dependencies are optional,
so nothing of the dev stack is reachable from the packaged jar or the container
image built from it.
