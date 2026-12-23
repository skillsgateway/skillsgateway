# Evidence

Code at 6c1d879, run in a cloud container on 2026-12-23.

| Gate | Result |
|---|---|
| New tests before the fix | failed: 6 of 6 in IngestionLimitTests (the tree-read test in TreeBoundTests was not run before the fix) |
| `mvn clean verify` | Tests run: 1518, Failures: 2 (InventoryBoundTests, PluginRootBoundTests); both fixed |
| After the fix | those two classes, IngestionLimitTests and the component, skill and surface tests re-run: passed. |
| Second `mvn clean verify` | BUILD SUCCESS; Tests run: 1518, Failures: 0, Errors: 0, Skipped: 9 |
| `reqstool status local` | 397/442; FAIL only for 45 e2e-only gaps; GW_INGEST_0078 to 0080 complete |
| `openspec validate --all --strict` | 31 passed, 0 failed |
| `mkdocs build --strict` | passed |

Not run: `pnpm e2e`, `pnpm test:stories`, `pnpm test:visual` (no portal source changed). CI must run the whole suite.
