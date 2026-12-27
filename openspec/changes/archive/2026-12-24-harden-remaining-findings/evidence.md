# Evidence

Commit: cf9c656

- `mvn -B clean verify`: BUILD SUCCESS, 1540 tests, 0 failures, 0 errors, 9 skipped. The verification case id
  was corrected afterwards and `MarketplaceReachTests` re-run, which passed.
- `reqstool status local -p docs/reqstool`: 410/455 complete; the 45 gaps are the e2e-only cases.
- `openspec validate --all --strict`: passed. `mkdocs build --strict`: built.
- Not run: `pnpm e2e`, `pnpm test:stories`, `pnpm test:visual`, `helm lint`, the changed workflows.
- Most fixes in this pass have no regression test of their own yet.
