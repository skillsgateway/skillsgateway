import type { ReactNode } from "react";
import { toast } from "sonner";
import type { BulkChainResult } from "@/api/queries";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import type { Change } from "@/lib/bulk-change";

/*
 * The parts of a bulk edit that do not depend on what is being edited: pick marketplaces, say why,
 * read what each would change from and to, read what the request did. The vetting chain's and
 * Skills over MCP's editors each add their own "the change" controls between them.
 */

/** Every marketplace as a checkbox, with an "All marketplaces" row on top. */
export function BulkMarketplacePicker({
  names,
  selected,
  onChange,
}: {
  names: string[];
  selected: Set<string>;
  onChange: (next: Set<string>) => void;
}) {
  const allSelected = names.length > 0 && names.every((name) => selected.has(name));
  return (
    <fieldset className="space-y-2">
      <legend className="text-sm leading-none font-medium">Marketplaces</legend>
      {names.length === 0 ? (
        <p className="text-sm text-muted-foreground">No marketplace is registered yet.</p>
      ) : (
        <div className="max-h-56 space-y-1 overflow-y-auto rounded-md border p-2">
          <label className="flex items-center gap-2 text-sm font-medium">
            <Checkbox
              checked={allSelected}
              onCheckedChange={(checked) => onChange(checked ? new Set(names) : new Set())}
            />
            All marketplaces
          </label>
          {names.map((name) => (
            <label key={name} className="flex items-center gap-2 text-sm">
              <Checkbox
                checked={selected.has(name)}
                onCheckedChange={(checked) => {
                  const next = new Set(selected);
                  if (checked) {
                    next.add(name);
                  } else {
                    next.delete(name);
                  }
                  onChange(next);
                }}
              />
              {name}
            </label>
          ))}
        </div>
      )}
    </fieldset>
  );
}

/** The optional note and the persistent hint that explains why the review button is disabled. */
export function BulkReasonField({
  reason,
  onReason,
  placeholder,
  hint,
}: {
  reason: string;
  onReason: (next: string) => void;
  placeholder: string;
  hint: string;
}) {
  return (
    <div className="space-y-1">
      <Label htmlFor="bulk-reason">Reason (optional)</Label>
      <Input
        id="bulk-reason"
        autoComplete="off"
        value={reason}
        aria-describedby="bulk-hint"
        onChange={(event) => onReason(event.target.value)}
        placeholder={placeholder}
      />
      <p id="bulk-hint" className="text-xs text-muted-foreground">
        {hint}
      </p>
    </div>
  );
}

/** The confirm step: the sentence, every marketplace's Now and After, then apply or go back. */
export function BulkReview({
  sentence,
  changes,
  note,
  pending,
  onApply,
  onBack,
}: {
  sentence: string;
  changes: Change[];
  /** What the table cannot say on its own, such as which rows write nothing. */
  note?: ReactNode;
  pending: boolean;
  onApply: () => void;
  onBack: () => void;
}) {
  return (
    <div className="space-y-3 rounded-md border bg-muted/40 p-3">
      <p className="text-sm font-medium">{sentence}</p>
      <div className="overflow-x-auto">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>Marketplace</TableHead>
              <TableHead>Now</TableHead>
              <TableHead>After</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {changes.map((change) => (
              <TableRow key={change.marketplace}>
                <TableCell className="font-medium">{change.marketplace}</TableCell>
                <TableCell className="text-muted-foreground">{change.before}</TableCell>
                <TableCell>{change.after}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </div>
      {note ? <p className="text-xs text-muted-foreground">{note}</p> : null}
      <div className="flex flex-wrap gap-2">
        <Button size="sm" disabled={pending} onClick={onApply}>
          {pending ? "Applying…" : "Apply to these marketplaces"}
        </Button>
        <Button size="sm" variant="outline" disabled={pending} onClick={onBack}>
          Go back
        </Button>
      </div>
    </div>
  );
}

/**
 * What the request actually did, marketplace by marketplace. The headline is the failure whenever
 * there is one: a summary that led with the successes would be the partial failure reported as a
 * success.
 */
export function BulkResult({ result }: { result: BulkChainResult }) {
  const failed = result.failed ?? 0;
  return (
    <div className="space-y-2 rounded-md border p-3" role={failed > 0 ? "alert" : "status"}>
      <p className={failed > 0 ? "text-sm font-medium text-destructive" : "text-sm font-medium"}>
        {failed > 0
          ? `${failed} refused, ${result.applied ?? 0} applied, ${result.unchanged ?? 0} already as asked`
          : `${result.applied ?? 0} applied, ${result.unchanged ?? 0} already as asked`}
      </p>
      <div className="overflow-x-auto">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>Marketplace</TableHead>
              <TableHead>Outcome</TableHead>
              <TableHead>Detail</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {(result.results ?? []).map((outcome) => (
              <TableRow key={outcome.marketplace}>
                <TableCell className="font-medium">{outcome.marketplace}</TableCell>
                <TableCell>
                  <Badge
                    variant={
                      outcome.status === "failed"
                        ? "destructive"
                        : outcome.status === "applied"
                          ? "default"
                          : "secondary"
                    }
                  >
                    {(outcome.status ?? "").toLowerCase()}
                  </Badge>
                </TableCell>
                <TableCell className="text-muted-foreground">{outcome.detail}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </div>
      <p className="text-xs text-muted-foreground">
        Correlation id <span className="font-mono">{result.correlationId}</span> — every ledger entry
        this act wrote carries it.
      </p>
    </div>
  );
}

/** A request in which anything was refused is a failure, whatever else succeeded. */
export function toastBulkAnswer(answer: BulkChainResult, requested: number, success: string) {
  if ((answer.failed ?? 0) > 0) {
    toast.error(`${answer.failed} of ${requested} refused — see the result below`);
  } else {
    toast.success(success);
  }
}
