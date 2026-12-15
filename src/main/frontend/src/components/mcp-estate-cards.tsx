import { useMemo } from "react";
import { Link } from "react-router-dom";
import type { McpMarketplaceRow, McpResolution, McpSettings, McpSettingsRequest } from "@/api/queries";
import { CopyButton } from "@/components/copy-snippet";
import { SegmentedGroup } from "@/components/segmented-group";
import { Timestamp } from "@/components/timestamp";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import {
  ON_OFF,
  SETTING_LABEL,
  hasOwnSetting,
  onOff,
  sourceText,
  type McpSettingName,
} from "@/lib/mcp-settings";

/** The global endpoint with its copy control, and the estate counted in three chips. */
export function McpEndpointsCard({ settings }: { settings: McpSettings }) {
  const rows = settings.marketplaces ?? [];
  const inGlobal = rows.filter((row) => row.global?.enabled).length;
  const ownEndpoint = rows.filter((row) => row.endpoint?.enabled).length;
  const own = rows.filter(hasOwnSetting).length;
  const chip = "rounded-md border bg-muted px-2 py-0.5 text-xs";
  return (
    <Card>
      <CardHeader>
        <CardTitle>Endpoints</CardTitle>
        <CardDescription>
          MCP serving is on for this deployment (
          <code className="font-mono">skills-gateway.mcp.enabled</code>). Each client sees only the
          marketplaces its token may read.
        </CardDescription>
      </CardHeader>
      <CardContent className="space-y-3">
        <div className="space-y-1">
          <div className="text-sm font-medium">Global endpoint</div>
          <div className="flex items-start gap-2">
            <code
              data-testid="mcp-global-endpoint"
              className="min-w-0 flex-1 rounded-md border bg-muted p-2 font-mono text-sm break-all"
            >
              {settings.globalEndpoint ?? "—"}
            </code>
            {settings.globalEndpoint ? (
              <CopyButton value={settings.globalEndpoint} label="Copy the global endpoint" />
            ) : null}
          </div>
        </div>
        <div className="flex flex-wrap gap-2">
          <span className={chip}>
            {inGlobal} of {rows.length} marketplaces in the global endpoint
          </span>
          <span className={chip}>
            {ownEndpoint} of {rows.length} with an endpoint of their own
          </span>
          <span className={chip}>
            {own} {own === 1 ? "marketplace" : "marketplaces"} with their own settings
          </span>
        </div>
      </CardContent>
    </Card>
  );
}

const DEFAULT_HINT: Record<McpSettingName, string> = {
  endpoint: "Whether /mcp/<marketplace> exists.",
  global: "Whether its skills appear in /mcp.",
};

function DefaultControl({
  setting,
  resolution,
  disabled,
  onChange,
}: {
  setting: McpSettingName;
  resolution: McpResolution | undefined;
  disabled: boolean;
  onChange: (enabled: boolean) => void;
}) {
  const hintId = `mcp-default-${setting}`;
  return (
    <div className="space-y-1">
      <SegmentedGroup
        label={SETTING_LABEL[setting]}
        value={onOff(resolution?.enabled)}
        options={ON_OFF}
        describedBy={hintId}
        onChange={(next) => !disabled && onChange(next === "on")}
      />
      <p id={hintId} className="text-xs text-muted-foreground">
        {DEFAULT_HINT[setting]}{" "}
        {resolution?.source === "default" ? (
          `Built-in default: ${onOff(resolution.enabled)}.`
        ) : (
          <>
            Set by {resolution?.updatedBy ?? "an administrator"}{" "}
            <Timestamp value={resolution?.updatedAt} relative />.
          </>
        )}
      </p>
    </div>
  );
}

/** The two defaults, which reach every marketplace without a setting of its own. */
export function McpDefaultsCard({
  defaults,
  pending = false,
  onChange,
}: {
  defaults: McpSettings["defaults"];
  pending?: boolean;
  onChange: (request: McpSettingsRequest) => void;
}) {
  return (
    <Card>
      <CardHeader>
        <CardTitle>Defaults</CardTitle>
        <CardDescription>
          What every marketplace without its own setting gets. Changing a default reaches all of
          them at once; a marketplace with its own setting keeps it until you clear it.
        </CardDescription>
      </CardHeader>
      <CardContent className="grid gap-4 md:grid-cols-2">
        <DefaultControl
          setting="endpoint"
          resolution={defaults?.endpoint}
          disabled={pending}
          onChange={(enabled) => onChange({ endpoint: enabled })}
        />
        <DefaultControl
          setting="global"
          resolution={defaults?.global}
          disabled={pending}
          onChange={(enabled) => onChange({ global: enabled })}
        />
      </CardContent>
    </Card>
  );
}

/** A setting's value with where it comes from: a badge for the value, words for the source. */
function ResolvedSetting({ resolution }: { resolution: McpResolution | undefined }) {
  return (
    <span className="inline-flex items-center gap-2">
      <Badge variant={resolution?.enabled ? "default" : "secondary"}>
        {onOff(resolution?.enabled)}
      </Badge>
      <span className="text-sm text-muted-foreground">{sourceText(resolution)}</span>
    </span>
  );
}

const clearText = (busy: boolean) => (busy ? "Clearing…" : "Use the defaults");

/** One row per marketplace: both settings with their source, and *Use the defaults* where it applies. */
export function McpMarketplacesCard({
  rows,
  clearing = null,
  onUseDefaults,
}: {
  rows: McpMarketplaceRow[];
  clearing?: string | null;
  onUseDefaults: (name: string) => void;
}) {
  const sorted = useMemo(
    () => [...rows].sort((a, b) => (a.name ?? "").localeCompare(b.name ?? "")),
    [rows],
  );
  const own = rows.filter(hasOwnSetting).length;
  return (
    <Card>
      <CardHeader>
        <CardTitle>Marketplaces</CardTitle>
        <CardDescription>
          Each marketplace&apos;s settings and where they come from. {own}{" "}
          {own === 1 ? "has" : "have"} settings of {own === 1 ? "its" : "their"} own.
        </CardDescription>
      </CardHeader>
      <CardContent>
        {sorted.length === 0 ? (
          <p className="text-sm text-muted-foreground">No marketplace is registered yet.</p>
        ) : (
          <div className="overflow-x-auto">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Marketplace</TableHead>
                  <TableHead>{SETTING_LABEL.endpoint}</TableHead>
                  <TableHead>In the global endpoint</TableHead>
                  <TableHead className="text-right">Action</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {sorted.map((row) => {
                  const name = row.name ?? "";
                  const busy = clearing === name;
                  return (
                    <TableRow key={name}>
                      <TableCell className="font-medium">
                        <Link
                          to={`/marketplaces/${encodeURIComponent(name)}/settings`}
                          className="text-primary-text underline-offset-4 hover:underline"
                        >
                          {name}
                        </Link>
                      </TableCell>
                      <TableCell>
                        <ResolvedSetting resolution={row.endpoint} />
                      </TableCell>
                      <TableCell>
                        <ResolvedSetting resolution={row.global} />
                      </TableCell>
                      <TableCell className="text-right">
                        <Button
                          size="sm"
                          variant="outline"
                          disabled={!hasOwnSetting(row) || busy}
                          aria-label={`${clearText(busy)} (${name})`}
                          onClick={() => onUseDefaults(name)}
                        >
                          {clearText(busy)}
                        </Button>
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          </div>
        )}
      </CardContent>
    </Card>
  );
}
