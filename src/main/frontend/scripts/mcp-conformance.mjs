#!/usr/bin/env node
// Runs the MCP conformance suite's Skills extension server scenarios (SEP-2640) against a
// Skills Gateway MCP endpoint (SVC_GW_FACADE_0049).
//
//   SGW_MCP_TOKEN=sgw_... pnpm conformance:mcp http://localhost:8080/mcp/<marketplace> [output-dir]
//
// The suite has no option for a credential, so the endpoint is reached through a loopback proxy
// that adds the bearer header and changes nothing else. Exits non-zero when any scenario fails.
import { spawn } from "node:child_process";
import { readFileSync } from "node:fs";
import http from "node:http";
import { fileURLToPath } from "node:url";

const SCENARIOS = ["sep-2640-skills-enumeration", "sep-2640-skills-manifest", "sep-2640-skills-directory"];

const [target, outputDir] = process.argv.slice(2);
const token = process.env.SGW_MCP_TOKEN;
if (!target || !token) {
  console.error("usage: SGW_MCP_TOKEN=<token> mcp-conformance.mjs <endpoint-url> [output-dir]");
  process.exit(2);
}

const packageDir = new URL("../node_modules/@modelcontextprotocol/conformance/", import.meta.url);
const { bin } = JSON.parse(readFileSync(new URL("package.json", packageDir), "utf8"));
const cli = fileURLToPath(new URL(typeof bin === "string" ? bin : bin.conformance, packageDir));

const upstream = new URL(target);
const proxy = http.createServer((request, response) => {
  const headers = { ...request.headers, host: upstream.host, authorization: `Bearer ${token}` };
  const forwarded = http.request(
    { host: upstream.hostname, port: upstream.port, path: upstream.pathname, method: request.method, headers },
    (answer) => {
      response.writeHead(answer.statusCode ?? 502, answer.headers);
      answer.pipe(response);
    },
  );
  forwarded.on("error", (error) => {
    response.writeHead(502);
    response.end(String(error));
  });
  request.pipe(forwarded);
});
await new Promise((resolve) => proxy.listen(0, "127.0.0.1", resolve));
const proxyUrl = `http://127.0.0.1:${proxy.address().port}${upstream.pathname}`;

let failed = 0;
for (const scenario of SCENARIOS) {
  const args = [cli, "server", "--url", proxyUrl, "--scenario", scenario];
  if (outputDir) {
    args.push("--output-dir", outputDir);
  }
  const code = await new Promise((resolve) => {
    const child = spawn(process.execPath, args, { stdio: "inherit" });
    child.on("error", () => resolve(1));
    child.on("exit", (exit) => resolve(exit ?? 1));
  });
  console.log(`${scenario}: exit ${code}`);
  if (code !== 0) {
    failed++;
  }
}
proxy.close();
process.exit(failed === 0 ? 0 : 1);
