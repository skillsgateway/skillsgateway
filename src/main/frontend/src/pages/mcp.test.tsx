import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { MemoryRouter } from "react-router-dom";
import { expect, test, vi } from "vitest";
import { mcpBulkApplied, mcpSettings } from "@/test/msw-handlers";
import { server } from "@/test/msw-server";
import { McpPage } from "./mcp";

function renderPage() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <McpPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

function asAdmin() {
  server.use(
    http.get("/api/v1/me", () =>
      HttpResponse.json({
        username: "alice",
        roles: [{ role: "admin", source: "config" }],
        claimsTruncated: false,
      }),
    ),
    http.get("/api/v1/mcp/settings", () => HttpResponse.json(mcpSettings)),
  );
}

const rowOf = (name: string) => screen.getByRole("row", { name: new RegExp(name) });

test("a_session_without_the_administrative_role_is_refused_the_page", async () => {
  server.use(
    http.get("/api/v1/me", () => HttpResponse.json({ username: "bob", roles: [], claimsTruncated: false })),
  );
  renderPage();
  expect(await screen.findByRole("alert")).toHaveTextContent("This page needs the administrative role.");
  expect(screen.queryByText("Endpoints")).not.toBeInTheDocument();
});

test("a_gateway_that_does_not_serve_mcp_says_so_instead_of_offering_settings", async () => {
  asAdmin();
  server.use(
    http.get("/api/v1/mcp/settings", () => HttpResponse.json({ enabled: false, marketplaces: [] })),
  );
  renderPage();
  expect(await screen.findByText(/does not serve MCP/)).toBeInTheDocument();
  expect(screen.queryByRole("button", { name: "Review the change" })).not.toBeInTheDocument();
});

/**
 * @SVCs SVC_GW_FACADE_0048
 */
test("each_marketplace_shows_its_two_settings_and_where_each_comes_from", async () => {
  asAdmin();
  renderPage();

  expect(await screen.findByTestId("mcp-global-endpoint")).toHaveTextContent(
    "https://skills.example.com/mcp",
  );
  // Counted from the rows, not stated: two of four are kept out of the global endpoint.
  expect(screen.getByText("2 of 4 marketplaces in the global endpoint")).toBeInTheDocument();

  const inherited = rowOf("corp-marketplace");
  expect(inherited).toHaveTextContent("global default");
  expect(within(inherited).getByRole("button", { name: /Use the defaults/ })).toBeDisabled();

  const own = rowOf("docs-writing");
  expect(own).toHaveTextContent("own setting");
  expect(within(own).getByRole("button", { name: "Use the defaults (docs-writing)" })).toBeEnabled();
});

/**
 * @SVCs SVC_GW_FACADE_0048
 */
test("use_the_defaults_is_a_bulk_clear_of_that_one_marketplace", async () => {
  asAdmin();
  const sent = vi.fn();
  server.use(
    http.post("/api/v1/mcp/settings/bulk", async ({ request }) => {
      sent(await request.json());
      return HttpResponse.json(mcpBulkApplied);
    }),
  );
  renderPage();
  await userEvent.click(await screen.findByRole("button", { name: "Use the defaults (docs-writing)" }));
  await waitFor(() =>
    expect(sent).toHaveBeenCalledWith(
      expect.objectContaining({ marketplaces: ["docs-writing"], action: "clear" }),
    ),
  );
});

test("changing_a_default_sends_only_that_setting", async () => {
  asAdmin();
  const sent = vi.fn();
  server.use(
    http.put("/api/v1/mcp/settings", async ({ request }) => {
      sent(await request.json());
      return HttpResponse.json(mcpSettings);
    }),
  );
  renderPage();
  const group = await screen.findByRole("group", { name: "Included in the global endpoint" });
  await userEvent.click(within(group).getByRole("button", { name: "Off" }));
  await waitFor(() => expect(sent).toHaveBeenCalledWith({ global: false }));
});

/**
 * The review is not a courtesy: it shows each marketplace's setting now and after, and says which
 * would write nothing, before anything is sent. A refusal comes back as an alert.
 *
 * @SVCs SVC_GW_FACADE_0048
 */
