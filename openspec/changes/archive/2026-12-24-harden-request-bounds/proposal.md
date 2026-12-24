## Why
A few requests were not bounded, or carried an old grant past a configured limit.

## What Changes
- Rotating a machine credential that outlives `tokens.max-ttl` is refused.
- Oversize held-content requests are refused before parsing; key set fetches are rate limited and timed out.
- One manual re-vetting pass per marketplace at a time; queued MCP reads per identity are capped.

## Capabilities
### New Capabilities
None.
### Modified Capabilities
- `token-lifecycle`: GW_AUTH_0097.
- `git-facade`: GW_FACADE_0044.

## Impact
New 409 and 413 answers. No schema or configuration change. No new package or surface.
