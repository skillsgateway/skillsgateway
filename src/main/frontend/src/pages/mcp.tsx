import { useEffect, useMemo, useState } from "react";
import { Link } from "react-router-dom";
import { toast } from "sonner";
import {
  useBulkMcpSettings,
  useIsAdmin,
  useMcpSettings,
  useMe,
  useSetMcpDefaults,
  type BulkChainResult,
  type McpMarketplaceRow,
  type McpResolution,
  type McpSettings,
  type McpSettingsRequest,
} from "@/api/queries";
import {
  BulkMarketplacePicker,
  BulkReasonField,
  BulkResult,
  BulkReview,
  toastBulkAnswer,
} from "@/components/bulk-edit";
import { CopyButton } from "@/components/copy-snippet";
import { RoleRequired } from "@/components/role-required";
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
  SETTING_LABEL,
  alreadyAsAsked,
  hasOwnSetting,
  mcpActionSentence,
  mcpBulkRequest,
  mcpPlannedChanges,
  onOff,
  sourceText,
  type McpAction,
  type McpSettingName,
} from "@/lib/mcp-settings";

const TITLE = "Skills over MCP";
const DESCRIPTION =
  "Approved skills served to MCP clients, beside the git facade: one endpoint for everything, and one per marketplace.";

const ON_OFF = [
  { value: "on", label: "On" },
  { value: "off", label: "Off" },
] as const;

/**
 * Governing Skills over MCP across the estate: the global endpoint, the two defaults, every
 * marketplace's settings with where they come from, and one change applied to many at once.
 *
 * Administrator-only, and offered in the sidebar only while the gateway serves MCP. The server
 * refuses each read and write independently, which is what actually protects them.
 *
 * @Requirements GW_FACADE_0042
 */
export function McpPage() {
  const me = useMe();
  const isAdmin = useIsAdmin();
  if (me.isLoading) {
    return <p className="text-sm text-muted-foreground">Loading…</p>;
  }
  if (!isAdmin) {
    return (
      <RoleRequired role="admin" title={TITLE} description={DESCRIPTION}>
        Whether a marketplace is reachable over MCP, and on which endpoint, is decided here, so
        neither the settings nor their values are shown to marketplace-scoped approvers or to
        auditors. A marketplace&apos;s own endpoint and its skills are on its Settings tab in{" "}
        <Link to="/marketplaces" className="font-medium text-primary-text underline-offset-4 hover:underline">
          Marketplaces
        </Link>
        .
      </RoleRequired>
    );
  }
  return <McpGovernance />;
}

function PageHeading() {
  return (
    <div className="space-y-1">
      <h1 className="text-2xl font-semibold">{TITLE}</h1>
      <p className="text-sm text-muted-foreground">{DESCRIPTION}</p>
    </div>
  );
}

function McpGovernance() {
  const settings = useMcpSettings();
  const defaults = useSetMcpDefaults();
  const bulk = useBulkMcpSettings();
  const [result, setResult] = useState<BulkChainResult | null>(null);
  const [clearing, setClearing] = useState<string | null>(null);

  if (settings.isLoading) {
    return <p className="text-sm text-muted-foreground">Loading…</p>;
  }
  if (settings.isError || !settings.data) {
    return (
      <div className="space-y-6">
        <PageHeading />
        <p role="alert" className="text-sm text-destructive">
          {settings.error?.message ?? "Could not read the settings."}
        </p>
      </div>
    );
  }
  const view = settings.data;
  if (!view.enabled) {
    return (
      <div className="space-y-6">
        <PageHeading />
        <Card>
          <CardContent className="py-6 text-sm text-muted-foreground">
            This gateway does not serve MCP. An operator turns it on with{" "}
            <code className="font-mono">skills-gateway.mcp.enabled</code>; until then there is
            nothing to set here.
          </CardContent>
        </Card>
      </div>
    );
  }

  const setDefault = (request: McpSettingsRequest) =>
    defaults.mutate(request, { onError: (error) => toast.error(error.message) });

  const useDefaults = (name: string) => {
    setClearing(name);
    bulk.mutate(
      { marketplaces: [name], action: "clear", reason: "back to the defaults" },
      {
        onSettled: () => setClearing(null),
        onSuccess: (answer) => {
          // Even one marketplace can be refused; a refusal that toasts success is a lie.
          if ((answer.failed ?? 0) > 0) {
            toast.error(answer.results?.[0]?.detail ?? `Could not clear ${name}`);
          } else {
            toast.success(`${name} uses the defaults`);
          }
        },
        onError: (error) => toast.error(error.message),
      },
    );
  };

  const apply = (action: McpAction, marketplaces: string[], reason: string) => {
    setResult(null);
    bulk.mutate(mcpBulkRequest(marketplaces, action, reason), {
      onSuccess: (answer) => {
        setResult(answer);
        toastBulkAnswer(answer, marketplaces.length, mcpActionSentence(action, marketplaces.length));
      },
      onError: (error) => toast.error(error.message),
    });
  };

  const rows = view.marketplaces ?? [];
  return (
    <div className="space-y-6">
      <PageHeading />
      <McpEndpointsCard settings={view} />
      <McpDefaultsCard defaults={view.defaults} pending={defaults.isPending} onChange={setDefault} />
      <McpMarketplacesCard rows={rows} clearing={clearing} onUseDefaults={useDefaults} />
      <McpBulkEditor
        rows={rows}
        defaults={view.defaults}
        onApply={apply}
        pending={bulk.isPending}
        result={result}
      />
    </div>
  );
}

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
export function ResolvedSetting({ resolution }: { resolution: McpResolution | undefined }) {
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
        <BulkMarketplacePicker names={names} selected={selected} onChange={setSelected} />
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
