// What a booking's first capture calls it (ClearList V2 UNI). A page heads one booking several ways ("Main room, evening" over
// "Room hire"); a reader keeps one of them, and a later notice may print only another. So all of them are kept, as keyed hashes
// (reconcile.ts), and a notice is held against each. A name alone ties nothing. Pure.

import type { ItemFacts } from "./facts.ts";
import { norm, suspectLine } from "./prompts.ts";

type Described = { subjects: { title: string | null; facts: ItemFacts }[] };

/** What a reading puts who a page is from under. Everything from them has that name in common. */
export const SENDER = /^(?:from|by|sender|sent by|signed(?: by)?|business|company|firm|provider|organi[sz](?:er|ation)|council|school|airline|carrier|host|seller|shop|venue|entreprise|compagnie|firma|unternehmen|företag|empresa|compañía|azienda|compagnia|bedrijf|von|van|de|da|od|par)$/iu;

/** The most names kept of one capture. */
export const MOST_NAMES = 10;
/** The words of a text, as things are compared by them. */
export const wordsOf = (s: string | null | undefined): string[] => norm(s ?? "").split(/[^\p{L}\p{N}]+/u).filter((w) => w.length > 1);

/** `s` as names are compared: its words, whatever their order, marks and capitals. Null when there is no word in it. */
export function nameOf(s: string | null | undefined): string | null {
  const words = [...new Set(wordsOf(s))].sort();
  return words.some((w) => /\p{L}/u.test(w)) ? words.join(" ") : null;
}
/** Whether a name says more than what kind of thing it is. One word may be only that ("Rota"), unless the kind is known and is another. */
export function tellsApart(name: string, kind: string | null | undefined): boolean {
  const words = name.split(" "), kinds = new Set(wordsOf(kind));
  return (words.length > 1 || kinds.size > 0) && words.some((w) => !kinds.has(w));
}

/** Everything a first capture may be calling its booking, the reading's own names first: titles, kind, short details, and the page's
 *  short lines of two words or more with no number in them. `tells`: `tellsApart`. */
export function namesIn(u: Described | null | undefined, titles: (string | null)[], text: string | null): { name: string; tells: boolean }[] {
  const one = u?.subjects.length === 1 ? u.subjects[0] : null, out = new Set<string>();
  const add = (s: string | null | undefined, least = 1) => { const n = s && s.length <= 80 ? nameOf(s) : null; if (n && n.split(" ").length >= least && out.size < MOST_NAMES) out.add(n); };
  [one?.title, ...titles, one?.facts.type].forEach((s) => add(s));
  for (const f of one?.facts.fields ?? []) if (f.kind === "text" && !/\d{3}/.test(f.text)) add(f.text, 2);
  for (const l of (text ?? "").split(/\r\n|\r|\n|\f/u)) if (!/\d/.test(l) && !suspectLine(l)) add(l, 2);
  return [...out].map((name) => ({ name, tells: tellsApart(name, one?.facts.type) }));
}

/** The days, or the starts, a reading found printed, without the year: "03-06", "03-06T12:15". */
export function printedDays(u: Described | null | undefined, starts = false): string[] {
  return [...new Set((u?.subjects ?? []).flatMap((s) => s.facts.dates ?? []).filter((d) => d.basis === "printed" && !d.ask && !d.or && (!starts || d.role === "starts")).flatMap((d) => {
    const m = /^(?:\d{4}|-)-(\d{2}-\d{2})(?:T(\d{2}:\d{2}))?/.exec(d.start), time = m?.[2] ?? d.time;
    return m ? starts ? time ? [`${m[1]}T${time}`] : [] : [m[1]] : [];
  }))];
}
