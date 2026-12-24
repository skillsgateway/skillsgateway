## Decisions

- `audit_sinks.exported_position` and `webhook_deliveries.audit_after` (folded into the unreleased V4) carry
  what was delivered; the watermark is the lowest of cursor, exported position and first undelivered batch.
- Orphaned packs are tombstoned rather than deleted, with 24 hours before deletion.
- Object-store collection runs on the retention compaction schedule even with retention off; no new sweep.
- Index limits are constants, not configuration. No new estate object or role.
