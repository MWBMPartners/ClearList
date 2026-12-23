// Whether a capture is about something the same person saved before (ClearList V2 UNI; android/docs/API_CONTRACT.md §19.4).
// What identifies a thing is what it prints about itself: a reference, its name, where it is, who it is with or from, and
// its day. The words a change is announced in ("moved", "cancelled") are not looked at: they differ by language and by
// sender. A fit is only ever offered, beside saving the capture as its own item, for the person to choose. Pure: no
// network, no database, no logs.

import type { FactField, ItemFacts } from "./facts.ts";
import { joined, mostOf } from "./codes.ts";
import { norm } from "./prompts.ts";

export type SavedBefore = { import: string; state: string; item: string; title: string | null; facts: ItemFacts | null };
export type Fit = { item: string; import: string; by: "reference" | "name" };

const words = (s: string | null | undefined): string[] => norm(s ?? "").split(/[^\p{L}\p{N}]+/u).filter((w) => w.length > 1);
const sameSet = (a: string[], b: string[]) => a.length > 0 && new Set(a).size === new Set(b).size && a.every((w) => b.includes(w));
const meet = <T>(a: T[], b: T[]) => a.some((x) => b.includes(x));

/** What a thing is numbered by: a run of letters and digits, hyphens and slashes with a digit in it and five or more
 *  characters without the marks, that isn't a day or a time. Upper case, marks removed. */
function references(title: string | null, facts: ItemFacts | null, more: string[] = []): string[] {
  const texts = [title ?? "", ...(facts?.fields ?? []).flatMap((f: FactField) => f.kind === "text" ? [f.text] : f.kind === "number" && !f.unit ? [f.number] : []), ...more];
  const out = new Set<string>();
  for (const t of texts) {
    for (const run of joined(t.normalize("NFKC")).match(/[\p{L}\p{N}][\p{L}\p{N}\-/]{3,}/gu) ?? []) {
      if (/^\d{1,4}[-/]\d{1,2}([-/]\d{1,4})?$/.test(run)) continue;
      const plain = run.replace(/[-/]/g, "").toUpperCase();
      if (plain.length >= 5 && /\d/.test(plain) && (/\p{L}/u.test(plain) || plain.length >= 6)) out.add(plain);
    }
  }
  return [...out];
}
/** What everything a capture was read as is numbered by. */
export const printedNumbers = (u: { subjects: { title: string | null; facts: ItemFacts }[] }): string[] => [...new Set(u.subjects.flatMap((s) => references(s.title, s.facts)))];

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
 * `codes`: what the page prints that only looks like one (codes.ts): it counts when most of the name or the start is the same too.
 */
export function savedBefore(title: string | null, facts: ItemFacts, saved: SavedBefore[], { told = [], codes = [] }: { told?: string[]; codes?: string[] } = {}): Fit[] {
  const refs = references(title, facts, told), name = words(title), where = places(facts), kind = words(facts.type), said = values(facts), on = days(facts);
  const fits: Fit[] = [];
  for (const s of saved) {
    if (!s.item || fits.some((f) => f.item === s.item)) continue;
    const theirs = places(s.facts);
    const their = references(s.title, s.facts), seen = !meet(refs, their) && meet(codes, their) && (mostOf(name, new Set(words(s.title))) || mostOf(words(s.title), new Set(name)) || sameMoment(facts, s.facts)), numbered = seen || meet(refs, their);
    if (where.length && theirs.length && !where.some((a) => theirs.some((b) => a.includes(b) || b.includes(a)))
      && !(numbered && (sameMoment(facts, s.facts) || saidIn(where, s.facts) || saidIn(theirs, facts)))) continue;
    if (numbered) { fits.push({ item: s.item, import: s.import, by: "reference" }); continue; }
    if (refs.length && their.length) continue;
    const theirKind = words(s.facts?.type);
    // A name of one word is a heading as often as a name ("Rota"): then only where or when it is says it is the same one.
    const firm = meet(where, theirs) || meet(on, days(s.facts));
    const more = firm || (new Set(name).size > 1 && (meet(kind, theirKind) || meet(said, values(s.facts))));
    // Against both kinds together: "Gym membership renewal", a gym membership to one reading and a renewal notice to the
    // other, says what kind of thing they are and no more. Then only where or when it is, or a detail of it, joins them.
    const generic = name.every((w) => kind.includes(w) || theirKind.includes(w));
    const named = (firm || !generic || meet(said, values(s.facts))) && name.some((w) => !kind.includes(w)) && name.some((w) => !theirKind.includes(w)) && printed(facts) && printed(s.facts);
    if (named && sameSet(name, words(s.title)) && more && !differs(facts, s.facts)) fits.push({ item: s.item, import: s.import, by: "name" });
  }
  const numbered = fits.filter((f) => f.by === "reference");
  return (numbered.length ? numbered : fits).slice(0, 3);
}
