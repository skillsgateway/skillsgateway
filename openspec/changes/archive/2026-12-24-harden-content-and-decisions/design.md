## Context
All fixes narrow existing behavior. No new package, table, role, sweep or gateway configuration.

## Decisions
- A withdrawal's "off" is recognised by the stored setting reason, so no migration is needed.
- The startup reconciler removes revoked content only where serving is suspended; elsewhere GW_APPROVAL_0014 keeps it report-only.
- A repeated plugin name reports its skills as changed rather than guessing which one is which.

## Risks / Trade-offs
- Operators of a PostgreSQL server without TLS must set `postgresql.sslMode: disable`.
- A marketplace re-enabled by estate declaration before now needs one API call after a withdrawal.
