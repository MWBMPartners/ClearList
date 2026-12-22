#!/usr/bin/env node
// Runs the reader over a set and answers its plan requests with the server's own code (parse-receipt/redact-plan.ts),
// then puts the server's text placeholders (the same layer every text path uses) over each sidecar, as the inbox does.
//   node reader/read.mjs [set directory] [--only a,b] [--text <file>]
// --text: only the text, into a file of its own beside read.jsonl; nothing is painted.
import { execFileSync, spawn } from "node:child_process";
import { createWriteStream, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { createInterface } from "node:readline";
import { fileURLToPath } from "node:url";
import { placeholders } from "../../../functions/_shared/pii/tokenise.ts";
import { redactPlan } from "../../../functions/parse-receipt/redact-plan.ts";
import { OUT } from "../lib.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const args = process.argv.slice(2);
const only = args.includes("--only") ? args.splice(args.indexOf("--only"), 2)[1].split(",") : null;
const textTo = args.includes("--text") ? args.splice(args.indexOf("--text"), 2)[1] : null;
const set = args[0] ?? join(HERE, "..");
const main = set === join(HERE, "..");
const dir = main ? OUT : set;
const manifest = JSON.parse(readFileSync(join(set, "manifest.json")));
const names = manifest.list.filter((m) => !only || only.includes(m.id)).map((m) => m.file);
const binary = join(OUT, "reader");
execFileSync(join(HERE, "build.sh"), [binary], { stdio: "inherit" });
writeFileSync(join(dir, "names.txt"), names.join("\n") + "\n");

const child = spawn(binary, [join(dir, "images"), join(dir, "painted"), join(dir, "names.txt"), ...(textTo ? ["text"] : [])], { stdio: ["pipe", "pipe", "ignore"] });
const exit = new Promise((r) => child.on("exit", r));
const out = createWriteStream(join(dir, textTo ?? (only ? "read.only.jsonl" : "read.jsonl")));
let done = 0;
for await (const line of createInterface({ input: child.stdout })) {
  const m = JSON.parse(line);
  if (m.plan) { child.stdin.write(JSON.stringify(await redactPlan(m.plan)) + "\n"); continue; }
  // What leaves the phone for an inbox picture: its text, placeholdered by the server before the model sees it.
  const sent = (text) => (text === null ? null : placeholders(text.trim(), {}).text);
  m.sent = sent(m.text);
  m.sentBlocks = sent(m.blocks);
  out.write(JSON.stringify(m) + "\n");
  if (++done % 100 === 0) console.log(`read ${done}/${names.length}`);
}
const code = await exit;
await new Promise((r) => out.end(r));
console.log(`read ${done} of ${names.length}, exit ${code}`);
process.exitCode = code === 0 && done === names.length ? 0 : 1;
