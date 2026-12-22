// The made-up ClearList as a server for the simulator: 127.0.0.1 and nothing else (README.md).
//   node supabase/eval/live/server.mjs --accounts <file> --dir <folder> [--port 54399] [--way mock|key|relay]
// It prints the launch arguments for each made-up person. Stop it with Ctrl-C; the same --dir carries on where it was.

import { readFile, realpath } from "node:fs/promises";
import { createServer } from "node:http";
import { Readable } from "node:stream";
import { fileURLToPath } from "node:url";
import { modelWay, WAYS } from "./ways.mjs";
import { openWorld } from "./world.mjs";

export const DEFAULT_PORT = 54399;
const MAX_BODY = 34_000_000;

/** Serves `handle(Request) → Response` on 127.0.0.1; { url, close }. */
export async function serve(handle, port = 0) {
  const server = createServer(async (req, res) => {
    try {
      const host = `127.0.0.1:${server.address().port}`;
      // Only the app: a web page open on this Mac sends an Origin, and one that renamed itself to us sends its own Host.
      if (req.headers.host !== host || req.headers.origin !== undefined || Number(req.headers["content-length"] ?? 0) > MAX_BODY) { res.writeHead(403).end(); return; }
      const body = ["GET", "HEAD"].includes(req.method) ? {} : { body: Readable.toWeb(req), duplex: "half" };
      const r = await handle(new Request(`http://${host}${req.url}`, { method: req.method, headers: Object.entries(req.headers).flatMap(([k, v]) => Array.isArray(v) ? v.map((x) => [k, x]) : [[k, v]]), ...body }));
      res.writeHead(r.status, Object.fromEntries(r.headers));
      res.end(r.body ? Buffer.from(await r.arrayBuffer()) : undefined);
    } catch { if (!res.headersSent) res.writeHead(500); res.end(); }
  });
  // A connection stays open until `close`: one timed out while the caller was about to use it again would end the run.
  server.keepAliveTimeout = 0;
  await new Promise((ok, no) => { server.once("error", no); server.listen(port, "127.0.0.1", ok); });
  return { url: `http://127.0.0.1:${server.address().port}`, port: server.address().port, close: () => new Promise((ok) => { server.close(ok); server.closeAllConnections(); }) };
}

export const flag = (argv, name, fallback = null) => { const i = argv.indexOf(`--${name}`); return i < 0 || argv[i + 1] === undefined ? fallback : argv[i + 1]; };

/** What the app is started with to be this person. */
export const launchArguments = (port, id) => ["-clearlist.liveTestPort", String(port), "-clearlist.liveTestPerson", id];

async function main(argv) {
  const accounts = flag(argv, "accounts"), dir = flag(argv, "dir"), way = flag(argv, "way", "mock");
  if (!accounts || !dir || !WAYS.includes(way)) { console.error("server.mjs --accounts <file> --dir <folder> [--port n] [--way mock|key|relay]"); return 2; }
  const reached = modelWay({ way, dir, onCall: (ctx, c) => console.log(JSON.stringify({ call: c.prompt, ms: c.ms, status: c.status, costMicroUsd: c.costMicroUsd })) });
  const world = await openWorld({ dir, accounts: JSON.parse(await readFile(accounts, "utf8")), modelFetch: reached.fetch });
  const server = await serve(world.handle, Number(flag(argv, "port", DEFAULT_PORT)));
  world.address = server.url;
  // A retry that waits, or a job another start left behind.
  const sweep = setInterval(() => world.work(), 5_000);
  console.log(`${server.url} (${way})`);
  for (const p of world.people.values()) console.log(`${p.key}: ${launchArguments(server.port, p.id).join(" ")}`);
  await new Promise((ok) => { process.once("SIGINT", ok); process.once("SIGTERM", ok); });
  clearInterval(sweep);
  await server.close();
  await world.close();
  return 0;
}

if (process.argv[1] && await realpath(process.argv[1]) === fileURLToPath(import.meta.url)) process.exitCode = await main(process.argv.slice(2));
