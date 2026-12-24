# Evidence

Base commit 925f86d0 plus this change, final run after the last code edit.

| Command | Result |
| --- | --- |
| `mvn -B clean verify` | Tests run: 1577, Failures: 0, Errors: 0, Skipped: 9, BUILD SUCCESS |
| `openspec validate --all --strict` | 30 passed, 0 failed |
| `mkdocs build --strict` | built |
| `reqstool status local -p docs/reqstool` | 412/457 complete; the 45 gaps are the e2e-only ones |

- A facade test ran against the code without the change and failed: the clone held the
  never-approved commit.
- Not run: `pnpm e2e` (no host available), stories and visual (no portal change).
- Existing tests changed because served commit IDs now differ from upstream ones: facade, ledger,
  mirror, revocation, sync and storage tests compare the approved commit behind what is served.
