# Evidence

Commit `2182cdf`.

| Command | Result |
| --- | --- |
| `mvn -B clean verify` | BUILD SUCCESS; 1533 tests, 0 failures, 0 errors, 9 skipped |
| `reqstool status local -p docs/reqstool` | 403/448; the 45 gaps are e2e-only (e2e not run here) |
| `openspec validate --all --strict` | 31 passed, 0 failed |
| `mkdocs build --strict` | passed |

Not run: `pnpm e2e`, `pnpm test:stories`, `pnpm test:visual`, `helm lint`.
Most tests added here were written with their fix and were not seen to fail first.
