/** Text cleaning shared by parse-receipt (bill mode) and list-notify (names in alerts, a bill's merchant). */

const BREAKS = /[\t\n\r\u000B\u000C\u0085]/g;
// Unpaired UTF-16 surrogates: Swift's JSONDecoder refuses a reply that carries one.
const LONE_SURROGATES = /\p{Cs}/gu;
// Invisible characters: C0 and C1 controls; the soft hyphen; the Arabic letter mark; the Hangul fillers; the
// Mongolian vowel separator; the zero-width space; the left-to-right and right-to-left marks; the bidi
// embeddings, overrides and isolates; the word joiner and the invisible operators; the deprecated format
// controls; the byte order mark; the interlinear annotation characters.
const INVISIBLE =
  /[\u0000-\u001F\u007F-\u009F\u00AD\u061C\u115F\u1160\u180E\u200B\u200E\u200F\u202A-\u202E\u2060-\u2064\u2066-\u206F\u3164\uFEFF\uFFA0\uFFF9-\uFFFB]/gu;
// Tag characters, except in an emoji tag sequence (the flags of England, Scotland and Wales: a black flag, tag
// letters or digits, a cancel tag), which is kept whole.
const TAGS = /(\u{1F3F4}[\u{E0030}-\u{E0039}\u{E0061}-\u{E007A}]{1,30}\u{E007F})|[\u{E0000}-\u{E007F}]/gu;
// The zero-width non-joiner and joiner shape Persian and Indic words and join emoji sequences: kept between two
// characters, removed at either end or beside a space.
const STRAY_JOINERS = /(?<![^\s\u200C\u200D])[\u200C\u200D]|[\u200C\u200D](?![^\s\u200C\u200D])/gu;

/** Lone surrogates, controls and invisible marks removed (line breaks become spaces), whitespace collapsed, trimmed. */
export function cleanText(raw: string): string {
  return raw.replace(BREAKS, " ").replace(LONE_SURROGATES, "").replace(INVISIBLE, "")
    .replace(TAGS, (_, flag: string | undefined) => flag ?? "").replace(STRAY_JOINERS, "")
    .replace(/\s+/gu, " ").trim();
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
