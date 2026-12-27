# Evidence

Commit `12e43ca`.

| Command | Result |
| --- | --- |
| `mvn -B clean verify` | BUILD SUCCESS; 1534 tests, 0 failures, 0 errors, 9 skipped |
| `reqstool status local -p docs/reqstool` | 404/449; the 45 gaps are e2e-only (e2e not run here) |
| `mkdocs build --strict` | passed |
| `openspec validate --all --strict` | passed (run before archiving) |

Not run: `pnpm e2e`, `pnpm test:stories`, `pnpm test:visual`. The workflow edits
have not run in CI. Most fixes here have no dedicated new test.
