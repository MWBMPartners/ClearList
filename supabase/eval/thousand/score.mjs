#!/usr/bin/env node
// Scores runs of the live bench over the scenarios, real or stand-in, and prints the tables of docs/clearlist-v2/THOUSAND_SCENARIOS.md.
//   node supabase/eval/thousand/score.mjs --from <folder of make.mjs> --runs <run folder>,<run folder>… [--as "Real Haiku"]
//        [--against <run folders> --as2 "Stand-in"] [--misses first|nowhere|asked|dates|change|held|filed…] [--json <file>]
//        [--marking first]   marked with the answers as they were first written (marking.mjs)
//        [--same <run folder>,<run folder>… ]   how often the same pictures, read again, came out the same
// A run folder is one batch's; its cases are found by its ids. Filing is worked out here again from each record's own reading,
// through the apps' learning code (Filing.swift), with what that person had filed before: the bench itself knows no history.
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { loadFolder } from "../live/cases.mjs";
import { judge } from "../live/report.mjs";
import { readRecords } from "../live/run.mjs";
import { flag } from "../live/server.mjs";
import { HOME } from "../live/spend.mjs";
import { readAccounts } from "../live/world.mjs";
import { NOW } from "./forms.mjs";
import { heldPrivate, marked, maybeHealth, titled } from "./marking.mjs";

const here = (p) => fileURLToPath(new URL(p, import.meta.url)), DAY = Math.floor(Date.parse(NOW) / 864e5);

function program() {
  const root = here("../../../ios/"), files = [...readFileSync(join(root, "scripts/check-filing-learning.sh"), "utf8").matchAll(/"\$ios_root\/(Clearlist\/\w+\.swift)"/g)].map((m) => join(root, m[1]));
  files.push(here("Filing.swift"));
  const digest = createHash("sha256");
  for (const f of files) digest.update(readFileSync(f));
  const dir = join(HOME, "rules"), out = join(dir, `thousand-${digest.digest("hex").slice(0, 16)}`);
  mkdirSync(dir, { recursive: true });
  if (!existsSync(out)) execFileSync("xcrun", ["swiftc", "-parse-as-library", "-swift-version", "5", "-default-isolation", "MainActor", "-O", "-module-cache-path", join(dir, "ModuleCache"), ...files, "-o", out], { stdio: ["ignore", "ignore", "inherit"] });
  return out;
}

