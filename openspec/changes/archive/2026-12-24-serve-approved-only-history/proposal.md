## Why

Publication copied the approved commit's whole upstream history, so commits that were never
approved, were rejected or were revoked were fetchable from the facade.

## What Changes

- The facade serves commits the gateway makes itself (GW_FACADE_0045): same tree, author,
  committer and message, no upstream parents or signature, chained to what was served before.
- Revocation removes the revoked commit from the history of what stays served.
- The revocation check accepts the served and the upstream commit ID.
- The first start rewrites published repositories.
- **BREAKING** for existing clones: one `git fetch` and `git reset --hard`; upstream commit IDs
  can no longer be checked out.

## Capabilities

### New Capabilities

### Modified Capabilities
- `git-facade`: only approved commits are reachable.
