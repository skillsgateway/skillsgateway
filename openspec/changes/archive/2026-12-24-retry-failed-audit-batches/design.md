## Decisions

- Retry on the existing export pass; no new sweep, state, or configuration. Nothing is dropped.
- The attempt count is kept, so each retry is a single attempt.
- Noticed through the existing export lag gauge and a warning log.
