# Evidence

Code at f86cd43 (both session and surface changes committed), run in a cloud container on 2026-12-23.

| Gate | Result |
|---|---|
| New tests before the fix | failed: 2 of 2 in BrowserSessionRevocationTests |
| `mvn clean verify` | BUILD SUCCESS; Tests run: 1511, Failures: 0, Errors: 0, Skipped: 9 |
| `reqstool status local -p docs/reqstool` | 394/439 complete, FAIL: 45 lack tests here because e2e did not run; the requirements of this change are complete |
| `openspec validate --all --strict` | 32 passed, 0 failed |
| `mkdocs build --strict` | passed |

Not run: `pnpm e2e` (mock IdP image host is blocked), `pnpm test:stories`, `pnpm test:visual` (no portal source changed beyond generated API types). CI must run them.
