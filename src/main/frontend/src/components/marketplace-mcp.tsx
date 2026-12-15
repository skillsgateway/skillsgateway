import { toast } from "sonner";
import {
  useBulkMcpSettings,
  useMarketplaceMcp,
  useSetMarketplaceMcp,
  type MarketplaceMcp,
  type McpResolution,
  type McpSettingsRequest,
} from "@/api/queries";
import { CopyButton, Snippet } from "@/components/copy-snippet";
import { SegmentedGroup } from "@/components/segmented-group";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import {
  SETTING_LABEL,
  claudeMcpAddCommand,
  onOff,
  sourceText,
  withheldReasonText,
  type McpSettingName,
} from "@/lib/mcp-settings";

const ON_OFF = [
  { value: "on", label: "On" },
  { value: "off", label: "Off" },
] as const;

function SettingControl({
  setting,
  resolution,
  canAdminister,
  disabled,
  onChange,
  onUseDefault,
}: {
  setting: McpSettingName;
  resolution: McpResolution | undefined;
  canAdminister: boolean;
  disabled: boolean;
  onChange: (enabled: boolean) => void;
  onUseDefault: () => void;
}) {
  const hintId = `marketplace-mcp-${setting}`;
  const own = resolution?.source === "marketplace";
  return (
    <div className="space-y-1">
      {canAdminister ? (
        <SegmentedGroup
          label={SETTING_LABEL[setting]}
          value={onOff(resolution?.enabled)}
          options={ON_OFF}
          describedBy={hintId}
          onChange={(next) => !disabled && onChange(next === "on")}
        />
      ) : (
        <>
          <div className="text-sm leading-none font-medium">{SETTING_LABEL[setting]}</div>
          <Badge variant={resolution?.enabled ? "default" : "secondary"}>
            {onOff(resolution?.enabled)}
          </Badge>
        </>
      )}
      <p id={hintId} className="text-xs text-muted-foreground">
        {own ? "Own setting." : `From the ${sourceText(resolution)}.`}{" "}
        {own && canAdminister ? (
          <Button
            variant="link"
            size="xs"
            className="h-auto p-0 text-xs"
            disabled={disabled}
            aria-label={`Use the default for ${SETTING_LABEL[setting].toLowerCase()}`}
            onClick={onUseDefault}
          >
            Use the default
          </Button>
        ) : null}
      </p>
    </div>
  );
}

/**
 * A marketplace's Skills over MCP: its endpoint, the two settings with where each comes from, a
 * client command, and the skills withheld from MCP. An administrator can change the settings; every
 * other role reads them.
 *
 * Presentational, so the states that matter (own setting, inherited, withheld skills, a reader
 * without the role) are stories.
 *
 * @Requirements GW_FACADE_0042
 */
