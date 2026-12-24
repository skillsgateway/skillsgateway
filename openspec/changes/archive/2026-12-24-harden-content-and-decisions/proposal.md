## Why
Several paths could clear, publish, keep serving or hide content that a person had doubted, withdrawn or never seen, and some reads of repository content cost far more than its size.

## What Changes
- Doubtful vetting results, hidden characters and unread instructions no longer clear a decision.
- Every command a client runs by itself is listed, scanned or reported.
- Reads of repository content are bounded; scheduled sweeps run on separate threads.
- Behavior change: a withdrawal turns automatic approval off and the estate does not turn it back on; a re-vetting quarantine suspends serving; a catalog that cannot be rebuilt after a withdrawal serves nothing.
- Behavior change: a URL change turns automatic approval off; a waived name collision needs a person.
- Behavior change: the chart connects to PostgreSQL with `sslmode=require` (`postgresql.sslMode`).

## Capabilities
### New Capabilities
None.
### Modified Capabilities
- `snapshot-vetting`: GW_VETTING_0083, GW_VETTING_0084.
- `marketplace-ingestion`: GW_INGEST_0081, GW_INGEST_0082.
- `snapshot-approval`: GW_APPROVAL_0048, GW_APPROVAL_0049.

## Impact
Trust boundary: `ApprovalService`, `RevocationService`, automatic approval. One chart value.
