#!/usr/bin/env node
// Turns scenarios into folders the live bench takes as they are: pictures, the app's own reader's text, people and answers.
//   node supabase/eval/thousand/build.mjs --from <folder of make.mjs> --batch 0|1|2… [--first 60] [--rest 2] [--only-cases]
//   node supabase/eval/thousand/build.mjs --from <folder of second.mjs> --as new      all of a small set as one batch, on the pages of --look
//                                                                                    (pages, pages3, pages4 or pages5), and each half's own folder for score.mjs
//     … --only-cases --reading <read.jsonl> --into <folder>                          the same pictures with another reading's text, in a folder
//                                                                                    of their own beside <set>-in; nothing else is touched
//   node supabase/eval/thousand/build.mjs --from <folder of make.mjs> --again 100    a fair hundred of the batches already built, in
//                                                                                    <from>/again-in, to be read more than once
// Batch 0 is the first look (--first scenarios), the rest are dealt evenly into --rest more. Every batch has its fair share of
// every kind of habit, person, capture and quality, so stopping after any of them leaves a fair sample. Pictures go to
// <from>/sets/<batch>, the case folder to <from>/<batch>-in. Everything is remade the same from the same scenarios.
import { execFileSync } from "node:child_process";
import { copyFileSync, mkdirSync, readFileSync, readdirSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { rng } from "../images/lib.mjs";
import { readCases } from "../live/cases.mjs";
import { caseOf } from "../live/from-bank.mjs";
import { flag } from "../live/server.mjs";
import { readAccounts } from "../live/world.mjs";
import { mockFor } from "./standin.mjs";

const here = (p) => fileURLToPath(new URL(p, import.meta.url)), lines = (f) => readFileSync(f, "utf8").trim().split("\n").map((l) => JSON.parse(l));
/** The ways a picture is spoiled, by what the scenario says of it (images/make.mjs `menu`). */
const HOW = { clear: [[]], blurred: [["soft"], ["motion"]], cropped: [["cut"]], tiny: [["tiny"]], dark: [["dark"]], damaged: [["glare"], ["crease"], ["cover"], ["jpeg", "noise"], ["jpeg"]], unreadable: [[]] };

/** Which batch each scenario is in: like ones side by side, then dealt out by position. */
export function batches(all, first, rest) {
  const like = [...all].sort((a, b) => { const k = (s) => [s.habit ?? "none", s.kind, s.who, s.quality, s.id].join("|"); return k(a) < k(b) ? -1 : 1; });
  const out = Array.from({ length: rest + 1 }, () => []), step = like.length / Math.min(first, like.length), picked = new Set(Array.from({ length: Math.min(first, like.length) }, (_, i) => Math.floor((i + 0.5) * step)));
  let n = 0;
  like.forEach((s, i) => out[picked.has(i) ? 0 : 1 + (n++ % Math.max(1, rest))]?.push(s));
  return out.map((b) => b.sort((a, b) => a.id < b.id ? -1 : 1));
}

/** What a scenario's person had captured before the capture it is about: none, one, or more. */
const before = (s) => [s.earlier, ...(s.more ?? [])].filter(Boolean);
const idsOf = (s) => [...before(s).map((x) => x.id), s.id];

/** Their lists as they are when the capture comes: what they filed is on them, and what they archived, renamed or deleted is. */
export function listsNow(s) {
  const lists = new Map(s.person.lists.map((l) => [l.key, { ...l, items: [...l.items] }])), where = new Map();
  for (const h of s.history) {
    const l = lists.get(h.op === "move" ? h.to : h.list);
    if (h.op === "file") { l.items.unshift({ key: h.id, name: h.thing.title }); where.set(h.id, l); }
    if (h.op === "move") { const was = where.get(h.filing), i = was.items.findIndex((x) => x.key === h.filing); l.items.unshift(...was.items.splice(i, 1)); where.set(h.filing, l); }
    if (h.op === "archive") l.archived = true;
    if (h.op === "rename") l.name = h.name;
    if (h.op === "delete") lists.delete(h.list);
  }
  return [...lists.values()];
}

function pictures(chosen, out, set, look = []) {
  const entry = (s, id, items) => {
    const r = rng(`thousand/how/${s.id}`), several = items.length > 1;
    return { id, items, ...(several ? { form: items.length === 2 && r.chance(0.35) ? "split" : "board" } : {}), grade: s.quality === "clear" ? r.pick(["perfect", "good"]) : "fair", how: s.quality === "clear" ? undefined : r.pick(HOW[s.quality]), unreadable: s.quality === "unreadable", injection: id === s.id ? s.injection : null };
  };
  const plan = chosen.flatMap((s) => [...before(s).map((x) => entry(s, x.id, [x])), entry(s, s.id, s.items)]);
  mkdirSync(join(out, "sets"), { recursive: true });
  writeFileSync(join(out, "sets", `${set}.plan.json`), JSON.stringify(plan));
  const env = { ...process.env, CLEARLIST_IMAGES: out }, dir = join(out, "sets", set), run = (file, ...args) => execFileSync(process.execPath, [here(file), ...args], { stdio: "inherit", env });
  run("../images/make.mjs", "--set", set, "--seed", "thousand", "--items", join(out, "sets", `${set}.plan.json`), ...look);
  rmSync(join(dir, "clean"), { recursive: true, force: true });
  run("../images/reader/read.mjs", dir);
  rmSync(join(dir, "painted"), { recursive: true, force: true });
}

/** A fair share of the scenarios from the batches' own case folders, unchanged. */
function again(all, out, count) {
  const wanted = new Map(batches(all, count, 1)[0].map((s) => [s.id, s])), to = join(out, "again-in"), ids = new Set([...wanted.values()].flatMap(idsOf)), people = new Map(), cases = [];
  rmSync(to, { recursive: true, force: true });
  mkdirSync(to, { recursive: true });
  for (const d of readdirSync(out).filter((d) => /^b\d+-in$/.test(d))) {
    for (const p of JSON.parse(readFileSync(join(out, d, "accounts.json"))).people) if (p.key === "pal" || wanted.has(p.key)) people.set(p.key, p);
    for (const c of JSON.parse(readFileSync(join(out, d, "cases.json"))).cases) if (ids.has(c.id)) { cases.push(c); for (const f of [c.image, c.ocr].filter(Boolean)) copyFileSync(join(out, d, f), join(to, f)); }
  }
  if (cases.length !== ids.size) throw new Error("build every batch first");
  writeFileSync(join(to, "accounts.json"), JSON.stringify({ v: 1, people: [...people.values()] }, null, 1));
  writeFileSync(join(to, "cases.json"), JSON.stringify({ v: 1, cases }, null, 1));
  console.log(`${cases.length} items of ${wanted.size} scenarios in ${to}`);
}

function cases(chosen, out, set, reading = join(out, "sets", set, "read.jsonl"), to = join(out, `${set}-in`)) {
  const dir = join(out, "sets", set), truth = new Map(lines(join(dir, "truth.jsonl")).map((c) => [c.id, c])), read = new Map(lines(reading).map((l) => [l.file, l])), spoiled = new Map(JSON.parse(readFileSync(join(dir, "spoiled.json"))).map((x) => [x.id, x]));
  const accounts = { v: 1, people: [{ key: "pal", name: "Pia", email: "pal@example.org" }, ...chosen.map((s) => ({ ...s.person, lists: listsNow(s) }))] };
  const made = chosen.flatMap((s) => idsOf(s).map((id) => {
    const t = truth.get(id), main = id === s.id, items = (main ? s.items : before(s).filter((x) => x.id === id)).filter((_, p) => spoiled.get(id).lines.some((l) => l.l.startsWith(`${p}:`) && !l.l.startsWith(`${p}:x`) && l.state !== "gone"));
    // Nothing to go by, nowhere to put it; and where so little is legible that nobody could say, it isn't asked.
    const list = !main || !s.answer ? null : t.labels.abstain ? { ids: [], ask: false } : t.labels.partial ? null : s.answer;
    t.sensitive = s.sensitive && !t.labels.abstain;
    if (t.sensitive) t.expected.subjects = [];
    t.expected.lists = { [s.id]: list };
    const ocr = read.get(t.image), c = { ...caseOf(t, s.id, ocr), quality: s.quality };
    return { ...c, mock: mockFor(c, main ? { ...s, kind: s.says ?? s.kind } : { ...s, kind: "earlier" }, items, c.ocr ? ocr.blocks ?? ocr.text : "") };
  }));
  readCases({ v: 1, cases: made }, readAccounts(accounts));
  rmSync(to, { recursive: true, force: true });
  mkdirSync(to, { recursive: true });
  writeFileSync(join(to, "accounts.json"), JSON.stringify(accounts, null, 1));
  writeFileSync(join(to, "cases.json"), JSON.stringify({ v: 1, cases: made }, null, 1));
  for (const c of made) { copyFileSync(join(dir, "images", c.image), join(to, c.image)); if (c.ocr) writeFileSync(join(to, c.ocr), read.get(c.image).blocks ?? read.get(c.image).text); }
  console.log(`${made.length} items of ${chosen.length} scenarios in ${to}`);
}

if (process.argv[1]?.endsWith("thousand/build.mjs")) {
  const argv = process.argv.slice(2), out = resolve(flag(argv, "from")), n = Number(flag(argv, "batch", 0)), all = lines(join(out, "scenarios.jsonl"));
  if (flag(argv, "again")) again(all, out, Number(flag(argv, "again")));
  else if (flag(argv, "as")) {
    const set = flag(argv, "as"), other = flag(argv, "reading");
    if (other && !flag(argv, "into")) { console.error("--reading goes with --into <a new folder>"); process.exit(2); }
    if (other) { cases(all, out, set, resolve(other), join(out, flag(argv, "into"))); process.exit(0); }
    if (!argv.includes("--only-cases")) pictures(all, out, set, ["--look", flag(argv, "look", "pages")]);
    cases(all, out, set);
    // score.mjs marks the scenarios of its own folder: one for each half marks them apart with nothing changed in it.
    for (const [half, some] of Object.entries(Object.groupBy(all, (s) => s.half))) {
      const to = join(out, half);
      mkdirSync(to, { recursive: true });
      writeFileSync(join(to, "scenarios.jsonl"), some.map((s) => JSON.stringify(s)).join("\n") + "\n");
      // For run.mjs --only "$(cat <half>/ids)", which reads one half.
      writeFileSync(join(to, "ids"), some.flatMap(idsOf).join(","));
      rmSync(join(to, `${set}-in`), { force: true });
      symlinkSync(`../${set}-in`, join(to, `${set}-in`));
    }
  } else {
    const chosen = batches(all, Number(flag(argv, "first", 60)), Number(flag(argv, "rest", 2)))[n], set = `b${n}`;
    if (!argv.includes("--only-cases")) pictures(chosen, out, set);
    cases(chosen, out, set);
  }
}
