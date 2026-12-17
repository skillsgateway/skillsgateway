import { MemoryRouter } from "react-router-dom";
import type { Meta, StoryObj } from "@storybook/react-vite";
import { expect, userEvent, within } from "storybook/test";
import { mcpBulkApplied, mcpSettings } from "@/test/msw-handlers";
import { McpBulkEditor } from "@/components/mcp-bulk-editor";
import { McpDefaultsCard, McpEndpointsCard, McpMarketplacesCard } from "@/components/mcp-estate-cards";

const meta = {
  title: "Configuration/SkillsOverMcp",
  decorators: [
    (Story) => (
      <MemoryRouter>
        <div className="space-y-6">
          <Story />
        </div>
      </MemoryRouter>
    ),
  ],
} satisfies Meta;

export default meta;

const ROWS = mcpSettings.marketplaces ?? [];

/** The global endpoint with its copy control, and the estate counted from the rows. */
export const Endpoints: StoryObj = {
  render: () => <McpEndpointsCard settings={mcpSettings} />,
  play: async ({ canvasElement }) => {
    const canvas = within(canvasElement);
    await expect(canvas.getByTestId("mcp-global-endpoint")).toHaveTextContent("https://skills.example.com/mcp");
    await expect(canvas.getByRole("button", { name: "Copy the global endpoint" })).toBeVisible();
    await expect(canvas.getByText("2 of 4 marketplaces in the global endpoint")).toBeVisible();
  },
};

/** The two defaults: what a marketplace without a setting of its own gets. */
export const Defaults: StoryObj = {
  render: () => <McpDefaultsCard defaults={mcpSettings.defaults} onChange={() => {}} />,
  play: async ({ canvasElement }) => {
    const canvas = within(canvasElement);
    const group = canvas.getByRole("group", { name: "Endpoint of its own" });
    await expect(within(group).getByRole("button", { name: "On" })).toHaveAttribute("aria-pressed", "true");
  },
};

/** Each marketplace's two settings with their source; *Use the defaults* only where one is its own. */
export const Marketplaces: StoryObj = {
  render: () => <McpMarketplacesCard rows={ROWS} onUseDefaults={() => {}} />,
  play: async ({ canvasElement }) => {
    const canvas = within(canvasElement);
    await expect(canvas.getByRole("button", { name: "Use the defaults (corp-marketplace)" })).toBeDisabled();
    await expect(canvas.getByRole("button", { name: "Use the defaults (docs-writing)" })).toBeEnabled();
  },
};

export const NoMarketplaces: StoryObj = {
  render: () => <McpMarketplacesCard rows={[]} onUseDefaults={() => {}} />,
  play: async ({ canvasElement }) => {
    await expect(within(canvasElement).getByText("No marketplace is registered yet.")).toBeVisible();
  },
};

/** The review step: Now and After for every marketplace, and which ones would write nothing. */
export const BulkReview: StoryObj = {
  render: () => <McpBulkEditor rows={ROWS} defaults={mcpSettings.defaults} onApply={() => {}} />,
  play: async ({ canvasElement }) => {
    const canvas = within(canvasElement);
    const review = canvas.getByRole("button", { name: "Review the change" });
    await expect(review).toBeDisabled();
    await expect(canvas.getByText("Select at least one marketplace to continue.")).toBeVisible();

    await userEvent.click(canvas.getByRole("checkbox", { name: "All marketplaces" }));
    await userEvent.type(canvas.getByLabelText("Reason (optional)"), "Keep it out of the global endpoint");
    await userEvent.click(review);

    await expect(await canvas.findByText("Take 4 marketplaces out of the global endpoint")).toBeVisible();
    await expect(canvas.getByRole("columnheader", { name: "Now" })).toBeVisible();
    await expect(canvas.getByRole("columnheader", { name: "After" })).toBeVisible();
    await expect(canvas.getByText(/docs-writing, experimental-hooks are already as asked/)).toBeVisible();
    await expect(canvas.getByRole("button", { name: "Apply to these marketplaces" })).toBeEnabled();
  },
};

/** One marketplace was refused: an alert that leads with the failure and carries the correlation id. */
export const BulkPartialFailure: StoryObj = {
  render: () => (
    <McpBulkEditor
      rows={ROWS}
      defaults={mcpSettings.defaults}
      onApply={() => {}}
      result={{
        ...mcpBulkApplied,
        applied: 1,
        unchanged: 1,
        failed: 1,
        results: [
          { marketplace: "docs-writing", status: "unchanged", detail: "global=false" },
          { marketplace: "partner-marketplace", status: "applied", detail: "global=false" },
          { marketplace: "corp-marketplace", status: "failed", detail: "marketplace 'corp-marketplace' not found" },
        ],
      }}
    />
  ),
  play: async ({ canvasElement }) => {
    const alert = within(canvasElement).getByRole("alert");
    await expect(alert).toHaveTextContent("1 refused, 1 applied, 1 already as asked");
    await expect(alert).toHaveTextContent("marketplace 'corp-marketplace' not found");
  },
};