test("a_bulk_change_is_reviewed_now_and_after_and_a_refusal_is_reported_as_a_failure", async () => {
  asAdmin();
  const sent = vi.fn();
  server.use(
    http.post("/api/v1/mcp/settings/bulk", async ({ request }) => {
      sent(await request.json());
      return HttpResponse.json(
        {
          ...mcpBulkApplied,
          applied: 1,
          unchanged: 1,
          failed: 1,
          results: [
            { marketplace: "docs-writing", status: "unchanged", detail: "global=false" },
            { marketplace: "partner-marketplace", status: "applied", detail: "global=false" },
            { marketplace: "corp-marketplace", status: "failed", detail: "marketplace 'corp-marketplace' not found" },
          ],
        },
        { status: 207 },
      );
    }),
  );
  renderPage();

  await userEvent.click(await screen.findByRole("checkbox", { name: "docs-writing" }));
  await userEvent.click(screen.getByRole("checkbox", { name: "partner-marketplace" }));
  await userEvent.click(screen.getByRole("checkbox", { name: "corp-marketplace" }));
  await userEvent.type(screen.getByLabelText("Reason (optional)"), "keep it out");
  // "Set it to: Off" is the choice the preview and the request carry.
  const setTo = screen.getByRole("group", { name: "Set it to" });
  expect(within(setTo).getByRole("button", { name: "Off" })).toHaveAttribute("aria-pressed", "true");

  expect(screen.queryByRole("button", { name: "Apply to these marketplaces" })).toBeNull();
  await userEvent.click(screen.getByRole("button", { name: "Review the change" }));

  expect(await screen.findByText("Take 3 marketplaces out of the global endpoint")).toBeInTheDocument();
  expect(
    screen.getByRole("row", { name: /partner-marketplace.*on \(global default\).*off \(own setting\)/ }),
  ).toBeInTheDocument();
  expect(screen.getByText(/docs-writing is already as asked/)).toBeInTheDocument();
  expect(sent).not.toHaveBeenCalled();

  await userEvent.click(screen.getByRole("button", { name: "Apply to these marketplaces" }));
  await waitFor(() =>
    expect(sent).toHaveBeenCalledWith({
      marketplaces: ["corp-marketplace", "docs-writing", "partner-marketplace"],
      action: "set-global",
      value: false,
      reason: "keep it out",
    }),
  );
  const outcome = (await screen.findAllByRole("alert")).find((el) => el.textContent?.includes("refused"));
  expect(outcome).toHaveTextContent("1 refused, 1 applied, 1 already as asked");
  expect(outcome).toHaveTextContent("marketplace 'corp-marketplace' not found");
  expect(outcome).toHaveTextContent(mcpBulkApplied.correlationId ?? "");
});

/** A review of a selection that has since changed would apply something nobody reviewed. */
test("changing_the_selection_closes_the_review_so_nothing_unreviewed_can_be_applied", async () => {
  asAdmin();
  renderPage();
  await userEvent.click(await screen.findByRole("checkbox", { name: "docs-writing" }));
  await userEvent.click(screen.getByRole("button", { name: "Review the change" }));
  expect(screen.getByRole("button", { name: "Apply to these marketplaces" })).toBeInTheDocument();

  await userEvent.click(screen.getByRole("checkbox", { name: "docs-writing" }));

  expect(screen.queryByRole("button", { name: "Apply to these marketplaces" })).toBeNull();
  expect(screen.getByRole("button", { name: "Review the change" })).toBeDisabled();
});

/** In-flight submits stay disabled: no On or Off can be pressed while a change is being saved. */
test("a_default_being_saved_leaves_no_on_or_off_pressable", async () => {
  asAdmin();
  let release: () => void = () => {};
  server.use(
    http.put("/api/v1/mcp/settings", async () => {
      await new Promise<void>((resolve) => (release = resolve));
      return HttpResponse.json(mcpSettings);
    }),
  );
  renderPage();
  const group = await screen.findByRole("group", { name: "Included in the global endpoint" });
  await userEvent.click(within(group).getByRole("button", { name: "Off" }));

  await waitFor(() => expect(within(group).getByRole("button", { name: "On" })).toBeDisabled());
  expect(within(group).getByRole("button", { name: "Off" })).toBeDisabled();
  release();
  await waitFor(() => expect(within(group).getByRole("button", { name: "On" })).toBeEnabled());
});

/** Clearing a row while Apply is in flight must not swallow Apply's result. */
test("clearing_a_row_while_a_bulk_change_is_in_flight_keeps_the_bulk_result", async () => {
  asAdmin();
  let releaseApply: () => void = () => {};
  server.use(
    http.post("/api/v1/mcp/settings/bulk", async ({ request }) => {
      const body = (await request.json()) as { action: string };
      if (body.action === "clear") return HttpResponse.json(mcpBulkApplied);
      await new Promise<void>((resolve) => (releaseApply = resolve));
      return HttpResponse.json(
        {
          ...mcpBulkApplied,
          applied: 0,
          unchanged: 0,
          failed: 1,
          results: [{ marketplace: "partner-marketplace", status: "failed", detail: "refused for the test" }],
        },
        { status: 207 },
      );
    }),
  );
  renderPage();
  await userEvent.click(await screen.findByRole("checkbox", { name: "partner-marketplace" }));
  await userEvent.click(screen.getByRole("button", { name: "Review the change" }));
  await userEvent.click(screen.getByRole("button", { name: "Apply to these marketplaces" }));

  await userEvent.click(screen.getByRole("button", { name: "Use the defaults (docs-writing)" }));
  releaseApply();

  await waitFor(() =>
    expect(
      screen.getAllByRole("alert").some((el) => el.textContent?.includes("refused for the test")),
    ).toBe(true),
  );
});
