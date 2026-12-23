#!/usr/bin/env node
// A menu run's answers with each choice's codes turned back into the scenario's own list keys, for whoever combines them with habits:
//   node supabase/eval/thousand/choices.mjs --run <run folder>        writes <run folder>/choices.jsonl
// One line a case: { id, menu: [list key…], subjects: [the reading's whole subject, with choice: { list: key | null, fit, also: [key…] }] }.
// The order of `menu` is the order of the codes L1, L2…; [] when the reading was sent with no menu.
import { writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { choiceOf } from "../live/menu.mjs";
import { readRecords } from "../live/run.mjs";
import { flag } from "../live/server.mjs";

const run = resolve(flag(process.argv.slice(2), "run")), lines = [];
for (const [id, r] of await readRecords(join(run, "records.jsonl"))) {
  const call = r.calls?.find((c) => c.prompt === "understand");
  let said = [];
  try { said = JSON.parse(call.raw).subjects; } catch { /* not read, or a broken reply */ }
  lines.push(JSON.stringify({ id, menu: call?.menu ?? [], subjects: said.map((s) => ({ ...s, choice: choiceOf(s.choice, call.menu ?? []) })) }));
}
writeFileSync(join(run, "choices.jsonl"), `${lines.join("\n")}\n`, { mode: 0o600 });
console.log(`${lines.length} cases in ${join(run, "choices.jsonl")}`);
