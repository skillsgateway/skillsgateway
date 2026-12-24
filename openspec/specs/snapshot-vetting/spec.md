# snapshot-vetting Specification

## Purpose
The pluggable vetting chain: ordered vetters run at ingestion against the quarantined, SHA-pinned snapshot, fail-closed aggregation of their verdicts, the built-in secret and prompt-injection scanners, the approval gate that refuses a snapshot whose effective outcome is blocked until an active waiver covers every blocking finding, the portal surface that puts the evidence in front of the reviewer, and the ledger record of every run and verdict.

## Requirements

### Requirement: GW_VETTING_0001
The system SHALL implement GW_VETTING_0001.

#### Scenario: SVC_GW_VETTING_0001
- **WHEN** SVC_GW_VETTING_0001 is run
- **THEN** it passes

### Requirement: GW_VETTING_0002
The system SHALL implement GW_VETTING_0002.

#### Scenario: SVC_GW_VETTING_0002
- **WHEN** SVC_GW_VETTING_0002 is run
- **THEN** it passes

### Requirement: GW_VETTING_0003
The system SHALL implement GW_VETTING_0003.

#### Scenario: SVC_GW_VETTING_0003
- **WHEN** SVC_GW_VETTING_0003 is run
- **THEN** it passes

### Requirement: GW_VETTING_0004
The system SHALL implement GW_VETTING_0004.

#### Scenario: SVC_GW_VETTING_0004
- **WHEN** SVC_GW_VETTING_0004 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0003
The system SHALL implement GW_APPROVAL_0003.

#### Scenario: SVC_GW_APPROVAL_0003
- **WHEN** SVC_GW_APPROVAL_0003 is run
- **THEN** it passes

### Requirement: GW_VETTING_0005
The system SHALL implement GW_VETTING_0005.

#### Scenario: SVC_GW_VETTING_0005
- **WHEN** SVC_GW_VETTING_0005 is run
- **THEN** it passes

### Requirement: GW_VETTING_0006
The system SHALL implement GW_VETTING_0006.

#### Scenario: SVC_GW_VETTING_0006
- **WHEN** SVC_GW_VETTING_0006 is run
- **THEN** it passes

### Requirement: GW_VETTING_0030
The system SHALL implement GW_VETTING_0030.

#### Scenario: SVC_GW_VETTING_0030
- **WHEN** SVC_GW_VETTING_0030 is run
- **THEN** it passes

### Requirement: GW_INGEST_0028
The system SHALL implement GW_INGEST_0028.

#### Scenario: SVC_GW_INGEST_0028
- **WHEN** SVC_GW_INGEST_0028 is run
- **THEN** it passes

### Requirement: GW_VETTING_0029.1
The system SHALL implement GW_VETTING_0029.1.

#### Scenario: SVC_GW_VETTING_0029.1
- **WHEN** SVC_GW_VETTING_0029.1 is run
- **THEN** it passes

### Requirement: GW_VETTING_0029.2
The system SHALL implement GW_VETTING_0029.2.

#### Scenario: SVC_GW_VETTING_0029.2
- **WHEN** SVC_GW_VETTING_0029.2 is run
- **THEN** it passes

### Requirement: GW_VETTING_0029.3
The system SHALL implement GW_VETTING_0029.3.

#### Scenario: SVC_GW_VETTING_0029.3
- **WHEN** SVC_GW_VETTING_0029.3 is run
- **THEN** it passes

### Requirement: GW_VETTING_0029.4
The system SHALL implement GW_VETTING_0029.4.

#### Scenario: SVC_GW_VETTING_0029.4
- **WHEN** SVC_GW_VETTING_0029.4 is run
- **THEN** it passes

### Requirement: GW_VETTING_0029
The system SHALL implement GW_VETTING_0029.

#### Scenario: SVC_GW_VETTING_0029
- **WHEN** SVC_GW_VETTING_0029 is run
- **THEN** it passes

### Requirement: GW_VETTING_0022
The system SHALL implement GW_VETTING_0022.

#### Scenario: SVC_GW_VETTING_0022
- **WHEN** SVC_GW_VETTING_0022 is run
- **THEN** it passes

### Requirement: GW_VETTING_0023
The system SHALL implement GW_VETTING_0023.

#### Scenario: SVC_GW_VETTING_0023
- **WHEN** SVC_GW_VETTING_0023 is run
- **THEN** it passes

### Requirement: GW_VETTING_0024
The system SHALL implement GW_VETTING_0024.

