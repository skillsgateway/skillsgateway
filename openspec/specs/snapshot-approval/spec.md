# snapshot-approval Specification

## Purpose

The held-until-approved gate between quarantine and served content: manual
approval decisions by reviewers and the provenance record of every approval.

## Requirements

### Requirement: GW_APPROVAL_0001
The system SHALL implement GW_APPROVAL_0001.

#### Scenario: SVC_GW_APPROVAL_0001
- **WHEN** SVC_GW_APPROVAL_0001 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0002
The system SHALL implement GW_APPROVAL_0002.

#### Scenario: SVC_GW_APPROVAL_0002
- **WHEN** SVC_GW_APPROVAL_0002 is run
- **THEN** it passes

### Requirement: GW_INGEST_0004
The system SHALL implement GW_INGEST_0004.

#### Scenario: SVC_GW_INGEST_0004
- **WHEN** SVC_GW_INGEST_0004 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0004
The system SHALL implement GW_APPROVAL_0004.

#### Scenario: SVC_GW_APPROVAL_0004
- **WHEN** SVC_GW_APPROVAL_0004 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0004.1
The system SHALL implement GW_APPROVAL_0004.1.

#### Scenario: SVC_GW_APPROVAL_0004.1
- **WHEN** SVC_GW_APPROVAL_0004.1 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0004.2
The system SHALL implement GW_APPROVAL_0004.2.

#### Scenario: SVC_GW_APPROVAL_0004.2
- **WHEN** SVC_GW_APPROVAL_0004.2 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0004.3
The system SHALL implement GW_APPROVAL_0004.3.

#### Scenario: SVC_GW_APPROVAL_0004.3
- **WHEN** SVC_GW_APPROVAL_0004.3 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0004.4
The system SHALL implement GW_APPROVAL_0004.4.

#### Scenario: SVC_GW_APPROVAL_0004.4
- **WHEN** SVC_GW_APPROVAL_0004.4 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0004.5
The system SHALL implement GW_APPROVAL_0004.5.

#### Scenario: SVC_GW_APPROVAL_0004.5
- **WHEN** SVC_GW_APPROVAL_0004.5 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0010
The system SHALL implement GW_APPROVAL_0010.

#### Scenario: SVC_GW_APPROVAL_0010
- **WHEN** SVC_GW_APPROVAL_0010 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0011
The system SHALL implement GW_APPROVAL_0011.

#### Scenario: SVC_GW_APPROVAL_0011
- **WHEN** SVC_GW_APPROVAL_0011 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0012
The system SHALL implement GW_APPROVAL_0012.

#### Scenario: SVC_GW_APPROVAL_0012
- **WHEN** SVC_GW_APPROVAL_0012 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0013
The system SHALL implement GW_APPROVAL_0013.

#### Scenario: SVC_GW_APPROVAL_0013
- **WHEN** SVC_GW_APPROVAL_0013 is run
- **THEN** it passes

### Requirement: GW_VETTING_0028
The system SHALL implement GW_VETTING_0028.

#### Scenario: SVC_GW_VETTING_0028
- **WHEN** SVC_GW_VETTING_0028 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0014
The system SHALL implement GW_APPROVAL_0014.

#### Scenario: SVC_GW_APPROVAL_0014
- **WHEN** SVC_GW_APPROVAL_0014 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0015
The system SHALL implement GW_APPROVAL_0015.

#### Scenario: SVC_GW_APPROVAL_0015
- **WHEN** SVC_GW_APPROVAL_0015 is run
- **THEN** it passes

WHEN an administrator revokes an approved snapshot with a non-empty stated
reason
THEN the snapshot SHALL be recorded revoked with that reason, the acting
identity and the time,
AND its content SHALL stop being served through the facade,
AND the revocation SHALL be appended to the append-only ledger and announced as
a lifecycle event.

WHEN the caller is not an administrator, or states no reason, or states an empty
reason
THEN the revocation SHALL be refused and nothing SHALL change.

WHEN the vetting chain would currently clear the snapshot
THEN the revocation SHALL still take effect, since the administrator's reason is
knowledge the chain does not hold.

WHEN the re-vetting mode is the one that only records findings rather than
acting on them
THEN the revocation SHALL still take effect, since that mode governs automated
re-vetting and not an administrator's decision.

WHEN the snapshot is not approved
THEN the revocation SHALL be refused.

### Requirement: GW_APPROVAL_0016
The system SHALL implement GW_APPROVAL_0016.

