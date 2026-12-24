/**
 * How the Skills over MCP settings read, and what a bulk change would do to them.
 *
 * Like the vetting overrides, this states a marketplace's **own** setting and never resolves one:
 * the gateway decides what a marketplace effectively gets, and a second copy of that rule here
 * could disagree with it.
 *
 * @Requirements GW_FACADE_0042
 */
import type {
  McpBulkChange,
  McpMarketplaceRow,
  McpResolution,
  McpSettings,
  McpWithheldSkill,
} from "@/api/queries";
import { marketplaceCount, planChanges, type Change } from "@/lib/bulk-change";
import { onOff } from "@/lib/on-off";

export type McpSettingName = "endpoint" | "global";

export const SETTING_LABEL: Record<McpSettingName, string> = {
  endpoint: "Endpoint of its own",
  global: "Included in the global endpoint",
};

const SOURCE_LABEL: Record<NonNullable<McpResolution["source"]>, string> = {
  marketplace: "own setting",
  global: "global default",
  default: "built-in default",
};

export function sourceText(resolution: McpResolution | undefined): string {
  return resolution?.source ? SOURCE_LABEL[resolution.source] : "built-in default";
}

/** "on (global default)": the value and where it comes from, never the value alone. */
function resolutionText(resolution: McpResolution | undefined): string {
  return `${onOff(resolution?.enabled)} (${sourceText(resolution)})`;
}

/** Whether the marketplace has a setting scoped to it, which is what *Use the defaults* removes. */
export function hasOwnSetting(row: Pick<McpMarketplaceRow, "endpoint" | "global">): boolean {
  return row.endpoint?.source === "marketplace" || row.global?.source === "marketplace";
}

/** The three things a bulk MCP change can do. */
export type McpAction =
  | { kind: "set-endpoint"; value: boolean }
  | { kind: "set-global"; value: boolean }
  | { kind: "clear" };

export function mcpActionSentence(action: McpAction, count: number): string {
  const scope = marketplaceCount(count);
  switch (action.kind) {
    case "set-endpoint":
      return action.value
        ? `Give ${scope} an endpoint of their own`
        : `Take away the endpoint of their own from ${scope}`;
    case "set-global":
      return action.value
        ? `Put ${scope} in the global endpoint`
        : `Take ${scope} out of the global endpoint`;
    case "clear":
      return `Use the defaults for ${scope}`;
  }
}

/** The request body for an action; the reason is sent only when it says something. */
export function mcpBulkRequest(
  marketplaces: string[],
  action: McpAction,
  reason: string,
): McpBulkChange {
  return {
    marketplaces,
    action: action.kind,
    ...(action.kind === "clear" ? {} : { value: action.value }),
    ...(reason.trim() ? { reason: reason.trim() } : {}),
  };
}

/**
 * Now and After for each chosen marketplace, in terms of what the request writes. Setting a
 * value always writes an own setting, so a marketplace is unchanged only when it already holds
 * that very setting.
 */
export function mcpPlannedChanges(
  selected: string[],
  rows: McpMarketplaceRow[],
  defaults: McpSettings["defaults"],
  action: McpAction,
): Change[] {
  return planChanges(
    selected,
    rows,
    (row) => row.name,
    (_marketplace, row) => {
      if (action.kind === "clear") {
        const own = (["endpoint", "global"] as const).filter(
          (setting) => row?.[setting]?.source === "marketplace",
        );
        return {
          before:
            own.length === 0
              ? "no settings of its own"
              : own.map((setting) => `${setting}: ${resolutionText(row?.[setting])}`).join(", "),
          after:
            own.length === 0
              ? "no settings of its own, nothing to clear"
              : own
                  .map((setting) => `${setting}: ${resolutionText(defaults?.[setting])}`)
                  .join(", "),
        };
      }
      const setting = action.kind === "set-endpoint" ? "endpoint" : "global";
      return {
        before: resolutionText(row?.[setting]),
        after: `${onOff(action.value)} (own setting)`,
      };
    },
  );
}

/**
 * The marketplaces in a plan that already hold exactly what the action would write. A bulk change
 * sets values only, so a marketplace holding the value is left alone whatever note it carries: the
 * gateway's bulk path compares the value and nothing else, which is what keeps "writes nothing" true.
 */
export function alreadyAsAsked(
  selected: string[],
  rows: McpMarketplaceRow[],
  action: McpAction,
): string[] {
  if (action.kind === "clear") {
    return selected.filter((name) => !rows.some((row) => row.name === name && hasOwnSetting(row)));
  }
  const setting = action.kind === "set-endpoint" ? "endpoint" : "global";
  return selected.filter((name) => {
    const current = rows.find((row) => row.name === name)?.[setting];
    return current?.source === "marketplace" && current.enabled === action.value;
  });
}

const WITHHELD_REASON: Record<NonNullable<McpWithheldSkill["reason"]>, string> = {
  "too-many-files": "more than 512 files",
  "too-large": "larger than 16 MiB",
  "name-mismatch": "name differs from its directory or breaks the naming rules",
  "invalid-frontmatter": "frontmatter without a name and a description, or that cannot be written as JSON",
  "uri-collision": "its address collides with another skill's",
  "index-limit": "it is past the snapshot's limit of 1000 skills or 256 MiB of files",
  "invalid-path": "a file name a skill address cannot carry (a space, %, or a non-ASCII character)",
};

export function withheldReasonText(reason: McpWithheldSkill["reason"]): string {
  return reason ? WITHHELD_REASON[reason] : "not served";
}

/**
 * The Claude Code command that adds an MCP endpoint. The token is read at a prompt that does not
 * echo it, as the wizard's git step reads it, so it is in neither the command nor the shell
 * history; the prompt is a separate `printf` because `read -p` means something else in zsh.
 */
export function claudeMcpAddCommand(name: string, url: string): string {
  return (
    `printf 'Token: ' && read -rs SGW_TOKEN && echo && ` +
    `claude mcp add --transport http ${name} ${url} --header "Authorization: Bearer $SGW_TOKEN"; ` +
    `unset SGW_TOKEN`
  );
}
