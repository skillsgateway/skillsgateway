import { useState } from "react";
import { Link } from "react-router-dom";
import { toast } from "sonner";
import {
  useBulkMcpSettings,
  useIsAdmin,
  useMcpSettings,
  useMe,
  useSetMcpDefaults,
  type BulkChainResult,
  type McpSettingsRequest,
} from "@/api/queries";
import { toastBulkAnswer } from "@/components/bulk-edit";
import { McpBulkEditor } from "@/components/mcp-bulk-editor";
import {
  McpDefaultsCard,
  McpEndpointsCard,
  McpMarketplacesCard,
} from "@/components/mcp-estate-cards";
import { RoleRequired } from "@/components/role-required";
import { Card, CardContent } from "@/components/ui/card";
import { mcpActionSentence, mcpBulkRequest, type McpAction } from "@/lib/mcp-settings";

const TITLE = "Skills over MCP";
const DESCRIPTION =
  "Approved skills served to MCP clients, beside the git facade: one endpoint for everything, and one per marketplace.";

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
  // Its own observer: a mutate replaces the per-call callbacks of the observer's previous one,
  // so sharing Apply's would drop Apply's result whenever a row is cleared meanwhile.
  const clear = useBulkMcpSettings();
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
    // The promise belongs to this call, so a second row's clear cannot swallow this one's answer.
    clear
      .mutateAsync({ marketplaces: [name], action: "clear", reason: "back to the defaults" })
      .then(
        (answer) => {
          // Even one marketplace can be refused; a refusal that toasts success is a lie.
          if ((answer.failed ?? 0) > 0) {
            toast.error(answer.results?.[0]?.detail ?? `Could not clear ${name}`);
          } else {
            toast.success(`${name} uses the defaults`);
          }
        },
        (error: Error) => toast.error(error.message),
      )
      .finally(() => setClearing((current) => (current === name ? null : current)));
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
