# Contributing to Skills Gateway

## Prerequisites

- JDK 25 (Temurin)
- A container runtime (Testcontainers/Arconia dev services, e2e infrastructure).
  Docker works out of the box; Podman needs setup — Ryuk cannot start rootless
  and the Floci dev service needs the in-VM socket path. Both present as a wall
  of test errors rather than as an environment problem; see
  [Running the gates on Podman](docs/manual/guides/local-development.md#running-the-gates-on-podman)
- `git`, `gh`
- reqstool CLI (`pipx install reqstool` — see `.github/workflows/ci.yml` for the
  currently pinned version) and OpenSpec CLI (`npm i -g @fission-ai/openspec`;
  `.github/workflows/ci.yml` pins the version, and it needs Node 22.12 or later)
- Node/pnpm are provisioned by the Maven build; for UI development enable
  corepack (`corepack enable pnpm`)

## Workflow

1. Every behavior change starts as an OpenSpec change (`/opsx:propose` with
   Claude Code, or follow `openspec/` conventions manually): proposal, delta
   specs, design, tasks.
2. New behavior gets a requirement + verification case in `docs/reqstool/`
   (`GW_<DOMAIN>_NNNN` / `SVC_GW_<DOMAIN>_NNNN`) and traceability annotations in
   the code and tests. The domain segment is one of the functional domains in
   `.reqstool-ai.yaml`'s comment block (`INGEST`, `VETTING`, `AUTH`, `FACADE`,
   `APPROVAL`, `AUDIT`, `WEBHOOK`, `RETENTION`, `RELEASE`, `ESTATE`,
   `OBSERVABILITY`, `API`); pick the domain the behavior belongs to and continue
   that domain's own sequence — ids are minted manually
   (`req_prefix`/`svc_prefix` are blank in `.reqstool-ai.yaml`), there is no
   single global counter to append to. A requirement covering several
   independently verifiable behaviors is written as a parent with dot-notation
   children (`GW_INGEST_0026.1`, `SVC_GW_INGEST_0026.1`) linked by
   `references.requirement_ids`, so one verdict per behavior is possible. A
   requirement describing a single atomic behavior stays whole — length is not
   the test. `GW_INGEST_0026` is the worked example; issue #299 carries the rationale.
3. Implement on a branch named `<type>/<kebab-description>`.
   Any change to behavior, the REST API, configuration, or the portal updates
   the affected pages under `docs/manual/` **in the same PR** — see
   `.claude/skills/documentation/SKILL.md`.
4. Run the gates (below) one final time after the last code edit and record the
   evidence: `openspec/changes/<name>/evidence.md` with each gate's command, the
   pasted tail of its actual output (numbers, not adjectives), and the commit
   SHA it was run against. The PR body carries an **Evidence** section
   summarizing it — the review target is the evidence, not every diff line.
5. Changes touching trust boundaries (facade auth, `ApprovalService`, the
   registration allowlist) are held to a higher bar: adversarial/negative tests
   are required, per `.claude/skills/old-coder/SKILL.md`.
6. Archive the OpenSpec change (including its `evidence.md`) into
   `openspec/specs/` as the final commit of the PR.
7. Open (or finalize) the PR; the PR title must be a Conventional Commit (it
   becomes the squash commit). The PR contains the implementation, docs,
   evidence, and the archived change. PRs are merged manually by the
   maintainer.

## Repository settings and labels