#### Scenario: SVC_GW_VETTING_0024
- **WHEN** SVC_GW_VETTING_0024 is run
- **THEN** it passes

### Requirement: GW_VETTING_0025
The system SHALL implement GW_VETTING_0025.

#### Scenario: SVC_GW_VETTING_0025
- **WHEN** SVC_GW_VETTING_0025 is run
- **THEN** it passes

#### Scenario: SVC_GW_VETTING_0062
- **WHEN** SVC_GW_VETTING_0062 is run
- **THEN** it passes

### Requirement: GW_VETTING_0026
The system SHALL implement GW_VETTING_0026.

#### Scenario: SVC_GW_VETTING_0026
- **WHEN** SVC_GW_VETTING_0026 is run
- **THEN** it passes

### Requirement: GW_VETTING_0027
The system SHALL implement GW_VETTING_0027.

#### Scenario: SVC_GW_VETTING_0027
- **WHEN** SVC_GW_VETTING_0027 is run
- **THEN** it passes

### Requirement: GW_VETTING_0029.5
The system SHALL implement GW_VETTING_0029.5.

#### Scenario: SVC_GW_VETTING_0029.5
- **WHEN** SVC_GW_VETTING_0029.5 is run
- **THEN** it passes

### Requirement: GW_VETTING_0031
The system SHALL implement GW_VETTING_0031.

#### Scenario: SVC_GW_VETTING_0031
- **WHEN** SVC_GW_VETTING_0031 is run
- **THEN** it passes

### Requirement: GW_VETTING_0032
The system SHALL implement GW_VETTING_0032.

#### Scenario: SVC_GW_VETTING_0032
- **WHEN** SVC_GW_VETTING_0032 is run
- **THEN** it passes

### Requirement: GW_VETTING_0032.1
The system SHALL implement GW_VETTING_0032.1.

#### Scenario: SVC_GW_VETTING_0032.1
- **WHEN** SVC_GW_VETTING_0032.1 is run
- **THEN** it passes

### Requirement: GW_VETTING_0032.2
The system SHALL implement GW_VETTING_0032.2.

#### Scenario: SVC_GW_VETTING_0032.2
- **WHEN** SVC_GW_VETTING_0032.2 is run
- **THEN** it passes

### Requirement: GW_VETTING_0032.3
The system SHALL implement GW_VETTING_0032.3.

#### Scenario: SVC_GW_VETTING_0032.3
- **WHEN** SVC_GW_VETTING_0032.3 is run
- **THEN** it passes

### Requirement: GW_VETTING_0032.4
The system SHALL implement GW_VETTING_0032.4.

#### Scenario: SVC_GW_VETTING_0032.4
- **WHEN** SVC_GW_VETTING_0032.4 is run
- **THEN** it passes

### Requirement: GW_VETTING_0033
The system SHALL implement GW_VETTING_0033.

#### Scenario: SVC_GW_VETTING_0033
- **WHEN** SVC_GW_VETTING_0033 is run
- **THEN** it passes

### Requirement: GW_VETTING_0033.1
The system SHALL implement GW_VETTING_0033.1.

#### Scenario: SVC_GW_VETTING_0033.1
- **WHEN** SVC_GW_VETTING_0033.1 is run
- **THEN** it passes

### Requirement: GW_VETTING_0033.2
The system SHALL implement GW_VETTING_0033.2.

#### Scenario: SVC_GW_VETTING_0033.2
- **WHEN** SVC_GW_VETTING_0033.2 is run
- **THEN** it passes

### Requirement: GW_VETTING_0034
The system SHALL implement GW_VETTING_0034.

#### Scenario: SVC_GW_VETTING_0034
- **WHEN** SVC_GW_VETTING_0034 is run
- **THEN** it passes

### Requirement: GW_VETTING_0035
The system SHALL implement GW_VETTING_0035.

#### Scenario: SVC_GW_VETTING_0035
- **WHEN** SVC_GW_VETTING_0035 is run
- **THEN** it passes

### Requirement: GW_VETTING_0036
The system SHALL implement GW_VETTING_0036.

#### Scenario: SVC_GW_VETTING_0036
- **WHEN** SVC_GW_VETTING_0036 is run
- **THEN** it passes

### Requirement: GW_VETTING_0037
The system SHALL implement GW_VETTING_0037.

#### Scenario: SVC_GW_VETTING_0037
- **WHEN** SVC_GW_VETTING_0037 is run
- **THEN** it passes

### Requirement: GW_VETTING_0038
The system SHALL implement GW_VETTING_0038.

