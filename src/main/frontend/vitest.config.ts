import tailwindcss from "@tailwindcss/vite";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { storybookTest } from '@storybook/addon-vitest/vitest-plugin';
import { playwright } from '@vitest/browser-playwright';
const dirname = path.dirname(fileURLToPath(import.meta.url));

/** The visual project's browser server port, pinned: see `api` on the project below. */
const VISUAL_PORT = 23399;

/**
 * Where the `visual` project's browser lives: the Playwright container that
 * .storybook/visual.global-setup.ts starts, which fills in the endpoint before any browser opens.
 * The browser reaches the host's Vite server, and only that port of the host, as localhost.
 */
const visualBrowser = ((globalThis as { __sgwVisualBrowser?: { wsEndpoint: string; exposeNetwork: string } })
  .__sgwVisualBrowser ??= { wsEndpoint: "", exposeNetwork: `localhost:${VISUAL_PORT},127.0.0.1:${VISUAL_PORT}` });

/** Both Storybook projects run every story in real chromium; `visual` adds screenshot comparison. */
function storybookProject(name: string, extra: { globalSetup?: string[]; provider?: ReturnType<typeof playwright>; setupFiles?: string[]; api?: { port: number; strictPort: boolean }; browser?: Record<string, unknown> } = {}) {
  const { provider, browser, setupFiles = [], ...rest } = extra;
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
        ...rest,
        setupFiles: ["./.storybook/vitest.setup.ts", ...setupFiles],
        browser: {
          ...browser,
          enabled: true,
          headless: true,
          // Raised from the 30s default while this project still ran inside
          // `mvnw verify` on a starved CI runner (#103); kept because waiting
          // longer costs nothing when the browser starts promptly.
          connectTimeout: 120_000,
          provider: provider ?? playwright({}),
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
        include: ["src/**/*.test.{ts,tsx}", "scripts/**/*.test.mjs"],
        css: false
      }
    },
    storybookProject("storybook"),
    // Visual regression: the same stories, captured in the pinned Playwright container (started by
    // Testcontainers) and compared with visual/baselines/. Needs Docker or Podman.
    storybookProject("visual", {
      globalSetup: ["./.storybook/visual.global-setup.ts"],
      provider: playwright({ connectOptions: visualBrowser }),
      setupFiles: ["./.storybook/visual.setup.ts"],
      // Some stories print the page's own address (the setup wizard's clone URLs), so the browser
      // server's port is part of the pixels: pinned, and refused rather than moved if it is taken.
      // Vitest takes a server driven by a remote browser for one exposed to the network and turns
      // file writes off, which leaves a new or mismatched story with no image to adopt. The
      // browser reaches only this port, through Playwright's exposeNetwork tunnel, and writes
      // only screenshots.
      api: { port: VISUAL_PORT, strictPort: true, allowWrite: true, allowExec: false },
      browser: {
        expect: {
          toMatchScreenshot: {
            // No platform in the names: every capture comes from the Linux container, whatever OS
            // runs Vitest, so a macOS or Windows run compares with the same files as CI.
            resolveScreenshotPath: ({ testFileDirectory, testFileName, arg, browserName, ext }) =>
              path.join(dirname, "visual/baselines", testFileDirectory, testFileName, `${arg}-${browserName}${ext}`),
            resolveDiffPath: ({ root, attachmentsDir, testFileDirectory, testFileName, arg, browserName, ext }) =>
              path.join(root, attachmentsDir, testFileDirectory, testFileName, `${arg}-${browserName}${ext}`),
          },
        },
      },
    })]
  }
});
