---
name: code-conventions
description: Skills Gateway build commands, quality gates, Java and TypeScript conventions, and reqstool traceability annotations. Load before writing or reviewing any code in this repo.
---

# Code conventions

## Build & gates

```bash
./mvnw clean verify                     # everything: Java tests (Arconia/Testcontainers PostgreSQL),
                                        # Spotless, Checkstyle, CycloneDX SBOM, UI gates, packaged jar
(cd src/main/frontend && pnpm test:stories)  # Storybook story tests in real chromium (axe-as-error)
(cd src/main/frontend && pnpm test:visual)   # every story at phone/desktop, light/dark vs baselines (needs Docker or Podman)
(cd src/main/frontend && pnpm e2e)    # Playwright vs the real jar + mock OIDC IdP (compose.e2e.yaml)
reqstool status local -p docs/reqstool  # must end "N/N complete · PASS" (run after the two above)
openspec validate --all --strict
```

- Always `clean` before trusting the reqstool gate: the annotation processor
  writes per-source-set files that incremental compilation truncates.
- The UI is built INSIDE `./mvnw verify` (frontend-maven-plugin, pinned
  node/pnpm); `cd src/main/frontend && pnpm …` is only for UI development loops and e2e.
- `./mvnw -q spotless:apply` before committing Java.

## Java

- Java 25, Spring Boot 4. Constructor injection, no Lombok, records for DTOs.
- Persistence via `JdbcClient` + Flyway (no JPA). **A schema change is a new
  migration** (`V<n>__<what>.sql`, after the latest), never an edit to an applied
  one: gateways hold live data, and editing `V1` changes its checksum so Flyway
  refuses to start on every existing database. The migration must apply to rows
  the previous schema allowed; if it tightens a constraint or moves data, state
  what happens to violating rows and test against them. Parallel PRs that add a
  migration collide on the number, and the second to merge renumbers.
- Enumerated values are native PostgreSQL enum types, never `TEXT ... CHECK (col
  IN (...))`: `CREATE TYPE <singular table>_<column> AS ENUM (...)` (the column
  name alone collides — three tables carry a `state`). Write through an explicit
  cast (`:state::snapshot_state`); reads are unchanged, the driver returns a
  `String`. The trade is deliberate and permanent-ish: a new value cannot be
  *used* in the transaction that adds it (adding one and backfilling rows with it
  takes two migrations), and no value can ever be dropped — `ALTER TYPE ... DROP
  VALUE` is "not implemented", so removing one means a replacement type and a
  rewrite of every dependent column.
- A multi-valued column is `TEXT[]`, never a delimited string parsed in Java.
  The array keeps the elements visible to the database, so membership is an
  indexable `'acme' = ANY(scopes)` and cardinality is a `CHECK` rather than a
  comment; a delimiter also silently depends on no value ever containing it.
- JGit for all git operations — never subprocess git in production code.
  Tests may run the git binary only via `AbstractGatewayTest.git(...)`
  (isolated from host config).
- Container-backed tests use **Arconia Dev Services** where one exists — one
  container serves both `bootRun` and the tests. This project uses `postgresql`
  (automatic) and `lgtm` (opt-in via the `observability` profile). Check the
  arconia BOM for what else is published before assuming a gap; `floci` (an AWS
  emulator) is there and is not obvious from a Maven Central name search. A raw Testcontainers container is a fallback
  for dependencies Arconia does not cover; justify it in the change's design and
  consider proposing the dev service upstream. See AGENTS.md, "Process".
- Formatting is Spotless (palantir-java-format) + Checkstyle — non-negotiable
  gates, auto-fix with `spotless:apply`.
- REST errors: `ResponseStatusException` / `ProblemDetail`. New endpoints get
  `@Tag`, `@Operation`, `@ApiResponse`, and `@Schema` on their DTOs (the
  Scalar reference at `/docs` renders them).

## TypeScript / UI (`src/main/frontend/`)

- Strict TS, oxlint, vitest (jsdom `unit` project), Storybook story tests
  with axe-as-error (browser `storybook` project, `pnpm test:stories`),
  visual regression of every story (browser `visual` project, `pnpm test:visual`,
  browser in the pinned Playwright container via Testcontainers; baselines in
  `visual/baselines/`),
  Playwright e2e. `pnpm verify` runs the jsdom UI gate; the story and e2e
  suites run outside `mvnw verify` — as their own commands locally and their
  own CI jobs (#103).
- API types are GENERATED: `src/main/frontend/openapi.json` → `src/api/types.gen.ts`
  (`pnpm gen:api-types` — it pins TypeScript 5.9.3 via `dlx`, because
  `openapi-typescript` cannot run against the workspace's TypeScript 7).
  Regenerate after backend API changes (snapshot comes from
  `OpenApiDocsTests` → `target/openapi.json`). Never hand-edit.
  `OpenApiContractTests` fails the build when the committed `openapi.json` is not
  the document the gateway serves, so regenerate it in the same change — it is
  the baseline the breaking-change gate diffs against, not just an input to
  codegen. `info.version` is a placeholder there by design (the served document
  carries the real one).
- MSW handlers are typed from the generated types; mocks never appear in the
  acceptance path (Playwright runs against the real gateway).

## Traceability (reqstool)

- SSOT: `docs/reqstool/requirements.yml` + `software_verification_cases.yml`
  (`GW_*`, `SVC_GW_*`). Follow the reqstool plugin skills' conventions.
- Java: `@Requirements({"GW_XXXX"})` on the implementing method,
  `@SVCs({"SVC_GW_XXXX"})` on the verifying test.
- TypeScript: JSDoc `@Requirements GW_XXXX` on components, `@SVCs SVC_GW_XXXX`
  above Playwright `test(...)` calls — test titles must be snake_case
  identifiers (junit-name matching).
- Never weaken or delete an existing SVC test to make a change pass.

## Git

- Conventional Commits, DCO sign-off (`git commit -s`), branches
  `<type>/<kebab-description>`, PR title = conventional commit (squash merge).
- AI-assisted commits: `Assisted-by: <agent>:<model>` trailer, never
  `Co-Authored-By:` for a tool (CONTRIBUTING.md, "Commits made with AI tools").
