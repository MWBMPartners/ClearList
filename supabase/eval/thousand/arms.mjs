// Scores another way of choosing the list beside today's, over the same readings (MENU.md). A way is a function from one judged row
// (real.mjs `really`) to what the phone would offer: { offered, chosen }. Which questions are asked of a scenario is what
// score.mjs's frozen marking says, so an arm can never leave one out or bring one in.
import { choiceOf } from "../live/menu.mjs";
import { listsNow } from "./build.mjs";
import { questions, recent } from "./real.mjs";
import { share } from "./score.mjs";

const NONE = { chosen: null, offered: [] };
const GROUPS = [["all", () => true], ["nothing learned", (x) => !x.s.habit], ["learned habit", (x) => x.s.habit]];

/** The person's lists that can take a thing now, as the phone has them: `DestinationSuggest.eligible`, without groups and with
 *  no trip that is over. */
export function openLists(s, today) {
  const lists = listsNow(s), shut = new Set(lists.filter((l) => l.kind === "group" && l.archived).map((l) => l.key));
  return lists.filter((l) => l.kind !== "group" && !l.archived && l.role !== "viewer" && !shut.has(l.in) && !(l.ends && l.ends.slice(0, 10) < today));
}

/** One row under `way`: the frozen marking's questions, and as the app would really file it. */
export function under(row, way) {
  const filing = way(row), want = row.want, right = (f) => f.offered[0] === want?.ids[0], { j } = row;
  // Every list named is right only when none was put before the person.
  const plain = row.r.raw && (row.r.kinds ?? []).length ? { ...filing, offered: [...filing.offered, ...recent(row.s).filter((k) => !filing.offered.includes(k))].slice(0, 4) } : NONE;
  const real = row.way === "plain" ? questions({ ...row, c: row.c ?? { expected: { list: want, subjects: [] } } }, plain) : row.real;
  return {
    filing, real, s: row.s, first: j.first === null ? null : right(filing), offered: j.offered === null ? null : filing.offered.includes(want.ids[0]),
    asked: j.asked === null ? null : !filing.chosen && want.ids.every((i) => filing.offered.includes(i)), nowhere: j.nowhere === null ? null : !filing.chosen, silent: j.nowhere === null ? null : filing.offered.length === 0,
    wrong: want && row.r.measured?.places && filing.chosen ? want.ask || !want.ids.includes(filing.chosen) : null,
    chose: j.first === null ? null : filing.chosen !== null,
  };
}

export const today = (row) => row.filing;
const LINES = [
  ["Right list first", (x) => x.first], ["Right list offered at all", (x) => x.offered], ["Asked when two fit", (x) => x.asked], ["Chose a list by itself, and wrongly", (x) => x.wrong],
  ["Chose none when none fits", (x) => x.nowhere], ["Offered no list when none fits", (x) => x.silent], ["Chose a list by itself (where one is right)", (x) => x.chose],
  ["Really: right list first", (x) => x.real.first], ["Really: offered at all", (x) => x.real.offered], ["Really: asked when two fit", (x) => x.real.asked], ["Really: chose a list wrongly", (x) => x.real.wrong],
];
/** ways: [[name, way]…]. One table: each question, for each way, over all, nothing learned and a learned habit. */
export function armsTable(rows, ways) {
  const sets = ways.map(([name, way]) => [name, rows.map((r) => under(r, way))]);
  const head = ["", ...sets.flatMap(([n]) => GROUPS.map(([g]) => `${n}: ${g}`))];
  return [head, head.map((_, i) => i ? "---:" : "---"), ...LINES.map(([name, f]) => [name, ...sets.flatMap(([, xs]) => GROUPS.map(([, g]) => share(xs.filter(g), f)))])].map((r) => `| ${r.join(" | ")} |`).join("\n");
}

// ---------------------------------------------------------------- arm A: Haiku's choice from the menu

/** What today's matching rests on when the person has shown or said where such things go: nothing overrules it. */
const SETTLED = /^(?:startedHere|rule|related|datesInTrip|learned)\b/;
/** The phone's rule over today's answer (`filing`) and Haiku's choice (live/menu.mjs `choiceOf`). Haiku's word alone puts a list first and
 *  never chooses it: only where today's own matching chose the same one is it chosen. */
export function phone(filing, { list, fit, also }) {
  if (SETTLED.test(filing.why?.[0] ?? "") || fit !== "well") return filing;
  return { offered: [...new Set([list, ...also, ...filing.offered])].slice(0, 4), chosen: !also.length && filing.chosen === list ? list : null };
}
/** Haiku's choice for the thing the row is marked by: the first subject the server kept. */
export function pickOf(row) {
  const call = row.r.calls?.find((c) => c.prompt === "understand"), none = choiceOf(null, []);
  if (!call?.menu) return none;
  try {
    const kept = JSON.parse(row.r.raw).subjects[0], all = JSON.parse(call.raw).subjects, same = (a, b) => JSON.stringify(a) === JSON.stringify(b);
    return kept ? choiceOf((all.find((s) => s.title === kept.title) ?? all.find((s) => same(s.belongs, kept.belongs)) ?? all[0])?.choice, call.menu) : none;
  } catch { return none; }
}
