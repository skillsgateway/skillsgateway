## Why
Small gaps let the ledger, logs, scanners and portal mislead a reader or lose an entry.

## What Changes
- Delivery targets with embedded credentials and cursors past the head are refused.
- Upstream text and credentials are kept out of logs; targets are named on the ledger.
- Further spellings of commands, fences and secrets are read; upstream text is shown faithfully.

## Capabilities
### New Capabilities
None.
### Modified Capabilities
- `audit-export`: GW_AUDIT_0012.

## Impact
No schema or configuration change.
