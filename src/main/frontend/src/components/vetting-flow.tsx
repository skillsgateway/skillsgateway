import { VisibleText } from "@/components/visible-text";
import { useCallback, useEffect, useRef, useState, type ReactNode } from "react";
import {
  AlertTriangle,
  ChevronRight,
  CircleAlert,
  CircleCheck,
  CircleDashed,
  CircleHelp,
  CircleSlash,
  PackageOpen,
  ShieldCheck,
  ShieldOff,
} from "lucide-react";
import type { FindingGroup, WaiverSuppression } from "@/api/queries";
import { Timestamp } from "@/components/timestamp";
import { Badge } from "@/components/ui/badge";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { FindingLocations } from "@/components/finding-locations";
import {
  sourceChip,
  sourceWord,
  verdictSummary,
  type FlowHeadline,
  type FlowNode,
  type FlowTone,
} from "@/lib/vetting-flow";

/**
 * Tone as colour, in the theme's existing verdict language — and never on its own: every node
 * prints its state as a word beside the icon, so the flow is readable without hue.
 */
const toneText: Record<FlowTone, string> = {
  pass: "text-primary-text",
  warn: "text-primary-text",
  blocked: "text-destructive",
  idle: "text-muted-foreground",
};

/**
 * The stage's top edge, in the same two semantic colours the rest of the portal uses. It is a
 * second, pre-attentive carrier of the state the node already spells out in words — a scanner
 * finds the red stage in a long chain without reading it, and a reader who cannot rely on hue
 * loses nothing, because the word is the carrier of meaning.
 */
const toneEdge: Record<FlowTone, string> = {
  pass: "border-t-primary",
  warn: "border-t-primary",
  blocked: "border-t-destructive",
  idle: "border-t-border",
};

function NodeIcon({ node }: { node: FlowNode }) {
  const className = `size-4 ${toneText[node.tone]}`;
  if (node.kind === "step" && node.id === "ingest") return <PackageOpen className={className} aria-hidden />;
  if (node.kind === "step") return <ShieldCheck className={className} aria-hidden />;
  if (node.state === "waived") return <ShieldOff className={className} aria-hidden />;
  if (node.tone === "pass") return <CircleCheck className={className} aria-hidden />;
  if (node.tone === "warn") return <AlertTriangle className={className} aria-hidden />;
  if (node.tone === "blocked") return <CircleAlert className={className} aria-hidden />;
  if (node.state === "skipped" || node.state === "disabled")
    return <CircleSlash className={className} aria-hidden />;
  // Its own icon, not the disabled one: a vetter nobody switched off and that still did not run is
  // a different fact, and the drawing has to be readable as such without opening the node.
  if (node.state === "not reached") return <CircleDashed className={className} aria-hidden />;
  return <CircleHelp className={className} aria-hidden />;
}

/** The system's stat chip, at the size a stage node can carry two of. */
function NodeChip({ children }: { children: ReactNode }) {
  return (
    <span className="rounded-md border bg-muted px-1.5 py-0.5 text-2xs text-muted-foreground">
      {children}
    </span>
  );
}

/** Stable identity of a finding within a run, matching the report's own key. */
function suppressionKey(vetter: string | undefined, rule: string | undefined, location: string | undefined) {
  return `${vetter ?? ""}|${rule ?? ""}|${location ?? ""}`;
}

/**
 * A list of finding rows on one grid: the severity in the first column and the rest in the second,
 * so a wrapped message lines up under its rule on every row. Each child is one `FindingRow`.
 */
function FindingRows({ children }: { children: ReactNode }) {
  return <div className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-2 gap-y-1 text-sm">{children}</div>;
}

function FindingRow({ severity, children }: { severity?: string; children: ReactNode }) {
  return (
    <div className="col-span-2 grid grid-cols-subgrid items-baseline">
      <Badge variant="outline">{severity?.toLowerCase()}</Badge>
      <div className="flex min-w-0 flex-wrap items-baseline gap-x-2 gap-y-1">{children}</div>
    </div>
  );
}

/** One finding group — identical content at every location it lists (GW_VETTING_0041). */
function GroupLine({
  group,
  covering,
}: {
  group: FindingGroup;
  covering: WaiverSuppression[];
}) {
  const locations = group.locations ?? [];
  const waived = locations.length > 0 && covering.length === locations.length;
  return (
    <FindingRow severity={group.severity}>
      <span className={`font-mono text-xs ${waived ? "line-through" : ""}`}>{group.ruleId}</span>
      <span className="font-mono text-xs break-all text-muted-foreground">
        <FindingLocations locations={locations} />
      </span>
      <span className="text-muted-foreground"><VisibleText text={group.message} /></span>
      {waived ? (
        <Badge variant="secondary">
          waived by {covering[0]!.approvedBy} until <Timestamp value={covering[0]!.expiresAt} dayOnly />
        </Badge>
      ) : covering.length > 0 ? (
        <Badge variant="outline">
          {covering.length} of {locations.length} waived
        </Badge>
      ) : null}
    </FindingRow>
  );
}

