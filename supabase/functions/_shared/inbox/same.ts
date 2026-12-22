// Whether a capture is about something the same person saved before (ClearList V2 UNI; android/docs/API_CONTRACT.md §19.4).
// What identifies a thing is what it prints about itself: a reference, its name, where it is, who it is with or from, and
// its day. The words a change is announced in ("moved", "cancelled") are not looked at: they differ by language and by
// sender. A fit is only ever offered, beside saving the capture as its own item, for the person to choose. Pure: no
// network, no database, no logs.

import type { FactField, ItemFacts } from "./facts.ts";
import { norm } from "./prompts.ts";

export type SavedBefore = { import: string; state: string; item: string; title: string | null; facts: ItemFacts | null };
export type Fit = { item: string; import: string; by: "reference" | "name" };

const words = (s: string | null | undefined): string[] => norm(s ?? "").split(/[^\p{L}\p{N}]+/u).filter((w) => w.length > 1);
const sameSet = (a: string[], b: string[]) => a.length > 0 && new Set(a).size === new Set(b).size && a.every((w) => b.includes(w));
const meet = <T>(a: T[], b: T[]) => a.some((x) => b.includes(x));

/** What a thing is numbered by: a run of letters and digits, hyphens and slashes with a digit in it and five or more
 *  characters without the marks, that isn't a day or a time. Upper case, marks removed. */
function references(title: string | null, facts: ItemFacts | null): string[] {
  const texts = [title ?? "", ...(facts?.fields ?? []).flatMap((f: FactField) => f.kind === "text" ? [f.text] : f.kind === "number" && !f.unit ? [f.number] : [])];
  const out = new Set<string>();
  for (const t of texts) {
    for (const run of t.normalize("NFKC").match(/[\p{L}\p{N}][\p{L}\p{N}\-/]{3,}/gu) ?? []) {
      if (/^\d{1,4}[-/]\d{1,2}([-/]\d{1,4})?$/.test(run)) continue;
      const plain = run.replace(/[-/]/g, "").toUpperCase();
      if (plain.length >= 5 && /\d/.test(plain) && (/\p{L}/u.test(plain) || plain.length >= 6)) out.add(plain);
    }
  }
  return [...out];
}
const places = (f: ItemFacts | null) => (f?.places ?? []).map((p) => norm(p.name ?? "")).filter((n) => n.length > 2);
const values = (f: ItemFacts | null) => (f?.fields ?? []).flatMap((x: FactField) => x.kind === "text" || x.kind === "place" || x.kind === "choice" ? [norm(x.text)] : []).filter((v) => v.length > 3);
const days = (f: ItemFacts | null) => (f?.dates ?? []).map((d) => d.start.slice(0, 10)).filter((d) => d.length === 10);

/**
 * The earlier saves `title` and `facts` fit, best first, at most three. One that prints the same reference fits, and when
 * any does only those count. Otherwise the two must have the same name, word for word in any order, with something more
 * in common (a word of what kind of thing it is, the place, a detail's value, a day), and no reference that differs. Never
 * one that is somewhere else: when both say where and neither place is within the other, they are two things.
 */
export function savedBefore(title: string | null, facts: ItemFacts, saved: SavedBefore[]): Fit[] {
  const refs = references(title, facts), name = words(title), where = places(facts), kind = words(facts.type), said = values(facts), on = days(facts);
  const fits: Fit[] = [];
  for (const s of saved) {
    if (!s.item || fits.some((f) => f.item === s.item)) continue;
    const theirs = places(s.facts);
    if (where.length && theirs.length && !where.some((a) => theirs.some((b) => a.includes(b) || b.includes(a)))) continue;
    const their = references(s.title, s.facts);
    if (meet(refs, their)) { fits.push({ item: s.item, import: s.import, by: "reference" }); continue; }
    if (refs.length && their.length) continue;
    const more = meet(kind, words(s.facts?.type)) || meet(where, theirs) || meet(said, values(s.facts)) || meet(on, days(s.facts));
    if (sameSet(name, words(s.title)) && more) fits.push({ item: s.item, import: s.import, by: "name" });
  }
  const numbered = fits.filter((f) => f.by === "reference");
  return (numbered.length ? numbered : fits).slice(0, 3);
}
