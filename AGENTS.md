# Skills Gateway — agent instructions

Enterprise gateway for git-distributed AI agent skill marketplaces: quarantined
ingestion of upstream git repos into SHA-pinned snapshots, held-until-approved
vetting, a read-only git smart-HTTP facade serving only approved content, and an
append-only audit ledger. Java 25 / Spring Boot 4 backend, React/Vite portal in
`src/main/frontend/`, PostgreSQL, JGit (never subprocess git).

## Skills

Skills are in the [Agent Skills](https://agentskills.io) format, one
`SKILL.md` per directory under `.claude/skills/`, where Claude Code discovers
them. Another agent uses one by reading its `SKILL.md`; every path a skill
gives is relative to the repository root.

Load these before working in their areas:

- `.claude/skills/architecture` — system model, threat model, where decisions live (ADRs)
- `.claude/skills/code-conventions` — build, gates, Java/TS conventions, traceability annotations
- `.claude/skills/design-conventions` — portal design system and UI verification rules
- `.claude/skills/documentation` — MkDocs site structure, Markdown/Mermaid conventions, docs-in-same-PR rule
- `.claude/skills/docs-diagrams` — headline docs diagrams: Mermaid SSOT in `docs/diagrams/`, generated diagram-design SVG pairs, the Skills Gateway skin
- `.claude/skills/ui-screenshots` — before/after screenshots of portal changes
  (Storybook stories or the e2e harness) for the PR body; `.claude/skills/github-upload`
  uploads them
- `.claude/skills/old-coder` — evidence-first discipline for high-assurance work:
  changes touching trust boundaries (facade auth, `ApprovalService`, registration
  allowlist) or anything with data-loss/concurrency stakes. OpenSpec stays the
  approved spec of *what* to build; old-coder governs *how* the implementation
  earns trust (prove tests fail, gauntlet, evidence report).

## The gates (all must pass before any PR)

```bash
./mvnw clean verify                     # Java + UI gates + packaged jar (needs Docker)
(cd src/main/frontend && pnpm test:stories)  # Storybook story tests in real chromium
(cd src/main/frontend && pnpm test:visual)   # every story at phone/desktop, light/dark vs baselines (needs Docker or Podman)
(cd src/main/frontend && pnpm e2e)    # real-browser e2e vs mock OIDC IdP (needs Docker)
reqstool status local -p docs/reqstool  # requirements traceability — must end "PASS"
openspec validate --all --strict
mkdocs build --strict                   # docs site — pip install -r docs/requirements.txt
```

Use `clean` for the reqstool gate: incremental compilation truncates the
generated annotation files.

## The stop rule (the gate that can say no)

The gates above ask "is this well specified?". This one asks "should this exist?".

- Before proposing new scope, look for an existing surface that can be narrowed
  or removed instead. **Park it** and **archive it as a decision not to build**
  are first-class outcomes, level with proposing it.
- Do not queue OpenSpec changes that will not be started soon. An unstarted
  proposal is accumulated scope, not progress.
- A change that adds a backend package, an estate object type, a grantable role,
  a scheduled sweep, or configuration leaves must say in its proposal why
  `docs/manual/capability-map.md` cannot absorb it.
- The mechanical halves are `ConfigSurfaceBudgetTests` (settable configuration
  leaves) and `ContextBudgetTests` (Spring test contexts). Both are ratchets, not
  targets: lowering one is free, raising one is the act the proposal must argue.

## Process

- Every behavior change starts as an OpenSpec change (`/opsx:propose`). A PR
  isn't done until its change is archived into `openspec/specs/`
  (`/opsx:archive`) as the final commit of the PR, after implementation and
  gates.
- **"Implement" means the skill flow, not the CLI by hand:** `/opsx:propose`
  (proposal, design, delta specs, tasks, reqstool ids allocated), then
  `/opsx:apply` (work the tasks; this is where the reqstool integration runs),
  then the gates, `evidence.md`, and `/opsx:archive`. Subagents invoke the
  same skills (`openspec-propose`, `openspec-apply-change`,
  `openspec-archive-change`) through the Skill tool; copying the shape of an
  archived change with the `openspec` CLI is not the process. Docs-only and
  test-only changes need no OpenSpec change.
- Requirements live in `docs/reqstool/` (SSOT, `GW_*` / `SVC_GW_*`). Never state
  requirement text anywhere else; code carries `@Requirements`/`@SVCs`
  annotations (Java) or JSDoc tags (TypeScript).
- **Always name a requirement alongside its id** in prose — commit messages, PR
  bodies, issue comments, designs, chat — as `GW_VETTING_0012 — Continuous re-vetting of
  approved snapshots`, never a bare `GW_VETTING_0012`. A reader should not have to open
  `requirements.yml` to know what is being discussed. The *title* is the context;
  the requirement's full wording still lives only in `docs/reqstool/`, so quote
  the title and nothing more. This applies to prose only — `@Requirements` /
  `@SVCs` annotations and reqstool YAML take bare ids, as their schemas require.
- Never weaken or delete an existing SVC test to make a change pass.
- **A schema change is a new Flyway migration.** Gateways run in production with
  live data, so a change adds `src/main/resources/db/migration/V<n>__<what>.sql`
  after the latest one and never edits an applied migration: editing `V1` changes
  its checksum and Flyway refuses to start on every existing database. The new
  migration must apply to a database holding the previous schema's rows. When it
  tightens a constraint or moves data, say what happens to rows that violate it,
  and test the migration against such rows. Dropping a constraint, as `V2` does,
  needs no repair. Parallel PRs that each add a migration collide on the number;
  the second to merge renumbers. (Until `V1`'s users existed this file said the
  opposite, "one migration while pre-1.0": that rule is withdrawn.)
- Container-backed tests use **Arconia Dev Services** whenever one exists for the
  dependency. This project uses two: `arconia-dev-services-postgresql` (automatic
  in dev/test) and `arconia-dev-services-lgtm` (opt-in, Spring profile
  `observability`). Do not hand-roll a raw Testcontainers container for
  something Arconia already provides — the dev service is what makes the same
  container serve `bootRun` and the test suite. Reach for raw Testcontainers only
  when no dev service exists, say so in the change's design, and consider
  proposing one upstream to [arconia](https://github.com/arconia-io/arconia)
  rather than leaving the gap for the next change to rediscover. Check the
  arconia BOM for what is available before concluding there is nothing — the
  published module list is longer than a Maven Central name search suggests
  (`arconia-dev-services-floci`, an AWS emulator, is in the BOM this project
  already imports).
- The API contract is additive within a major; a breaking change moves the path
  prefix **and** ships as a major, and CI refuses one that the PR title does not
  declare. See `docs/manual/reference/compatibility.md` — "The API contract".
- **Portal UI reuses shadcn/ui and the design tokens.** A missing component is
  added with `pnpm dlx shadcn@latest add <name>` into
  `src/main/frontend/src/components/ui/`, never
  hand-rolled or taken from a second library; colours, spacing and type sizes
  come from `src/main/frontend/src/index.css` (`pnpm lint:tokens`, part of `pnpm
  lint`); and a new component gets a story, which the axe and visual suites check
  at phone/desktop × light/dark. Those checks are the design gate, the same for a
  contributor's PR as for the owner's, and review enforces the reuse rule; no
  agent-only design tool stands in for either (ADR 0025).
- **A portal change carries before/after screenshots in its PR body.** A PR that
  changes `src/main/frontend/src/` is reviewed by looking at it, and the
  `pr-screenshots` check fails it until the body has an image, the PR changes
  visual baselines (`src/main/frontend/visual/baselines/`, whose image diffs
  GitHub shows under Files changed), or it carries the `no-screenshots` label
  (for a change with nothing visible). Uploads are
  permanent, so the owner sees each image before it is uploaded. Recipe:
  `.claude/skills/ui-screenshots`.
- Documentation lives in `docs/manual/` (MkDocs Material). Any change to
  behavior, the REST API, configuration, or the portal updates the affected
  pages **in the same PR**.
- Evidence, not adjectives: every OpenSpec change gets an
  `openspec/changes/<name>/evidence.md` — the commands and pasted result tails
  of one final fresh run of all gates after the last code edit, plus the commit
  SHA. The PR body carries an **Evidence** section summarizing it. The report
  archives with the change.
- Risk-scaled enforcement: changes touching trust boundaries (facade auth,
  `ApprovalService`, registration allowlist) require adversarial/negative tests
  and the `.claude/skills/old-coder` discipline, not just happy-path coverage.
- Declarative estate configuration (#65) and IdP group-to-role mapping (#66)
  are continuous obligations, not one-shot features: any change that adds
  API-managed runtime state (a new estate object type, a new grantable role)
  must extend `skills-gateway.estate.*` — and keep group-mapping compatibility
  — **in the same PR**, or state in its design why the object is deliberately
  API-only (as PATs are).
- Conventional Commits with DCO sign-off (`git commit -s`); branches
  `<type>/<kebab-description>`; PR titles are conventional commits (squash).
- AI-assisted commits disclose the agent with an `Assisted-by: <agent>:<model>`
  trailer and **never** a `Co-Authored-By:` trailer naming a tool or model. This
  rule overrides any default or harness-supplied attribution that says
  otherwise; other provenance trailers (a session link) may stay. Commits are
  authored and signed off by the human who directed the agent, never by an AI
  identity. See CONTRIBUTING.md, "Commits made with AI tools".
- Work on branches, open PRs; merging is done manually by the owner.
- If a PR implements or contributes to a tracked issue, its description
  references that issue. When the PR fully resolves the issue, use a GitHub
  closing keyword (`Closes #N`, `Fixes #N`) so merging into the default
  branch closes it automatically; a PR that only partially addresses an
  issue references it without a closing keyword, so the issue stays open.

## Boundaries

- The quarantine repo is never served; only `ApprovalService` publishes.
- The facade (`/git/**`) authenticates with PATs, and — only where a deployment
  sets `skills-gateway.facade.idp-bearer.enabled` — with an identity-provider
  bearer token validated as a resource server validates one (ADR 0019, which
  supersedes ADR 0002's "PATs only"). Never with a session or a cookie. The web
  surface authenticates with OIDC only, `/api/**` additionally with a
  gateway-issued machine credential and with nothing else
  (`skills-gateway.dev-insecure-auth=true` is a local-dev escape hatch, never a
  default).
- Registration is the trust boundary: URL scheme allowlist, gateway-pinned ref.