export function McpSettingsCard({
  name,
  view,
  canAdminister,
  pending = false,
  onChange,
  onUseDefault,
}: {
  name: string;
  view: MarketplaceMcp;
  canAdminister: boolean;
  pending?: boolean;
  onChange: (request: McpSettingsRequest) => void;
  onUseDefault: (setting: McpSettingName) => void;
}) {
  // null: the marketplace's index could not be built, which is not the same as nothing withheld.
  const unreadable = view.withheld === null;
  const withheld = view.withheld ?? [];
  return (
    <Card>
      <CardHeader>
        <CardTitle>Skills over MCP</CardTitle>
        <CardDescription>
          How MCP clients reach this marketplace&apos;s approved skills. Plugins, hooks, commands,
          agents and bundled MCP servers are served over git only.
        </CardDescription>
      </CardHeader>
      <CardContent className="space-y-5">
        {view.endpointUrl ? (
          <div className="space-y-1">
            <div className="text-sm font-medium">Endpoint</div>
            <div className="flex items-start gap-2">
              <code
                data-testid="marketplace-mcp-endpoint"
                className="min-w-0 flex-1 rounded-md border bg-muted p-2 font-mono text-sm break-all"
              >
                {view.endpointUrl}
              </code>
              <CopyButton value={view.endpointUrl} label="Copy the MCP endpoint" />
            </div>
          </div>
        ) : (
          <p className="text-xs text-muted-foreground">
            This marketplace has no endpoint of its own while the setting below is off; its skills
            are served only on the global endpoint, if it is included there.
          </p>
        )}

        <div className="grid gap-4 md:grid-cols-2">
          <SettingControl
            setting="endpoint"
            resolution={view.endpoint}
            canAdminister={canAdminister}
            disabled={pending}
            onChange={(enabled) => onChange({ endpoint: enabled })}
            onUseDefault={() => onUseDefault("endpoint")}
          />
          <SettingControl
            setting="global"
            resolution={view.global}
            canAdminister={canAdminister}
            disabled={pending}
            onChange={(enabled) => onChange({ global: enabled })}
            onUseDefault={() => onUseDefault("global")}
          />
        </div>

        {view.endpointUrl ? (
          <div className="space-y-1">
            <Snippet
              title="Connect a client"
              command={claudeMcpAddCommand(name, view.endpointUrl)}
              copyLabel="Copy the MCP client command"
              testId="marketplace-mcp-command"
            />
            <p className="text-xs text-muted-foreground">
              Use a token limited to this marketplace; the same tokens as for git work here.
            </p>
          </div>
        ) : null}

        <div role="group" aria-label="Skills withheld from MCP" className="space-y-2 rounded-md border p-3">
          <p className="text-sm font-medium">
            {unreadable
              ? "Could not read which skills are withheld from MCP"
              : withheld.length === 0
                ? "No skill is withheld from MCP"
                : `${withheld.length} ${withheld.length === 1 ? "skill is" : "skills are"} withheld from MCP`}
          </p>
          <p className="text-xs text-muted-foreground">
            {unreadable
              ? "This marketplace's skills could not be read, so none is served over MCP until they can be. They still work over git."
              : withheld.length === 0
                ? "Every approved skill of this marketplace can be listed over MCP."
                : "These are not listed over MCP, because the extension cannot carry them as they are. They still work over git."}
          </p>
          {withheld.length > 0 ? (
            <ul className="flex flex-wrap gap-1">
              {withheld.map((skill) => (
                <li
                  key={skill.skill}
                  className="rounded-md border bg-muted px-2 py-0.5 text-xs"
                >
                  {skill.skill}: {withheldReasonText(skill.reason)}
                </li>
              ))}
            </ul>
          ) : null}
        </div>
      </CardContent>
    </Card>
  );
}

/**
 * The card wired to the gateway. Nothing is drawn while the gateway does not serve MCP: there is
 * no endpoint to show and no setting that would take effect.
 *
 * @Requirements GW_FACADE_0042
 */
export function MarketplaceMcpCard({
  marketplace,
  canAdminister,
}: {
  marketplace: string;
  canAdminister: boolean;
}) {
  const mcp = useMarketplaceMcp(marketplace);
  const set = useSetMarketplaceMcp(marketplace);
  const bulk = useBulkMcpSettings();

  if (mcp.isError) {
    return (
      <p role="alert" className="text-sm text-destructive">
        {mcp.error.message}
      </p>
    );
  }
  if (!mcp.data?.enabled) return null;

  return (
    <McpSettingsCard
      name={marketplace}
      view={mcp.data}
      canAdminister={canAdminister}
      pending={set.isPending || bulk.isPending}
      onChange={(request) => set.mutate(request, { onError: (error) => toast.error(error.message) })}
      onUseDefault={(setting) =>
        bulk.mutate(
          { marketplaces: [marketplace], action: "clear", settings: [setting], reason: "back to the default" },
          {
            onSuccess: (answer) => {
              if ((answer.failed ?? 0) > 0) {
                toast.error(answer.results?.[0]?.detail ?? `Could not clear ${marketplace}`);
              }
            },
            onError: (error) => toast.error(error.message),
          },
        )
      }
    />
  );
}
