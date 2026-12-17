import type { ReactNode } from "react";
import type { McpResolution } from "@/api/queries";
import { SegmentedGroup } from "@/components/segmented-group";
import { Badge } from "@/components/ui/badge";
import { sourceText } from "@/lib/mcp-settings";
import { ON_OFF, onOff } from "@/lib/on-off";

/** A setting's value as a badge: the read-only form of the toggle. */
function ValueBadge({ resolution }: { resolution: McpResolution | undefined }) {
  return (
    <Badge variant={resolution?.enabled ? "default" : "secondary"}>{onOff(resolution?.enabled)}</Badge>
  );
}

/** A setting's value with where it comes from: a badge for the value, words for the source. */
export function ResolvedSetting({ resolution }: { resolution: McpResolution | undefined }) {
  return (
    <span className="inline-flex items-center gap-2">
      <ValueBadge resolution={resolution} />
      <span className="text-sm text-muted-foreground">{sourceText(resolution)}</span>
    </span>
  );
}

/**
 * One on/off MCP setting with its hint underneath: a toggle for an administrator, the value alone
 * for a reader without the role. The hint is bound to the toggle, so it is read with it.
 *
 * @Requirements GW_FACADE_0042
 */
export function McpSettingToggle({
  hintId,
  label,
  resolution,
  hint,
  readOnly = false,
  disabled = false,
  onChange,
}: {
  hintId: string;
  label: string;
  resolution: McpResolution | undefined;
  hint: ReactNode;
  readOnly?: boolean;
  disabled?: boolean;
  onChange?: (enabled: boolean) => void;
}) {
  return (
    <div className="space-y-1">
      {readOnly ? (
        <>
          <div className="text-sm leading-none font-medium">{label}</div>
          <ValueBadge resolution={resolution} />
        </>
      ) : (
        <SegmentedGroup
          label={label}
          value={onOff(resolution?.enabled)}
          options={ON_OFF}
          describedBy={hintId}
          disabled={disabled}
          onChange={(next) => onChange?.(next === "on")}
        />
      )}
      <p id={hintId} className="text-xs text-muted-foreground">
        {hint}
      </p>
    </div>
  );
}
