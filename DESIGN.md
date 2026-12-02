# Design System: Skills Gateway Portal

The design system as built in `src/main/frontend/`. It records what exists, not
what is planned. Token values live only in `src/main/frontend/src/index.css`
(Tailwind v4, CSS-first, light and `.dark` blocks); this file says which token to
use and why. `.claude/skills/design-conventions/SKILL.md` holds the working rules
and outranks this file where they differ. `PRODUCT.md` describes the audience.

What CI enforces, for every PR alike (ADR 0025): axe on every story, visual
regression of every story at phone/desktop × light/dark, and `pnpm lint:tokens`
(no palette or arbitrary colours, no one-off spacing or type sizes, no
`text-primary` for text).

## Overview: "The Control Room"

The console of a checkpoint. Every screen answers what came in, what is it, and
who let it through, and is built to be read at speed by someone accountable for
the answer. No hero, no illustration, no persuasion: a greyscale field, hairline
borders, flat surfaces, and dense type, because the reader wants more facts per
screen, not more air.

- Greyscale field, one violet accent, red reserved for objection and destruction.
- Flat: no `shadow-*` anywhere. Structure comes from hairlines, tonal fills and
  one 1px ring on cards.
- Dense: 14px body, 32px controls, 40px table headers.
- Every page has loading, empty and error states.
- Light, dark and system are equal; nothing may be legible in only one.
- Copy is unhedged and uses the domain's words: quarantine, held, revoked,
  waiver, ledger. The one emphasis allowed is accepted risk: a waived finding
  never renders as clean.

## Colour

| Role | Token classes | Use |
| --- | --- | --- |
| Gateway Violet, fill | `bg-primary` / `text-primary-foreground`, `bg-sidebar-primary` | Primary button, default badge, active nav item, toggles |
| Gateway Violet, text | `text-primary-text` | Breadcrumb, links, verdict icons |
| Paper / Ink | `bg-background`, `text-foreground`, `bg-card` | Page, body text; dark cards are a lifted tone, not a shadow |
| Muted | `bg-muted`, `text-muted-foreground` | Chips, code, evidence panels, table hover; every secondary line |
| Hairline | `border`, `border-input` | All borders; translucent white in dark mode |
| Objection Red | `text-destructive` on `bg-destructive/10` | Failing verdicts, `role="alert"` text, revoked/failed badges, destructive buttons |
| Chart ramp | `chart-1` … `chart-5` | Five greys; there is no categorical palette |

In dark mode violet splits: fills take a deeper violet that carries white text at
WCAG AA, and violet text takes a brighter one that reads on the dark field. No
single violet does both, which is why `text-primary` is never used for text. In
light mode the two are the same colour. Red text meets AA on its own 10% tint and
on the muted fill in both themes.

**The One Voice Rule.** Violet means "you are here" or "the system offers you
this". It never decorates: the active nav item, the breadcrumb, and at most one
primary action per screen. A second competing violet element is a bug.

**The Quiet Destruction Rule.** Destructive actions are red text on a faint red
tint, never a solid red button: available and deliberate, not an alarm.

**The No Raw Colour Rule.** Every colour comes from a token class. The token lint
refuses Tailwind palette steps and arbitrary colours.

**The Grey Data Rule.** Charts use the grey ramp. More than five series needs a
different chart, not a new hue.

## Typography

Geist Variable for everything (`--font-heading` is aliased to `--font-sans`);
the platform monospace stack for machine values. One face, differentiated by
size, weight and case.

| Level | Classes | Use |
| --- | --- | --- |
| Display | `text-2xl font-semibold` | The page `h1`, once, followed by one muted line |
| Headline | `text-lg font-semibold` | Section headings |
| Title | `text-sm font-medium` (cards `text-base font-medium`) | Control labels, row names, table headers |
| Body | `text-sm` | Everything read; secondary in `text-muted-foreground` |
| Label | `text-2xs font-semibold uppercase tracking-wider` | Sidebar group labels, breadcrumb: the signature move |
| Mono | `font-mono text-xs` | SHAs, rule ids, paths, cursors, ledger cells, show-once secrets |
| Inline code | `font-mono text-code` | Code inside running text, sized to it |

**The Machine Value Rule.** A value produced by a machine and compared by a human
is monospace and visibly truncated (`sha.slice(0, 12)`), never wrapped mid-token.

**The One Description Rule.** One muted sentence under each `h1`. More belongs in
the docs.

**The Mobile Input Exception.** Inputs are `text-base md:text-sm` so iOS does not
zoom on focus; the only place the scale bends.

## Layout, depth and shape

- Shell: a 240px sidebar (`w-60`) with brand and grouped nav; a bordered top bar
  (breadcrumb left, user menu right); content centred at `max-w-6xl`, `px-6 py-8`.