#### Scenario: SVC_GW_APPROVAL_0016
- **WHEN** SVC_GW_APPROVAL_0016 is run
- **THEN** it passes

WHEN a revocation request does not state what the marketplace serves afterwards
THEN it SHALL be refused before anything is revoked.

WHEN the request states that the marketplace serves nothing afterwards
THEN the marketplace SHALL serve nothing, and that outcome SHALL be recorded on
the ledger.

WHEN the request states that the marketplace rolls back, and an earlier approved
snapshot of that marketplace exists
THEN that snapshot SHALL be served, and the rollback SHALL be recorded on the
ledger as a publication distinct from the revocation.

WHEN the request states that the marketplace rolls back and no earlier approved
snapshot of that marketplace exists
THEN the request SHALL be refused before anything is revoked, rather than
serving nothing instead.

WHEN the revoked snapshot is not the one the marketplace is serving
THEN what the marketplace serves SHALL be unchanged.

### Requirement: GW_APPROVAL_0017
The system SHALL implement GW_APPROVAL_0017.

#### Scenario: SVC_GW_APPROVAL_0017
- **WHEN** SVC_GW_APPROVAL_0017 is run
- **THEN** it passes

WHEN a snapshot an administrator revoked is approved ordinarily
THEN the approval SHALL be refused naming the revocation with its stated reason,
acting identity and time, the snapshot SHALL remain unapproved, and nothing
SHALL be published for it.

WHEN the refusal happens and the vetting chain would currently clear the
snapshot
THEN the approval SHALL still be refused, since there is no finding to waive and
only a person can contradict the person who withdrew it.

WHEN an administrator reverses the revocation on a stated, non-empty reason and
is not the identity that revoked it
THEN the approval SHALL proceed subject to every other approval gate unchanged,
the reversal SHALL be appended to the append-only audit ledger naming the
revocation it reverses, and the snapshot SHALL be marked so that content served
over a reversed administrative revocation is distinguishable from content no
administrator ever withdrew.

WHEN the identity that revoked the snapshot attempts to reverse it
THEN the reversal SHALL be refused.

WHEN a reversal states no reason or an empty reason, or is requested by a caller
who is not an administrator
THEN it SHALL be refused.

WHEN a snapshot was revoked by re-vetting rather than by an administrator
THEN it SHALL be approved again by clearing the finding that caused it, exactly
as before, and SHALL NOT require a reversal.

### Requirement: GW_VETTING_0038.1
The system SHALL implement GW_VETTING_0038.1.

#### Scenario: SVC_GW_VETTING_0038.1
- **WHEN** SVC_GW_VETTING_0038.1 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0018
The system SHALL implement GW_APPROVAL_0018.

#### Scenario: SVC_GW_APPROVAL_0018
- **WHEN** SVC_GW_APPROVAL_0018 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0019
The system SHALL implement GW_APPROVAL_0019.

#### Scenario: SVC_GW_APPROVAL_0019
- **WHEN** SVC_GW_APPROVAL_0019 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0019.1
The system SHALL implement GW_APPROVAL_0019.1.

#### Scenario: SVC_GW_APPROVAL_0019.1
- **WHEN** SVC_GW_APPROVAL_0019.1 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0019.2
The system SHALL implement GW_APPROVAL_0019.2.

#### Scenario: SVC_GW_APPROVAL_0019.2
- **WHEN** SVC_GW_APPROVAL_0019.2 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0019.3
The system SHALL implement GW_APPROVAL_0019.3.

#### Scenario: SVC_GW_APPROVAL_0019.3
- **WHEN** SVC_GW_APPROVAL_0019.3 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0019.4
The system SHALL implement GW_APPROVAL_0019.4.

#### Scenario: SVC_GW_APPROVAL_0019.4
- **WHEN** SVC_GW_APPROVAL_0019.4 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0020
The system SHALL implement GW_APPROVAL_0020.

#### Scenario: SVC_GW_APPROVAL_0020
- **WHEN** SVC_GW_APPROVAL_0020 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0021
The system SHALL implement GW_APPROVAL_0021.

#### Scenario: SVC_GW_APPROVAL_0021
- **WHEN** SVC_GW_APPROVAL_0021 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0031
The system SHALL implement GW_APPROVAL_0031.

#### Scenario: SVC_GW_APPROVAL_0032
- **WHEN** SVC_GW_APPROVAL_0032 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0032
The system SHALL implement GW_APPROVAL_0032.

#### Scenario: SVC_GW_APPROVAL_0033
- **WHEN** SVC_GW_APPROVAL_0033 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0033
The system SHALL implement GW_APPROVAL_0033.

