# Evidence

Commit `0eb5e47e`, 2026-12-24, cloud container.

- `mvn -B clean verify`: Tests run: 1567, Failures: 0, Errors: 0, Skipped: 9. BUILD SUCCESS.
- `pnpm test:stories`: 170 passed. `pnpm test:visual`: 170 passed (marketplace MCP baselines updated).
- `openspec validate --all --strict`: 31 passed. `mkdocs build --strict`: built.
- `reqstool status local -p docs/reqstool`: 410/455 complete; the 45 open are e2e-only.
- Not run: `pnpm e2e` (no host for it).
