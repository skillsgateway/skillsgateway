## Why
Small repository content can make the gateway hold or compute far more than its size: repeated or aliased declarations, collection-valued YAML keys, long names, and reads that skip the tree bounds.

## What Changes
- Fixed bounds on plugin components, hook module bytes, JSON value locations, frontmatter hook characters, path and plugin-name length; each declared path is followed once.
- Frontmatter with a non-scalar mapping key is malformed.
- Every snapshot tree read uses the bounded walk.
- Behavior change: content past a bound is refused. No configuration.

## Capabilities
### New Capabilities
None.
### Modified Capabilities
- `marketplace-ingestion`: GW_INGEST_0078, GW_INGEST_0079, GW_INGEST_0080.

## Impact
Upstream content handling. A snapshot held today that exceeds a bound can no longer be listed or approved.
