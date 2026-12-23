#!/usr/bin/env node
// The reading's own choice of a list (MENU.md, arm A) put through the phone's rules together with what the person taught it, by the frozen marking:
//   node supabase/eval/thousand/combined.mjs --from <folder of make.mjs> --run <a menu run> [--topics tune|check] [--misses first|wrong|asked|silent]
// The columns are the same readings each time: the phone without the choice, the bench's own rule (arms.mjs `phone`), the phone with the choice,
// that as if no list were seen by others (what "never first by the reading alone" costs), and with word meanings where nothing is offered.
// The halves are the curve's: rules are changed on `tune` and believed on `check`. Free: no picture is read.
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { flag } from "../live/server.mjs";
import { HOME } from "../live/spend.mjs";
import { phone, pickOf } from "./arms.mjs";
import { half } from "./curve.mjs";
import { NOW } from "./forms.mjs";
import { alike } from "./meaning.mjs";
import { QUESTIONS, scored, share } from "./score.mjs";

const here = (p) => fileURLToPath(new URL(p, import.meta.url)), DAY = Math.floor(Date.parse(NOW) / 864e5);

/** Filing.swift with the phone's own rules, which score.mjs builds too. */
function program() {
  const root = here("../../../ios/"), files = [...readFileSync(join(root, "scripts/check-filing-learning.sh"), "utf8").matchAll(/"\$ios_root\/(Clearlist\/\w+\.swift)"/g)].map((m) => join(root, m[1])), digest = createHash("sha256");
  files.push(here("Filing.swift"));
  for (const f of files) digest.update(readFileSync(f));
  const dir = join(HOME, "rules"), out = join(dir, `thousand-${digest.digest("hex").slice(0, 16)}`);
  mkdirSync(dir, { recursive: true });
  if (!existsSync(out)) execFileSync("xcrun", ["swiftc", "-parse-as-library", "-swift-version", "5", "-default-isolation", "MainActor", "-O", "-module-cache-path", join(dir, "ModuleCache"), ...files, "-o", out], { stdio: ["ignore", "ignore", "inherit"] });
  return out;
}

/** A run's rows with the choice and the word meanings each would have had. */
export async function rowsOf(from, run) {
  const rows = (await scored(from, [run])).map((x) => ({ ...x, choice: pickOf(x), menu: x.r.calls?.find((c) => c.prompt === "understand")?.menu ?? [] })), near = alike(rows);
  return rows.map((x) => ({ ...x, alike: (near.get(x.s.id) ?? []).map(([id, score]) => ({ id, score })), half: half(x.s.topic ? `${x.s.language}/${x.s.topic}` : x.s.id) }));
}
/** What the phone's rules answer for these rows: [{ plain, chose, asOwn, filled }]. */
export function answers(rows, exe = program(), env = {}) {
  const input = rows.map(({ s, r, choice, menu, alike }) => {
    const { title, actions: _, belongs, ...facts } = JSON.parse(r.raw ?? "{}").subjects?.[0] ?? {};
    const named = (p) => ({ key: p.key, history: p.history, lists: p.lists.map(({ projectType: _, starts: __, ...l }) => l) });
    return JSON.stringify({ me: named({ ...s.person, history: s.history }), ...(s.other ? { other: named(s.other) } : {}), day: DAY, capture: { title, belongs, facts: { v: 1, ...facts } }, choice: { ...choice, menu }, alike });
  });
  const out = execFileSync(exe, { input: input.join("\n") + "\n", maxBuffer: 1 << 30, env: { ...process.env, ...env } }).toString().trim().split("\n").map((l) => JSON.parse(l));
  if (out.length !== rows.length) throw new Error("the filing rules stopped early");
  return out;
}

const NONE = { chosen: null, offered: [], why: [] };
/** One row's answers to the frozen questions under another filing: what marking.mjs leaves out stays out. */
export function under(x, filing) {
  if (!(JSON.parse(x.r.raw ?? "{}").subjects?.[0]?.concepts)) filing = NONE;
  const want = x.c.expected.list, { j } = x;
  return { ...x, filing, j: { ...j, first: j.first === null ? null : filing.offered[0] === want.ids[0], offered: j.offered === null ? null : filing.offered.includes(want.ids[0]),
    asked: j.asked === null ? null : !filing.chosen && want.ids.every((i) => filing.offered.includes(i)), nowhere: j.nowhere === null ? null : !filing.chosen } };
}
export const GROUPS = [["all", () => true], ["nothing learned", (x) => !x.s.habit], ["learned", (x) => x.s.habit], ["changed", (x) => x.s.habit === "changed"]];
const LINES = [...QUESTIONS.slice(0, 6), ["Chose a list by itself (where one is right)", (x) => x.j.first === null ? null : x.filing.chosen !== null]];
export function table(ways) {
  const row = (cells) => `| ${cells.join(" | ")} |`;
  return [row(["", ...ways.flatMap(([n]) => GROUPS.map(([g]) => `${n}: ${g}`))]), row(["---", ...ways.flatMap(() => GROUPS.map(() => "---:"))]),
    ...LINES.map(([name, f]) => row([name, ...ways.flatMap(([, xs]) => GROUPS.map(([, g]) => share(xs.filter(g), f)))]))].join("\n");
}

if (process.argv[1]?.endsWith("thousand/combined.mjs")) {
  const argv = process.argv.slice(2), topics = flag(argv, "topics"), misses = flag(argv, "misses");
  const rows = (await rowsOf(resolve(flag(argv, "from")), resolve(flag(argv, "run")))).filter((x) => !topics || x.half === topics), said = answers(rows);
  const way = (name) => rows.map((x, i) => under(x, said[i][name]));
  if (misses) {
    const bad = { first: (x) => x.j.first === false, asked: (x) => x.j.asked === false, silent: (x) => x.j.nowhere !== null && x.filing.offered.length > 0, wrong: QUESTIONS[5][1] }[misses];
    for (const x of way("filled").filter(bad)) {
      const n = new Map(x.s.person.lists.map((l) => [l.key, `${l.name}${l.by || l.shared?.length ? " (shared)" : ""}`])), g = JSON.parse(x.r.raw ?? "{}").subjects?.[0] ?? {}, w = x.c.expected.list, name = (k) => n.get(k) ?? k;
      console.log(`${x.s.id} ${x.half} ${x.s.habit ?? "-"} ${x.s.who} | ${g.title} <${g.type}> [${(g.belongs ?? []).join(", ")}]\n   want ${w.ask ? "ASK " : ""}${w.ids.map(name).join(" + ") || "nothing"} (${x.s.why}); read ${name(x.choice.list)} ${x.choice.fit} also ${x.choice.also.map(name).join(", ")}; got ${x.filing.chosen ? "CHOSE " : ""}${x.filing.offered.map((k, i) => `${name(k)} <${x.filing.why[i]}>`).join(" / ") || "nothing"}`);
    }
  } else console.log(`${rows.length} scenarios${topics ? `, the ${topics} half` : ""}\n\n${table([["Without", way("plain")], ["Bench rule", rows.map((x) => under(x, phone(x.filing, x.choice)))], ["With", way("chose")], ["None shared", way("asOwn")], ["And meanings", way("filled")]])}`);
}
