# Evidence

Commit cb7d3fb. `mvn -B clean verify`: 1537 tests, 0 failures, 9 skipped, BUILD SUCCESS.
`reqstool status local`: 407/452, the 45 gaps need the e2e suite, which was not run.
`mkdocs build --strict` and `openspec validate --all --strict` passed.
Most fixes in this change have no dedicated test.
