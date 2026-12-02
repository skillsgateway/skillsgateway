/**
 * Visual regression for every story: after a story renders (and its play function passes), the
 * page is captured at phone and desktop width, in the light and the dark theme, and compared with
 * the committed baseline under `visual/baselines/`.
 *
 * Runs only in the `visual` Vitest project, and only inside the pinned Playwright container
 * (`pnpm test:visual`), because font rasterisation differs between operating systems: a baseline
 * made on one machine is only comparable with a capture made on the same image. CI runs the same
 * script, so a contributor's local run and CI agree pixel for pixel.
 *
 * A story pinned with `parameters: { theme: "dark" }` is captured in the dark theme only.
 * A story opts out with `parameters: { visual: false }` (for content that cannot be made
 * deterministic, which should be rare: fix the clock or the data instead).
 */
import { afterEach, expect } from "vitest";
import { page } from "vitest/browser";

const MODES = [
  { name: "desktop-light", width: 1280, height: 800, dark: false },
  { name: "desktop-dark", width: 1280, height: 800, dark: true },
  { name: "phone-light", width: 390, height: 844, dark: false },
  { name: "phone-dark", width: 390, height: 844, dark: true },
] as const;

type StoryContext = { story?: { parameters?: Record<string, unknown> } };

const nextFrame = () => new Promise((resolve) => requestAnimationFrame(() => resolve(undefined)));

afterEach(async (ctx) => {
  const story = (ctx as unknown as StoryContext).story;
  if (!story || story.parameters?.visual === false || ctx.task.result?.state === "fail") return;

  const slug = ctx.task.name.replace(/[^\w-]+/g, "-").replace(/^-|-$/g, "");
  const root = document.documentElement;
  const wasDark = root.classList.contains("dark");
  try {
    // A story pinned to the dark theme (`parameters: { theme: "dark" }`) is captured in that theme
    // only; every other story in both.
    const modes = story.parameters?.theme === "dark" ? MODES.filter((m) => m.dark) : MODES;
    for (const mode of modes) {
      await page.viewport(mode.width, mode.height);
      root.classList.toggle("dark", mode.dark);
      await document.fonts.ready;
      await nextFrame();
      await expect.element(page.elementLocator(document.body)).toMatchScreenshot(`${slug}-${mode.name}`, {
        screenshotOptions: { animations: "disabled", caret: "hide" },
      });
    }
  } finally {
    root.classList.toggle("dark", wasDark);
  }
});