/** What one node is evidence of. The vetter body is the report's row, opened from the drawing. */
function NodeDetail({
  node,
  suppressions,
}: {
  node: FlowNode;
  suppressions: Map<string, WaiverSuppression>;
}) {
  if (node.kind === "vetter") {
    const groups = node.verdict?.groups ?? [];
    const summary = node.verdict ? verdictSummary(node.verdict) : {};
    return (
      <div className="space-y-3">
        <dl className="grid grid-cols-[max-content_1fr] gap-x-6 gap-y-1 text-sm">
          <dt className="font-medium">Verdict</dt>
          <dd className={toneText[node.tone]}>
            {node.state}
            {node.state === "waived" ? (
              <span className="text-muted-foreground">
                {" "}
                — recorded {node.verdict?.state}; every blocking finding is covered by a waiver
              </span>
            ) : null}
          </dd>
          <dt className="font-medium">Version</dt>
          <dd className="font-mono text-xs">{node.vetter?.version ?? "—"}</dd>
          <dt className="font-medium">Kind</dt>
          <dd>{node.external ? "external service" : "built in"}</dd>
        </dl>
        {node.vetter?.description ? (
          <p className="text-sm text-muted-foreground">{node.vetter.description}</p>
        ) : null}
        {summary.count ? <p className="text-sm text-muted-foreground">{summary.count}</p> : null}
        {summary.detail ? <p className="text-sm text-muted-foreground"><VisibleText text={summary.detail} /></p> : null}
        {node.state === "not reached" ? (
          <p className="text-sm text-muted-foreground">
            The chain stopped before this vetter and it was not run, so nothing here has been
            examined by it. This is not a clean result and it is not a failure — it is an absence,
            and it is why the run as a whole stays blocked until the chain is run again. Accepting
            the finding that stopped the chain lets the next run get this far; it does not stand in
            for the verdict this vetter never gave.
          </p>
        ) : null}
        {node.state === "skipped" ? (
          <p className="text-sm text-muted-foreground">
            An administrator switched this vetter off for this marketplace, so the chain recorded
            the skip instead of running it. Who did it, at what scope and why are vetter settings,
            shown on the marketplace's effective chain to an administrator — a skipped vetter is
            never a clearing verdict, and a run with nothing left to clear it stays blocked.
          </p>
        ) : null}
        {groups.length > 0 ? (
          <FindingRows>
            {groups.map((group, index) => (
              <GroupLine
                key={`${group.ruleId}-${group.content ?? ""}-${group.locations?.[0] ?? ""}-${index}`}
                group={group}
                covering={(group.locations ?? [])
                  .map((location) =>
                    suppressions.get(suppressionKey(node.verdict?.vetter, group.ruleId, location)),
                  )
                  .filter((suppression): suppression is WaiverSuppression => suppression !== undefined)}
              />
            ))}
          </FindingRows>
        ) : (
          <p className="text-sm text-muted-foreground">Nothing found.</p>
        )}
      </div>
    );
  }

  if (node.kind === "outcome") {
    const blocking = node.outcome?.blocking ?? [];
    const uncovered = node.outcome?.uncovered ?? [];
    const notReached = node.outcome?.notReached ?? [];
    return (
      <div className="space-y-3 text-sm">
        <p className="text-muted-foreground">
          The outcome is recomputed from the run and the waivers active right now: every vetter
          has to clear, a skipped one counts as neither clearing nor blocking, and at least one
          vetter must have cleared for the chain to clear at all. A run the chain stopped early is
          blocked outright, because the vetters it did not reach have said nothing either way.
        </p>
        {node.outcome?.recordedOutcome ? (
          <p className="text-muted-foreground">
            The vetters themselves recorded{" "}
            <span className="font-medium text-foreground">{node.outcome.recordedOutcome}</span>.
          </p>
        ) : null}
        {blocking.length > 0 ? (
          <p>
            Objecting: <span className="font-mono text-xs">{blocking.join(", ")}</span>.
          </p>
        ) : (
          <p className="text-muted-foreground">No vetter is objecting.</p>
        )}
        {notReached.length > 0 ? (
          <p>
            The chain stopped early, so{" "}
            <span className="font-mono text-xs">{notReached.join(", ")}</span> never looked at this
            snapshot. A run missing their verdicts is blocked whatever is waived; re-vet to get a
            complete answer.
          </p>
        ) : null}
        {uncovered.length > 0 ? (
          <div className="space-y-1">
            <p>Approval is blocked until each of these is waived:</p>
            <FindingRows>
              {uncovered.map((finding, index) => (
                <FindingRow key={`${finding.ruleId}-${finding.location}-${index}`} severity={finding.severity}>
                  <span className="font-mono text-xs">{finding.ruleId}</span>
                  <span className="font-mono text-xs break-all text-muted-foreground">
                    <FindingLocations locations={finding.locations ?? (finding.location ? [finding.location] : [])} />
                  </span>
                  <span className="text-muted-foreground"><VisibleText text={finding.message} /></span>
                </FindingRow>
              ))}
            </FindingRows>
          </div>
        ) : (
          <p className="text-muted-foreground">No finding is waiting on a waiver.</p>
        )}
      </div>
    );
  }

  if (node.kind === "setting") {
    const setting = node.setting;
    return (
      <div className="space-y-3">
        <dl className="grid grid-cols-[max-content_1fr] gap-x-6 gap-y-1 text-sm">
          <dt className="font-medium">State</dt>
          <dd className={toneText[node.tone]}>{node.state}</dd>
          <dt className="font-medium">Decided by</dt>
          <dd>{sourceWord(setting?.source)}</dd>
          <dt className="font-medium">Version</dt>
          <dd className="font-mono text-xs">{setting?.version ?? "—"}</dd>
          <dt className="font-medium">Kind</dt>
          <dd>{node.external ? "external service" : "built in"}</dd>
          <dt className="font-medium">Last set</dt>
          <dd>
            {setting?.updatedBy ? (
              <>
                {setting.updatedBy}, <Timestamp value={setting.updatedAt} />
              </>
            ) : (
              "—"
            )}
          </dd>
          <dt className="font-medium">Reason</dt>
          <dd>{setting?.reason ?? "—"}</dd>
        </dl>
        {setting?.description ? (
          <p className="text-sm text-muted-foreground">{setting.description}</p>
        ) : null}
      </div>
    );
  }

  return <p className="text-sm text-muted-foreground">{node.note}</p>;
}

