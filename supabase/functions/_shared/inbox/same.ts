// Whether a capture is about something the same person saved before (ClearList V2 UNI; android/docs/API_CONTRACT.md §19.4).
// What identifies a thing is what it prints about itself: a reference, its name, where it is, who it is with or from, and
// its day. The words a change is announced in ("moved", "cancelled") are not looked at: they differ by language and by
// sender. A fit is only ever offered, beside saving the capture as its own item, for the person to choose. Pure: no
// network, no database, no logs.

import type { FactField, ItemFacts } from "./facts.ts";
import { fold, joined, mostOf, partOf, tokensOf, wholeOf } from "./codes.ts";
import { SENDER } from "./names.ts";
import { norm } from "./prompts.ts";

export type SavedBefore = { import: string; state: string; item: string; title: string | null; facts: ItemFacts | null };
/** `day`: by its name and the day it had, for a capture that says something happened to it. */
export type Fit = { item: string; import: string; by: "reference" | "name"; day?: true };

/** The words of a text, as things are compared by them. */
export const words = (s: string | null | undefined): string[] => norm(s ?? "").split(/[^\p{L}\p{N}]+/u).filter((w) => w.length > 1);
const sameSet = (a: string[], b: string[]) => a.length > 0 && new Set(a).size === new Set(b).size && a.every((w) => b.includes(w));
const meet = <T>(a: T[], b: T[]) => a.some((x) => b.includes(x));

/** What a thing is numbered by: a run of letters and digits, hyphens and slashes with a digit in it and five or more
 *  characters without the marks, that isn't a day or a time. Upper case, marks removed. */
function references(title: string | null, facts: ItemFacts | null, more: string[] = []): string[] {
  const texts = [title ?? "", ...(facts?.fields ?? []).flatMap((f: FactField) => f.kind === "text" ? [f.text] : f.kind === "number" && !f.unit ? [f.number] : []), ...more];
  const out = new Set<string>();
  for (const t of texts) {
    const whole = t.normalize("NFKC").trim();
    // One code printed in groups ("QD4 7RX"): the whole detail is capitals and digits, and nothing in it is a word, an hour or a month.
    if (/^(?:[A-Z0-9]{1,5} ){1,3}[A-Z0-9]{2,5}$/.test(whole) && (whole.match(/\d/g) ?? []).length > 1 && whole.length > 6 && !/(?<![A-Z0-9])(?:[A-Z]{3,}|\d*[AP]M)(?![A-Z0-9])/.test(whole)) out.add(whole.replaceAll(" ", ""));
    for (const run of joined(whole).match(/[\p{L}\p{N}][\p{L}\p{N}\-/]{3,}/gu) ?? []) {
      if (/^\d{1,4}[-/]\d{1,2}([-/]\d{1,4})?$/.test(run)) continue;
      const plain = run.replace(/[-/]/g, "").toUpperCase();
      if (plain.length >= 5 && /\d/.test(plain) && (/\p{L}/u.test(plain) || plain.length >= 6)) out.add(plain);
    }
  }
  return [...out];
}
/** What everything a capture was read as is numbered by. */
export const printedNumbers = (u: { subjects: { title: string | null; facts: ItemFacts }[] }): string[] => [...new Set(u.subjects.flatMap((s) => references(s.title, s.facts)))];

/** Every distinctive run among its details, as a page's are found: under its label, so that one of the person's own is none. */
const detailsOf = (title: string | null, facts: ItemFacts | null) => [title ?? "", ...(facts?.fields ?? []).flatMap((f) => f.kind === "text" ? [`${f.label}: ${f.text}`] : f.kind === "number" && !f.unit ? [`${f.label}: ${f.number}`] : [])].join("\n");
const runsOf = (s: SavedBefore) => tokensOf(detailsOf(s.title, s.facts));
/** The days of the year it prints, but for those `but`. */
const yearDays = (f: ItemFacts | null, but: string[] = []) => (f?.dates ?? []).filter((d) => d.basis !== "guessed").map((d) => d.start.startsWith("--") ? d.start.slice(2, 7) : d.start.slice(5, 10)).filter((d) => d.length === 5 && !but.includes(d));

/** Whether a detail of it, or its name, is or has in it the short or all-letter code `code`, as a word of its own. */
const saysCode = (s: SavedBefore, code: string) => [s.title ?? "", ...(s.facts?.fields ?? []).flatMap((f) => f.kind === "text" ? [f.text] : f.kind === "number" ? [f.number] : [])]
  .some((t) => t.normalize("NFKC").split(/[^\p{L}\p{N}/-]+/u).some((w) => fold(w) === fold(code)));

/** Its details that are nothing but a short code or one word in capitals. */
const shortCodes = (f: ItemFacts | null) => (f?.fields ?? []).flatMap((x) => x.kind === "text" && /^(?:[A-Z]{5,12}|(?=.*\d)[A-Z0-9]{3,4})$/.test(x.text.trim()) ? [x.text.trim()] : []);

