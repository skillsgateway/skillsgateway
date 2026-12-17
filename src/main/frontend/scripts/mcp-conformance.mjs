#!/usr/bin/env node
// Runs the MCP conformance suite's Skills extension server scenarios (SEP-2640) against a
// Skills Gateway MCP endpoint (SVC_GW_FACADE_0049).
//
//   SGW_MCP_TOKEN=sgw_... pnpm conformance:mcp http://localhost:8080/mcp/<marketplace> [output-dir]
//
// The suite has no option for a credential, so the endpoint is reached through a loopback proxy
// that adds the bearer header and changes nothing else; it forwards over HTTPS when the endpoint is
// HTTPS, verifying the certificate. The suite skips a Skills scenario, and exits 0, against a server
// that does not declare the extension, so the run first requires the declaration. Exits non-zero
// when the extension is not declared or any scenario fails.
import { spawn } from "node:child_process";
import { readFileSync } from "node:fs";
import http from "node:http";
import https from "node:https";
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
const transport = upstream.protocol === "https:" ? https : http;
const proxy = http.createServer((request, response) => {
  const headers = { ...request.headers, host: upstream.host, authorization: `Bearer ${token}` };
  const forwarded = transport.request(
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

const PROTOCOL = "2026-07-28";
const discovery = await fetch(proxyUrl, {
  method: "POST",
  headers: {
    "content-type": "application/json",
    accept: "application/json, text/event-stream",
    "mcp-method": "server/discover",
    "mcp-protocol-version": PROTOCOL,
  },
  body: JSON.stringify({
    jsonrpc: "2.0",
    id: 1,
    method: "server/discover",
    params: {
      _meta: {
        "io.modelcontextprotocol/protocolVersion": PROTOCOL,
        "io.modelcontextprotocol/clientInfo": { name: "sgw-conformance", version: "1" },
        "io.modelcontextprotocol/clientCapabilities": {},
      },
    },
  }),
}).then(async (answer) => `${answer.status} ${await answer.text()}`, (error) => String(error));
if (!discovery.includes('"io.modelcontextprotocol/skills"')) {
  console.error(`server/discover does not declare io.modelcontextprotocol/skills, so no Skills check would run: ${discovery}`);
  proxy.close();
  process.exit(1);
}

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
