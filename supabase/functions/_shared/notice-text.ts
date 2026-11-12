/** Text cleaning shared by parse-receipt (bill mode) and list-notify (bill wording). */

// C0 and C1 controls, bidi marks and zero-width characters.
const INVISIBLE = /[\u0000-\u001F\u007F-\u009F؜​-‏‪-‮⁠⁦-⁩﻿]/g;
const BREAKS = /[\t\n\r\u000B\u000C\u0085]/g;

/** Controls and invisible direction/width marks removed (line breaks become spaces), whitespace collapsed, trimmed. */
export function cleanText(raw: string): string {
  return raw.replace(BREAKS, " ").replace(INVISIBLE, "").replace(/\s+/gu, " ").trim();
}

/** Grapheme clusters of [text]. */
export function graphemes(text: string): string[] {
  return Array.from(new Intl.Segmenter(undefined, { granularity: "grapheme" }).segment(text), s => s.segment);
}

/** At most [max] code points, cut at a grapheme boundary. */
export function cutCodePoints(text: string, max: number): string {
  if (Array.from(text).length <= max) return text;
  let out = "";
  let count = 0;
  for (const g of graphemes(text)) {
    const n = Array.from(g).length;
    if (count + n > max) break;
    out += g;
    count += n;
  }
  return out;
}