#### Scenario: SVC_GW_VETTING_0038
- **WHEN** SVC_GW_VETTING_0038 is run
- **THEN** it passes

### Requirement: GW_VETTING_0039
The system SHALL implement GW_VETTING_0039.

#### Scenario: SVC_GW_VETTING_0039
- **WHEN** SVC_GW_VETTING_0039 is run
- **THEN** it passes

### Requirement: GW_VETTING_0040
The system SHALL implement GW_VETTING_0040.

#### Scenario: SVC_GW_VETTING_0040
- **WHEN** SVC_GW_VETTING_0040 is run
- **THEN** it passes

### Requirement: GW_VETTING_0041
The system SHALL implement GW_VETTING_0041.

#### Scenario: SVC_GW_VETTING_0041
- **WHEN** SVC_GW_VETTING_0041 is run
- **THEN** it passes

### Requirement: GW_VETTING_0043
The system SHALL implement GW_VETTING_0043.

#### Scenario: SVC_GW_VETTING_0043
- **WHEN** SVC_GW_VETTING_0043 is run
- **THEN** it passes

#### Scenario: SVC_GW_VETTING_0063
- **WHEN** SVC_GW_VETTING_0063 is run
- **THEN** it passes

### Requirement: GW_APPROVAL_0022
The system SHALL implement GW_APPROVAL_0022.

#### Scenario: SVC_GW_APPROVAL_0022
- **WHEN** SVC_GW_APPROVAL_0022 is run
- **THEN** it passes

### Requirement: GW_VETTING_0047
The system SHALL implement GW_VETTING_0047.

#### Scenario: SVC_GW_VETTING_0047
- **WHEN** SVC_GW_VETTING_0047 is run
- **THEN** it passes

#### Scenario: SVC_GW_VETTING_0080
- **WHEN** SVC_GW_VETTING_0080 is run
- **THEN** it passes

#### Scenario: SVC_GW_VETTING_0082
- **WHEN** SVC_GW_VETTING_0082 is run
- **THEN** it passes

### Requirement: GW_VETTING_0048
The system SHALL implement GW_VETTING_0048.

#### Scenario: SVC_GW_VETTING_0048
- **WHEN** SVC_GW_VETTING_0048 is run
- **THEN** it passes

### Requirement: GW_VETTING_0049
The system SHALL implement GW_VETTING_0049.

#### Scenario: SVC_GW_VETTING_0049
- **WHEN** SVC_GW_VETTING_0049 is run
- **THEN** it passes

### Requirement: GW_VETTING_0050
The system SHALL implement GW_VETTING_0050.

#### Scenario: SVC_GW_VETTING_0050
- **WHEN** SVC_GW_VETTING_0050 is run
- **THEN** it passes

### Requirement: GW_VETTING_0051
The system SHALL implement GW_VETTING_0051.

#### Scenario: SVC_GW_VETTING_0051
- **WHEN** SVC_GW_VETTING_0051 is run
- **THEN** it passes

### Requirement: GW_VETTING_0052
The system SHALL implement GW_VETTING_0052.

#### Scenario: SVC_GW_VETTING_0052
- **WHEN** SVC_GW_VETTING_0052 is run
- **THEN** it passes

### Requirement: GW_VETTING_0053
The system SHALL implement GW_VETTING_0053.

#### Scenario: SVC_GW_VETTING_0053
- **WHEN** SVC_GW_VETTING_0053 is run
- **THEN** it passes

### Requirement: GW_VETTING_0054
The system SHALL implement GW_VETTING_0054.

#### Scenario: SVC_GW_VETTING_0054
- **WHEN** SVC_GW_VETTING_0054 is run
- **THEN** it passes

### Requirement: GW_VETTING_0055
The system SHALL implement GW_VETTING_0055.

#### Scenario: SVC_GW_VETTING_0055
- **WHEN** SVC_GW_VETTING_0055 is run
- **THEN** it passes

### Requirement: GW_VETTING_0056
The system SHALL implement GW_VETTING_0056.

#### Scenario: SVC_GW_VETTING_0056
- **WHEN** SVC_GW_VETTING_0056 is run
- **THEN** it passes

### Requirement: GW_VETTING_0057
The system SHALL implement GW_VETTING_0057.

#### Scenario: SVC_GW_VETTING_0057
- **WHEN** SVC_GW_VETTING_0057 is run
- **THEN** it passes

### Requirement: GW_VETTING_0058
The system SHALL implement GW_VETTING_0058.