const places = (f: ItemFacts | null) => (f?.places ?? []).map((p) => norm(p.name ?? "")).filter((n) => n.length > 2);
const values = (f: ItemFacts | null) => (f?.fields ?? []).flatMap((x: FactField) => x.kind === "text" || x.kind === "place" || x.kind === "choice" ? [norm(x.text)] : []).filter((v) => v.length > 3);
/** A detail both have under the same label that says something else: "Zone K" and "Zone F" are two things. */
function differs(a: ItemFacts | null, b: ItemFacts | null): boolean {
  const said = (f: ItemFacts | null) => new Map((f?.fields ?? []).flatMap((x: FactField) => x.kind === "text" || x.kind === "number" ? [[norm(x.label), norm(x.kind === "text" ? x.text : x.number)] as const] : []));
  const theirs = said(b);
  return [...said(a)].some(([label, value]) => theirs.has(label) && theirs.get(label) !== value);
}
/** Whether anything of it was read from its own words. A picture of a kettle prints nothing: its name is the reader's. */
const printed = (f: ItemFacts | null) => [...(f?.fields ?? []), ...(f?.dates ?? []), ...(f?.places ?? [])].some((x) => x.basis === "printed" || x.basis === "checked" || x.basis === "you");
/** Whether both print the same moment, to the minute. */
const sameMoment = (a: ItemFacts, b: ItemFacts | null) =>
  meet(...([a, b].map((f) => (f?.dates ?? []).filter((d) => d.role === "starts" && (d.time || d.start.length > 10)).map((d) => `${d.start}|${d.time ?? ""}`)) as [string[], string[]]));
/** Whether one of `named` is said in the other's details: who a booking is with is a place to one reading and a detail to another. */
const saidIn = (named: string[], f: ItemFacts | null) => values(f).some((v) => named.some((n) => v.includes(n)));
const days = (f: ItemFacts | null) => (f?.dates ?? []).map((d) => d.start.slice(0, 10)).filter((d) => d.length === 10);

/**
 * The earlier saves `title` and `facts` fit, best first, at most three. One that prints the same reference fits, and when
 * any does only those count. Otherwise the two must have the same name, word for word in any order, with something more
 * in common (a word of what kind of thing it is, the place, a detail's value, a day), no reference that differs and no
 * detail under the same label that says something else. The name has to be one: a title that only says what kind of
 * thing it is ("Note" for a note) names nothing, and two of those are not the same thing for it. A name of a single word
 * needs the same place or day, not just the same kind or a line in common. Nor is a name the reader gave to something
 * that prints nothing enough (two photographs of a green umbrella are two umbrellas, for all it can tell). Never one that is
 * somewhere else: when both say where and neither place is within the other, they are two things. Unless they print the same
 * reference and either start at the same minute or one names the other's place among its details: then two readings took
 * another line of the page for the place. `told`: the number the reading says the capture goes by, as good as one in its details.
 * `weak`: such a number that is short or only letters: it counts when one is named in the other too, or both are the same kind of thing.
 * `codes`: every distinctive run the page prints (codes.ts), whatever it is: one in common counts when most of the name or the start is the same too.
 * `loose`: those of them that stand on one line. `words`: what may be a short code or one of only letters. `page`: the words the page prints.
 * `had`: for a capture that says something was changed or cancelled, the days that thing may have had. The same name and one of them say which
 * it is without a code, unless each goes by a code and not by the same one; with none of them, or beside a code the
 * earlier one doesn't hold, a name says nothing. Nor does the sender's name, on its own, for any capture.
 */
