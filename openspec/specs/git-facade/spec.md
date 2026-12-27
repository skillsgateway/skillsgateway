# git-facade Specification

## Purpose

Serving approved snapshots as read-only git repositories over smart-HTTP for
unmodified git clients, exposing only approved content and audit-logging
every fetch.

## Requirements

### Requirement: GW_FACADE_0001
The system SHALL implement GW_FACADE_0001.

#### Scenario: SVC_GW_FACADE_0001
- **WHEN** SVC_GW_FACADE_0001 is run
- **THEN** it passes

### Requirement: GW_FACADE_0002
The system SHALL implement GW_FACADE_0002.

#### Scenario: SVC_GW_FACADE_0002
- **WHEN** SVC_GW_FACADE_0002 is run
- **THEN** it passes

#### Scenario: SVC_GW_FACADE_0036
- **WHEN** SVC_GW_FACADE_0036 is run
- **THEN** it passes

### Requirement: GW_AUDIT_0001
The system SHALL implement GW_AUDIT_0001.

#### Scenario: SVC_GW_AUDIT_0001
- **WHEN** SVC_GW_AUDIT_0001 is run
- **THEN** it passes

### Requirement: GW_FACADE_0016
The system SHALL implement GW_FACADE_0016.

#### Scenario: SVC_GW_FACADE_0016
- **WHEN** SVC_GW_FACADE_0016 is run
- **THEN** it passes

### Requirement: GW_FACADE_0018
The system SHALL implement GW_FACADE_0018.

#### Scenario: SVC_GW_FACADE_0018
- **WHEN** SVC_GW_FACADE_0018 is run
- **THEN** it passes

### Requirement: GW_FACADE_0031
The system SHALL implement GW_FACADE_0031.

#### Scenario: SVC_GW_FACADE_0031
- **WHEN** SVC_GW_FACADE_0031 is run
- **THEN** it passes

### Requirement: GW_FACADE_0032
The system SHALL implement GW_FACADE_0032.

#### Scenario: SVC_GW_FACADE_0032
- **WHEN** SVC_GW_FACADE_0032 is run
- **THEN** it passes

### Requirement: GW_FACADE_0033
The system SHALL implement GW_FACADE_0033.

#### Scenario: SVC_GW_FACADE_0033
- **WHEN** SVC_GW_FACADE_0033 is run
- **THEN** it passes

### Requirement: GW_FACADE_0034
The system SHALL implement GW_FACADE_0034.

#### Scenario: SVC_GW_FACADE_0034
- **WHEN** SVC_GW_FACADE_0034 is run
- **THEN** it passes

### Requirement: GW_FACADE_0043
The system SHALL implement GW_FACADE_0043.

#### Scenario: SVC_GW_FACADE_0050
- **WHEN** SVC_GW_FACADE_0050 is run
- **THEN** it passes

#### Scenario: SVC_GW_FACADE_0051
- **WHEN** SVC_GW_FACADE_0051 is run
- **THEN** it passes

### Requirement: GW_FACADE_0044
The system SHALL implement GW_FACADE_0044.

#### Scenario: SVC_GW_FACADE_0052
- **WHEN** SVC_GW_FACADE_0052 is run
- **THEN** it passes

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