#### Scenario: SVC_GW_APPROVAL_0034
- **WHEN** SVC_GW_APPROVAL_0034 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0034
The system SHALL implement GW_APPROVAL_0034.

#### Scenario: SVC_GW_APPROVAL_0035
- **WHEN** SVC_GW_APPROVAL_0035 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0035
The system SHALL implement GW_APPROVAL_0035.

#### Scenario: SVC_GW_APPROVAL_0036
- **WHEN** SVC_GW_APPROVAL_0036 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044
The system SHALL implement GW_APPROVAL_0044.

#### Scenario: SVC_GW_APPROVAL_0044
- **WHEN** SVC_GW_APPROVAL_0044 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.1
The system SHALL implement GW_APPROVAL_0044.1.

#### Scenario: SVC_GW_APPROVAL_0044.1
- **WHEN** SVC_GW_APPROVAL_0044.1 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.2
The system SHALL implement GW_APPROVAL_0044.2.

#### Scenario: SVC_GW_APPROVAL_0044.2
- **WHEN** SVC_GW_APPROVAL_0044.2 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.3
The system SHALL implement GW_APPROVAL_0044.3.

#### Scenario: SVC_GW_APPROVAL_0044.3
- **WHEN** SVC_GW_APPROVAL_0044.3 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.4
The system SHALL implement GW_APPROVAL_0044.4.

#### Scenario: SVC_GW_APPROVAL_0044.4
- **WHEN** SVC_GW_APPROVAL_0044.4 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.5
The system SHALL implement GW_APPROVAL_0044.5.

#### Scenario: SVC_GW_APPROVAL_0044.5
- **WHEN** SVC_GW_APPROVAL_0044.5 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.6
The system SHALL implement GW_APPROVAL_0044.6.

#### Scenario: SVC_GW_APPROVAL_0044.6
- **WHEN** SVC_GW_APPROVAL_0044.6 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.7
The system SHALL implement GW_APPROVAL_0044.7.

#### Scenario: SVC_GW_APPROVAL_0044.7
- **WHEN** SVC_GW_APPROVAL_0044.7 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.8
The system SHALL implement GW_APPROVAL_0044.8.

#### Scenario: SVC_GW_APPROVAL_0044.8
- **WHEN** SVC_GW_APPROVAL_0044.8 is run
- **THEN** it passes

#### Scenario: SVC_GW_APPROVAL_0045
- **WHEN** SVC_GW_APPROVAL_0045 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.9
The system SHALL implement GW_APPROVAL_0044.9.

#### Scenario: SVC_GW_APPROVAL_0044.9
- **WHEN** SVC_GW_APPROVAL_0044.9 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.10
The system SHALL implement GW_APPROVAL_0044.10.

#### Scenario: SVC_GW_APPROVAL_0044.10
- **WHEN** SVC_GW_APPROVAL_0044.10 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.11
The system SHALL implement GW_APPROVAL_0044.11.

#### Scenario: SVC_GW_APPROVAL_0044.11
- **WHEN** SVC_GW_APPROVAL_0044.11 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.12
The system SHALL implement GW_APPROVAL_0044.12.

#### Scenario: SVC_GW_APPROVAL_0044.12
- **WHEN** SVC_GW_APPROVAL_0044.12 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.13
The system SHALL implement GW_APPROVAL_0044.13.

#### Scenario: SVC_GW_APPROVAL_0044.13
- **WHEN** SVC_GW_APPROVAL_0044.13 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.14
The system SHALL implement GW_APPROVAL_0044.14.

#### Scenario: SVC_GW_APPROVAL_0044.14
- **WHEN** SVC_GW_APPROVAL_0044.14 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0044.15
The system SHALL implement GW_APPROVAL_0044.15.

#### Scenario: SVC_GW_APPROVAL_0044.15
- **WHEN** SVC_GW_APPROVAL_0044.15 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0048
The system SHALL implement GW_APPROVAL_0048.

#### Scenario: SVC_GW_APPROVAL_0048
- **WHEN** SVC_GW_APPROVAL_0048 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0049
The system SHALL implement GW_APPROVAL_0049.

#### Scenario: SVC_GW_APPROVAL_0049
- **WHEN** SVC_GW_APPROVAL_0049 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0050
The system SHALL implement GW_APPROVAL_0050.

#### Scenario: SVC_GW_APPROVAL_0050
- **WHEN** SVC_GW_APPROVAL_0050 is run
- **THEN** it passes
