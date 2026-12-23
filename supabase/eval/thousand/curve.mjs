#!/usr/bin/env node
// How fast the app learns where a person keeps things, from readings already paid for (README.md, "The learning curve"):
//   node supabase/eval/thousand/curve.mjs --from <folder of make.mjs> --runs <run folder>,<run folder>… [--topics tune|check] [--calibration] [--misses <words of a row> [--wrong]] [--json <file>]
// Every reading of one thing is asked about in turn, as the next thing a made-up person keeps. What they filed before is other readings
// of the same runs, never one with its title, put in an order made here; the stand-in's (standin.mjs) fill in where a kind has too few.
// The right list is the one those filings went to, so it says how the rules learn, not how people behave. Free: no picture is read.
// The topics fall in two halves, `tune` and `check`: rules are changed on the first and believed on the second.
import { execFileSync, spawn } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { rng } from "../images/lib.mjs";
import { readRecords } from "../live/run.mjs";
import { flag } from "../live/server.mjs";
import { HOME } from "../live/spend.mjs";
import { NOW } from "./forms.mjs";
import { tells } from "./marking.mjs";
import { reading } from "./standin.mjs";
import { TONGUES } from "./tongues.mjs";
import { OPAQUE, TOPICS } from "./topics.mjs";

const here = (p) => fileURLToPath(new URL(p, import.meta.url)), TODAY = Math.floor(Date.parse(NOW) / 864e5);
/** Homes whose names say nothing of what is in them, in any of the languages. */
const SILENT = ["Nora", "2027", "Box 9", "A–Z", "Lola"];

function program() {
  const root = here("../../../ios/"), files = [...readFileSync(join(root, "scripts/check-filing-learning.sh"), "utf8").matchAll(/"\$ios_root\/(Clearlist\/\w+\.swift)"/g)].map((m) => join(root, m[1]));
  // Filing.swift as it is, but for its own `main`.
  const filing = readFileSync(here("Filing.swift"), "utf8").replace("@main\n", ""), digest = createHash("sha256").update(filing);
  for (const f of [...files, here("Curve.swift")]) digest.update(readFileSync(f));
  const dir = join(HOME, "rules"), name = `thousand-curve-${digest.digest("hex").slice(0, 16)}`, out = join(dir, name), copy = join(dir, `${name}.swift`);
  mkdirSync(dir, { recursive: true });
  if (!existsSync(out)) {
    writeFileSync(copy, filing);
    execFileSync("xcrun", ["swiftc", "-parse-as-library", "-swift-version", "5", "-default-isolation", "MainActor", "-O", "-module-cache-path", join(dir, "ModuleCache"), ...files, copy, here("Curve.swift"), "-o", out], { stdio: ["ignore", "ignore", "inherit"] });
  }
  return out;
}

const answers = (exe, lines) => new Promise((done, fail) => {
  const p = spawn(exe, { stdio: ["pipe", "pipe", "inherit"] }), out = [];
  p.stdout.on("data", (d) => out.push(d)).on("end", () => done(Buffer.concat(out).toString().split("\n").filter(Boolean).map((l) => JSON.parse(l)))); p.on("error", fail);
  p.stdin.on("error", fail).end(lines.map((l) => l + "\n").join(""));
});

const half = (key) => createHash("sha256").update(`curve/${key}`).digest()[0] % 2 ? "tune" : "check";

