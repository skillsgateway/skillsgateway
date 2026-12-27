## Why

A permanently failed audit export batch held the ledger trim until someone noticed and replayed it.

## What Changes

- A failed batch is retried hourly; no new batch is queued for that sink while one is failing.

## Capabilities

### Modified Capabilities
- `audit-export`