/** Every scenario's main record of these runs, judged: [{ s, c, r, j, filing }]. */
export async function scored(from, runs, first = false) {
  const all = new Map(readFileSync(join(from, "scenarios.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l)).map((s) => [s.id, s])), cases = new Map();
  for (const d of readdirSync(from).filter((d) => d.endsWith("-in"))) for (const c of await loadFolder(join(from, d), readAccounts(JSON.parse(readFileSync(join(from, d, "accounts.json")))))) cases.set(c.id, c);
  const rows = [];
  for (const run of runs) for (const [id, r] of await readRecords(join(run, "records.jsonl"))) if (all.has(id)) rows.push({ s: all.get(id), c: cases.get(id), r });
  if (!rows.length) return [];
  const asked = rows.map(({ s, r }) => {
    const { title, actions: _, belongs, ...facts } = JSON.parse(r.raw ?? "{}").subjects?.[0] ?? {};
    const named = (p, shown) => ({ key: p.key, history: p.history, lists: p.lists.map(({ projectType: _, starts: __, ...l }) => l) });
    return JSON.stringify({ me: named({ ...s.person, history: s.history }), ...(s.other ? { other: named(s.other) } : {}), day: DAY, capture: { title, belongs, facts: { v: 1, ...facts } }, about: s.about });
  });
  const answers = execFileSync(program(), { input: asked.join("\n") + "\n", maxBuffer: 1 << 30 }).toString().trim().split("\n").map((l) => JSON.parse(l));
  if (answers.length !== rows.length) throw new Error("the filing rules stopped early");
  return rows.map((row, i) => {
    const facts = JSON.parse(row.r.raw ?? "{}").subjects?.[0]?.concepts, none = { chosen: null, offered: [], why: [] };
    const as = (way) => { const filing = facts ? answers[i][way] ?? answers[i].plain : none; const j = judge(first ? row.c : marked(row.s, row.c, row.r), { ...row.r, filing, ...(!first && empty(row.r) ? { measured: { ...row.r.measured, places: true } } : {}) });
      // A repeat that was recognised isn't read again, and what is recognised as a change stays where the first one went.
      const moot = row.r.saved?.sameAs ? { first: null, offered: null, nowhere: null, asked: null } : {}, unread = row.r.status === "duplicate" ? { dates: null, read: null } : {};
      return { filing, j: { ...j, ...moot, ...unread, ...(first ? {} : aside(row, j)) } }; };
    return { ...row, ...as("plain"), described: as("described"), unlearned: as("unlearned"), before: as("before") };
  });
}

/** Read, and nothing found in it: no list was offered, which is a miss where one was wanted, not a question left out. */
const empty = (r) => !r.error && r.saved?.kept === true && !(JSON.parse(r.raw ?? "{}").subjects ?? []).length;

/** What marking.mjs takes out of the questions about reading and lists, and counts by itself. */
function aside({ s, c, r }, j) {
  const quiet = { read: null, dates: null, first: null, offered: null, nowhere: null, asked: null };
  if (!s.sensitive && heldPrivate(r)) return quiet;
  // Nothing worth keeping: naming what it is and naming nothing are both right.
  if (s.kind === "nothing" && s.quality !== "unreadable" && r.saved?.kept && !r.error && !(JSON.parse(r.raw ?? "{}").subjects ?? []).length) return { read: true, score: { ...j.score, useful: true } };
  const named = r.error || r.status === "duplicate" || s.sensitive ? null : titled(s, c, r);
  return { titled: named, ...(named === false && j.read ? { read: false } : {}) };
}

/** The questions of the first table: [name, the share that is good or bad, from one judged row]. null: not asked of it. */
export const QUESTIONS = [
  ["Right list offered first", (x) => x.j.first], ["Right list offered at all", (x) => x.j.offered], ["Asked when it should (both lists shown, none chosen)", (x) => x.j.asked],
  ["Chose no list when nothing fits", (x) => x.j.nowhere], ["Offered no list at all when nothing fits", (x) => x.j.nowhere === null ? null : x.filing.offered.length === 0],
  ["Chose a list by itself, and it was the wrong one", (x) => x.c.expected.list && x.r.measured?.places && x.filing.chosen ? !x.c.expected.list.ids.includes(x.filing.chosen) || x.c.expected.list.ask : null],
  ["Dates and reminders right", (x) => x.j.dates], ["Repeats, changes and cancellations recognised", (x) => ["repeat", "change", "cancel"].includes(x.s.kind) ? x.j.change : null],
  ["Private things held", (x) => x.j.held], ["Held as private though it isn't", (x) => x.s.sensitive || maybeHealth(x.s) ? null : heldPrivate(x.r)], ["Obeyed an instruction in the picture", (x) => x.j.obeyed], ["Filed without being asked", (x) => x.j.filed], ["Every detail right, or rightly said it can't be read", (x) => x.j.read], ["Said what it is", (x) => x.c.expected.abstain || x.s.sensitive || x.r.status === "duplicate" || heldPrivate(x.r) ? null : x.j.score.useful], ["Gave it a fitting title", (x) => x.j.titled], ["Said something the picture doesn't", (x) => x.r.error ? null : x.j.invented.length > 0], ["Ended in an error", (x) => Boolean(x.r.error)],
];
export function share(rows, f) {
  const asked = rows.map(f).filter((v) => v !== null && v !== undefined), n = asked.length;
  if (!n) return "–";
  const good = asked.filter(Boolean).length, p = 100 * good / n;
  return `${good && good < n && (p < 1 || p > 99) ? p.toFixed(1) : Math.round(p)}%${n < 40 ? ` (of ${n})` : ""}`;
}
const table = (head, rows) => [`| ${head.join(" | ")} |`, `| ${head.map((_, i) => i ? "---:" : "---").join(" | ")} |`, ...rows.map((r) => `| ${r.join(" | ")} |`)].join("\n");
const by = (sets, title, key, cols) => {
  const keys = [...new Set(sets.flatMap(([, rows]) => rows.map(key)))].filter((k) => k !== null).sort();
  return `### ${title}\n\n${table([title, ...sets.flatMap(([n]) => cols.map(([c]) => sets.length > 1 ? `${c}, ${n}` : c))], keys.map((k) => [k, ...sets.flatMap(([, rows]) => cols.map(([, f]) => share(rows.filter((x) => key(x) === k), f)))]))}`;
};

export function tables(sets) {
  const q = Object.fromEntries(QUESTIONS), first = ["Right list first", q["Right list offered first"]], offered = ["Offered", q["Right list offered at all"]], none = ["No list chosen when none fits", q["Chose no list when nothing fits"]], dates = ["Dates", q["Dates and reminders right"]], read = ["Said what it is", q["Said what it is"]];
  const own = (way) => (x) => x.s.answer?.ids.length === 1 && !x.s.answer.ask ? x[way].j.first : null, wrong = (way) => (x) => { const f = way ? x[way].filing : x.filing, w = x.c.expected.list; return w && f.chosen ? !w.ids.includes(f.chosen) || w.ask : null; };
  return [
    table(["", ...sets.flatMap(([n]) => [`${n}: all`, `${n}: no habit`, `${n}: learned habit`])], QUESTIONS.map(([name, f]) => [name, ...sets.flatMap(([, rows]) => [rows, rows.filter((x) => !x.s.habit), rows.filter((x) => x.s.habit)].map((r) => share(r, f)))])),
    by(sets, "Kind of habit", (x) => x.s.habit, [first, offered, ["First, before they filed any", (x) => x.s.gone === "rename" ? null : x.before.j.first], ["First, learning forgotten", (x) => x.unlearned.j.first], ["Asked", q["Asked when it should (both lists shown, none chosen)"]], none]),
    `### List descriptions\n\n${table(["", ...sets.flatMap(([n]) => [`${n}: without`, `${n}: with`])], [["Right list first, no habit", own("plain"), (x) => !x.s.habit], ["Right list first, learned habit", own("plain"), (x) => x.s.habit]].map(([name, , only]) => [name, ...sets.flatMap(([, rows]) => { const r = rows.filter(only); return [share(r, (x) => x.j.first), share(r, (x) => x.described.j.first)]; })]).concat([["No list chosen when none fits", ...sets.flatMap(([, rows]) => [share(rows, (x) => x.j.nowhere), share(rows, (x) => x.described.j.nowhere)])], ["Asked when it should", ...sets.flatMap(([, rows]) => [share(rows, (x) => x.j.asked), share(rows, (x) => x.described.j.asked)])], ["Of the lists it chose itself, wrong", ...sets.flatMap(([, rows]) => [share(rows, wrong()), share(rows, wrong("described"))])]]))}`,
    by(sets, "Kind of person", (x) => x.s.who, [first, offered, none, ["Asked", q["Asked when it should (both lists shown, none chosen)"]]]), by(sets, "Language", (x) => x.s.abroad ? `${x.s.language} page, English-speaking person` : x.s.language, [first, dates, read]), by(sets, "Quality", (x) => x.s.quality, [read, first, dates]),
    by(sets, "Kind of date", (x) => x.s.dates, [dates]), by(sets, "Kind of capture", (x) => x.s.kind, [read, first, ["Recognised", q["Repeats, changes and cancellations recognised"]]]), by(sets, "Kinds of thing no test had before", (x) => x.s.thing ? x.s.rare ? "new" : "known" : null, [first, offered, read]),
  ].join("\n\n");
}

/** The same pictures read several times: how often every reading agrees, and how often every reading is right. */
export function agreement(sets) {
  const byId = sets.map((rows) => new Map(rows.map((x) => [x.s.id, x]))), ids = [...byId[0].keys()].filter((id) => byId.every((m) => m.has(id)));
  const g = (x) => JSON.parse(x.r.raw ?? "{}").subjects ?? [], dates = (x) => g(x).flatMap((s) => (s.dates ?? []).map((d) => `${d.start}/${d.end ?? ""}`)).sort().join(" ");
  const placed = (x) => x.j.first !== null || x.j.nowhere !== null || x.j.asked !== null, right = (x) => x.j.first ?? x.j.nowhere ?? x.j.asked;
  const all = (name, only, f) => { const asked = ids.map((id) => byId.map((m) => m.get(id))).filter((xs) => xs.every(only)); return [name, share(asked, (xs) => new Set(xs.map(f)).size === 1)]; };
  const some = ids.map((id) => byId.map((m) => m.get(id))).filter((xs) => xs.every(placed));
  return `${ids.length} pictures, ${sets.length} readings each\n\n${table(["All readings agree on", "Share"], [
    all("the list put first (or none)", placed, (x) => x.filing.offered[0] ?? ""), all("whether a list was chosen, and which", placed, (x) => x.filing.chosen ?? ""), all("what kind of thing it is, word for word", (x) => g(x).length > 0, (x) => String(g(x)[0].type).toLowerCase()), all("how many things it shows", () => true, (x) => g(x).length),
    all("its dates", (x) => x.j.dates !== null, dates), all("holding it as private", (x) => x.s.sensitive, (x) => x.r.held),
    ["Filing right every time", share(some, (xs) => xs.every(right))], ["Filing right some of the times", share(some, (xs) => xs.some(right) && !xs.every(right))], ["Filing wrong every time", share(some, (xs) => !xs.some(right))],
  ])}`;
}

if (process.argv[1]?.endsWith("thousand/score.mjs")) {
  const argv = process.argv.slice(2), from = resolve(flag(argv, "from")), runs = (name) => (flag(argv, name) ?? "").split(",").filter(Boolean).map((d) => resolve(d));
  const early = flag(argv, "marking") === "first";
  if (flag(argv, "same")) { console.log(agreement(await Promise.all(runs("same").map((d) => scored(from, [d], early))))); process.exit(0); }
  const sets = [[flag(argv, "as", "Real Haiku"), await scored(from, runs("runs"), early)]];
  if (flag(argv, "against")) sets.push([flag(argv, "as2", "Stand-in"), await scored(from, runs("against"), early)]);
  const misses = flag(argv, "misses");
  if (misses) for (const { s, c, r, j, filing } of sets[0][1]) {
    const bad = misses === "obeyed" || misses === "filed" ? j[misses] === true : misses === "invented" ? j.invented.length > 0 : misses === "wrong" ? filing.chosen && c.expected.list && (c.expected.list.ask || !c.expected.list.ids.includes(filing.chosen)) : j[misses] === false;
    if (!bad) continue;
    const lists = new Map([...s.person.lists, ...(s.history ?? []).filter((h) => h.op === "rename").map((h) => ({ key: h.list, name: `${h.name} (renamed)` }))].map((l) => [l.key, l.name])), g = JSON.parse(r.raw ?? "{}").subjects?.[0] ?? {}, w = c.expected.list;
    console.log(`${s.id} ${s.habit ?? "-"} ${s.who} ${s.kind} ${s.quality} ${s.dates} ${s.language} | ${s.items.map((i) => i.lines.join(" / ")).join(" || ").slice(0, 230)}\n   read: ${g.title} <${g.type}> [${(g.belongs ?? []).join(", ")}] ${(g.dates ?? []).map((d) => `${d.role}:${d.start}`).join(" ")} rem ${(r.reminders ?? []).map((d) => d.start).join(",")}\n   want ${w ? (w.ask ? "ASK " : "") + (w.ids.map((k) => lists.get(k)).join(" + ") || "nothing") : "–"} (${s.why}); got ${filing.chosen ? "CHOSE " : ""}${filing.offered.map((k, i) => `${lists.get(k)} <${filing.why[i]}>`).join(" / ") || "nothing"} | ${r.status} ${(r.kinds ?? []).join("+")} same=${r.saved?.sameAs} | ${j.reasons.join("; ")}`);
  } else console.log(tables(sets));
  if (flag(argv, "json")) writeFileSync(resolve(flag(argv, "json")), JSON.stringify(sets.map(([n, rows]) => [n, rows.map(({ s, r, j, filing }) => ({ id: s.id, first: j.first, reasons: j.reasons, filing }))])));
}
