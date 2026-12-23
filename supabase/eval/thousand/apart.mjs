#!/usr/bin/env node
// Which earlier booking each notice of the fourth, fifth or sixth set was tied to, in per cent: the row score.mjs lacks (README.md).
//   node supabase/eval/thousand/apart.mjs --from <the set's folder> --runs <run folder>[,<run folder>…]
// It reads what each capture was tied to as the bench recorded it (`saved.sameAs`), and the right answer where the scene
// was composed. It prints no ids and nothing of what a page says. Free.
import { readFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { readRecords } from "../live/run.mjs";
import { flag } from "../live/server.mjs";
import { share } from "./score.mjs";

const argv = process.argv.slice(2), from = resolve(flag(argv, "from")), records = new Map();
for (const run of flag(argv, "runs").split(",").filter(Boolean)) for (const [id, r] of await readRecords(join(resolve(run), "records.jsonl"))) records.set(id, r);
const all = readFileSync(join(from, "scenarios.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l));

/** The capture this one belongs to, or null when it belongs to none. */
const belongs = (item) => { const { relation } = item.story; return relation === "new" ? null : relation.slice(relation.indexOf(":") + 1); };
const rows = all.filter((s) => records.has(s.id)).map((s) => {
  const r = records.get(s.id), says = s.says ?? s.kind, done = !r.error, got = r.saved?.sameAs ?? null, want = belongs(s.items[0]);
  // A second booking of theirs is never the first one over again.
  const second = s.more?.length ? records.get(`${s.id}b`) : null;
  return { s, says, done, got, want, right: done && got === want, swallowed: done && ["cancel", "change"].includes(says) && r.status === "duplicate", merged: second ? !second.error && (second.saved?.sameAs ?? null) !== null : null };
});
if (!rows.length) { console.error("None of this set's scenarios are in that run."); process.exit(2); }

const table = (head, lines) => console.log([`| ${head.join(" | ")} |`, `| ${head.map((_, i) => i ? "---:" : "---").join(" | ")} |`, ...lines.map((l) => `| ${l.join(" | ")} |`)].join("\n") + "\n");
const linked = rows.filter((x) => x.s.half === "linked"), apart = rows.filter((x) => x.s.half === "apart"), alone = apart.filter((x) => x.want === null), shared = apart.filter((x) => x.want !== null);
const when = (on, f) => (x) => on(x) ? f(x) : null, finished = (f) => when((x) => x.done, f);

console.log(`Read to the end: ${share(rows, (x) => x.done)} of the ${rows.length} notices in this run (the set has ${all.length}).\n`);
if (apart.length) {
  console.log("## Must not be tied\n");
  const wrongly = finished((x) => x.got !== null && x.got !== x.want), kinds = [...new Set(apart.map((x) => x.s.aim.apart))].sort();
  table(["", "Tied to a booking it isn't about", "Tied to anything at all"], [["**All of them**", share(apart, wrongly), share(apart, finished((x) => x.got !== null))], ["Those that belong to none", share(alone, wrongly), share(alone, finished((x) => x.got !== null))],
    ...kinds.map((k) => { const of = apart.filter((x) => x.s.aim.apart === k); return [k, share(of, wrongly), share(of, finished((x) => x.got !== null))]; }),
    ...[...new Set(apart.map((x) => x.s.aim.like).filter(Boolean))].sort().map((k) => { const of = apart.filter((x) => x.s.aim.like === k); return [`· ${k}`, share(of, wrongly), share(of, finished((x) => x.got !== null))]; })]);
  if (shared.length) table(["Two bookings that print one code", ""], [["The notice was tied to the one it names", share(shared, (x) => x.right)], ["It was tied to the other one", share(shared, wrongly)], ["It was tied to neither", share(shared, finished((x) => x.got === null))], ["The second booking was taken for the first", share(shared, (x) => x.merged)]]);
}
if (linked.length) {
  console.log("## Must be tied\n");
  const cols = [(x) => x.right, finished((x) => x.got !== null && x.got !== x.want), when((x) => x.says !== "repeat", (x) => x.swallowed)];
  table(["", "Tied to its booking", "Tied to another", "A change taken for a repeat"], [["**All of them**", ...cols.map((f) => share(linked, f))]]);
  const a = (k) => (x) => x.s.aim[k];
  for (const [name, f] of [["What it does", a("what")], ["How it says so", a("said")], ["Where the code is", a("code")], ["What the code looks like", a("looks")], ["What else is on the page", (x) => x.s.aim.beside.length ? x.s.aim.beside : ["nothing else"]], ["What it calls the booking", a("names")], ["What sort of thing it is", (x) => x.s.aim.sort ?? []], ["The day it was", a("day")], ["No code, and it", (x) => x.s.aim.code === "none" ? x.s.aim.day : []], ["A code broken over a line", (x) => x.s.aim.broken ?? []], ["Language", (x) => x.s.language === "en" ? "English" : "another"], ["The picture", (x) => x.s.quality]]) {
    const keys = [...new Set(linked.flatMap(f))].sort();
    if (keys.length) table([name, "Tied to its booking", "Tied to another"], keys.map((k) => { const of = linked.filter((x) => [f(x)].flat().includes(k)); return [k, share(of, cols[0]), share(of, cols[1])]; }));
  }
}
