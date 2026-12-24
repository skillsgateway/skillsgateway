## Why
A few decisions could rest on evidence or settings that no longer described what was being decided on.

## What Changes
- A URL change revokes waivers and re-enables switched-off vetters.
- Approval rechecks waivers under its lock; re-vetting judges its own run; bulk withdrawal turns automatic approval off first.
- Mirror pushes follow no redirect off the target and overwrite only what was read; the catalog is rebuilt at startup.
- External source fetches stop at the deadline; ingestion is serialised by name; report caches are bounded.

## Capabilities
### New Capabilities
None.
### Modified Capabilities
- `marketplace-ingestion`: GW_INGEST_0083.

## Impact
No schema or configuration change. No new package or surface.
