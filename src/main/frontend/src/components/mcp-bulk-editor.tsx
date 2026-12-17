import { useEffect, useMemo, useState } from "react";
import type { BulkChainResult, McpMarketplaceRow, McpSettings } from "@/api/queries";
import {
  BulkMarketplacePicker,
  BulkReasonField,
  BulkResult,
  BulkReview,
} from "@/components/bulk-edit";
import { SegmentedGroup } from "@/components/segmented-group";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import {
  alreadyAsAsked,
  mcpActionSentence,
  mcpPlannedChanges,
  type McpAction,
} from "@/lib/mcp-settings";
import { ON_OFF, onOff } from "@/lib/on-off";

const ACTIONS = [
  { value: "set-endpoint", label: "Set the endpoint of its own" },
  { value: "set-global", label: "Set inclusion in the global endpoint" },
  { value: "clear", label: "Use the defaults" },
] as const;

type ActionKind = (typeof ACTIONS)[number]["value"];

/**
 * Select marketplaces, choose one change, read what it would do, then apply it: the vetting
 * chain's bulk edit, with this page's three changes.
 *
 * @Requirements GW_FACADE_0042
 */
export function McpBulkEditor({
  rows,
  defaults,
  onApply,
  pending = false,
  result = null,
}: {
  rows: McpMarketplaceRow[];
  defaults: McpSettings["defaults"];
  onApply: (action: McpAction, marketplaces: string[], reason: string) => void;
  pending?: boolean;
  result?: BulkChainResult | null;
}) {
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [kind, setKind] = useState<ActionKind>("set-global");
  const [value, setValue] = useState(false);
  const [reason, setReason] = useState("");
  const [confirming, setConfirming] = useState(false);

  // The screen a reader is looking at must be the result, not the plan that produced it.
  useEffect(() => {
    if (result !== null) setConfirming(false);
  }, [result]);

  const names = useMemo(
    () => rows.map((row) => row.name ?? "").sort((a, b) => a.localeCompare(b)),
    [rows],
  );
  const chosen = names.filter((name) => selected.has(name));
  const action: McpAction = kind === "clear" ? { kind } : { kind, value };
  const changes = confirming ? mcpPlannedChanges(chosen, rows, defaults, action) : [];
  const unchanged = confirming ? alreadyAsAsked(chosen, rows, action) : [];

  return (
    <Card>
      <CardHeader>
        <CardTitle>Bulk edit</CardTitle>
        <CardDescription>
          One change, several marketplaces, one audited act: every marketplace it changes gets its
          own ledger entry carrying this note and one correlation id, so an auditor reads them
          together. You see exactly what will change before anything is applied.
        </CardDescription>
      </CardHeader>
      <CardContent className="space-y-4">
        <BulkMarketplacePicker
          names={names}
          selected={selected}
          onChange={(next) => {
            setSelected(next);
            setConfirming(false);
          }}
        />
        <SegmentedGroup
          label="The change"
          value={kind}
          options={ACTIONS}
          onChange={(next) => {
            setKind(next);
            setConfirming(false);
          }}
        />
        {kind === "clear" ? null : (
          <SegmentedGroup
            label="Set it to"
            value={onOff(value)}
            options={ON_OFF}
            onChange={(next) => {
              setValue(next === "on");
              setConfirming(false);
            }}
          />
        )}
        <BulkReasonField
          reason={reason}
          onReason={setReason}
          placeholder="Why is the estate changing?"
          hint={
            chosen.length === 0
              ? "Select at least one marketplace to continue."
              : `${chosen.length} selected. The next step lists what each one would change from and to.`
          }
        />
        {confirming ? (
          <BulkReview
            sentence={mcpActionSentence(action, chosen.length)}
            changes={changes}
            note={
              unchanged.length > 0
                ? `${unchanged.join(", ")} ${unchanged.length === 1 ? "is" : "are"} already as asked, so ${unchanged.length === 1 ? "it is" : "they are"} reported unchanged and write nothing.`
                : undefined
            }
            pending={pending}
            onApply={() => onApply(action, chosen, reason)}
            onBack={() => setConfirming(false)}
          />
        ) : (
          <Button
            size="sm"
            disabled={chosen.length === 0}
            aria-describedby="bulk-hint"
            onClick={() => setConfirming(true)}
          >
            Review the change
          </Button>
        )}
        {result ? <BulkResult result={result} /> : null}
      </CardContent>
    </Card>
  );
}