Repository settings are not configured by clicking through the GitHub UI, and
they are **not** in this repo. They live as code under `safe-settings/` in
`skillsgateway/.github` and are applied by
[`github/safe-settings`](https://github.com/github/safe-settings) — merge
methods, the label set, the `protect-main` and `protect-tags` rulesets, and the
deployment environments. This repo previously carried `.github/settings.yml`
for the same purpose; it was retired in favour of that single source
(issue #23).

Worth knowing before you open a PR:

- **`main` is protected.** A PR needs fourteen required checks green:
  `Build & gates`, `Storybook tests`, `Portal e2e`,
  `Traceability & spec gates`, `Documentation (strict)`,
  `Breaking change detection`, `semantic-pr / Validate PR title`,
  `Apply subsystem labels`, `DCO`, `license/cla`, `CodeQL`,
  `Analyze (actions)`, `Analyze (java-kotlin)` and
  `Analyze (javascript-typescript)`. All review
  threads must be resolved, and a maintainer's approving review is required.
  Direct pushes, force-pushes and branch deletion are blocked.
- **Tags are permanent.** No tag can be moved or deleted; a wrong release is
  fixed by a new one. Both rulesets are declared in
  `safe-settings/suborgs/product.yml` of the admin repo.
- **Labels are declarative.** `.github/labeler.yml` may only reference labels
  declared in the admin repo; a label that exists on the repo but not there is
  deleted on the next sync. Adding a label means a PR against that repo. CI
  checks that every glob in that file still matches a tracked path
  (`.github/verify-labeler.py`), because one that matches nothing applies no
  label and reports nothing.
- **`⚠️ BREAKING CONTRACT` is applied by hand.** It is the API contract
  workflow's escape hatch, so no glob in `.github/labeler.yml` applies it — a
  person does, deliberately. Like every other label it has to be declared in the
  admin repo, or the next sync deletes it and the escape hatch becomes
  unreachable.

- **CodeRabbit reviews every non-draft PR.** Its review is advisory: it never
  requests changes and does not count as the maintainer approval. Its comments
  are review threads, so they must be resolved like any other; reply in the
  thread when one is wrong. Configuration: `skillsgateway/coderabbit` (shared)
  and `.coderabbit.yaml` (this repository's path rules).

## Gates — all must pass

```bash
./mvnw clean verify                     # Java + UI gates + packaged jar
(cd src/main/frontend && pnpm test:stories)  # Storybook story tests in real chromium
(cd src/main/frontend && pnpm test:visual)   # every story at phone/desktop, light/dark vs baselines (needs Docker or Podman)
(cd src/main/frontend && pnpm e2e)    # real-browser e2e (compose.e2e.yaml)
reqstool status local -p docs/reqstool  # must end "PASS"
openspec validate --all --strict
mkdocs build --strict                   # docs site (pip install -r docs/requirements.txt)
```

CI enforces the same gates per PR (`.github/workflows/ci.yml`) plus a container
image build and smoke test on main (`container-image.yml`). For speed, CI
splits them across parallel jobs: build + unit gates, the Storybook story
tests, and the portal e2e run
concurrently (the e2e job packages its own jar with `-DskipTests
-Dskip.ui.verify=true`; the story tests get their own runner because a real
chromium starves when it shares two cores with the Java build, #103), and a
final job joins the gates and e2e jobs' junit results for the reqstool and
OpenSpec gates.

`clean` matters for the reqstool gate: incremental compilation truncates the
generated annotation files. The list is an ordered sequence, not a set:
`reqstool status` reads the portal suites' JUnit output from
`src/main/frontend/test-results/`, so it must run after `pnpm e2e`. It **exits 0
even when it prints FAIL** — read its last line, or add `--check-all-reqs-met`
before `local` (CI does) to get a nonzero exit when a requirement is unmet.

### Flaky suites

No suite is known to be flaky: every one is expected to pass every time, and the
build does not re-run failures. A test that fails on a change that cannot reach
it is a defect to investigate, not a job to re-run. The last ones tracked are
closed in [#549](https://github.com/skillsgateway/skillsgateway/issues/549).

## Building and running the packaged artifacts

```bash
./mvnw -DskipTests -Dskip.ui.verify=true package   # the application jar
docker build -t skills-gateway:local .             # distroless image: the jar on a jlink runtime
docker compose up                                  # gateway + PostgreSQL on :8080 (compose.yaml)
```

The `native` Maven profile is still there (`./mvnw -Pnative -DskipTests
native:compile`, needs GraalVM CE 25) and still builds a binary, but nothing
ships it: ADR 0012 made the release artifact the jar in a container. It is kept
so the way back stays open, not because it is on any path.

The admin portal (React/Vite, `src/main/frontend/`) is **built by the Maven
build** — the frontend-maven-plugin provisions node/pnpm, runs the UI gates,
and packages the bundle into the jar, served at `/` behind the OIDC login. You
never need pnpm to build or run the gateway. The `cd src/main/frontend &&
pnpm …` commands exist only for UI development loops (`pnpm dev` proxies
`/api` to a running gateway, `pnpm test`, `pnpm storybook`) and for the two
real-browser suites — Storybook story tests (`pnpm test:stories`, plus the
visual regression run `pnpm test:visual`) and e2e (`pnpm e2e`) — which are
deliberately outside `mvnw verify`.

Portal UI reuses what is there. Components come from shadcn/ui
(`pnpm dlx shadcn@latest add <name>` puts a missing one into
`src/components/ui/`), never from a second library or hand-rolled; colours,
spacing and type sizes come from the tokens in `src/index.css`, which `pnpm lint`
enforces; and a new component gets a Storybook story, which CI then checks with
axe and against screenshot baselines at phone and desktop width in light and
dark. `DESIGN.md` describes the system those checks protect.

## Local observability and dev services

Container-backed dependencies come from **Arconia Dev Services**, so one
container serves both `bootRun` and the tests rather than each being configured
separately. Two are wired up:

| Dev service | Starts |
| --- | --- |
| `arconia-dev-services-postgresql` | **Automatically**, in dev and test. Nothing to enable. |
| `arconia-dev-services-lgtm` | **Only** under the `observability` Spring profile. |

The LGTM stack (OpenTelemetry Collector, Loki, Tempo, Prometheus, Grafana) is
opt-in because it is heavy and unnecessary for ordinary work:

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=observability \
                       -Dspring-boot.run.useTestClasspath=true
```

`useTestClasspath` is required, not optional: the dev-service dependencies are
test-scoped, so the profile finds nothing without it — deliberately, so nothing
observability-related is reachable from the packaged jar or the container image
built from it. The Grafana URL is logged at startup. Configuration lives in
`src/main/resources/application-observability.yaml`, including a 5-minute startup
timeout because the image boots six processes and the default is tight on a small
container VM.

Metrics are always recorded; only the *export* is opt-in. In a deployment it is
enabled with `arconia.otel.enabled=true` plus the standard `OTEL_EXPORTER_OTLP_*`
variables — see `docs/manual/reference/observability.md`.

When adding a container-backed dependency, check the arconia BOM for an existing
dev service before hand-rolling a Testcontainers container; the published list is
longer than a Maven Central name search suggests.

Dependency updates are automated with Renovate (`renovate.json`); enable the
Renovate GitHub App on the repository for it to take effect.

## Commits

- [Conventional Commits](https://www.conventionalcommits.org/):
  `<type>(<scope>): <description>` with types
  `feat|fix|build|chore|ci|docs|perf|refactor|revert|style|test`.
- **DCO sign-off required**: commit with `git commit -s`
  (`Signed-off-by: Your Name <you@example.com>`).
- Format Java before committing: `./mvnw spotless:apply`.

## Code conventions

See `.claude/skills/code-conventions/SKILL.md` (build, Java/TS style,
traceability), `.claude/skills/design-conventions/SKILL.md` (portal UI), and
`.claude/skills/documentation/SKILL.md` (docs structure, Markdown and Mermaid
conventions). Architecture context: `docs/manual/architecture.md` and
`docs/decisions/`.

## Documentation

The published site is MkDocs Material, built from `docs/manual/` and configured
by `mkdocs.yml`. Rolling `dev` docs publish from `main`; a release publishes a versioned
release behind the `stable` alias (mike). Release tags are bare semantic
versions with no `v` prefix, and publishing runs from the gated release
workflow rather than from a tag push — see
`docs/manual/guides/releasing.md`.

```bash
pip install -r docs/requirements.txt
mkdocs build --strict
```

## Contribution terms

Nothing in this section is legal advice.

Skills Gateway is licensed under the Apache License 2.0 ([`LICENSE`](LICENSE)),
and a contribution is licensed to everyone under the same terms. Jimisola
Laursen, the copyright holder, also offers Skills Gateway under separate
commercial terms ([ADR 0022](docs/decisions/0022-contributor-license-agreement-and-commercial-terms.md)).
Section 5 of the Apache License yields to a separate agreement with the
licensor, and the CLA below is that agreement. Every contributor does two
things:

### 1. Sign off every commit (DCO)

Every commit carries a Developer Certificate of Origin sign-off:

```bash
git commit -s
```

The sign-off certifies what the
[DCO](https://github.com/skillsgateway/.github/blob/main/dco.txt) says: that
you wrote the change or have the right to submit it under the license of the
files you touched. Use your real name and a working email address. The `DCO`
check is required, so a commit without a sign-off cannot be merged.

### 2. Agree to the CLA once

Before your first pull request is merged you will be asked to agree to
[`CLA.md`](CLA.md). It is the Harmony Individual Contributor License Agreement
with outbound Option Five, which means:

- **You keep your copyright.** The CLA is a license to the maintainer, not an
  assignment.
- **The maintainer may license your contribution under other terms as well**,
  including commercial or proprietary terms, and must always also offer it
  under the license the project used on the day you submitted it.
- **Governing law is Sweden.**

What the CLA cannot do: withdraw a version already released. Every release
under the Apache License 2.0 stays under it (the license grants in its
sections 2 and 3 are irrevocable), and anyone may keep using and forking it.

If you contribute as part of your job, your employer may own your work: have
them approve the CLA before you agree to it, or ask the maintainer for an
entity version for your employer to sign.

**Signing the CLA.** The CLA Assistant check (`license/cla`) asks you to
sign on your first pull request; it records your agreement under your GitHub
account. If the check is not running yet, the maintainer will ask you to
comment on your pull request instead, under the name and email of your
sign-offs: "I have read CLA.md and agree to it". A pull request from someone
who has not agreed is not merged.

### Code you did not write

If a contribution contains code, text, images or data that you did not author
yourself (copied from another project, generated with a tool from someone
else's material, or written by a colleague), say so in the pull request: what
it is, where it came from and under which license. It can only be accepted if
that license is compatible with the Apache License 2.0, and it must keep its
original notices. This is what the DCO's clause (b) and the CLA's section 3(d)
refer to.

### Commits made with AI tools

You are the contributor, not the tool. A commit made with an AI coding tool is
authored and signed off by you, the person who directed it. An AI identity is
never a commit's author, a co-signer or a party to the CLA.

- **Your sign-off covers the whole commit**, generated parts included. It
  means you have reviewed what you submit and understand it well enough to
  make the DCO's certification. On the maintainer's own agent-made commits,
  that review is the one before merge.
- **AI output is "a tool"** in the sense of [Code you did not write](#code-you-did-not-write):
  check it for reproduced third-party code, and disclose any you find.
- **Disclose assistance with `Assisted-by:`**, the trailer the Linux kernel
  introduced, in the form `Assisted-by: <agent>:<model> [<tool> ...]`, where
  `<model>` is the model id the agent reports. Give the model when it is
  known; `Assisted-by: <agent>` alone is accepted.
- **Never `Co-Authored-By:` for a tool.** That trailer credits a human
  co-author, and GitHub links it to an account. Remove or replace the one your
  tool adds by default (Claude Code's `attribution.commit` setting, for
  example). Other provenance trailers, such as a session link, may stay.

Some tools author commits under their own identity (Claude Code, for example,
uses `noreply@anthropic.com`, which maps to the `claude` GitHub account). CLA
Assistant checks each commit's author, so such a commit leaves `license/cla`
pending however many times you sign. Set your own `user.name` and `user.email`,
then re-author the branch's commits as yourself and force-push:

```bash
git rebase --exec 'git commit --amend --no-edit --reset-author -s' main
```

`-s` adds your own sign-off, which the `DCO` check matches against the new
author. Remove any sign-off line the tool added under its own name.
