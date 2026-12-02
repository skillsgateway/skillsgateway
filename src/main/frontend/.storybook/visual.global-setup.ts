/**
 * Global setup of the `visual` project: starts the browser for the screenshots in the Playwright
 * container that matches the `playwright` version in package.json, through Testcontainers.
 *
 * Font rasterisation differs between operating systems, so baselines are only comparable when
 * every capture comes from the same image. Vitest stays on the host and drives that browser over
 * Playwright's remote protocol; `exposeNetwork: "<loopback>"` (set in vitest.config.ts) lets the
 * browser reach the host's Vite server as localhost. Works with Docker, and with Podman set up
 * as described in docs/manual/guides/local-development.md.
 */
import { readFileSync, existsSync } from "node:fs";
import { createRequire } from "node:module";
import { GenericContainer, Wait, type StartedTestContainer } from "testcontainers";

const PORT = 3000;

export default async function setup(): Promise<() => Promise<void>> {
  const require = createRequire(import.meta.url);
  const { version } = require("playwright/package.json") as { version: string };

  let container = new GenericContainer(`mcr.microsoft.com/playwright:v${version}-noble`)
    .withCommand(["npx", "--yes", `playwright@${version}`, "run-server", "--port", String(PORT), "--host", "0.0.0.0"])
    .withEnvironment({ TZ: "UTC", LANG: "en_US.UTF-8" })
    .withExposedPorts(PORT)
    .withWaitStrategy(Wait.forLogMessage(/Listening on/))
    .withStartupTimeout(180_000);

  // Behind a TLS-intercepting proxy, the npx download inside the container needs the host's CA.
  const ca = process.env.NODE_EXTRA_CA_CERTS;
  if (ca && existsSync(ca)) {
    container = container
      .withCopyContentToContainer([{ content: readFileSync(ca), target: "/etc/ssl/extra-ca.crt" }])
      .withEnvironment({ TZ: "UTC", LANG: "en_US.UTF-8", NODE_EXTRA_CA_CERTS: "/etc/ssl/extra-ca.crt" });
  }

  const started: StartedTestContainer = await container.start();
  const endpoint = `ws://${started.getHost()}:${started.getMappedPort(PORT)}/`;
  // vitest.config.ts hands this same object to the Playwright provider, which reads it when it
  // connects, after global setup has run.
  (globalThis as { __sgwVisualBrowser?: { wsEndpoint: string } }).__sgwVisualBrowser!.wsEndpoint = endpoint;

  return async () => {
    await started.stop();
  };
}
