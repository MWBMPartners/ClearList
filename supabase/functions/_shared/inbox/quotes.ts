// Where a quote stands on a page (ClearList V2, the general reading's path; understand.ts, schemas.ts). A page breaks its lines
// where it runs out of room, so what a reader quotes and what the page prints can differ in nothing but a break, a space or a
// hyphen, and a value can go on where the quoted line stopped. Nothing here says what a value is: `wider` only gives the text
// round a quote, and whoever checks the value still has to find it printed there. Pure TypeScript: no logs.

import { norm, suspectLine } from "./prompts.ts";

const escaped = (c: string) => c.replace(/[.*+?^${}()|[\]\\/]/g, "\\$&");
const LETTER = /\p{L}/u, DIGIT = /\p{Nd}/u, EITHER = /[\p{L}\p{N}]/u;
/** `said` as a pattern that a break, a space or a hyphen in the middle of a word doesn't stop; null for one too short to tell. */
const loosely = (said: string): RegExp | null => {
  const chars = Array.from(said.replace(/\p{Cf}/gu, "")), out: string[] = [];
  if (chars.filter((c) => EITHER.test(c)).length < 3) return null;
  let gap = false, last = "";
  for (const c of chars) {
    if (c === " ") { gap = true; continue; }
    // Two numbers stay two, and one stays one: "1 4" is never "14". A word broken at the end of a line has a hyphen there.
    if (last) out.push(DIGIT.test(last) && DIGIT.test(c) ? (gap ? " " : "") : LETTER.test(last) && LETTER.test(c) && !gap ? "(?:-? )?" : " ?");
    out.push(escaped(c));
    last = c;
    gap = false;
  }
  return new RegExp(`${EITHER.test(chars[0]) ? "(?<![\\p{L}\\p{N}])" : ""}${out.join("")}${EITHER.test(last) ? "(?![\\p{L}\\p{N}])" : ""}`, "u");
};

/** Where `page` (`norm`ed) prints `said` (`norm`ed), whatever its lines and spaces do; null when it doesn't. */
export function standsAt(page: string, said: string): [number, number] | null {
  if (said === "") return null;
  const at = page.indexOf(said);
  if (at >= 0) return [at, at + said.length];
  const m = loosely(said)?.exec(page);
  return m ? [m.index, m.index + m[0].length] : null;
}
export const prints = (page: string, text: string): boolean => standsAt(page, norm(text)) !== null;

/** The lines of a content that follow each other. One that reads as an instruction to a model, which is no evidence for anything,
 *  parts what is before it from what is after. An empty line doesn't: a phone puts one inside a sentence where a picture's lines
 *  stand far apart, and a quote may run across it as well (prompts.ts `prepareSource`). */
export function blocksOf(text: string): string[][] {
  const out: string[][] = [[]];
  for (const raw of text.split(/\r\n|\r|\n|\f/u)) {
    const line = raw.trim();
    if (line === "") continue;
    if (suspectLine(line)) { if (out[out.length - 1].length) out.push([]); } else out[out.length - 1].push(line);
  }
  return out.filter((b) => b.length);
}

/** The most places of one quote that are looked at. One printed over and over doesn't say where it was read, and each takes time. */
const PLACES = 40;
/** `quote`, and then the text round it that a value it stops short of can go on into: the rest of its own line, then the line
 *  after it where it ends its line, and the one before where it begins it. At most `max` characters each. */
export function wider(blocks: readonly string[][], quote: string, max: number): string[] {
  const out = [quote], said = norm(quote), put = (t: string) => { if (Array.from(t).length <= max && !out.includes(t)) out.push(t); };
  let places = 0;
  for (const lines of blocks) {
    if (places === PLACES) break;
    const starts: number[] = [];
    let page = "";
    for (const line of lines) { if (page) page += " "; starts.push(page.length); page += norm(line); }
    for (let from = 0; from < page.length && places < PLACES; places++) {
      const at = standsAt(page.slice(from), said);
      if (!at) break;
      const [a, b] = [from + at[0], from + at[1]], line = (i: number) => starts.findLastIndex((s) => s <= i);
      const first = line(a), last = line(b - 1), end = last + 1 < starts.length ? starts[last + 1] : page.length;
      put(lines.slice(first, last + 1).join(" "));
      if (last + 1 < lines.length && !EITHER.test(page.slice(b, end))) put(`${quote} ${lines[last + 1]}`);
      if (first > 0 && !EITHER.test(page.slice(starts[first], a))) put(`${lines[first - 1]} ${quote}`);
      from = b;
    }
  }
  return out;
}
