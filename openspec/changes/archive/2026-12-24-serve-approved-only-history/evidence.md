# Evidence

Base commit 925f86d0 plus this change, final run after the last code edit.

| Command | Result |
| --- | --- |
| `mvn -B clean verify` | Tests run: 1577, Failures: 0, Errors: 0, Skipped: 9, BUILD SUCCESS |
| `openspec validate --all --strict` | 30 passed, 0 failed |
| `mkdocs build --strict` | built |
| `reqstool status local -p docs/reqstool` | 457/457 complete, PASS (with the e2e results) |

- A facade test ran against the code without the change and failed: the clone held the
  never-approved commit.
- `pnpm e2e` (2026-12-25, same code): 35 passed, with the mock IdP run from its Maven jar.
- Not run: stories and visual (no portal change).
- Existing tests changed because served commit IDs now differ from upstream ones: facade, ledger,
  mirror, revocation, sync and storage tests compare the approved commit behind what is served.
