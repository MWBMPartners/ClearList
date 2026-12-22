// Files a run's records again with the rules as they are in this checkout, so a change to the rules costs nothing to measure:
//   node supabase/eval/live/refile.mjs --images <folder> --out <run folder> [--account i-second,i-third] [--others] [--people <file>] [--translate] [--belongs <file>] [--misses]
// --account: the bank's other people's lists for the same pictures, scored by its answer sheet's `tuning` half. --others: the
// people in others.json, by the pictures' topics. --people: the same for another file of them (aside.json: once, at the end).
// --belongs: { "<case id>": ["words"] } for records made before the reading gave them, and `<file>-<language>.json` beside it for
// a person with another language; without it the record's own are used.
import { readFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { mayRead } from "../../functions/_shared/ai/lists.ts";
import { ACCOUNTS } from "../images/accounts.mjs";
import { loadCases as bankCases } from "../images/cases.mjs";
import { loadFolder } from "./cases.mjs";
import { accountsOf } from "./from-bank.mjs";
import { judge } from "./report.mjs";
import { openRules, question } from "./rules.mjs";
import { readRecords } from "./run.mjs";
import { flag } from "./server.mjs";
import { readAccounts } from "./world.mjs";

const argv = process.argv.slice(2), images = resolve(flag(argv, "images")), out = resolve(flag(argv, "out"));
const json = async (path) => JSON.parse(await readFile(path, "utf8")), byHand = flag(argv, "belongs") ? await json(flag(argv, "belongs")) : null;
const main = await json(join(images, "accounts.json")), cases = await loadFolder(images, readAccounts(main)), records = await readRecords(join(out, "records.jsonl"));
// --translate: a person with a `language` gets `belongs` in it, from belongs-words.json, as a reading with their locale would give.
const words = argv.includes("--translate") ? await json(new URL("belongs-words.json", import.meta.url)) : null;
// --about: { "<person>/<list>": ["words"] }, what each list is for as a reading of the list itself would say it (`ListProfile.about`).
const about = flag(argv, "about") ? await json(flag(argv, "about")) : null;
// A list the server would leave out for what is on it is left out here too.
const read = (l) => ({ name: l.name, kind: l.type ?? "general", items: (l.items ?? []).map((i) => typeof i === "string" ? i : i.name).slice(0, 12) });
const learns = argv.includes("--learn");
const rules = openRules(flag(argv, "rules") ? { ios: resolve(flag(argv, "rules")) } : {});

/** A run made before the answer carried `belongs` still has it in the reading's own reply: that subject's, by its title. */
function said(r, title) {
  for (const call of r.calls ?? []) {
    try { const all = JSON.parse(call.raw).subjects ?? [], s = all.find((x) => x.title === title) ?? all[0]; if (Array.isArray(s?.belongs)) return s.belongs; } catch { /* not a reading */ }
  }
}

/** One person's lists against every record. `answers`: the right list per case id; the run's own person has them in its cases. */
async function refile(person, answers, given = byHand, language = null) {
  const own = language && words?.[language];
  person.listIds = new Map(person.lists.map((l) => [l.key, l.key]));
  if (about) person = { ...person, lists: person.lists.map((l) => ({ ...l, about: !l.archived && mayRead(read(l)) ? about[`${person.key}/${l.key}`] : undefined })) };
  const judged = [];
  for (const c of cases) {
    const r = records.get(c.id), list = answers ? answers.get(c.id) ?? null : c.expected.list;
    if (!r?.raw || !list) continue;
    const { title, actions: _, belongs, ...facts } = JSON.parse(r.raw).subjects?.[0] ?? {};
    const subject = { title, facts: { v: 1, ...facts }, belongs: given ? given[c.id] : belongs ?? said(r, title) };
    if (own && subject.belongs) subject.belongs = subject.belongs.map((b) => own[b.toLowerCase()] ?? b);
    const filing = { chosen: null, offered: [], words: [] };
    if (facts.concepts) {
      const { places } = await rules.ask(question(person, subject, { now: new Date(c.now ?? "2026-12-22T09:00:00Z").toISOString(), zone: person.timeZone ?? c.timeZone }));
      filing.offered = places.suggestions.map((s) => s.id).filter(Boolean);
      filing.words = places.suggestions.filter((s) => s.id).map((s) => `${s.reason === "purpose" ? s.field : s.reason}:${(s.words ?? []).join("+")}`);
      if (places.preselect) filing.chosen = filing.offered[0] ?? null;
    }
    // --learn: the person then puts it where it belongs, and the next thing is filed knowing that.
    if (learns && facts.concepts && list.ids.length === 1 && !list.ask) person.past = [...(person.past ?? []), { title, type: facts.type, concepts: facts.concepts, belongs: subject.belongs, list: list.ids[0], day: "2026-12-01" }];
    judged.push({ c, list, title, filing, belongs: subject.belongs ?? [], j: judge({ ...c, expected: { ...c.expected, list } }, { ...r, filing }) });
  }
  const share = (key) => { const asked = judged.filter((x) => x.j[key] !== null); return `${asked.filter((x) => x.j[key]).length}/${asked.length}`; };
  const none = judged.filter((x) => x.j.nowhere !== null), one = judged.filter((x) => x.j.first !== null), ask = judged.filter((x) => x.j.asked !== null);
  const chose = one.filter((x) => x.filing.chosen);
  console.log(`${person.key}: first ${share("first")}, offered ${share("offered")}, asked ${share("asked")}, nowhere ${share("nowhere")}; chosen for them ${chose.length}, wrongly ${chose.filter((x) => !x.j.first).length};`,
    `offered beside the right one ${(one.reduce((n, x) => n + x.filing.offered.filter((o) => !x.list.ids.includes(o)).length, 0) / one.length).toFixed(2)}; something offered where nothing belongs ${none.filter((x) => x.filing.offered.length).length}/${none.length}; both shown when it should ask ${ask.filter((x) => x.list.ids.every((i) => x.filing.offered.includes(i))).length}/${ask.length}`);
  if (!argv.includes("--misses")) return;
  const name = (id) => person.lists.find((l) => l.key === id)?.name;
  for (const { c, list, title, filing, belongs, j } of judged) if (j.first === false || j.asked === false || j.nowhere === false)
    console.log(` ${c.id} ${JSON.stringify(title)} [${belongs.join(", ")}] want ${list.ids.map(name).join(" / ") || "nothing"}${list.ask ? " (ask)" : ""}; got ${filing.chosen ? "CHOSE " : ""}${filing.offered.map((o, i) => `${name(o)} <${filing.words[i]}>`).join(" / ")}`);
}

await refile(main.people[0]);
for (const id of (flag(argv, "account") ?? "").split(",").filter(Boolean)) {
  const held = ACCOUNTS.find((a) => a.id === id);
  await refile(accountsOf(held).people[0], new Map(bankCases({ account: id, split: "tuning" }).map((c) => [c.id, c.expected.list])), byHand, held.locale?.slice(0, 2));
}
for (const file of [argv.includes("--others") && new URL("others.json", import.meta.url), flag(argv, "people")].filter(Boolean)) {
  const topic = new Map(bankCases({ split: "tuning" }).map((c) => [c.id, c.labels.topic]));
  for (const { home, language, ...person } of (await json(file)).people) {
    const answers = new Map(cases.map((c) => { const ids = [home[topic.get(c.id)] ?? []].flat(); return [c.id, { ask: ids.length > 1, ids }]; }));
    await refile(person, answers, language && byHand ? await json(flag(argv, "belongs").replace(/\.json$/, `-${language}.json`)).catch(() => byHand) : byHand, language);
  }
}
rules.close();