- Rhythm: `space-y-6` between page blocks, `space-y-3` within a section,
  `space-y-2` between a label and its control. Forms are
  `flex flex-wrap items-end gap-3`, sharing one baseline.
- Dense on purpose. A desk tool, not mobile-first, but nothing overflows
  horizontally: long values wrap with `break-all`.
- **The Flat Field Rule.** Separation is a border, a ring or a tonal fill, never a
  `box-shadow`. Cards use `ring-1 ring-foreground/10`, which reads as a hairline.
  Dialogs separate by their overlay.
- Radii come from `--radius` (10px): `rounded-lg` on buttons, inputs and dialogs,
  `rounded-xl` on cards, `rounded-md` on chips and nav items. Small buttons step
  down to `rounded-md`. Badges are the outlier: a full pill, so a state reads as a
  token and not as a panel.
- Recurring shapes: the **row card** (icon, title and status left, chips centre,
  action right), the **stat chip** (`rounded-md border bg-muted px-2 py-0.5
  text-xs`), the **status pill** (Badge), and the **evidence panel**
  (`rounded-md border bg-muted/40 p-3`) opening inline under its finding.

## Components

shadcn/ui on Base UI, lucide-react icons, TanStack Table for table state over the
shadcn table primitives. A missing component is added with
`pnpm dlx shadcn@latest add <name>`, never hand-rolled.

- **Buttons.** 24/28/32/36px (`xs`/`sm`/default/`lg`) plus icon sizes. Primary is
  the violet fill, one per region. Outline is the default for secondary and
  per-row actions. Secondary darkens by OKLCH `color-mix`, not opacity.
  Destructive follows the Quiet Destruction Rule. Ghost for icon chrome, link for
  inline navigation. All share a 3px `ring-ring/50` focus ring; pressing moves the
  control down 1px, except popup triggers. Disabled is 50% opacity.
- **Badges.** Status is always a badge, never coloured text. Default violet for
  the healthy terminal state (approved, active, delivered); `secondary` for
  in-between or accepted risk (held, waived, pending); `destructive` for
  revoked/rejected/failed; `outline` for unknown. Lowercase, in the API's own
  words.
- **Inputs.** Transparent, hairline border, 32px. Focus moves the border to the
  ring colour with a 3px halo. `aria-invalid` turns both destructive and the
  message renders beneath as `role="alert"`. Every input has a `<Label htmlFor>`.
- **Forms.** A submit is disabled until every required input is valid, with a
  muted `aria-describedby` hint saying why. The client mirrors the server's rule,
  never a stricter one; whitespace is never valid; an in-flight submit stays
  disabled and reads "Creating…". `src/pages/tokens.tsx` is the canonical form.
- **Tables.** Header cells `h-10 px-2` in full-strength foreground. Rows hover to
  `bg-muted/50` and expand in place, keeping that fill while open
  (`has-aria-expanded:bg-muted/50`).
- **Navigation.** Grouped sidebar: Label-style group names over 14px items with
  16px icons; the active item is filled `bg-sidebar-primary`. Personal access
  tokens are reached from the user menu, not the sidebar.
- **User menu.** Names the signed-in user on its trigger; inside, the roles as
  sentences (`approver of acme-skills — granted in the portal`), the theme
  control, Your tokens, Sign out. It reports and never hides a control by role:
  the server decides what a session may do.
- **Theme control.** Cycles system → light → dark, defaulting to system; the
  label states the current mode.
- **Vetting report** (signature). A section per vetter: verdict icon, name,
  verdict badge, then one dense line per finding (severity, mono rule id, mono
  location, message). "Waive…" opens the evidence panel under the finding; a
  waived finding keeps its row, struck through, with a "waived by … until …"
  badge.
- **Snapshot content diff** (signature). No green/red: additions and removals
  are told apart by label and monospace path, so red keeps meaning "the system
  objects".

## Do and don't

Do:

- Take every colour, size and space from a token, and look at all three theme
  states before calling a surface done.
- Give every control an accessible name; `aria-label` icon-only and per-row
  controls (`Revoke token ci-runner`).
- Disable a control that cannot succeed and say why, rather than letting it fail
  on press.
- Use the Badge for states and the stat chip for counts.
- Show the server's `ProblemDetail` message in a toast when a mutation fails.

Don't:

- Add a shadow, a gradient, a second accent, or a second typeface.
- Add a categorical chart palette, or colour a diff green and red.
- Add a second component library, or hand-roll a primitive shadcn ships.
- Soften the domain's vocabulary.
- Render accepted risk as a clean result, or offer approval without the evidence
  above it.
- Add an expressive layer (bold colour, delight, illustration) or a motion
  vocabulary. The only motion is the primitives' colour transition and the 1px
  press; this audience scans under audit conditions, and expression reads as
  persuasion.
- Update a visual baseline or loosen an assertion to make a test pass, unless the
  change was the point of the work.
