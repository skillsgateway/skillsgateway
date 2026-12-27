## Decisions

- **Gateway-made commits, not shallow serving.** A shallow boundary leaves the parents' IDs in the
  served commit and depends on every client honouring it.
- **A `gateway-upstream` header** maps a served commit to the approved one without changing the
  message, and keeps two snapshots with equal content distinct.
- **`refs/snapshots/<upstream sha>`** keeps its name, so everything keyed on it is unchanged, and a
  snapshot published again keeps its served ID while the reference exists.
- **`snapshots.served_shas`** (folded into the unreleased V4) keeps every served ID, so the
  revocation check answers holders of an earlier one.
- **Upgrade rewrite** runs before the web server starts and is deterministic; a failure stops the
  start.

## Risks

- A published repository lost and rebuilt may give new served IDs; clients reset once.
- Signatures are not served. The gateway's approval record is the provenance.
- A revocation changes the IDs of later snapshots; a forge mirror is force-updated.
