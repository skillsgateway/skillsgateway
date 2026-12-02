import tailwindcss from "@tailwindcss/vite";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { storybookTest } from '@storybook/addon-vitest/vitest-plugin';
import { playwright } from '@vitest/browser-playwright';
const dirname = path.dirname(fileURLToPath(import.meta.url));

/** Both Storybook projects run every story in real chromium; `visual` adds screenshot comparison. */
function storybookProject(name: string, extra: { setupFiles?: string[]; api?: { port: number; strictPort: boolean }; browser?: Record<string, unknown> } = {}) {
  return {
      extends: true,
      // Dependencies that only some stories import. Left to Vite's on-demand discovery, a cold
      // cache (every CI run) finds them while tests are already running, re-optimizes, reloads the
      // page under a running file and fails it ("Vite unexpectedly reloaded a test", see #103).
      // Listing them makes the first optimization pass complete. Vite names any new late arrival
      // in its log, so extend this list from that message when a story adds a dependency.
      optimizeDeps: {
        include: [
          "@base-ui/react/separator",
          "@base-ui/react/tabs",
          "@hookform/resolvers/zod",
          "@tanstack/react-table",
          "react-hook-form",
          "zod"
        ]
      },
      plugins: [
      // Without it, index.css reaches the browser unprocessed: stories render unstyled, and axe's
      // colour-contrast rule judges browser defaults instead of the portal's theme.
      tailwindcss(),
      // The plugin will run tests for the stories defined in your Storybook config
      // See options at: https://storybook.js.org/docs/next/writing-tests/integrations/vitest-addon#storybooktest
      storybookTest({
        configDir: path.join(dirname, '.storybook')
      })],
      test: {
        name,
        ...extra,
        setupFiles: ["./.storybook/vitest.setup.ts", ...(extra.setupFiles ?? [])],
        browser: {
          ...extra.browser,
          enabled: true,
          headless: true,
          // Raised from the 30s default while this project still ran inside
          // `mvnw verify` on a starved CI runner (#103); kept because waiting
          // longer costs nothing when the browser starts promptly.
          connectTimeout: 120_000,
          provider: playwright({}),
          instances: [{
            browser: 'chromium'
          }]
        }
      }
    };
}

// More info at: https://storybook.js.org/docs/next/writing-tests/integrations/vitest-addon
export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: {
      "@": new URL("./src", import.meta.url).pathname
    }
  },
  test: {
    reporters: ["default", "junit"],
    // Top-level (not in the junit reporter's options) so `pnpm test:stories`
    // can redirect its report with --outputFile.junit and never clobber the
    // unit report that the traceability gate consumes.
    outputFile: {
      junit: "test-results/vitest-junit.xml"
    },
    projects: [{
      extends: true,
      test: {
        name: 'unit',
        environment: "jsdom",
        setupFiles: ["./src/test/setup.ts"],
        include: ["src/**/*.test.{ts,tsx}"],
        css: false
      }
    },
    storybookProject("storybook"),
    // Visual regression: the same stories, captured and compared with visual/baselines/. Run only
    // through `pnpm test:visual` (scripts/visual.sh), inside the pinned Playwright container.
    storybookProject("visual", {
      setupFiles: ["./.storybook/visual.setup.ts"],
      // Some stories print the page's own address (the setup wizard's clone URLs), so the browser
      // server's port is part of the pixels: pinned, and refused rather than moved if it is taken.
      api: { port: 23399, strictPort: true },
      browser: {
        expect: {
          toMatchScreenshot: {
            resolveScreenshotPath: ({ testFileDirectory, testFileName, arg, browserName, platform, ext }) =>
              path.join(dirname, "visual/baselines", testFileDirectory, testFileName, `${arg}-${browserName}-${platform}${ext}`),
          },
        },
      },
    })]
  }
});
