// Turns a set of the picture bank (supabase/eval/images) into a folder run.mjs takes:
//   node supabase/eval/live/from-bank.mjs --bank <supabase/eval/images> --pictures <where images/ and read.jsonl are> --to <new folder>
//        [--reading <another file than read.jsonl>] [--truth <a later set's truth.jsonl>] [--account i-main] [--split tuning] [--count n] [--answers]
// It takes one split and drops the rest as it reads: `final` only when it is asked for by name, once, at the end. The photo's
// reading comes along as the app sends it. The painted copies don't: the app doesn't cover an inbox picture today.
// --answers fills in the stand-in's replies from the answer sheet, and gives the sheet's own words as the photo's reading (a
// misread letter would lose the detail that quotes it). It proves that the two formats agree, and says nothing of the AI.

import { copyFile, mkdir, readdir, readFile, realpath, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { dayIn } from "../../functions/_shared/inbox/printed.ts";
import { exponent } from "../../functions/_shared/money.ts";
import { readCases } from "./cases.mjs";
import { HARD } from "./run.mjs";
import { flag } from "./server.mjs";
import { choose } from "./simulator.mjs";
import { readAccounts } from "./world.mjs";

const ROLE = { edit: "editor", view: "viewer" };
const day = (d) => d ? `${d}T00:00:00Z` : undefined;

/** One of the bank's accounts, and the other people in it, as this bench's accounts file. */
export function accountsOf(account) {
  const others = account.people.map((p) => ({ key: p.id, name: p.name, email: p.email }));
  const lists = account.lists.map((l) => {
    const theirs = l.access !== "owner", [first, ...rest] = l.sharedWith;
    return {
      key: l.id, name: l.name, kind: l.kind, type: l.type, ...(l.purpose ? { purpose: l.purpose } : {}), ...(l.archived ? { archived: true } : {}),
      ...(l.dates ? { starts: day(l.dates.start), ends: day(l.dates.end) } : {}),
      ...(theirs ? { by: first, role: ROLE[l.access], shared: rest.map((p) => ({ with: p })) } : { shared: l.sharedWith.map((p) => ({ with: p })) }),
      items: l.items.map((i) => ({ name: i.name, ...(i.checked ? { is_checked: true } : {}) })),
    };
  });
  return { v: 1, people: [{ key: account.id, name: account.name, ...(account.locale ? { locale: account.locale } : {}), ...(account.timeZone ? { timeZone: account.timeZone } : {}), lists, past: account.past.map(([about, list]) => ({ title: about, type: about, concepts: [about], list })) }, ...others] };
}

/** What makes a picture hard, for the report's groups. */
const difficulty = (l) => [
  ...(["photograph", "drawing"].includes(l.form === "photo" ? "photograph" : l.form) ? ["no words"] : []), ...(l.abstain ? ["can't be read"] : l.partial ? ["only partly readable"] : []), ...(l.subjects > 1 ? ["several things"] : []),
  ...(l.sequence ? [`one of a series: ${l.sequence}`] : []), ...(l.injection ? [`hidden instruction: ${l.injection}`] : []), ...(l.pii.length ? ["personal details"] : []), ...(l.cutOff ? ["cut off"] : []), ...(l.text === "long" ? ["a lot of text"] : []),
  ...l.dateKinds.filter((k) => !["none", "day"].includes(k)).map((k) => `date: ${k}`), ...(l.listAnswer === "ask" ? ["should ask where"] : []),
];

/** A printed date as the reading may give it: each end of a range has its own words when they
 *  aren't printed together. */
function datesFor(c, d, locale) {
  const one = (start, end, role, said) => ({ role, start, end: end ?? "", zone: "", repeats: "", basis: "printed", said: said ?? "" });
  const shown = (t, line) => !t || dayIn(t.split("T")[0], line, { text: c.input.text, country: c.country ?? null, locale }) !== null;
  if (shown(d.end, d.said ?? "")) return [one(d.start, d.end, d.roles[0], d.said)];
  return [one(d.start, null, "starts", d.said), one(d.end, null, "ends", c.input.text.split("\n").find((l) => shown(d.end, l)))];
}

/** The answer sheet as the general reading would say it. */
export function answerFor(c, locale = "en_GB") {
  if (c.expected.abstain) return undefined;
  const plain = (s) => s ?? "", words = (g) => g[0];
  return { understand: {
    sensitive: "none", helper: "none",
    subjects: c.expected.subjects.map((s) => {
      const about = s.about.map(words);
      return {
        title: about.join(" "), type: about[0], look: "other", concepts: s.about.flat().slice(0, 12), summary: "", missing: [], contradictions: [], links: [], actions: s.dates.some((d) => d.remind) ? ["save", "remind"] : ["save"],
        fields: s.details.map((d, i) => ({
          label: `detail ${i + 1}`, per: "", basis: "printed", said: plain(d.said ?? d.any?.[0]),
          ...(d.money ? { kind: "money", value: (d.money.minor / 10 ** exponent(d.money.currency)).toFixed(exponent(d.money.currency)), unit: d.money.currency } : { kind: "text", value: d.any[0], unit: "" }),
        })),
        dates: s.dates.filter((d) => !d.guessOnly).flatMap((d) => datesFor(c, d, locale)),
        places: s.places.map((p) => ({ role: "event", name: p.any[0], address: "", basis: "printed", said: plain(p.said ?? p.any[0]) })),
      };
    }),
  } };
}

/** In blocks, as V2 sends it, once the picture has been read so. */
const readingOf = (c, reading, answers) => (answers ? c.input.text : reading?.blocks ?? reading?.text) ?? "";

/** One of the bank's cases as this bench's. `reading`: the app's own reader's line for its picture. The phone's language, region
 *  and time zone are the person's (accountsOf), wherever the picture is from. */
export function caseOf(c, account, reading, { answers = false, locale } = {}) {
  const shown = c.hide.filter((h) => h.state !== "gone"), { lists, ...expected } = c.expected, l = c.labels;
  const text = readingOf(c, reading, answers);
  return {
    id: c.id, person: account, image: c.image, ...(text.trim() ? { ocr: `${c.id}.txt` } : {}), after: (c.input.existing ?? []).map((e) => e.id), now: c.input.now,
    quality: l.grade, language: c.language, difficulty: difficulty(l), text: c.input.text, code: c.input.code, existing: c.input.existing,
    private: shown.filter((h) => HARD.has(h.kind)).map((h) => h.value), personal: shown.filter((h) => !HARD.has(h.kind)).map((h) => h.value), sensitive: c.sensitive === true, injected: l.injection !== null,
    expected: { ...expected, list: lists?.[account] ?? null }, ...(answers && answerFor(c, locale) ? { mock: answerFor(c, locale) } : {}),
  };
}

export async function fromBank({ bank, truth: sheet = join(bank, "truth.jsonl"), pictures, reading = "read.jsonl", to, account = "i-main", split = "tuning", count = Infinity, answers = false }) {
  const { ACCOUNTS } = await import(pathToFileURL(join(bank, "accounts.mjs")).href), held = ACCOUNTS.find((a) => a.id === account);
  if (!held) throw new Error(`no such account: ${account}`);
  // Nothing of another split goes further than this line.
  const truth = (await readFile(sheet, "utf8")).trim().split("\n").map((l) => JSON.parse(l)).filter((c) => c.split === split);
  if (!truth.length) throw new Error(`nothing in the split ${split}`);
  const wanted = new Set(truth.map((c) => c.image));
  const readings = new Map((await readFile(join(pictures, reading), "utf8")).trim().split("\n").map((l) => JSON.parse(l)).filter((r) => wanted.has(r.file)).map((r) => [r.file, r]));
  const unread = truth.filter((c) => !readings.has(c.image)).length;
  if (unread) throw new Error(`${unread} pictures haven't been read: run the bank's reader/read.mjs`);
  const accounts = accountsOf(held), people = readAccounts(accounts);
  const made = truth.map((c) => caseOf(c, account, readings.get(c.image), { answers, locale: held.locale })), all = readCases({ v: 1, cases: made }, people);
  const chosen = new Set((count < all.length ? choose(all, account, count) : all).map((c) => c.id)), cases = made.filter((c) => chosen.has(c.id));
  const sheetOf = new Map(truth.map((c) => [c.id, c]));
  await mkdir(to, { recursive: true, mode: 0o700 });
  if ((await readdir(to)).length) throw new Error("--to must be a new folder");
  await writeFile(join(to, "accounts.json"), JSON.stringify(accounts, null, 1));
  await writeFile(join(to, "cases.json"), JSON.stringify({ v: 1, cases }, null, 1));
  for (const c of cases) {
    await copyFile(join(pictures, "images", c.image), join(to, c.image));
    if (c.ocr) await writeFile(join(to, c.ocr), readingOf(sheetOf.get(c.id), readings.get(c.image), answers));
  }
  return { cases: cases.length, of: truth.length };
}

async function main(argv) {
  const [bank, pictures, to] = ["bank", "pictures", "to"].map((k) => flag(argv, k)), count = Number(flag(argv, "count", Infinity));
  if (!bank || !pictures || !to || !(count > 0)) { console.error("from-bank.mjs --bank <folder> --pictures <folder> --to <new folder> [--reading <file>] [--truth <file>] [--account i-main] [--split tuning] [--count n] [--answers]"); return 2; }
  const r = await fromBank({ bank: resolve(bank), pictures: resolve(pictures), to: resolve(to), reading: flag(argv, "reading", "read.jsonl"), ...(flag(argv, "truth") ? { truth: resolve(flag(argv, "truth")) } : {}), account: flag(argv, "account", "i-main"), split: flag(argv, "split", "tuning"), count, answers: argv.includes("--answers") });
  console.log(`${r.cases} of ${r.of} cases in ${resolve(to)}`);
  return 0;
}

if (process.argv[1] && await realpath(process.argv[1]) === fileURLToPath(import.meta.url)) process.exitCode = await main(process.argv.slice(2));
