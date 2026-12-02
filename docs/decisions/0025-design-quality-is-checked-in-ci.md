# ADR 0025 — Design quality is checked in CI, not by an agent harness

*Accepted, 2026-12-02. Supersedes the "Design-quality channel: Impeccable"
bullet of [ADR 0003](0003-agentic-first-frontend-stack.md); the rest of that ADR
stands. Tracked in
[#887](https://github.com/skillsgateway/skillsgateway/issues/887).*

## Context

ADR 0003 adopted Impeccable, a Claude Code skill, as the portal's design-quality
channel: `/impeccable audit`, `harden` and `critique` were to run on any PR that
touched a portal page. It lived vendored in `.claude/skills/impeccable` (about
1.2 MB, with a native engine downloaded on first use and a weekly update
workflow).

Two things went wrong with that. It ran only where an agent session ran it, so a
third-party contributor's PR, or a PR written by hand, got no design check at
all; the owner wanted contributions to be held to exactly what the owner's own
work is held to. And its findings were advisory prose, so "ran it" could not be
told apart from "skipped it" in review.

Meanwhile the harness ADR 0003 also decided had grown to cover most of what
Impeccable was for, once story tests rendered with the real stylesheet.

## Decision

The design gate is three CI checks, which run on every PR, and one rule that
review enforces:

1. **axe on every Storybook story**, violations as errors (`pnpm test:stories`),
   with Tailwind applied so contrast is judged on the real styles.
2. **Visual regression of every story** at phone and desktop width in light and
   dark (`pnpm test:visual`), in a pinned Playwright container started by
   Testcontainers, against baselines committed in
   `src/main/frontend/visual/baselines/`.
3. **A token lint** (`pnpm lint:tokens`, part of `pnpm lint` and therefore of the
   build) refusing raw colours, one-off spacing and type sizes, and
   `text-primary` for text.
4. **A reuse rule**, written in `AGENTS.md` and `CONTRIBUTING.md` and enforced
   by the reviewer, not by a check: shadcn/ui primitives only, and a story for
   every new component. The story is what brings a component under checks 1
   and 2; a hand-rolled primitive or a missing story passes CI and is caught in
   review.

Impeccable is removed: the skill, its agents, its update workflow and its
configuration. `DESIGN.md` and `PRODUCT.md` stay as plain documents describing
the system and its audience, no longer as a tool's input.

## Consequences

- A contributor without any agent tooling gets the same verdict from CI as the
  owner, and the same review.
- A visual change is reviewed as baseline image diffs in the PR (GitHub shows
  them side by side), which also satisfies the `pr-screenshots` check.
- What no check can judge, whether a new page is well designed in the first
  place, is left to the reviewer, with the baseline diffs or PR screenshots in
  front of them. Impeccable's critique was a prompt for that judgement, not a
  substitute; nothing equivalent replaces it, by choice.
- Anyone who wants Impeccable for their own work can still install it locally;
  the repository neither requires nor configures it.