/** Every reading of one known thing in the person's own language, where the page says what it is about at all: [{ id, topic, kind, title, thing, capture }]. */
export async function readings(from, runs) {
  const all = new Map(readFileSync(join(from, "scenarios.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l)).map((s) => [s.id, s])), out = [];
  const topics = new Map([...TOPICS.map((t) => ({ ...t, language: "en" })), ...TONGUES.flatMap((g) => g.topics.map((t) => ({ ...t, language: g.language })))].map((t) => [`${t.language}/${t.key}`, t]));
  for (const run of runs) for (const [id, r] of await readRecords(join(run, "records.jsonl"))) {
    const s = all.get(id), is = s?.items[0]?.is, topic = topics.get(`${s?.language}/${s?.topic}`);
    if (!s?.thing || !is || !topic || s.items.length !== 1 || s.abroad || !tells(s)) continue;
    let g; try { g = JSON.parse(r.raw ?? "{}").subjects?.[0]; } catch { continue; }
    if (!g?.concepts) continue;
    const { title, actions: _, belongs, ...facts } = g, kind = topic.kinds.findIndex((k) => k.type === is.kind.type);
    out.push({ id, topic, kind, name: s.items[0].title, thing: { title, type: g.type, concepts: g.concepts, belongs }, capture: { title, belongs, facts: { v: 1, ...facts } } });
  }
  return out;
}

/** The people of one probe: [{ row, stops: [column], right | ask | none, person, at }]. */
function people(p, pool) {
  const out = [], other = 1 - p.kind, has = p.topic.kinds.length > 1;
  const make = (row) => {
    const r = rng(`curve/${row}/${p.id}`), lists = [], history = [], used = new Map();
    const add = (name, items = [], more = {}) => { lists.push({ key: `l${lists.length + 1}`, name, kind: "list", items: items.map((x) => ({ name: x })), ...more }); return lists.at(-1).key; };
    /** A reading of this kind of thing, never of the probe's own: each one there is before any comes again. */
    const read = (topic, kind) => {
      const key = `${topic.language}/${topic.key}/${kind}`;
      if (!used.has(key)) {
        const real = pool.filter((x) => x.topic === topic && x.kind === kind && x.name !== p.name), had = new Set(real.map((x) => x.name)), k = topic.kinds[kind];
        const made = k.titles.filter((t) => t !== p.name && !had.has(t)).map((title) => reading(r, { topic, kind: k, title }));
        const seen = new Set(), [first, again] = Object.values(r.shuffle(real).reduce((o, x) => { (seen.has(x.name) ? o.again : o.first).push(x.thing); seen.add(x.name); return o; }, { first: [], again: [] }));
        used.set(key, { all: [...first, ...made, ...again], at: 0 });
      }
      const u = used.get(key);
      return u.all[u.at++ % u.all.length];
    };
    const file = (day, topic, kind, list) => { history.push({ op: "file", id: `f${history.length}`, day: TODAY - day, thing: read(topic, kind), list }); return history.at(-1); };
    // What else they have: four lists of other things, each used twice, long enough ago not to matter to the order.
    const others = r.some([...new Set(pool.map((x) => x.topic))].filter((t) => t.language === p.topic.language && t.family !== p.topic.family), 4);
    const silent = r.shuffle(p.topic.language === "en" ? [...OPAQUE] : SILENT);
    const named = () => add(p.topic.names[0], r.some(p.topic.seeds, 2), p.topic.purpose && r.chance(0.25) ? { purpose: p.topic.purpose } : {});
    for (const t of others) { const l = add(t.names[0], r.some(t.seeds, 2)); for (const d of [70, 45]) file(d + r.int(0, 9), t, r.int(0, t.kinds.length - 1), l); }
    history.sort((a, b) => a.day - b.day);
    const me = { r, add, file, named, home: () => add(silent.pop()), any: () => has ? r.int(0, 1) : 0, history, stops: [] };
    me.stop = (column, day, more) => me.stops.push({ column, after: history.length, day: TODAY - day, ...more });
    me.done = () => { const shuffled = r.shuffle(lists); out.push({ row, p, person: { key: p.id, lists: shuffled, history }, stops: me.stops }); };
    return me;
  };
  // `before`: the right one until the first of these filings, where they have shown another or it has the name.
  const N = [0, 1, 2, 3, 5], upTo = (me, day, right, step, before = right) => { let n = 0; for (const to of N) { while (n < to) { n++; step(day(n)); } me.stop(to, day(Math.max(1, n)) - 1, { right: to ? right : before }); } };
  const soon = (n) => 26 - n * 4;
  const learn = (row, kind, lists) => { const me = make(row), { right, to, before } = lists(me); upTo(me, soon, right, (d) => me.file(d, p.topic, kind(me), to), before); me.done(); };
  const silent = (me) => { const l = me.home(); return { right: l, to: l }; }, against = (me) => ({ before: me.named(), ...silent(me) }), own = (me) => { const l = me.named(); return { right: l, to: l }; };
  learn("same kind; no list is named for it", () => p.kind, silent);
  learn("same kind; another list is named for it", () => p.kind, against);
  learn("same kind; the list is named for it", () => p.kind, own);
  if (has) {
    learn("related kind; no list is named for it", () => other, silent);
    learn("related kind; another list is named for it", () => other, against);
  }
  // They change their mind after six.
  for (const [row, home, kind, first] of [["changed, same kind; the old list says nothing", "home", () => p.kind, 60], ["changed, same kind; the old list is named for it", "named", () => p.kind, 60], ...(has ? [["changed, both kinds; the old list says nothing", "home", (me) => me.any(), 60], ["changed, both kinds; the old list is named for it", "named", (me) => me.any(), 60]] : []), ["changed, the old habit five months old", "home", () => p.kind, 170]]) {
    const me = make(row), old = me[home](), now = me.home();
    for (let i = 0; i < 6; i++) me.file(first - i * 5, p.topic, kind(me), old);
    upTo(me, soon, now, (d) => me.file(d, p.topic, kind(me), now), old);
    me.done();
  }
  { // They move what they had just put in the old place.
    const me = make("changed by moving things, same kind"), old = me.home(), now = me.home();
    for (let i = 0; i < 6; i++) me.file(60 - i * 5, p.topic, p.kind, old);
    upTo(me, soon, now, (d) => { const f = me.file(d, p.topic, p.kind, old); me.history.push({ op: "move", filing: f.id, to: now, day: TODAY - d }); }, old);
    me.done();
  }
  for (const [row, home] of [["one odd filing after n in the usual list", "home"], ["one odd filing, then n in the usual list", "named"]]) {
    const me = make(row), usual = me[home](), odd = me.home(), last = home === "home";
    let n = 0;
    if (!last) { for (let i = 0; i < 3; i++) me.file(60 - i * 5, p.topic, p.kind, usual); me.file(40, p.topic, p.kind, odd); }
    for (const to of last ? [2, 3, 5] : N) {
      while (n < to) { n++; me.file(soon(n), p.topic, p.kind, usual); }
      if (!last) { me.stop(to, soon(Math.max(1, n)) - 1, { right: usual }); continue; }
      // Asked with the odd one last, which is then taken out again for the next stop: a person of its own.
      const one = make(`${row}`); const u = one.home(), o = one.home();
      for (let i = 1; i <= to; i++) one.file(30 - i * 4, p.topic, p.kind, u);
      one.file(5, p.topic, p.kind, o); one.stop(to, 4, { right: u }); one.done();
    }
    if (!last) me.done();
  }
  if (has) {
    const both = (row, mine, theirs, right) => {
      const me = make(row), narrow = me.home(), wide = me.named();
      upTo(me, soon, right === "narrow" ? narrow : wide, (d) => { me.file(d, p.topic, mine, narrow); me.file(d - 1, p.topic, theirs, wide); }, wide);
      me.done();
    };
    both("one kind has a list of its own, the rest goes to the named one", p.kind, other, "narrow");
    both("… and a thing of the rest", other, p.kind, "wide");
  }
  { // Two near-identical lists: both offered, none chosen; then one of them is used.
    const twins = (me) => [0, 1].map((i) => me.add(p.topic.names[i], [p.topic.seeds[i]]));
    const me = make("two near-identical lists: asked, before any and filed evenly in both"), ab = twins(me);
    let n = 0; for (const to of N) { while (n < to) { n++; for (const i of [n % 2, 1 - n % 2]) me.file(soon(n) - (i === n % 2 ? 0 : 1), p.topic, me.any(), ab[i]); } me.stop(to, soon(Math.max(1, n)) - 2, { ask: ab }); }
    me.done();
    learn("two near-identical lists, one of them used", () => p.kind, (me) => { const [a, b] = twins(me), l = me.r.pick([a, b]); return { right: l, to: l }; });
  }
  { const me = make("nothing fits (share left unchosen)"); me.home(); me.stop(0, 1, { none: true }); me.done(); }
  return out;
}

const percent = (n, of) => of ? `${Math.round(100 * n / of)}%` : "–";

export async function curve(from, runs, topics = null) {
  const pool = await readings(from, runs), asked = pool.filter((p) => !topics || half(`${p.topic.language}/${p.topic.key}`) === topics).flatMap((p) => people(p, pool));
  const lines = asked.map((q) => JSON.stringify({ me: q.person, capture: q.p.capture, stops: q.stops.map(({ after, day }) => ({ after, day })) }));
  const exe = program(), size = Math.ceil(lines.length / 4), said = (await Promise.all([0, 1, 2, 3].map((i) => answers(exe, lines.slice(i * size, (i + 1) * size))))).flat();
  if (said.length !== asked.length) throw new Error("the filing rules stopped early");
  return asked.flatMap((q, i) => q.stops.map((s, j) => {
    const f = said[i][j], good = s.none ? !f.chosen : s.ask ? !f.chosen && s.ask.every((k) => f.offered.slice(0, 2).includes(k)) : f.offered[0] === s.right;
    return { row: q.row, column: s.column, probe: q.p, person: q.person, stop: s, filing: f, good, offered: s.right ? f.offered.includes(s.right) : null, wrong: f.chosen ? f.chosen !== s.right : null };
  }));
}

export function table(rows) {
  const N = [0, 1, 2, 3, 5], names = [...new Set(rows.map((x) => x.row))], out = ["| Right list first after n filings (at 0: the one things point to until then) | 0 | 1 | 2 | 3 | 5 | offered at 1 | offered at 5 | chosen for them, all n | of those wrong |", "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"];
  for (const name of names) {
    const of = rows.filter((x) => x.row === name), at = (n, f) => { const c = of.filter((x) => x.column === n && f(x) !== null); return percent(c.filter(f).length, c.length); }, chosen = of.filter((x) => x.wrong !== null);
    out.push(`| ${name} | ${N.map((n) => at(n, (x) => x.good)).join(" | ")} | ${at(1, (x) => x.offered)} | ${at(5, (x) => x.offered)} | ${percent(chosen.length, of.length)} | ${percent(chosen.filter((x) => x.wrong).length, chosen.length)} |`);
  }
  const chosen = rows.filter((x) => x.wrong !== null);
  const said = (n) => n === 9 ? "more than 5" : n;
  // Until when: the first stop from which the new list stays first.
  const until = names.filter((n) => n.startsWith("changed")).map((name) => {
    const by = Object.values(Object.groupBy(rows.filter((x) => x.row === name), (x) => x.probe.id)).map((c) => { let n = null; for (const x of c.filter((x) => x.column).reverse()) { if (!x.good) break; n = x.column; } return n ?? 9; }).sort((a, b) => a - b);
    return `- ${name}: new list first for good after ${said(by[Math.floor(by.length / 2)])} (middle person), ${said(by[Math.floor(by.length * 0.8)])} (four in five)`;
  });
  return [...out, "", ...until, "", `A list chosen for them: ${percent(chosen.length, rows.length)} of all questions, wrong in ${(100 * chosen.filter((x) => x.wrong).length / Math.max(1, chosen.length)).toFixed(1)}%. ${new Set(rows.map((x) => x.probe.id)).size} readings, ${rows.length} questions.`].join("\n");
}

/** How often the first list was right, by why it was first, and whether it was chosen for them. */
export function calibration(rows) {
  const of = rows.filter((x) => x.stop.right && x.filing.offered.length), key = (x) => `${x.filing.why[0].replace(/:.*/, "")}${x.filing.chosen ? ", chosen" : ""}`;
  return ["| Why it came first | questions | right |", "| --- | ---: | ---: |", ...Object.entries(Object.groupBy(of, key)).sort().map(([k, c]) => `| ${k} | ${c.length} | ${percent(c.filter((x) => x.good).length, c.length)} |`)].join("\n");
}

if (process.argv[1]?.endsWith("thousand/curve.mjs")) {
  const argv = process.argv.slice(2), rows = await curve(resolve(flag(argv, "from")), flag(argv, "runs").split(",").map((d) => resolve(d)), flag(argv, "topics")), misses = flag(argv, "misses");
  if (misses) for (const x of rows.filter((x) => x.row.includes(misses) && (argv.includes("--wrong") ? x.wrong : !x.good))) {
    const n = new Map(x.person.lists.map((l) => [l.key, l.name])), g = x.probe.thing;
    console.log(`${x.probe.id} n=${x.column} ${g.title} <${g.type}> [${(g.belongs ?? []).join(", ")}] {${g.concepts.join(", ")}}\n   want ${x.stop.ask ? "ASK " + x.stop.ask.map((k) => n.get(k)).join(" + ") : n.get(x.stop.right)}; got (${x.row}) ${x.filing.chosen ? "CHOSE " : ""}${x.filing.offered.map((k, i) => `${n.get(k)} <${x.filing.why[i]}>`).join(" / ") || "nothing"}\n   filed: ${x.person.history.slice(0, x.stop.after).slice(-6).map((h) => h.thing ? `${n.get(h.list)}: ${h.thing.title} <${h.thing.type}> [${(h.thing.belongs ?? []).join(", ")}] {${h.thing.concepts.join(", ")}}` : `moved to ${n.get(h.to)}`).join("\n      ")}`);
  } else console.log(table(rows) + (argv.includes("--calibration") ? "\n\n" + calibration(rows) : ""));
  if (flag(argv, "json")) writeFileSync(resolve(flag(argv, "json")), JSON.stringify(rows.map((x) => ({ row: x.row, n: x.column, id: x.probe.id, good: x.good, filing: x.filing }))));
}
