import type { Meta, StoryObj } from "@storybook/react-vite";
import { expect, within } from "storybook/test";
import { marketplaceMcp } from "@/test/msw-handlers";
import { McpSettingsCard } from "./marketplace-mcp";

const meta = {
  title: "Marketplaces/McpSettingsCard",
  component: McpSettingsCard,
  args: {
    name: "corp-marketplace",
    view: marketplaceMcp,
    canAdminister: true,
    onChange: () => {},
    onUseDefault: () => {},
  },
} satisfies Meta<typeof McpSettingsCard>;

export default meta;
type Story = StoryObj<typeof meta>;

/** An own setting beside an inherited one, a client command, and two skills withheld. */
export const Administrator: Story = {
  play: async ({ canvasElement }) => {
    const canvas = within(canvasElement);
    await expect(canvas.getByTestId("marketplace-mcp-endpoint")).toHaveTextContent("/mcp/corp-marketplace");
    await expect(canvas.getByTestId("marketplace-mcp-command")).toHaveTextContent("claude mcp add --transport http");
    await expect(canvas.getByText("From the global default.")).toBeVisible();
    await expect(canvas.getByRole("button", { name: "Use the default for included in the global endpoint" })).toBeVisible();
    await expect(canvas.getByText("2 skills are withheld from MCP")).toBeVisible();
  },
};

/** Every other role reads the values; nothing offers to change them. */
export const Reader: Story = {
  args: { canAdminister: false },
  play: async ({ canvasElement }) => {
    const canvas = within(canvasElement);
    await expect(canvas.queryByRole("button", { name: "On" })).toBeNull();
    await expect(canvas.queryByRole("button", { name: /Use the default/ })).toBeNull();
    await expect(canvas.getByTestId("marketplace-mcp-endpoint")).toBeVisible();
  },
};

/** A marketplace nobody has opted in: nothing withheld, and both settings off by the built-in default. */
export const NothingWithheld: Story = {
  args: {
    view: {
      ...marketplaceMcp,
      endpointUrl: null,
      endpoint: { enabled: false, source: "default" },
      global: { enabled: false, source: "default" },
      withheld: [],
    },
  },
  play: async ({ canvasElement }) => {
    const canvas = within(canvasElement);
    await expect(canvas.getByText("No skill is withheld from MCP")).toBeVisible();
    await expect(canvas.getAllByText("From the built-in default.")).toHaveLength(2);
  },
};

/** Its own endpoint is off: the card says where the skills are served instead. */
export const NoEndpointOfItsOwn: Story = {
  args: {
    view: { ...marketplaceMcp, endpointUrl: null, endpoint: { enabled: false, source: "marketplace" } },
  },
  play: async ({ canvasElement }) => {
    await expect(within(canvasElement).getByText(/has no endpoint of its own/)).toBeVisible();
  },
};

/** Two skills that would share an address: said as that, not as a naming fault. */
export const UriCollision: Story = {
  args: {
    view: {
      ...marketplaceMcp,
      withheld: [{ skill: "bar", reason: "uri-collision" }],
    },
  },
  play: async ({ canvasElement }) => {
    await expect(
      within(canvasElement).getByText("bar: its address collides with another skill's"),
    ).toBeVisible();
  },
};

/** The index could not be built: not "nothing withheld". */
export const WithheldUnreadable: Story = {
  args: { view: { ...marketplaceMcp, withheld: null } },
  play: async ({ canvasElement }) => {
    const canvas = within(canvasElement);
    await expect(canvas.getByText("Could not read which skills are withheld from MCP")).toBeVisible();
    await expect(canvas.queryByText("No skill is withheld from MCP")).toBeNull();
  },
};