/**
 * The vetting chain drawn as the ordered path it is: ingestion, each vetter in the order it
 * runs, the aggregated outcome, and the approval gate.
 *
 * It is a list of buttons rather than a rendered graph. The chain has one predecessor and one
 * successor per node and the server already computes the order, so a layout engine would solve a
 * problem that does not exist — and a real button keeps tab order, the accessibility tree and the
 * role/name test contract working without anything having to be re-implemented.
 *
 * @Requirements GW_VETTING_0031
 */
export function VettingFlow({
  label,
  headline,
  nodes,
  suppressions,
  detailFooter,
}: {
  label: string;
  /** The one sentence above the drawing: what the chain concluded, and where it stopped. */
  headline: FlowHeadline;
  nodes: FlowNode[];
  suppressions?: Map<string, WaiverSuppression>;
  /** Extra controls for a node's detail — the marketplace chain puts its toggle here. */
  detailFooter?: (node: FlowNode) => ReactNode;
}) {
  const [openNode, setOpenNode] = useState<string | null>(null);
  const selected = nodes.find((node) => node.id === openNode);
  const scroller = useRef<HTMLDivElement>(null);
  const [overflow, setOverflow] = useState({ start: false, end: false });

  const measure = useCallback(() => {
    const element = scroller.current;
    if (element === null) return;
    const furthest = element.scrollWidth - element.clientWidth;
    setOverflow({
      start: element.scrollLeft > 1,
      end: furthest > 1 && element.scrollLeft < furthest - 1,
    });
  }, []);

  useEffect(() => {
    const element = scroller.current;
    if (element === null) return;
    measure();
    element.addEventListener("scroll", measure, { passive: true });
    // jsdom has no ResizeObserver; the unit environment simply never re-measures, which is
    // correct there — nothing resizes.
    const observer =
      typeof ResizeObserver === "undefined" ? undefined : new ResizeObserver(measure);
    observer?.observe(element);
    return () => {
      element.removeEventListener("scroll", measure);
      observer?.disconnect();
    };
  }, [measure, nodes]);

  const mask =
    overflow.start || overflow.end
      ? `linear-gradient(to right, ${overflow.start ? "transparent" : "#000"}, #000 2rem, #000 calc(100% - 2rem), ${overflow.end ? "transparent" : "#000"})`
      : undefined;

  if (nodes.length === 0) {
    return <p className="text-sm text-muted-foreground">No chain is configured.</p>;
  }

  return (
    <>
      <p className="text-sm">
        <span className={`font-medium ${toneText[headline.tone]}`}>{headline.result}</span>
        <span className="text-muted-foreground"> · {headline.detail}</span>
      </p>
      {/*
        One row, never two: a wrapped chain orphans the gate on a line of its own, detached from
        the result it follows. The negative margin gives the nodes' focus ring room inside a box
        that clips. The fade is drawn only on an edge content actually continues past, and is a
        mask rather than an overlay so it introduces no colour and needs no per-theme variant.
      */}
      <div
        ref={scroller}
        className="-m-1 overflow-x-auto p-1 [scrollbar-color:var(--border)_transparent] [scrollbar-gutter:stable] [scrollbar-width:thin]"
        style={{ maskImage: mask, WebkitMaskImage: mask }}
      >
        <ol aria-label={label} className="flex items-stretch">
          {nodes.map((node, index) => {
            // The stage the chain arrives at is the one drawn as a surface rather than an outline —
            // terminal reads as terminal without a shadow, a second accent, or a size the others do
            // not have. The ring is the Card's own silhouette, borrowed for the same reason.
            const terminal = node.terminal === true;
            return (
              // Not shrinkable: the row scrolls, so a step keeps its whole name rather than "secret-sc…".
              <li key={node.id} className="flex min-w-36 shrink-0 items-stretch">
                {index > 0 ? (
                  <span className="flex w-6 shrink-0 items-center" aria-hidden>
                    <span className="h-px flex-1 bg-border" />
                    <ChevronRight className="-ml-1.5 size-3.5 shrink-0 text-muted-foreground/60" />
                  </span>
                ) : null}
                <button
                  type="button"
                  onClick={() => setOpenNode(node.id)}
                  className={`flex min-h-20 min-w-0 flex-1 flex-col gap-0.5 rounded-md border border-t-[3px] px-3 py-2 text-left outline-none transition-colors hover:bg-muted focus-visible:border-ring focus-visible:ring-3 focus-visible:ring-ring/50 motion-reduce:transition-none ${toneEdge[node.tone]} ${terminal ? "bg-muted ring-1 ring-foreground/10" : "bg-muted/40"}`}
                >
                  {/* The button is named by its content, so a real space separates each piece: the
                      names would otherwise run together ("Step 1secret-scanfail"). */}
                  <span className="text-2xs font-semibold tracking-wider text-muted-foreground uppercase">
                    {node.eyebrow}
                  </span>{" "}
                  <span
                    className={`flex items-center gap-1.5 text-sm ${terminal ? "font-semibold" : "font-medium"}`}
                  >
                    <NodeIcon node={node} />
                    <span className="whitespace-nowrap" title={node.label}>
                      {node.label}
                    </span>
                  </span>
                  {" "}
                  <span className={`text-xs ${toneText[node.tone]}`}>{node.state}</span>
                  {node.meta ? (
                    <>
                      {" "}
                      <span className="text-2xs text-muted-foreground">{node.meta}</span>
                    </>
                  ) : null}
                  {node.external || (node.waived ?? 0) > 0 || node.setting ? (
                    <>
                      {" "}
                      <span className="mt-auto flex flex-wrap gap-1 pt-1">
                        {node.setting ? <NodeChip>{sourceChip(node.setting.source)}</NodeChip> : null}{" "}
                        {node.external ? <NodeChip>external</NodeChip> : null}{" "}
                        {(node.waived ?? 0) > 0 ? <NodeChip>{node.waived} waived</NodeChip> : null}
                      </span>
                    </>
                  ) : null}
                </button>
              </li>
            );
          })}
        </ol>
      </div>
      {selected ? (
        <Dialog open onOpenChange={(open) => (open ? undefined : setOpenNode(null))}>
          <DialogContent className="sm:max-w-2xl">
            <DialogHeader>
              <DialogTitle>{selected.label}</DialogTitle>
              <DialogDescription>
                {selected.eyebrow} of the chain — {selected.state}.
              </DialogDescription>
            </DialogHeader>
            <NodeDetail node={selected} suppressions={suppressions ?? new Map()} />
            {detailFooter ? detailFooter(selected) : null}
          </DialogContent>
        </Dialog>
      ) : null}
    </>
  );
}
