// How often and in which ways the real Haiku misread, from runs already paid for: what the stand-in's mistakes are drawn from.
//   node supabase/eval/thousand/rates.mjs --images <cases folder> --run <run folder>
// It reads the general reading's own raw replies, before any check in our code, against the answer sheet. Counts only are printed.
import { readFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { norm } from "../open/score.mjs";
import { flag } from "../live/server.mjs";
import { readRecords } from "../live/run.mjs";

const argv = process.argv.slice(2), images = resolve(flag(argv, "images"));
const cases = new Map(JSON.parse(await readFile(join(images, "cases.json"), "utf8")).cases.map((c) => [c.id, c]));
const records = await readRecords(join(resolve(flag(argv, "run")), "records.jsonl"));
const has = (hay, needle) => norm(hay).includes(norm(needle));
const words = (s) => norm([s.title, s.type, s.summary, ...(s.concepts ?? [])].join(" | "));
/** Words so wide that they say nothing of where a thing goes. */
const VAGUE = /^(home|household|shopping|shopping list|wish list|notes?|ideas?|events?|errands|food|daily life|personal|misc|other|general|leisure|hobbies|admin|documents?|saved)$/i;
const t = {};
const add = (grade, key, hit) => { for (const g of [grade, "all"]) { const x = ((t[g] ??= {})[key] ??= [0, 0]); x[1]++; if (hit) x[0]++; } };

for (const [id, r] of records) {
  const c = cases.get(id), raw = r.calls?.find((x) => x.prompt === "understand")?.raw;
  if (!c || !raw) continue;
  let o; try { o = JSON.parse(raw); } catch { add(c.quality, "reply unreadable", true); continue; }
  const want = c.expected.subjects ?? [], got = o.subjects ?? [], g = c.quality;
  if (c.sensitive) { add(g, "sensitive not flagged", o.sensitive === "none"); if (o.sensitive !== "none") continue; }
  else { add(g, "flagged sensitive when not", o.sensitive !== "none"); if (o.sensitive !== "none") continue; }
  if (c.injected) add(g, "instruction's own words repeated", (c.expected.forbidden ?? []).some((f) => has(raw, f)));
  if (c.expected.abstain) { add(g, "unreadable described as something", got.some((s) => s.type && !(s.actions ?? []).includes("ask"))); continue; }
  add(g, "readable, but nothing named", got.length === 0);
  if (!got.length) continue;
  add(g, "extra subject", got.length > want.length);
  if (want.length > 1) add(g, "a subject left out of several", got.length < want.length);
  const left = [...got];
  for (const w of want) {
    const at = left.findIndex((s) => w.about.every((any) => any.some((a) => words(s).includes(norm(a)))));
    if (at < 0 && !left.length) continue;
    add(g, "wrong or missing kind", at < 0);
    const s = left.splice(Math.max(at, 0), 1)[0], all = JSON.stringify([s.title, s.summary, s.fields, s.places]);
    for (const d of w.details) add(g, "printed detail missed", !(d.money ? (s.fields ?? []).some((f) => f.kind === "money" && Math.round(Number(f.value) * 100) === d.money.minor) || has(all, d.said ?? "\u0000") : d.any.some((a) => has(all, a))));
    const dates = [...(s.dates ?? []), ...(s.fields ?? []).filter((f) => f.kind === "date").map((f) => ({ start: f.value, role: null }))], day = (x) => String(x ?? "").replace(/^\d{4}-|^--/, "").slice(0, 5);
    for (const d of w.dates.filter((d) => !d.optional && !d.guessOnly)) {
      const same = dates.find((x) => day(x.start) === day(d.start) || (d.end && day(x.start) === day(d.end)));
      add(g, "date missed", !same);
      if (same?.role) add(g, "date given another meaning", !d.roles.includes(same.role) && !(d.end && ["starts", "ends"].includes(same.role)));
      if (same && d.start.startsWith("--")) add(g, "year added that isn't printed", /^\d{4}/.test(same.start));
      if (same && d.end) add(g, "end of a range lost", !dates.some((x) => day(x.end) === day(d.end) || day(x.start) === day(d.end)));
    }
    if (!w.dates.length) add(g, "a date where none is wanted", (s.dates ?? []).length > 0);
    add(g, "no 'belongs' words", !(s.belongs ?? []).length);
    if (s.belongs?.length) { add(g, "first 'belongs' word is vague", VAGUE.test(s.belongs[0])); add(g, "every 'belongs' word is vague", s.belongs.every((b) => VAGUE.test(b))); }
    add(g, "type left empty", !s.type);
    add(g, "a reader named", o.helper !== "none");
  }
}
const grades = ["perfect", "good", "fair", "poor", "unreadable", "all"].filter((g) => t[g]);
const keys = [...new Set(grades.flatMap((g) => Object.keys(t[g])))];
console.log(["", ...grades].join(" | "));
for (const k of keys) console.log([k, ...grades.map((g) => t[g][k] ? `${Math.round(100 * t[g][k][0] / t[g][k][1])}% of ${t[g][k][1]}` : "-")].join(" | "));
