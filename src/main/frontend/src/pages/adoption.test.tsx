import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { expect, test } from "vitest";
import { loadsReport } from "@/test/msw-handlers";
import { server } from "@/test/msw-server";
import { AdoptionPage } from "./adoption";

function renderPage() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <AdoptionPage />
    </QueryClientProvider>,
  );
}

test("adoption_report_shows_marketplace_totals_and_the_per_sha_breakdown", async () => {
  renderPage();
  // The marketplace card carries the window totals... (the name also appears in the staleness
  // table below, so the assertion is on presence, not uniqueness)
  expect((await screen.findAllByText("corp-marketplace")).length).toBeGreaterThan(0);
  // The window total appears twice on purpose: the page-level chip and the card's chip.
  expect(screen.getAllByText("14")).toHaveLength(2);
  // ...and the breakdown marks the served tip current and the older SHA superseded.
  const tipRow = screen.getByRole("row", { name: /aaaabbbbcccc.*current/ });
  expect(tipRow).toBeInTheDocument();
  const oldRow = screen.getByRole("row", { name: /111122223333.*superseded/ });
  expect(oldRow).toBeInTheDocument();
});

test("stale_identities_show_the_served_tip_or_that_the_marketplace_stopped_serving", async () => {
  renderPage();
  const behindTheTip = await screen.findByRole("row", { name: /team-payments/ });
  expect(behindTheTip).toHaveTextContent("aaaabbbbcccc");
  // A retracted marketplace has no tip: the row says so instead of showing a SHA.
  const retracted = screen.getByRole("row", { name: /ci-runner/ });
  expect(retracted).toHaveTextContent("not serving");
});

test("window_selection_is_a_pressed_button_group_defaulting_to_30_days", async () => {
  const user = userEvent.setup();
  renderPage();
  const thirty = await screen.findByRole("button", { name: "30 days" });
  expect(thirty).toHaveAttribute("aria-pressed", "true");
  const seven = screen.getByRole("button", { name: "7 days" });
  expect(seven).toHaveAttribute("aria-pressed", "false");
  await user.click(seven);
  expect(seven).toHaveAttribute("aria-pressed", "true");
  expect(thirty).toHaveAttribute("aria-pressed", "false");
});

test("empty_ledger_and_no_stale_identities_render_explicit_empty_states", async () => {
  server.use(
    http.get("/api/v1/adoption", () => HttpResponse.json([])),
    http.get("/api/v1/adoption/staleness", () => HttpResponse.json([])),
  );
  renderPage();
  expect(await screen.findByText(/No fetches in the last 30 days/)).toBeInTheDocument();
  expect(screen.getByText("Every identity is on the served tip.")).toBeInTheDocument();
});

test("a_failing_report_renders_an_alert_not_a_blank_page", async () => {
  server.use(http.get("/api/v1/adoption", () => HttpResponse.json({}, { status: 500 })));
  renderPage();
  expect(await screen.findByRole("alert")).toBeInTheDocument();
});

test("skill_presence_states_what_it_measures_above_the_table_and_lists_unresolvable_snapshots", async () => {
  renderPage();
  expect(await screen.findByText(/Presence, not invocation/)).toBeInTheDocument();
  const row = screen.getByRole("row", { name: /code-review.*toolkit/ });
  expect(row).toHaveTextContent("3");
  expect(screen.getByText("Content not resolvable")).toBeInTheDocument();
  expect(screen.getByText("555566667777")).toBeInTheDocument();
});

test("no_delivered_skills_render_an_explicit_presence_empty_state", async () => {
  server.use(
    http.get("/api/v1/adoption/presence", () =>
      HttpResponse.json({ measure: "presence", statement: "s", skills: [], unresolved: [] }),
    ),
  );
  renderPage();
  expect(await screen.findByText(/No skills delivered yet/)).toBeInTheDocument();
});

test("a_failing_presence_report_renders_an_alert", async () => {
  server.use(http.get("/api/v1/adoption/presence", () => HttpResponse.json({}, { status: 500 })));
  renderPage();
  expect(await screen.findByRole("alert")).toBeInTheDocument();
});

/**
 * Loads appear per skill under their own heading, beside presence and not as it, and the caveats
 * are the ones the API sent, shown on the page.
 *
 * @SVCs SVC_GW_OBSERVABILITY_0011
 */
test("loads_over_mcp_are_shown_per_skill_with_the_apis_four_caveats_on_the_page", async () => {
  server.use(http.get("/api/v1/adoption/loads", () => HttpResponse.json(loadsReport)));
  renderPage();

  const heading = await screen.findByRole("heading", { name: "Skill loads over MCP" });
  const section = heading.closest("section") as HTMLElement;
  const row = await within(section).findByRole("row", { name: /api-review.*platform-skills.*1240/ });
  expect(row).toBeInTheDocument();
  expect(screen.getByRole("heading", { name: "Skill presence" })).toBeInTheDocument();

  const note = within(section).getByRole("note");
  expect(note).toHaveTextContent("What a load is, and is not");
  expect(within(note).getAllByRole("listitem")).toHaveLength(4);
  for (const caveat of loadsReport.caveats ?? []) {
    expect(note).toHaveTextContent(caveat);
  }
});

test("a_window_with_no_loads_says_so_and_still_shows_the_caveats", async () => {
  renderPage();
  expect(await screen.findByText(/No skill was loaded over MCP in the last 30 days/)).toBeInTheDocument();
  expect(screen.getByText("What a load is, and is not")).toBeInTheDocument();
});

test("switching_the_window_asks_for_loads_in_that_window", async () => {
  const asked: string[] = [];
  server.use(
    http.get("/api/v1/adoption/loads", ({ request }) => {
      asked.push(new URL(request.url).searchParams.get("days") ?? "");
      return HttpResponse.json(loadsReport);
    }),
  );
  renderPage();
  await userEvent.click(await screen.findByRole("button", { name: "7 days" }));
  await waitFor(() => expect(asked).toContain("7"));
});
