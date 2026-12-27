## ADDED Requirements

### Requirement: Only approved commits are reachable from the facade
The system SHALL serve, in place of an approved upstream commit, a commit of its own with the same
content and no upstream parents, so that no commit that was not approved is reachable
(GW_FACADE_0045).

#### Scenario: An unapproved ancestor stays out of a clone
- **WHEN** a snapshot whose history holds an unapproved commit is approved and cloned
- **THEN** the clone does not contain that commit

#### Scenario: A revoked commit leaves the history
- **WHEN** an earlier approved snapshot is revoked while a later one is served
- **THEN** the served history no longer contains the revoked commit
