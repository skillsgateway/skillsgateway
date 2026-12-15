import { Check, Copy } from "lucide-react";
import { useState } from "react";
import { toast } from "sonner";
import { Button } from "@/components/ui/button";
import { cn } from "@/lib/utils";

export function CopyButton({ value, label }: { value: string; label: string }) {
  const [copied, setCopied] = useState(false);
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(value);
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    } catch {
      toast.error("Could not access the clipboard");
    }
  };
  return (
    <Button variant="outline" size="icon" aria-label={label} onClick={() => void copy()}>
      {copied ? <Check className="size-4" aria-hidden /> : <Copy className="size-4" aria-hidden />}
    </Button>
  );
}

/**
 * One command with its own copy control.
 *
 * `lead` marks the credential line — the one a consumer who copies a single thing should copy.
 * That emphasis is carried by the box, not by a differently shaped control: all three snippets
 * copy from the same corner with the same icon button, so the set reads as one family.
 */
export function Snippet({
  title,
  command,
  copyLabel,
  testId,
  lead = false,
}: {
  title: string;
  command: string;
  copyLabel: string;
  testId: string;
  lead?: boolean;
}) {
  return (
    <div className="space-y-1">
      <div className="text-sm font-medium">{title}</div>
      <div
        className={cn(
          "flex items-start gap-2 rounded-md border p-3",
          lead ? "border-primary/40 bg-primary/5" : "bg-muted",
        )}
      >
        <code data-testid={testId} className="min-w-0 flex-1 font-mono text-xs whitespace-pre-wrap break-all">
          {command}
        </code>
        <CopyButton value={command} label={copyLabel} />
      </div>
    </div>
  );
}