export function savedBefore(title: string | null, facts: ItemFacts, saved: SavedBefore[], { told = [], weak = [], codes = [], loose = codes, words: short = [], page = new Set(), had }: { told?: string[]; weak?: string[]; codes?: string[]; loose?: string[]; words?: string[]; page?: ReadonlySet<string>; had?: string[] } = {}): Fit[] {
  const refs = references(title, facts, told), name = words(title), where = places(facts), kind = words(facts.type), said = values(facts), on = days(facts);
  const mine = tokensOf(detailsOf(title, facts)).tokens;
  const fits: (Fit & { on: boolean })[] = [];
  for (const s of saved) {
    if (!s.item || fits.some((f) => f.item === s.item)) continue;
    const theirs = places(s.facts);
    const their = references(s.title, s.facts), theirKind = words(s.facts?.type);
    // A page heads one thing several ways, and a reading keeps one as its name and the others among its details.
    const named = mostOf(name, new Set(words(s.title))) || mostOf(words(s.title), new Set(name)) || (codes.length > 0 && mostOf(words(s.title), page)) || (name.length > 1 && (s.facts?.fields ?? []).some((f) => f.kind === "text" && !SENDER.test(f.label.trim()) && words(f.text).length > 1 && mostOf(words(f.text), new Set(name))));
    const alike = (theirKind.length > 0 && (sameSet(name, theirKind) || sameSet(kind, theirKind))) || (theirKind.length > 1 && [name, kind, [...page]].some((w) => mostOf(theirKind, new Set(w))));
    const { tokens: runs, own } = runsOf(s), theirDays = yearDays(s.facts), onOne = !!had && meet(had, theirDays), other = !!had?.length && theirDays.length > 0 && !onOne;
    const known = [...told, ...weak].map(fold).flatMap((c) => wholeOf(c, codes.map(fold))), another = known.length > 0 && runs.length > 0 && !runs.some((r) => known.some((c) => c === r || partOf(c, r))) && !weak.some((c) => saysCode(s, c));
    const strange = loose.filter((c) => !runs.some((r) => partOf(fold(c), r) || r === fold(c)) && !codes.some((x) => x !== c && partOf(fold(c), fold(x)) && runs.includes(fold(x))));
    const detail = (facts.fields ?? []).some((f) => f.kind === "text" && !SENDER.test(f.label.trim()) && words(f.text).length > 1 && !/\d{3}/.test(f.text) && (s.facts?.fields ?? []).some((x) => x.kind === "text" && !SENDER.test(x.label.trim()) && sameSet(words(f.text), words(x.text))));
    const numbered = meet(refs.filter((x) => !own.includes(fold(x))), their) || (!other && meet(told.map(fold), runs)) || (codes.map(fold).some((c) => runs.some((r) => r === c || (r.length > 5 && partOf(c, r)))) && !another && !other && (named || alike || onOne || detail || sameMoment(facts, s.facts))) || (weak.some((c) => saysCode(s, c)) && (named || alike || meet(on, days(s.facts))));
    if (where.length && theirs.length && !where.some((a) => theirs.some((b) => a.includes(b) || b.includes(a)))
      && !(numbered && (sameMoment(facts, s.facts) || saidIn(where, s.facts) || saidIn(theirs, facts)))) continue;
    if (numbered) { fits.push({ item: s.item, import: s.import, on: onOne, by: "reference" }); continue; }
    // Each goes by a code, and not by the same one.
    if (mine.length > 0 && runs.length > 0 && !mine.some((c) => runs.some((r) => r === c || partOf(c, r)))) continue;
    if (onOne && named && !another && strange.length === 0 && short.every((c) => saysCode(s, c))) { fits.push({ item: s.item, import: s.import, on: onOne, by: "name", day: true }); continue; }
    // The same page in other words: one kind of thing at one minute, with a detail in common.
    if (!had && alike && detail && !another && strange.length === 0 && sameMoment(facts, s.facts)) { fits.push({ item: s.item, import: s.import, on: onOne, by: "name" }); continue; }
    // Something happened to a thing of another day, or to one that goes by a code nothing says is this one's.
    if (had && ((!onOne && theirDays.length > 0) || known.length + strange.length > 0)) continue;
    // Of another day, and under a code that nothing says is this one's.
    if (known.length > 0 && !known.some((c) => runs.includes(c)) && yearDays(facts).length > 0 && theirDays.length > 0 && !meet(yearDays(facts), theirDays)) continue;
    if (another || refs.length + weak.length && their.length + shortCodes(s.facts).length) continue;
    // A name of one word is a heading as often as a name ("Rota"): then only where or when it is says it is the same one.
    // Nor is the name of who it is from: everything they send has it.
    const signed = [facts, s.facts].some((f) => (f?.fields ?? []).some((x) => x.kind === "text" && SENDER.test(x.label.trim()) && sameSet(name, words(x.text))));
    const firm = meet(where, theirs) || meet(on, days(s.facts));
    const more = firm || (new Set(name).size > 1 && !signed && (meet(kind, theirKind) || meet(said, values(s.facts))));
    // Against both kinds together: "Gym membership renewal", a gym membership to one reading and a renewal notice to the
    // other, says what kind of thing they are and no more. Then only where or when it is, or a detail of it, joins them.
    const generic = name.every((w) => kind.includes(w) || theirKind.includes(w));
    const same = (firm || !generic || meet(said, values(s.facts))) && name.some((w) => !kind.includes(w)) && name.some((w) => !theirKind.includes(w)) && printed(facts) && printed(s.facts);
    if (same && sameSet(name, words(s.title)) && more && !differs(facts, s.facts)) fits.push({ item: s.item, import: s.import, on: onOne, by: "name" });
  }
  const numbered = fits.filter((f) => f.by === "reference"), some = numbered.length ? numbered : fits;
  // One code on several things: the one that had the day this capture gives.
  return (some.some((f) => f.on) ? some.filter((f) => f.on) : some).slice(0, 3).map(({ on: _, ...f }) => f);
}
