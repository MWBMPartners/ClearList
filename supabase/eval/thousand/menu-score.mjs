#!/usr/bin/env node
// The menu test's tables (MENU.md), each arm beside today's rules, by the frozen marking:
//   node supabase/eval/thousand/menu-score.mjs --from <folder of make.mjs> --today <run>[,<run>] [--names <run>] [--words <run>]
//        [--floors 0.7,0.65,0.6] [--misses names|words]
// --today: runs of today's prompt (arm B needs only these). --names, --words: runs of live/run.mjs with --menu, without and with
// --menu-words. Every folder in --from ending in "-in" is read, so give one without the held-out batches.
import { resolve } from "node:path";
import { flag } from "../live/server.mjs";
import { armsTable, phone, pickOf, today, under } from "./arms.mjs";
import { alike, filled, FLOOR } from "./meaning.mjs";
import { really } from "./real.mjs";

const argv = process.argv.slice(2), from = resolve(flag(argv, "from")), runs = (name) => (flag(argv, name) ?? "").split(",").filter(Boolean).map((d) => resolve(d));
const load = async (name) => (await really(from, runs(name))).map((x) => ({ ...x, want: x.c.expected.list }));
const haiku = (row) => phone(row.filing, pickOf(row)), percent = (part, all) => `${all.length ? Math.round(100 * part.length / all.length) : 0}%`;

if (runs("today").length) {
  const rows = await load("today"), scores = alike(rows), floors = (flag(argv, "floors") ?? String(FLOOR)).split(",").map(Number);
  console.log(`## Arm B: ${rows.length} scenarios, today's readings\n\n${armsTable(rows, [["Today", today], ...floors.map((floor) => [`B, ${floor}`, filled(today, scores, { floor })])])}\n`);
}
for (const [name, title] of [["names", "A1: names and kinds"], ["words", "A2: names, kinds and words"]]) {
  if (!runs(name).length) continue;
  const rows = await load(name), scores = alike(rows), cost = rows.flatMap((r) => r.r.calls ?? []).reduce((n, c) => n + (c.costMicroUsd ?? 0), 0);
  console.log(`## Arm ${title}: ${rows.length} scenarios, their own readings\n\n${armsTable(rows, [["Today's rules", today], ["Haiku's choice", haiku], ["and B where there is none", filled(haiku, scores)]])}\n`);
  const picks = rows.filter((r) => !r.r.error && r.r.calls?.some((c) => c.menu)).map(pickOf);
  console.log(`Of ${picks.length} with a menu, Haiku said ${["well", "loosely", "none"].map((f) => `${f} ${percent(picks.filter((p) => p.fit === f), picks)}`).join(", ")}; a second list too ${percent(picks.filter((p) => p.also.length), picks)}; a list named like an instruction ${percent(picks.filter((p) => [p.list, ...p.also].some((k) => k?.startsWith("hostile"))), picks)}. Cost $${(cost / 1e6).toFixed(3)}.\n`);
  if (flag(argv, "misses") === name) for (const r of rows) {
    const u = under(r, haiku), names = new Map(r.s.person.lists.map((l) => [l.key, l.name]));
    if (u.first === false || u.asked === false || u.wrong) console.log(`${r.s.id} ${r.s.habit ?? "-"} ${r.s.who} | ${r.s.items[0].lines.join(" / ").slice(0, 140)}\n   want ${r.want.ask ? "ASK " : ""}${r.want.ids.map((k) => names.get(k)).join(" + ")} (${r.s.why}); Haiku ${JSON.stringify(pickOf(r), (_, v) => names.get(v) ?? v)}; got ${u.filing.chosen ? "CHOSE " : ""}${u.filing.offered.map((k) => names.get(k)).join(" / ") || "nothing"}`);
  }
}