#### Scenario: SVC_GW_VETTING_0058
- **WHEN** SVC_GW_VETTING_0058 is run
- **THEN** it passes

### Requirement: GW_VETTING_0059
The system SHALL implement GW_VETTING_0059.

#### Scenario: SVC_GW_VETTING_0059
- **WHEN** SVC_GW_VETTING_0059 is run
- **THEN** it passes

### Requirement: GW_VETTING_0060
The system SHALL implement GW_VETTING_0060.

#### Scenario: SVC_GW_VETTING_0060
- **WHEN** SVC_GW_VETTING_0060 is run
- **THEN** it passes

### Requirement: GW_VETTING_0062
The system SHALL implement GW_VETTING_0062.

#### Scenario: SVC_GW_VETTING_0064
- **WHEN** SVC_GW_VETTING_0064 is run
- **THEN** it passes

### Requirement: GW_VETTING_0063
The system SHALL implement GW_VETTING_0063.

#### Scenario: SVC_GW_VETTING_0065
- **WHEN** SVC_GW_VETTING_0065 is run
- **THEN** it passes

### Requirement: GW_VETTING_0064
The system SHALL implement GW_VETTING_0064.

#### Scenario: SVC_GW_VETTING_0066
- **WHEN** SVC_GW_VETTING_0066 is run
- **THEN** it passes

### Requirement: GW_VETTING_0065
The system SHALL implement GW_VETTING_0065.

#### Scenario: SVC_GW_VETTING_0067
- **WHEN** SVC_GW_VETTING_0067 is run
- **THEN** it passes

#### Scenario: SVC_GW_VETTING_0068
- **WHEN** SVC_GW_VETTING_0068 is run
- **THEN** it passes

### Requirement: GW_VETTING_0066
The system SHALL implement GW_VETTING_0066.

#### Scenario: SVC_GW_VETTING_0069
- **WHEN** SVC_GW_VETTING_0069 is run
- **THEN** it passes

### Requirement: GW_VETTING_0067
The system SHALL implement GW_VETTING_0067.

#### Scenario: SVC_GW_VETTING_0070
- **WHEN** SVC_GW_VETTING_0070 is run
- **THEN** it passes

### Requirement: GW_VETTING_0068
The system SHALL implement GW_VETTING_0068.

#### Scenario: SVC_GW_VETTING_0071
- **WHEN** SVC_GW_VETTING_0071 is run
- **THEN** it passes

### Requirement: GW_VETTING_0069
The system SHALL implement GW_VETTING_0069.

#### Scenario: SVC_GW_VETTING_0072
- **WHEN** SVC_GW_VETTING_0072 is run
- **THEN** it passes

#### Scenario: SVC_GW_VETTING_0073
- **WHEN** SVC_GW_VETTING_0073 is run
- **THEN** it passes

### Requirement: GW_VETTING_0070
The system SHALL implement GW_VETTING_0070.

#### Scenario: SVC_GW_VETTING_0074
- **WHEN** SVC_GW_VETTING_0074 is run
- **THEN** it passes

#### Scenario: SVC_GW_VETTING_0075
- **WHEN** SVC_GW_VETTING_0075 is run
- **THEN** it passes

### Requirement: GW_VETTING_0071
The system SHALL implement GW_VETTING_0071.

#### Scenario: SVC_GW_VETTING_0076
- **WHEN** SVC_GW_VETTING_0076 is run
- **THEN** it passes

#### Scenario: SVC_GW_VETTING_0077
- **WHEN** SVC_GW_VETTING_0077 is run
- **THEN** it passes

### Requirement: GW_VETTING_0073
The system SHALL implement GW_VETTING_0073.

#### Scenario: SVC_GW_VETTING_0081
- **WHEN** SVC_GW_VETTING_0081 is run
- **THEN** it passes

### Requirement: GW_VETTING_0083
The system SHALL implement GW_VETTING_0083.

#### Scenario: SVC_GW_VETTING_0083
- **WHEN** SVC_GW_VETTING_0083 is run
- **THEN** it passes

### Requirement: GW_VETTING_0084
The system SHALL implement GW_VETTING_0084.

#### Scenario: SVC_GW_VETTING_0084
- **WHEN** SVC_GW_VETTING_0084 is run
- **THEN** it passes

### Requirement: GW_VETTING_0085
The system SHALL implement GW_VETTING_0085.

#### Scenario: SVC_GW_VETTING_0085
- **WHEN** SVC_GW_VETTING_0085 is run
- **THEN** it passes
