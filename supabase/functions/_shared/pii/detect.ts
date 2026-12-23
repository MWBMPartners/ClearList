// The personal-data detector (decision G-D1; docs/gdpr/PII_LAYER.md). `detect` returns the personal values in a text as
// character ranges, so the same spans can blank text (trip-ai), become placeholders (tokenise.ts) or, later, redact
// image regions on a device. Indices are UTF-16 code units of the input, as JavaScript, Kotlin and Swift's `utf16`
// view count them.
//
// Every detector is general: labels, shapes, checksums and a bounded Article 9 lexicon, in English, Spanish, German,
// French and Italian, with Dutch, Welsh, Irish and Japanese labels and street words (red team R-01, docs/gdpr/
// REDTEAM_1.md). None knows any person. The text is folded first (invisible characters out, NFKC), and every span maps
// back to the original. Business details a feature needs are kept: a hotel's own phone, a restaurant's street, a venue's
// postcode, a merchant's order number, a city or country, dates, times, amounts, flight and train numbers, seats and
// currencies.
// Every pattern is bounded (no unbounded repetition), so a megabyte of hostile text stays linear. Pure TypeScript: no
// Deno or Node API, no network, no logs.

import * as L from "./lexicon.ts";
import { identityFields } from "./identity.ts";

export type PiiKind =
  | "email" | "phone" | "card" | "iban" | "bank" | "id" | "dob" | "ip" | "plate" | "ref" | "name" | "address" | "postcode"
  | "query" | "health" | "number" | "secret";
export type Span = { start: number; end: number; kind: PiiKind; value: string };
/** `knownNames`: names (or e-mail addresses) the caller knows belong to people here: the account's own display name
 *  and e-mail, trip and list members. Each is found however it is spaced, cased or accented, and in Latin letters when
 *  it is written in Greek or Cyrillic. `strict`: a sensitive document (a clinic's letter, a pharmacy's message, an
 *  identity check) the person chose to send anyway: every name-like run of capitalised words and every number that is
 *  not a date, a time, a price, a flight or train number or a venue's room or gate is a placeholder too (R-03).
 *  `wide`: also reads digits of any script, percent and HTML escapes, and card, phone and IBAN groups split by other
 *  marks (`widen`). Only the AI boundary's strict purposes set it (`_shared/ai`): without it nothing here differs, so
 *  what the inbox, the receipt scans and trip AI send doesn't move. `codes`: also reads a long number or code by its shape
 *  alone, whatever its label says and in whatever language (`codes` below). Only the inbox's general reading sets it. */
export type PiiContext = { knownNames?: readonly string[]; strict?: boolean; wide?: boolean; codes?: boolean };

/** `label`: where the label that names a labelled value begins. `sharing`: it was read across a line break or by its place on a
 *  document, so it can take in the end of another value: the rest of that one is still found. */
type Found = { start: number; end: number; kind: PiiKind | "keep"; priority: number; label?: number; sharing?: true };

// ---------------------------------------------------------------- regex helpers

/** [src] with its ASCII letters matched in either case, outside escapes and quantifiers: labels are case-insensitive
 *  while the values after them keep their case rules (one flag can't do both). */
function ci(src: string): string {
  let out = "";
  let inClass = false;
  for (let i = 0; i < src.length; i++) {
    const c = src[i];
    if (c === "\\") {
      if ((src[i + 1] === "p" || src[i + 1] === "P") && src[i + 2] === "{") {
        const j = src.indexOf("}", i);
        out += src.slice(i, j + 1);
        i = j;
      } else { out += src.slice(i, i + 2); i++; }
      continue;
    }
    if (inClass) {
      if (c === "]") inClass = false;
      const other = c === c.toLowerCase() ? c.toUpperCase() : c.toLowerCase();
      out += c + (other !== c && other.length === 1 ? other : "");
      continue;
    }
    if (c === "[") { inClass = true; out += c; continue; }
    if (c === "{") { const j = src.indexOf("}", i); out += src.slice(i, j + 1); i = j; continue; }
    if (c === "(" && src[i + 1] === "?") {
      // (?: (?= (?! (?<= (?<! (?<name>
      if (src[i + 2] === "<" && src[i + 3] !== "=" && src[i + 3] !== "!") { const j = src.indexOf(">", i); out += src.slice(i, j + 1); i = j; }
      else if (src[i + 2] === "<") { out += src.slice(i, i + 4); i += 3; }
      else { out += src.slice(i, i + 3); i += 2; }
      continue;
    }
    const lower = c.toLowerCase(), upper = c.toUpperCase();
    out += lower !== upper && lower.length === 1 && upper.length === 1 ? `[${lower}${upper}]` : c;
  }
  return out;
}

const B0 = "(?<![\\p{L}\\p{N}_])";
const B1 = "(?![\\p{L}\\p{N}_])";
/** A capitalised name word: "Okonkwo-Hale", "O'Neill", "Ní", "Nguyễn", an initial "A.". */
const NW = "\\p{Lu}[\\p{L}\\p{M}'’]{0,24}(?:-\\p{L}[\\p{L}\\p{M}'’]{0,24}){0,2}\\.?";
/** A name word after the first, which may carry a hyphenated particle ("al-Rashid", "el-Amin"). */
const NWP = `(?:(?:${L.HYPHEN_PARTICLES})-)?${NW}`;
/** One to five name words, with lowercase particles between them ("José Ángel Martínez Ruiz", "Ludwig van Beethoven",
 *  "Gwilym ap Rhys", "Omar al-Rashid"). A full stop ends the name, as it ends a sentence ("… with Nova. Doors open"),
 *  unless it stands after an initial or two letters ("J. R. Hartley", "Ma. Isabel"). */
const NAMESEQ = `${NW}(?:(?<![\\p{L}\\p{M}]{3}\\.)[ \\t]{1,2}(?:(?:${L.PARTICLES})[ \\t]{1,2}){0,2}${NWP}){0,4}`;
/** A shortened name in a field of its own: "Guest: Thos. Hardy". */
const NAMESEQ_SHORTENED = `${NW}(?:[ \\t]{1,2}(?:(?:${L.PARTICLES})[ \\t]{1,2}){0,2}${NWP}){0,4}`;
/** A name in Han, Kana or Hangul: "中村 陽翔", an optional honorific suffix (様, さま, 殿, さん, 씨) and a reading in
 *  brackets ("(ナカムラ ハルト)"). */
const CJK_NAME = "(?:[\\p{Script=Han}]{1,4}(?:[ \\t\\u3000][\\p{Script=Han}]{1,4})?|[\\p{Script=Katakana}ー]{2,12}(?:[ \\t\\u3000・][\\p{Script=Katakana}ー]{2,12})?|[\\p{Script=Hangul}]{2,4}(?:[ \\t][\\p{Script=Hangul}]{1,4})?)(?:[ \\t\\u3000]?(?:様|さま|殿|さん|씨|님))?(?:[ \\t\\u3000]?[(（][\\p{Script=Katakana}\\p{Script=Hiragana}ー・ \\t\\u3000]{2,24}[)）])?";
/** A lower-case name in a labelled field: "first name: haruto", "naam: fern okoro". */
const LOWER_NAME = "\\p{Ll}[\\p{Ll}\\p{M}'’-]{1,24}(?:[ \\t]{1,2}\\p{Ll}[\\p{Ll}\\p{M}'’-]{0,24}){0,3}";
/** SURNAME/GIVEN, as airlines print a passenger. */
const AIRLINE = `\\p{Lu}[\\p{L}'’-]{1,30}(?: \\p{Lu}[\\p{L}'’-]{1,30})?\\/\\p{Lu}[\\p{L}'’-]{0,30}(?: (?!(?:${L.PAX_TITLES})(?![\\p{L}]))\\p{Lu}[\\p{L}'’-]{0,30}){0,2}(?: (?:${L.PAX_TITLES}))?`;
const HONORIFIC = `(?:${L.HONORIFICS})\\.?[ \\t]{1,2}`;

const rx = (src: string, flags = "gu") => new RegExp(src, flags);
const sticky = (src: string) => new RegExp(src, "uy");

/** Runs [re] (global) over [text]: every match. */
function* matches(re: RegExp, text: string): Generator<RegExpExecArray> {
  re.lastIndex = 0;
  let m: RegExpExecArray | null;
  while ((m = re.exec(text)) !== null) {
    yield m;
    if (m[0].length === 0) re.lastIndex++;
  }
}

/** The match of sticky [re] at [at], or null. */
function at(re: RegExp, text: string, index: number): RegExpExecArray | null {
  re.lastIndex = index;
  return re.exec(text);
}

const ascii = (s: string) => { for (let i = 0; i < s.length; i++) if (s.charCodeAt(i) > 127) return false; return true; };

// ---------------------------------------------------------------- normalisation

/** Characters that print nothing: zero-width spaces and joiners, bidi controls, word joiners, the BOM, a soft hyphen.
 *  "07700​900124" is a phone, so they go before anything is detected. */
const INVISIBLE = /[­᠎​-‏‪-‮⁠-⁤⁦-⁩﻿]/;
/** Compatibility characters NFKC would fold but a detector reads as they are: Spanish ordinals ("4º B", "Nº"). */
const KEEP_AS_IS = new Set(["º", "ª"]);

/** [text] as the detectors read it: invisible characters removed and every other character NFKC-folded (fullwidth
 *  "０９０－５５５０" is "090-5550", a non-breaking space a space), with "‐" and "‑" as "-". `start[i]` and `end[i]` are the
 *  original range of the normalised text's code unit i, so a span maps back to the original text. Null when nothing
 *  changes (the common case: no copy, no map). */
function normalise(text: string): { text: string; start: Int32Array; end: Int32Array } | null {
  const cache = new Map<string, string>();
  /** What [ch] (one code point, not ASCII) becomes. */
  const foldChar = (ch: string, code: number) => {
    if (INVISIBLE.test(ch)) return "";
    if (code === 0x2010 || code === 0x2011) return "-";
    if (KEEP_AS_IS.has(ch)) return ch;
    let n = cache.get(ch);
    if (n === undefined) { n = ch.normalize("NFKC"); if (cache.size < 4096) cache.set(ch, n); }
    return n;
  };
  // The first character that changes, if any (most texts have none: no copy, no map).
  let first = -1;
  for (let i = 0; i < text.length; i++) {
    const code = text.charCodeAt(i);
    if (code < 0x80) continue;
    const cp = text.codePointAt(i)!;
    const ch = cp > 0xffff ? text.slice(i, i + 2) : text[i];
    if (foldChar(ch, cp) !== ch) { first = i; break; }
    if (cp > 0xffff) i++;
  }
  if (first < 0) return null;
  const parts: string[] = [text.slice(0, first)];
  const from: number[] = [], to: number[] = [];
  for (let i = 0; i < first; i++) { from.push(i); to.push(i + 1); }
  for (let i = first; i < text.length;) {
    const code = text.codePointAt(i)!;
    const width = code > 0xffff ? 2 : 1;
    const ch = width === 2 ? text.slice(i, i + 2) : text[i];
    const out = code < 0x80 ? ch : foldChar(ch, code);
    for (let k = 0; k < out.length; k++) { from.push(i); to.push(i + width); }
    parts.push(out);
    i += width;
  }
  return { text: parts.join(""), start: Int32Array.from(from), end: Int32Array.from(to) };
}
/** A character written as a percent escape (escaped again up to three times) or an HTML entity. */
const ESCAPE = /%(?:25){0,3}([2-7][0-9a-f])|&(?:#0{0,5}(\d{2,3})|#x0{0,5}([2-7][0-9a-f])|(commat));/iy;
const DECIMAL = /\p{Nd}/u, IGNORABLE = /\p{Default_Ignorable_Code_Point}/u, MARK = /\p{M}/u, DASH = /[\p{Pd}\u2212]/u;
/** The value of a decimal digit of any script: Unicode keeps each script's ten together, in order from 0. */
export function digitOf(code: number): string {
  let n = 0;
  while (DECIMAL.test(String.fromCodePoint(code - n - 1))) n++;
  return String(n % 10);
}
/** The `wide` reading, over [folded] (or [text], when nothing was folded): digits of any script as 0 to 9 with their
 *  decimal and thousands marks, any dash as "-", escaped characters as themselves, and what draws nothing or sits on a
 *  digit (variation selectors, joiners, tags, a keycap's frame) left out. The ranges still lead to the original text. */
function widen(text: string, folded: ReturnType<typeof normalise>): ReturnType<typeof normalise> {
  const src = folded?.text ?? text;
  const startOf = (i: number) => folded ? folded.start[i] : i, endOf = (i: number) => folded ? folded.end[i] : i + 1;
  let out = "";
  const from: number[] = [], to: number[] = [];
  const put = (s: string, a: number, b: number) => { for (let k = 0; k < s.length; k++) { from.push(startOf(a)); to.push(endOf(b - 1)); } out += s; };
  for (let i = 0; i < src.length;) {
    const code = src.codePointAt(i)!;
    if (code === 0x25 || code === 0x26) {
      const m = at(ESCAPE, src, i);
      const ch = !m ? "" : m[4] ? "@" : String.fromCharCode(m[2] ? Number(m[2]) : parseInt(m[1] ?? m[3], 16));
      // Only what a value is written with. A percent-escaped space is read as "_", so a link still ends where it ends.
      const read = ch === " " ? (m![1] ? "_" : " ") : /[A-Za-z0-9@._+()\/-]/.test(ch) ? ch : "";
      if (read) { put(read, i, i + m![0].length); i += m![0].length; continue; }
    }
    const width = code > 0xffff ? 2 : 1;
    const ch = src.slice(i, i + width);
    if (code < 0x80) put(ch, i, i + 1);
    else if (DECIMAL.test(ch)) put(digitOf(code), i, i + width);
    else if (code === 0x066b || code === 0x066c) put(code === 0x066b ? "." : ",", i, i + 1);
    else if (DASH.test(ch)) put("-", i, i + width);
    else if (!IGNORABLE.test(ch) && !(MARK.test(ch) && /[0-9@.]$/.test(out.slice(-1)))) {
      for (let k = 0; k < width; k++) { from.push(startOf(i)); to.push(endOf(i + width - 1)); }
      out += ch;
    }
    i += width;
  }
  return { text: out, start: Int32Array.from(from), end: Int32Array.from(to) };
}
/** Folded words, so a word in another script (Greek, Turkish, Arabic) printed thousands of times is normalised once. */
const FOLDED = new Map<string, string>();
const fold = (s: string) => {
  if (ascii(s)) return s.toLowerCase();
  let f = s.length <= 40 ? FOLDED.get(s) : undefined;
  if (f === undefined) {
    f = s.normalize("NFKD").replace(/\p{M}/gu, "").toLowerCase();
    if (s.length <= 40) { if (FOLDED.size >= 20_000) FOLDED.clear(); FOLDED.set(s, f); }
  }
  return f;
};
const translit = (s: string) => s.replace(/[äÄ]/g, "ae").replace(/[öÖ]/g, "oe").replace(/[üÜ]/g, "ue").replace(/ß/g, "ss");
const letters = (s: string) => fold(s).replace(/[^\p{L}]/gu, "");

// ---------------------------------------------------------------- lines and protected spans

/** Line starts, for the line an index falls on. */
class Lines {
  readonly starts: number[] = [0];
  readonly text: string;
  constructor(text: string) {
    this.text = text;
    for (let i = text.indexOf("\n"); i !== -1; i = text.indexOf("\n", i + 1)) this.starts.push(i + 1);
  }
  /** The index of the line holding [i]. */
  of(i: number): number {
    let lo = 0, hi = this.starts.length - 1;
    while (lo < hi) { const mid = (lo + hi + 1) >> 1; if (this.starts[mid] <= i) lo = mid; else hi = mid - 1; }
    return lo;
  }
  start(n: number): number { return this.starts[n]; }
  end(n: number): number { return n + 1 < this.starts.length ? this.starts[n + 1] - 1 : this.text.length; }
  line(n: number): string { return this.text.slice(this.start(n), this.end(n)); }
  get count(): number { return this.starts.length; }
}

// Dates, times and amounts: never personal, and a digit rule must not swallow them (`Tel 0345 677 9000 13/12/2026`).
const PROTECTED = [
  /(?<!\d)\d{1,2}[./-]\d{1,2}[./-](?:\d{4}|\d{2})(?!\d)/g,
  /(?<!\d)\d{4}-\d{2}-\d{2}(?!\d)/g,
  /(?<![\d:])\d{1,2}[:h]\d{2}(?::\d{2})?(?![\d:])/g,
  /(?<![\d.,])\d{1,7}(?:[.,]\d{3}){0,3}[.,]\d{2}(?![\d])/g,
];

/** A date written year first with slashes: read only when slashes can join a number (`wide`). */
const SLASHED_DATE = /(?<!\d)(?:19|20)\d{2}\/(?:0?[1-9]|1[0-2])\/(?:0?[1-9]|[12]\d|3[01])(?!\d)/g;

function protectedMask(text: string, wide = false): Uint8Array {
  const mask = new Uint8Array(text.length);
  for (const re of wide ? [...PROTECTED, SLASHED_DATE] : PROTECTED) for (const m of matches(re, text)) mask.fill(1, m.index, m.index + m[0].length);
  return mask;
}

// ---------------------------------------------------------------- checksums

/** [r], the remainder so far, with one more IBAN character: a letter counts as two digits (A = 10). */
function mod97Append(r: number, ch: string): number {
  const v = ch >= "A" && ch <= "Z" ? ch.charCodeAt(0) - 55 : ch.charCodeAt(0) - 48;
  return v > 9 ? (r * 100 + v) % 97 : (r * 10 + v) % 97;
}
/** An IBAN's length in each country this file knows. */
export const IBAN_LENGTHS: Readonly<Record<string, number>> = {
  GB: 22, IE: 22, ES: 24, DE: 22, FR: 27, IT: 27, NL: 18, BE: 16, PT: 25, CH: 21, AT: 20, LU: 20, DK: 18, SE: 24, NO: 15,
  FI: 18, PL: 28, GR: 27, MT: 31, CY: 28, CZ: 24, HU: 28, RO: 24, HR: 21, SI: 19, SK: 24, EE: 20, LV: 21, LT: 20, IS: 26,
};

function nhs(digits: string): boolean {
  if (digits.length !== 10) return false;
  let sum = 0;
  for (let i = 0; i < 9; i++) sum += (digits.charCodeAt(i) - 48) * (10 - i);
  const check = 11 - (sum % 11);
  return (check === 11 ? 0 : check) === digits.charCodeAt(9) - 48 && check !== 10;
}

const DNI_LETTERS = "TRWAGMYFPDXBNJZSQVHLCKE";
function dni(number: string, letter: string): boolean { return DNI_LETTERS[Number(number) % 23] === letter.toUpperCase(); }

// ---------------------------------------------------------------- the detectors

type Ctx = { text: string; lines: Lines; mask: Uint8Array; out: Found[]; names: Found[]; joined: Found[]; context: PiiContext };
const push = (c: Ctx, start: number, end: number, kind: Found["kind"], priority: number, label?: number) => {
  if (end > start) c.out.push({ start, end, kind, priority, ...(label === undefined ? {} : { label }) });
};
const isProtected = (c: Ctx, start: number, end: number) => { for (let i = start; i < end; i++) if (c.mask[i]) return true; return false; };

// Ids: a UUID, hyphenated or not. First, so no digit rule takes part of one.
const UUID = /(?<![0-9a-f])[0-9a-f]{8}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{12}(?![0-9a-f])/giu;

// A link's query and fragment: scheme, host and path stay.
const URL_QUERY = /(?<![\p{L}\p{N}@./])(?:https?:\/\/|www\.)[^\s?#<>"'`]{1,2000}([?#][^\s<>"'`]{0,4000})/dgiu;

const EMAIL = /(?<![\p{L}\p{N}._%+-])[\p{L}\p{N}._%+-]{1,64}@(?:[\p{L}\p{N}-]{1,63}\.){1,8}\p{L}{2,24}(?![\p{L}\p{N}-])/gu;
// "name [at] host [dot] org", "name(at)host(dot)org", "name at host dot org".
// The local part may be spelled out too: "ana dot ruiz at host dot com", "ana [dot] ruiz [at] host [dot] com".
const SPOKEN_DOT = `(?:[ \\t]{0,2}[\\[({<][ \\t]{0,2}${ci("dot")}[ \\t]{0,2}[\\])}>][ \\t]{0,2}|[ \\t]${ci("dot")}[ \\t])`;
const EMAIL_OBFUSCATED = rx(`(?<![\\p{L}\\p{N}._%+-])[\\p{L}\\p{N}._%+-]{1,64}(?:${SPOKEN_DOT}[\\p{L}\\p{N}._%+-]{1,64}){0,3}[ \\t]{0,2}(?:[\\[({<][ \\t]{0,2}(?:${ci("at")}|@)[ \\t]{0,2}[\\])}>]|[ \\t]${ci("at")}[ \\t])[ \\t]{0,2}[\\p{L}\\p{N}-]{1,63}(?:[ \\t]{0,2}(?:[\\[({<][ \\t]{0,2}(?:${ci("dot")}|\\.)[ \\t]{0,2}[\\])}>]|[ \\t]${ci("dot")}[ \\t]|\\.)[ \\t]{0,2}[\\p{L}\\p{N}-]{1,63}){1,6}`);
const TLD = /^(?:com|org|net|edu|gov|io|co|uk|ie|es|de|fr|it|nl|eu|info|biz|me|us|ca|au|example|test)$/i;
// An address broken across two lines at its "@": "ana.ruiz@\nhost.example" or "ana.ruiz\n@host.example".
const EMAIL_WRAPPED = /(?<![\p{L}\p{N}._%+-])[\p{L}\p{N}._%+-]{1,64}(?:@[ \t]{0,3}\r?\n[ \t]{0,16}|[ \t]{0,3}\r?\n[ \t]{0,16}@)(?:[\p{L}\p{N}-]{1,63}\.){1,8}\p{L}{2,24}(?![\p{L}\p{N}-])/gu;

function emails(c: Ctx) {
  for (const m of matches(EMAIL, c.text)) push(c, m.index, m.index + m[0].length, "email", 90);
  for (const m of matches(EMAIL_WRAPPED, c.text)) push(c, m.index, m.index + m[0].length, "email", 91);
  for (const m of matches(EMAIL_OBFUSCATED, c.text)) {
    const s = m[0];
    const bracketed = /[\[({<]\s{0,2}(?:at|@)\s{0,2}[\])}>]/i.test(s);
    const last = s.split(/[\s\[\](){}<>.]+/).filter(Boolean).pop() ?? "";
    if (s.includes("@") && !bracketed) continue;
    if (!bracketed && !TLD.test(last)) continue;
    push(c, m.index, m.index + s.length, "email", 90);
  }
}

function queries(c: Ctx) {
  for (const m of matches(URL_QUERY, c.text)) {
    const [qs, qe] = m.indices![1]!;
    const q = c.text.slice(qs, qe).replace(/[.,;:!?)\]}'"]+$/u, "");
    if (q.length > 1) push(c, qs, qs + q.length, "query", 95, m.index);
  }
}

const IBAN = /(?<![A-Za-z0-9])[A-Za-z]{2}\d{2}(?:[ ]?[A-Za-z0-9]){11,30}/g;
/** `wide`: its groups split by other marks too. The check digits decide. */
const IBAN_WIDE = /(?<![A-Za-z0-9])[A-Za-z]{2}\d{2}(?:[ ._\/-]?[A-Za-z0-9]){11,30}/g;
function ibans(c: Ctx) {
  for (const m of matches(c.context.wide ? IBAN_WIDE : IBAN, c.text)) {
    const raw = m[0];
    const alnum = raw.replace(/[ ._/-]/g, "").toUpperCase();
    const want = IBAN_LENGTHS[alnum.slice(0, 2)];
    // The check moves the first four characters to the end: the body's remainder grows one character at a time, and
    // the four are appended for each length, so every length is checked in one pass.
    const valid: number[] = [];
    let body = 0;
    for (let n = 5; n <= Math.min(34, alnum.length); n++) {
      body = mod97Append(body, alnum[n - 1]);
      if (n < 15 || (want !== undefined && n !== want)) continue;
      let r = body;
      for (const ch of alnum.slice(0, 4)) r = mod97Append(r, ch);
      if (r === 1) valid.push(n);
    }
    for (const n of valid.reverse()) {
      let seen = 0, end = 0;
      for (; end < raw.length && seen < n; end++) if (!" ._/-".includes(raw[end])) seen++;
      push(c, m.index, m.index + end, "iban", 85);
      break;
    }
  }
}

// Digit groups, for cards, phones and long numbers. A group inside a date, time or amount breaks a run.
type Group = { start: number; end: number; digits: string };
function groupsOf(c: Ctx): Group[] {
  const out: Group[] = [];
  for (const m of matches(/\d{1,30}/g, c.text)) {
    if (isProtected(c, m.index, m.index + m[0].length)) { out.push({ start: m.index, end: m.index + m[0].length, digits: "" }); continue; }
    out.push({ start: m.index, end: m.index + m[0].length, digits: m[0] });
  }
  return out;
}

/** Consecutive groups joined by separators [sep] accepts; a protected group (no digits) ends a run. */
function runs(c: Ctx, groups: Group[], sep: (between: string, prev: Group, next: Group) => boolean): Group[][] {
  const out: Group[][] = [];
  let run: Group[] = [];
  for (const g of groups) {
    if (g.digits === "") { if (run.length) out.push(run); run = []; continue; }
    if (run.length && sep(c.text.slice(run[run.length - 1].end, g.start), run[run.length - 1], g)) run.push(g);
    else { if (run.length) out.push(run); run = [g]; }
  }
  if (run.length) out.push(run);
  return out;
}

const CARD_SEP = /^(?:[ \t]{1,3}|[ \t]{0,2}-?\r?\n[ \t]{0,16}|[ \t]?[-.][ \t]?)$/;
const DOUBLED = [0, 2, 4, 6, 8, 1, 3, 5, 7, 9];
function cards(c: Ctx, groups: Group[]) {
  for (const run of runs(c, groups, (s) => s.length <= 20 && CARD_SEP.test(s))) {
    // Luhn sums by parity, as prefix sums, so every window of groups is checked in constant time.
    const digits = run.length === 1 ? run[0].digits : run.map((g) => g.digits).join("");
    const n = digits.length;
    if (n < 13) continue;
    const plain = [new Int32Array(n + 1), new Int32Array(n + 1)], doubled = [new Int32Array(n + 1), new Int32Array(n + 1)];
    for (let p = 0; p < n; p++) {
      const d = digits.charCodeAt(p) - 48;
      for (const q of [0, 1]) {
        plain[q][p + 1] = plain[q][p] + (p % 2 === q ? d : 0);
        doubled[q][p + 1] = doubled[q][p] + (p % 2 === q ? DOUBLED[d] : 0);
      }
    }
    const offsets: number[] = [];
    let total = 0;
    for (const g of run) { offsets.push(total); total += g.digits.length; }
    const valid = (a: number, b: number) => {
      // The rightmost digit (b - 1) is not doubled, nor any of its parity; the others are.
      const q = (b - 1) % 2;
      const sum = plain[q][b] - plain[q][a] + doubled[1 - q][b] - doubled[1 - q][a];
      return sum % 10 === 0;
    };
    let i = 0;
    while (i < run.length) {
      let best = -1;
      const a = offsets[i];
      if (digits[a] !== "0") {
        for (let j = i; j < run.length; j++) {
          const b = offsets[j] + run[j].digits.length;
          if (b - a > 19) break;
          if (b - a >= 13 && valid(a, b)) best = j;
        }
      }
      if (best >= 0) { push(c, run[i].start, run[best].end, "card", 84); i = best + 1; } else i++;
    }
  }
}

// `wide`: a card's own grouping (4-4-4-4, 4-6-5, 4-6-4) with any of these marks between the groups. The grouping, the
// first digit and the check digit are all asked for, so fractions, dates and references with slashes stay.
const GROUP_MARK = "[ \\t]{0,2}[-./_|\\\\·•∙*~]?[ \\t]{0,2}";
const CARD_WIDE = rx(`(?<!\\d)(?:[2-6]\\d{3}(?:${GROUP_MARK}\\d{4}){3}|3[47]\\d{2}${GROUP_MARK}\\d{6}${GROUP_MARK}\\d{5}|3[0689]\\d{2}${GROUP_MARK}\\d{6}${GROUP_MARK}\\d{4})(?!\\d)`);
function wideCards(c: Ctx) {
  for (const m of matches(CARD_WIDE, c.text)) if (luhn(m[0].replace(/\D/g, ""))) push(c, m.index, m.index + m[0].length, "card", 84);
}

const PHONE_SEP = /^(?:[ \t]{1,2}|[ \t]?[-.–][ \t]?|[ \t]?\([ \t]?|[ \t]?\)[ \t]?(?:[-.][ \t]?)?)$/;
const PHONE_WRAP = /^[ \t]{0,2}\r?\n[ \t]{0,16}$/;
/** `wide`: a slash, an underscore or a bar between two groups, one of them of three digits or more ("0171/1234567"), so
 *  fractions and short dates don't join. French numbers have only pairs: five of them, from 01 to 09. */
const PHONE_MARK = /^[ \t]?[/_|][ \t]?$/;
const PHONE_PAIRS = /(?<![\d/_|])0[1-9](?:[/_|]\d{2}){4}(?![\d/_|])/g;
const PHONE_LABEL = rx(`${B0}(?:${ci(L.PHONE_LABELS)})${B1}[^\\n\\d+]{0,16}$`, "u");
const BUSINESS_PHONE = rx(`${B0}${ci(L.BUSINESS_PHONE)}[ \\t]{0,2}(?:${ci(L.PHONE_LABELS)})?\\.?[ \\t]{0,2}[:：]?[ \\t]{0,3}$`, "u");

function phones(c: Ctx, groups: Group[]) {
  const labelOf = (g: Group) => {
    const ln = c.lines.of(g.start);
    const before = c.text.slice(Math.max(c.lines.start(ln), g.start - 40), g.start).replace(/[+(]\s{0,2}$/, "");
    if (!/\p{L}/u.test(before)) return null;
    if (BUSINESS_PHONE.test(before)) return "business";
    return PHONE_LABEL.test(before) ? "label" : null;
  };
  const wide = c.context.wide === true;
  if (wide) for (const m of matches(PHONE_PAIRS, c.text)) push(c, m.index, m.index + m[0].length, "phone", 65);
  const marked = (s: string, a: Group, b: Group) => wide && PHONE_MARK.test(s) && Math.max(a.digits.length, b.digits.length) >= 3;
  for (const run of runs(c, groups, (s, a, b) => s.length <= 20 && (PHONE_SEP.test(s) || PHONE_WRAP.test(s) || marked(s, a, b)))) {
    let i = 0;
    while (i < run.length) {
      const first = run[i];
      const lead = c.text.slice(Math.max(0, first.start - 3), first.start);
      const intl = /\+[ \t(]{0,2}$/.test(lead) || first.digits.startsWith("00");
      // Fewer than seven digits within reach is never a phone.
      let reach = 0;
      for (let j = i; j < Math.min(run.length, i + 16) && reach < 7; j++) reach += run[j].digits.length;
      if (reach < 7) { i++; continue; }
      const label = labelOf(first);
      // Only a leading 0, a three-digit area or a 1 before one can start an unlabelled national number.
      if (!intl && !label && first.digits[0] !== "0" && first.digits.length !== 3 && !(first.digits === "1" && run[i + 1]?.digits.length === 3)) { i++; continue; }
      // A line break joins a number only when a label says it is a phone.
      let limit = Math.min(run.length, i + 16);
      if (!label) for (let j = i + 1; j < limit; j++) if (PHONE_WRAP.test(c.text.slice(run[j - 1].end, run[j].start))) { limit = j; break; }
      let sizes = "", digits = "", best = -1;
      for (let j = i; j < limit; j++) {
        digits += run[j].digits;
        sizes += run[j].digits.length;
        const n = intl && digits.startsWith("00") ? digits.length - 2 : digits.length;
        if (n > 15) break;
        if (intl && n >= 8) best = j;
        else if (label && n >= 7) best = j;
        else if (intl) continue;
        else if (digits[0] === "0" && n >= 9 && n <= 12) best = j;
        // US (415) 555-0187 and 1-800-555-0199; Spanish 612 48 90 37 and 612 489 037.
        else if (sizes === "334" && /^[2-9]/.test(digits)) best = j;
        else if (sizes === "1334" && digits[0] === "1") best = j;
        else if ((sizes === "3222" || sizes === "333") && /^[6-9]/.test(digits)) best = j;
      }
      if (best >= 0) {
        const start = intl && /\+[ \t(]{0,2}$/.test(lead) ? first.start - lead.length + lead.lastIndexOf("+")
          : c.text[first.start - 1] === "(" ? first.start - 1 : first.start;
        // `wide`: "Shop" may be the name of somebody's own list, and a placeholder comes back, so this one isn't kept.
        const keep = label === "business" && !wide;
        push(c, start, run[best].end, keep ? "keep" : "phone", keep ? 99 : 65);
        i = best + 1;
      } else i++;
    }
  }
}

const NUMBER_SEP = /^(?:[ \t]|[ \t]?[-.][ \t]?)$/;
function numbers(c: Ctx, groups: Group[]) {
  for (const run of runs(c, groups, (s) => NUMBER_SEP.test(s))) {
    const total = run.reduce((n, g) => n + g.digits.length, 0);
    if (total >= 10) push(c, run[0].start, run[run.length - 1].end, "number", 40);
  }
}

// `codes`: the number of a card, a member, a policy or an account that no label here knows: seven digits or more, or six with
// letters, in groups or in one, with no more than a short prefix. Nothing says whose it is, so it is a `number`: the model never
// sees it, and what it answers gets it back. So an order number read this way is lost to nobody, and a seat, a flight, a
// price or a short booking reference isn't read at all.
const CODE = /(?<![\p{L}\p{N}._/@+-])(?:\p{Lu}{1,4} |\p{L}{1,4}-?)?\p{Nd}[\p{Nd}\p{Lu}]{0,30}(?:[ -][\p{Nd}\p{Lu}]{1,12}){0,7}(?![\p{L}\p{N}])/gu;
const COMPACT_DATE = /^(?:(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])|(?:(?:0[1-9]|[12]\d|3[01])(?:0[1-9]|1[0-2])|(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01]))(?:19|20)\d{2})/;
const CLOCK = /^(?:[01]\d|2[0-4])[0-5]\d$/, YEAR = /^(?:19|20)\d{2}$/;
function codes(c: Ctx) {
  for (const m of matches(CODE, c.text)) {
    // A word after it ("4471 902 A") is no part of it unless digits follow.
    const value = m[0].replace(/(?:[ -]\p{Lu}{3,})+$/u, ""), end = m.index + value.length;
    const groups = value.replace(/\p{Nd}/gu, (d) => digitOf(d.codePointAt(0)!)).split(/[ -]/), digits = groups.join("").replace(/\D/g, "");
    if (digits.length < (/\p{L}/u.test(value) ? 6 : 7) || isProtected(c, m.index, end) || !groups.some((g) => g.replace(/\D/g, "").length >= 3)) continue;
    // Dates, years and opening hours written with no marks of their own.
    if (COMPACT_DATE.test(digits) && (groups.length === 1 || (groups.length === 3 && groups.some((g) => YEAR.test(g)) && groups.every((g) => /^\d+$/.test(g))))) continue;
    if (groups.length > 1 && (groups.every((g) => YEAR.test(g)) || (value.includes("-") && groups.every((g) => CLOCK.test(g))))) continue;
    // An amount or a quantity: a currency's sign beside it, or thousands with what they count.
    if (/\p{Sc} ?$/u.test(c.text.slice(Math.max(0, m.index - 2), m.index)) || /^ ?\p{Sc}/u.test(c.text.slice(end, end + 2))) continue;
    if (/^\d{1,3}(?: \d{3})+$/.test(groups.join(" ")) && value.includes(" ") && /^ ?\p{L}/u.test(c.text.slice(end, end + 2))) continue;
    push(c, m.index, end, "number", 41);
  }
}

// National ids by shape and checksum.
const NI = /(?<![A-Za-z0-9])(?:[A-CEGHJ-PR-TW-Z][A-CEGHJ-NPR-TW-Z]|QQ)[ ]?\d{2}[ ]?\d{2}[ ]?\d{2}[ ]?[A-D](?![A-Za-z0-9])/g;
const NI_NEVER = /^(?:BG|GB|NK|KN|TN|NT|ZZ)/;
const DNI = /(?<![A-Za-z0-9])(\d{8})[- ]?([A-Za-z])(?![A-Za-z0-9])/g;
const NIE = /(?<![A-Za-z0-9])([XYZxyz])[- ]?(\d{7})[- ]?([A-Za-z])(?![A-Za-z0-9])/g;
const SSN = /(?<![\d-])(\d{3})-(\d{2})-(\d{4})(?![\d-])/g;
const NHS = /(?<!\d)(?<!\d[ -])\d{3}[ -]\d{3}[ -]\d{4}(?!\d)/g;
const CODICE_FISCALE = /(?<![A-Za-z0-9])[A-Z]{6}\d{2}[A-EHLMPR-T]\d{2}[A-Z]\d{3}[A-Z](?![A-Za-z0-9])/g;

function nationalIds(c: Ctx) {
  for (const m of matches(NI, c.text)) if (!NI_NEVER.test(m[0])) push(c, m.index, m.index + m[0].length, "id", 75);
  for (const m of matches(DNI, c.text)) if (dni(m[1], m[2])) push(c, m.index, m.index + m[0].length, "id", 75);
  for (const m of matches(NIE, c.text)) if (dni(String("XYZ".indexOf(m[1].toUpperCase())) + m[2], m[3])) push(c, m.index, m.index + m[0].length, "id", 75);
  for (const m of matches(SSN, c.text)) {
    if (m[1] === "000" || m[1] === "666" || m[2] === "00" || m[3] === "0000") continue;
    push(c, m.index, m.index + m[0].length, "id", 75);
  }
  for (const m of matches(NHS, c.text)) {
    const d = m[0].replace(/\D/g, "");
    if (d[0] !== "0" && nhs(d)) push(c, m.index, m.index + m[0].length, "id", 75);
  }
  for (const m of matches(CODICE_FISCALE, c.text)) push(c, m.index, m.index + m[0].length, "id", 75);
  for (const m of matches(PPSN, c.text)) if (ppsn(m[1], m[2], m[3] ?? "")) push(c, m.index, m.index + m[0].length, "id", 75);
  for (const m of matches(BSN_SPACED, c.text)) if (elfproef(m[0].replace(/\D/g, ""))) push(c, m.index, m.index + m[0].length, "id", 75);
  for (const m of matches(INSEE, c.text)) if (insee(m[0])) push(c, m.index, m.index + m[0].length, "id", 81);
  for (const m of matches(UK_LICENCE, c.text)) {
    const month = Number(m[2].slice(1, 3));
    if ((month >= 1 && month <= 12) || (month >= 51 && month <= 62)) push(c, m.index, m.index + m[0].length, "id", 75);
  }
  // R-03: more national numbers by their check digits.
  for (const m of matches(NINE_GROUPED, c.text)) {
    const d = m[0].replace(/\D/g, "");
    if ((d[0] !== "0" && d[0] !== "8" && luhn(d)) || tfn(d)) push(c, m.index, m.index + m[0].length, "id", 75);
  }
  for (const m of matches(MEDICARE_AU, c.text)) if (medicare(m[0].replace(/\D/g, ""))) push(c, m.index, m.index + m[0].length, "id", 75);
  for (const m of matches(STEUER_ID, c.text)) if (steuerId(m[0].replace(/\D/g, ""))) push(c, m.index, m.index + m[0].length, "id", 75);
  for (const m of matches(AHV, c.text)) if (ean13(m[0].replace(/\D/g, ""))) push(c, m.index, m.index + m[0].length, "id", 81);
  for (const m of matches(PERSONNUMMER, c.text)) {
    const d = m[0].replace(/\D/g, "").slice(-10);
    const month = Number(d.slice(2, 4)), day = Number(d.slice(4, 6)) % 60;
    if (month >= 1 && month <= 12 && day >= 1 && day <= 31 && luhn(d)) push(c, m.index, m.index + m[0].length, "id", 75);
  }
}

// R-03. Nine digits in three groups: a Canadian SIN (Luhn; never 0 or 8 first) or an Australian TFN (weights 1, 4, 3,
// 7, 5, 8, 6, 9, 10, mod 11). An Australian Medicare number: 4-5-1 (weights 1, 3, 7, 9 on the first eight, mod 10).
// A German tax id (Steuer-ID): eleven digits, ISO 7064 mod 11,10 (the check digit only). A Swiss AHV number: 756 and EAN-13. A Swedish
// personal number: (YY)YYMMDD-NNNC, Luhn on the last ten.
const NINE_GROUPED = /(?<![\d-])\d{3}[ -]\d{3}[ -]\d{3}(?![\d]|[ -]\d)/g;
const MEDICARE_AU = /(?<![\d-])[2-6]\d{3}[ ]?\d{5}[ ]?\d(?![\d]|[ ]\d)/g;
const STEUER_ID = /(?<![\d-])[1-9]\d[ ]?\d{3}[ ]?\d{3}[ ]?\d{3}(?![\d]|[ ]\d)/g;
const AHV = /(?<![\d.])756[. ]?\d{4}[. ]?\d{4}[. ]?\d{2}(?![\d]|\.\d)/g;
const PERSONNUMMER = /(?<![\d-])(?:19|20)?\d{6}[-+]\d{4}(?![\d-])/g;
function luhn(d: string): boolean {
  let sum = 0;
  for (let i = 0; i < d.length; i++) {
    const n = d.charCodeAt(d.length - 1 - i) - 48;
    sum += i % 2 === 1 ? DOUBLED[n] : n;
  }
  return sum % 10 === 0;
}
function tfn(d: string): boolean {
  if (d.length !== 9) return false;
  const w = [1, 4, 3, 7, 5, 8, 6, 9, 10];
  let sum = 0;
  for (let i = 0; i < 9; i++) sum += (d.charCodeAt(i) - 48) * w[i];
  return sum % 11 === 0;
}
function medicare(d: string): boolean {
  if (d.length !== 10) return false;
  const w = [1, 3, 7, 9, 1, 3, 7, 9];
  let sum = 0;
  for (let i = 0; i < 8; i++) sum += (d.charCodeAt(i) - 48) * w[i];
  return sum % 10 === d.charCodeAt(8) - 48;
}
function steuerId(d: string): boolean {
  if (d.length !== 11 || d[0] === "0") return false;
  let product = 10;
  for (let i = 0; i < 10; i++) {
    let sum = (d.charCodeAt(i) - 48 + product) % 10;
    if (sum === 0) sum = 10;
    product = (sum * 2) % 11;
  }
  const check = (11 - product) % 10;
  return check === d.charCodeAt(10) - 48;
}
function ean13(d: string): boolean {
  if (d.length !== 13) return false;
  let sum = 0;
  for (let i = 0; i < 12; i++) sum += (d.charCodeAt(i) - 48) * (i % 2 === 0 ? 1 : 3);
  return (10 - (sum % 10)) % 10 === d.charCodeAt(12) - 48;
}

// Irish PPS number: seven digits, a check letter (mod 23, weights 8 to 2, a second letter weighs 9 with W = 0).
const PPSN = /(?<![A-Za-z0-9])(\d{7})[ ]?([A-W])([A-IW])?(?![A-Za-z0-9])/g;
function ppsn(digits: string, check: string, second: string): boolean {
  let sum = 0;
  for (let i = 0; i < 7; i++) sum += (digits.charCodeAt(i) - 48) * (8 - i);
  if (second) sum += 9 * (second === "W" ? 0 : second.charCodeAt(0) - 64);
  const r = sum % 23;
  return (r === 0 ? "W" : String.fromCharCode(64 + r)) === check;
}
// Dutch BSN as printed "1234 56 782": nine digits passing the eleven-test. Labelled ("BSN 123456782"), any grouping.
const BSN_SPACED = /(?<!\d)(?<!\d )\d{4} \d{2} \d{3}(?! ?\d)/g;
function elfproef(d: string): boolean {
  if (d.length !== 9) return false;
  let sum = 0;
  for (let i = 0; i < 8; i++) sum += (d.charCodeAt(i) - 48) * (9 - i);
  sum -= d.charCodeAt(8) - 48;
  return sum % 11 === 0 && sum > 0;
}
// French social security number (NIR / INSEE): sex, year, month, department (2A, 2B in Corsica), commune, order, then the
// key 97 - (the first thirteen digits mod 97). One span, so no phone rule takes its tail.
const INSEE = /(?<![\dA-Za-z])[12][ ]?\d{2}[ ]?(?:0[1-9]|1[0-2]|[2-9]\d)[ ]?(?:\d{2}|2[AB])[ ]?\d{3}[ ]?\d{3}[ ]?\d{2}(?![\dA-Za-z])/g;
function insee(value: string): boolean {
  const s = value.replace(/ /g, "").toUpperCase();
  const body = s.slice(0, 13).replace("2A", "19").replace("2B", "18");
  let r = 0;
  for (const ch of body) r = (r * 10 + ch.charCodeAt(0) - 48) % 97;
  return 97 - r === Number(s.slice(13));
}
// UK driving licence: five letters of the surname (9 pads), six digits (the month is 51-62 for women), two initials,
// a digit, two letters.
const UK_LICENCE = /(?<![A-Za-z0-9])([A-Z9]{5})[ ]?(\d{6})[ ]?[A-Z9]{2}\d[ ]?[A-Z]{2}(?:[ ]?\d{2})?(?![A-Za-z0-9])/g;

// Crypto wallets. Bech32 ("bc1…", checked when cheap: polymod) and Ethereum ("0x" and forty hex digits) by shape; a
// bech32 or base58 ("1…", "3…") string whose checksum fails or can't be read here counts beside a crypto word.
const BECH32 = /(?<![A-Za-z0-9])(?:bc|tb|ltc)1[02-9ac-hj-np-z]{11,87}(?![A-Za-z0-9])|(?<![A-Za-z0-9])(?:BC|TB|LTC)1[02-9AC-HJ-NP-Z]{11,87}(?![A-Za-z0-9])/g;
const ETH = /(?<![A-Za-z0-9])0x[0-9a-fA-F]{40}(?![0-9a-fA-F])/g;
const BASE58 = /(?<![A-Za-z0-9])[13][a-km-zA-HJ-NP-Z1-9]{25,34}(?![A-Za-z0-9])/g;
const CRYPTO_CUE = rx(`${B0}(?:${ci(L.CRYPTO_CUES)})${B1}`, "u");
const BECH32_CHARS = "qpzry9x8gf2tvdw0s3jn54khce6mua7l";
function bech32(value: string): boolean {
  const s = value.toLowerCase();
  const p = s.lastIndexOf("1");
  const G = [0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3];
  let chk = 1;
  const step = (x: number) => {
    const b = chk >>> 25;
    chk = ((chk & 0x1ffffff) << 5) ^ x;
    for (let i = 0; i < 5; i++) if ((b >>> i) & 1) chk ^= G[i];
  };
  for (let i = 0; i < p; i++) step(s.charCodeAt(i) >> 5);
  step(0);
  for (let i = 0; i < p; i++) step(s.charCodeAt(i) & 31);
  for (let i = p + 1; i < s.length; i++) step(BECH32_CHARS.indexOf(s[i]));
  const r = chk >>> 0;
  return r === 1 || r === 0x2bc830a3;
}
// A MAC address: six hex pairs by colons or hyphens (one hex letter at least, or a MAC label), or three groups of four.
const MAC = /(?<![0-9A-Fa-f:-])[0-9A-Fa-f]{2}([:-])[0-9A-Fa-f]{2}(?:\1[0-9A-Fa-f]{2}){4}(?![0-9A-Fa-f:-])|(?<![0-9A-Fa-f.])[0-9a-f]{4}\.[0-9a-f]{4}\.[0-9a-f]{4}(?![0-9a-f.])/g;
const MAC_LABEL = rx(`${B0}${ci("mac|wi-?fi|device|hardware|ethernet|bluetooth")}${B1}`, "u");

function wallets(c: Ctx) {
  const cued = (i: number) => CRYPTO_CUE.test(c.text.slice(Math.max(c.lines.start(c.lines.of(i)), i - 60), i));
  for (const m of matches(BECH32, c.text)) if (m[0].length >= 14 && (bech32(m[0]) || cued(m.index))) push(c, m.index, m.index + m[0].length, "bank", 86);
  for (const m of matches(ETH, c.text)) push(c, m.index, m.index + m[0].length, "bank", 86);
  for (const m of matches(BASE58, c.text)) if (/\d/.test(m[0]) && /[a-z]/.test(m[0]) && /[A-Z]/.test(m[0]) && cued(m.index)) push(c, m.index, m.index + m[0].length, "bank", 86);
  for (const m of matches(MAC, c.text)) {
    const before = c.text.slice(Math.max(c.lines.start(c.lines.of(m.index)), m.index - 30), m.index);
    if (/[A-Fa-f]/.test(m[0]) || MAC_LABEL.test(before)) push(c, m.index, m.index + m[0].length, "id", 84);
  }
}

// A social handle: "@name" (not an e-mail's "@"), or a bare handle after a network's name ("tiktok ana_ruiz") when it has
// a digit, "_" or "." in it or a colon before it.
const HANDLE = /(?<![\p{L}\p{N}._%+@-])@[A-Za-z0-9_](?:[A-Za-z0-9_.]{0,28}[A-Za-z0-9_])?(?![\p{L}\p{N}@-]|\.[\p{L}\p{N}])/gu;
const SOCIAL = rx(`${B0}(?:${ci(L.SOCIAL_LABELS)})${B1}[ \\t]{0,2}(?<colon>[:：])?[ \\t]{0,2}(?:${ci("is")}[ \\t]{1,2})?@?(?<handle>[A-Za-z0-9_](?:[A-Za-z0-9_.]{0,28}[A-Za-z0-9_])?)(?![\\p{L}\\p{N}@])`);
// A personal website after its label: the whole link or bare host, path included ("Portfolio: https://ana.example/work").
const WEBSITE = rx(`${B0}(?:${ci(L.WEBSITE_LABELS)})${B1}[ \\t]{0,2}(?<colon>[:：])?[ \\t]{0,2}(?<url>(?:${ci("https?")}:\\/\\/)?(?:${ci("www")}\\.)?[\\p{L}\\p{N}][\\p{L}\\p{N}-]{0,62}(?:\\.[\\p{L}\\p{N}-]{1,63}){1,5}(?:\\/[^\\s<>"'\`]{0,300})?)`, "dgu");

const WEB_TLD = /^(?:com|org|net|edu|gov|io|co|uk|ie|es|de|fr|it|nl|be|ch|at|pt|pl|se|dk|no|fi|eu|info|biz|me|us|ca|au|nz|jp|app|dev|site|online|store|shop|blog|art|photo|photography|studio|design|page|link|xyz|space|world|travel|example|test)$/i;
// CSS at-rules in an HTML e-mail's style block are not handles.
const CSS_AT = /^@(?:media|import|font-face|charset|keyframes|supports|page|namespace|layer|container|-webkit-keyframes)$/i;

function handles(c: Ctx) {
  for (const m of matches(HANDLE, c.text)) {
    if (/[A-Za-z]/.test(m[0]) && m[0].length >= 3 && !CSS_AT.test(m[0])) push(c, m.index, m.index + m[0].length, "name", 88);
  }
  for (const m of matches(SOCIAL, c.text)) {
    const h = m.groups!.handle;
    if (h.length < 3 || (!m.groups!.colon && !/[\d_.]/.test(h))) continue;
    const s = m.index + m[0].length - h.length;
    push(c, s, s + h.length, "name", 88);
  }
  for (const m of matches(WEBSITE, c.text)) {
    const [us, ue] = m.indices!.groups!.url!;
    // The link's query is the query rule's; an e-mail spelled out ("ana.ruiz [at] …") is no website.
    const url = m.groups!.url.split(/[?#]/)[0].replace(/[.,;:!?)\]}'"]+$/u, "");
    if (/^[ \t]{0,2}(?:[\[({<][ \t]{0,2})?(?:@|at\b|\(at\))/i.test(c.text.slice(ue, ue + 8))) continue;
    const bare = !/^(?:[a-z]+:\/\/|www\.)/i.test(url);
    const tld = url.replace(/^[a-z]+:\/\//i, "").split("/")[0].split(".").pop() ?? "";
    // "Contact:" is generic: only a link or a host after its colon. A bare host needs a known top-level domain.
    if (!/^\p{L}{2,24}$/u.test(tld) || (bare && !WEB_TLD.test(tld))) continue;
    if (/^contact$/i.test(m[0].trim().split(/[\s:：]/)[0]) && !m.groups!.colon) continue;
    push(c, us, us + url.length, "id", 89, m.groups!.colon ? m.index : undefined);
  }
}

// An entry code after "gate", "door", "lockbox" and the like: "gate code 4821", "the lockbox by the door is code 7392", in
// groups too ("door code 48-21-7", "30 94").
// A secret (R-03): never restored, as no feature needs one.
const ACCESS = rx(`${B0}(?:${ci(L.ACCESS_CODE)})${B1}[^\\n\\d]{0,30}?${B0}(?:${ci("code|pin|combination|combo|passcode")})${B1}[ \\t]{0,2}[:：#=-]?[ \\t]{0,2}(?:${ci("is")}[ \\t]{1,2})?(?<v>[#*]?(?:\\d{1,8}(?:[-.]\\d{1,8}){1,5}|\\d{2}(?: \\d{2}){1,3}|\\d{3}(?: \\d{3}){1,2}|\\d{4} \\d{4}|\\d{3,8})[#*]?)(?![\\p{L}\\p{N}])`, "dgu");
// A password, passcode or PIN after its label: "The Wi-Fi is Seagull!Harbour77", "WLAN-Passwort: 84729163", "- WLAN
// Birke-Linde-4471", "PIN 5521 0094#". The value is one run with no space (digit groups for a number), and it reads as
// a secret: a digit or a symbol in it, a capital inside it, or all capitals; "Wi-Fi is free", "password is on the
// fridge" are words.
const SECRET = rx(`${B0}(?<lab>${ci(L.SECRET_LABELS)})${B1}[ \\t]{0,2}(?:\\([^()\\n]{1,20}\\)[ \\t]{0,2})?(?:[:：=]|-(?=[ \\t])|(?:${ci("is|was|ist|es|est|è|é|:")})(?=[ \\t]))?[ \\t]{0,3}(?:${ci("is")}[ \\t]{1,2})?["'“‘«]?(?<v>[^\\s"'“”‘’«»<>]{3,64})`, "dgu");
const SECRET_DIGITS = sticky(`[#*]?\\d{3,8}(?:[ -]\\d{2,8}){0,3}[#*]?(?![\\p{L}\\p{N}])`);
const SECRET_WORDS = new Set(["free", "available", "included", "provided", "below", "above", "attached", "same", "none", "n/a",
  "unknown", "required", "optional", "enabled", "disabled", "on", "off", "yes", "no", "please", "the", "your", "our", "not",
  "network", "code", "password", "access", "fast", "good", "great", "working", "down", "slow"]);
function secrets(c: Ctx) {
  for (const m of matches(ACCESS, c.text)) {
    const [vs, ve] = m.indices!.groups!.v!;
    // Fewer than three digits, or a day, a month and a full year, is no code.
    if (m.groups!.v.replace(/\D/g, "").length < 3 || /^\d{1,2}[-.]\d{1,2}[-.](?:19|20)\d{2}$/.test(m.groups!.v)) continue;
    push(c, vs, ve, "secret", 82, m.index);
  }
  for (const m of matches(SECRET, c.text)) {
    const [vs] = m.indices!.groups!.v!;
    const numeric = new RegExp(`^(?:${L.SECRET_NUMERIC})`, "i").test(m.groups!.lab.split(/[ \t]+/).pop() ?? "") || /^pin/i.test(m.groups!.lab);
    const digits = at(SECRET_DIGITS, c.text, vs);
    if (digits && (numeric || digits[0].replace(/\D/g, "").length >= 6)) { push(c, vs, vs + digits[0].length, "secret", 83, m.index); continue; }
    if (numeric) continue;
    const v = m.groups!.v.replace(/[.,;:)\]}]+$/u, "");
    if (v.length < 4 || SECRET_WORDS.has(v.toLowerCase())) continue;
    const secretLike = /\d/.test(v) || /[^\p{L}\p{N}]/u.test(v) || /\p{Ll}\p{Lu}/u.test(v) || (/^\p{Lu}{6,}$/u.test(v));
    if (secretLike) push(c, vs, vs + v.length, "secret", 83, m.index);
  }
}

// Labelled values: the label is case-insensitive, the value keeps its case rules (sticky, at the label's end).
const SEP = `\\.?[ \\t]{0,3}(?:\\([^()\\n]{1,24}\\)[ \\t]{0,3})?(?:(?:${ci("no|nr|n[º°o]|num|number|code|id")})\\.?(?:[ \\t]{1,2}|(?=[:：#])))?(?<colon>[:：#=–—-]{1,2})?[ \\t]{0,3}(?:(?:${ci("is|was|es|ist|est|è")})[ \\t]{1,2})?`;
const labelRe = (labels: string, cased = false) => rx(`${B0}(?<lab>${cased ? labels : ci(labels)})${B1}${SEP}`, "dgu");

const REF_LABEL = labelRe(L.REF_LABELS);
const REF_VALUE = sticky(`(?:[A-Z]{2,3}[ ](?=\\d))?[A-Za-z0-9][A-Za-z0-9/_-]{1,29}(?:[ ]\\d{2,6}){0,5}`);
const MERCHANT_LABEL = rx(`(?:${ci(L.MERCHANT_LABEL)})`, "u");
const MERCHANT_CONTEXT = rx(`${B0}(?:${ci(L.MERCHANT_CONTEXT)})${B1}`, "u");
const ID_LABEL = labelRe(L.ID_LABELS);
const ID_LABEL_CASED = labelRe(L.ID_LABELS_CASED, true);
const DEVICE_LABEL = labelRe(L.DEVICE_LABELS);
// "Passport scanned at check-in: TK4429815", "Student ID checked: BU-2210847": a few words between the label and its colon.
const ID_LABEL_LOOSE = rx(`${B0}(?:${ci(L.ID_LABELS)})${B1}(?:[ \\t]{1,2}[\\p{L}'’-]{2,14}){1,4}[ \\t]{0,2}(?<colon>[:：])[ \\t]{0,3}`, "dgu");
const ID_VALUE = sticky(`[A-Za-z0-9]{1,16}(?:[ -][A-Za-z0-9]{1,8}){0,4}`);
/** Markup between a label and its value: "<td>Guest:</td><td>Ana Ruiz</td>", "Reference:</td><td><span>K8DPQ2". */
const MARKUP = sticky(`(?:[ \\t]{0,3}<[^<>\\n]{0,80}>){1,6}[ \\t]{0,3}`);
const DOB_LABEL = labelRe(L.DOB_LABELS);
const MONTH = ci(L.MONTHS);
// A reader of a picture often leaves a space at a mark ("14/ 03 /1988"); the label says it is a birth date.
const DOB_VALUE = sticky(`(?:\\d{1,2}[ ]?[./-][ ]?\\d{1,2}[ ]?[./-][ ]?\\d{2,4}|\\d{4}[ ]?[./-][ ]?\\d{1,2}[ ]?[./-][ ]?\\d{1,2}|\\d{1,2}(?:st|nd|rd|th|º|er)?\\.?[ \\t]{1,2}(?:${ci("of")}[ \\t]{1,2})?(?:${ci("de")}[ \\t]{1,2})?(?:${MONTH})\\.?,?[ \\t]{1,2}(?:${ci("de")}[ \\t]{1,2})?\\d{4}|(?:${MONTH})\\.?[ \\t]{1,2}\\d{1,2}(?:st|nd|rd|th)?,?[ \\t]{1,2}\\d{4})(?![\\p{L}\\p{N}])`);
const PLATE_LABEL = labelRe(L.PLATE_LABELS);
const PLATE_VALUE = sticky(`[A-Za-z0-9]{1,8}(?:[ -][A-Za-z0-9]{1,4}){0,2}(?![\\p{L}\\p{N}])`);
const SORT_LABEL = labelRe(L.SORT_CODE_LABELS);
const SORT_VALUE = sticky(`\\d{2}[- ]?\\d{2}[- ]?\\d{2}(?:\\d{3})?(?!\\d)`);
const ACCOUNT_LABEL = labelRe(L.ACCOUNT_LABELS);
// A customer account may carry a short letter prefix: "Account no: SE-48820937".
const ACCOUNT_VALUE = sticky(`(?:[A-Z]{1,3}[- ]?)?\\d(?:[ -]?\\d){5,11}(?![\\d])`);

/** A value in brackets right after its label: "NIF (123456789)", "date of birth (3 March 1979)". */
const BRACKET_OPEN = sticky(`[ \\t]{0,3}[(（][ \\t]{0,2}`);
const BRACKET_CLOSE = sticky(`[ \\t]{0,2}[)）]`);

/** [label]'s values, as [kind]. [accept] gives the value's length (0: not a value) and sees the label's text. A value may
 *  sit after markup ("Reference:</td><td>K8DPQ2") or in brackets ("NIF (123456789)"). */
function labelled(c: Ctx, label: RegExp, value: RegExp, kind: Found["kind"], accept: (v: string, colon: boolean, label: string) => number, priority = 80) {
  for (const m of matches(label, c.text)) {
    let end = m.index + m[0].length;
    const colon = m.groups?.colon !== undefined;
    const tags = colon ? at(MARKUP, c.text, end) : null;
    if (tags) end += tags[0].length;
    if (colon || /[ \t]$/.test(m[0])) {
      const v = at(value, c.text, end);
      const n = v ? accept(v[0], colon, m[0]) : 0;
      if (n > 0) { push(c, end, end + n, kind, priority, m.index); continue; }
    }
    // The value in brackets after the label word (the separator took the bracket as a qualifier).
    const labEnd = m.indices?.groups?.lab?.[1];
    if (labEnd !== undefined) {
      const open = at(BRACKET_OPEN, c.text, labEnd);
      if (open) {
        const vs = labEnd + open[0].length;
        const v = at(value, c.text, vs);
        const n = v ? accept(v[0], true, m[0]) : 0;
        if (n > 0 && at(BRACKET_CLOSE, c.text, vs + n)) { push(c, vs, vs + n, kind, priority, m.index); continue; }
      }
    }
    // A label alone at the end of its line (OCR splits "Booking reference" from the value printed under it): the next
    // line, when it holds the value and nothing else. Without a colon the label must also start its line.
    if (!endsLine(c.text, end)) continue;
    const ln = c.lines.of(m.index);
    if (ln + 1 >= c.lines.count) continue;
    if (!colon && !/^[ \t]{0,3}$/.test(c.text.slice(c.lines.start(ln), m.index))) continue;
    const next = c.lines.line(ln + 1);
    const lead = next.length - next.trimStart().length;
    const start = c.lines.start(ln + 1) + lead;
    const v = at(value, c.text, start);
    const n = v ? accept(v[0], colon, m[0]) : 0;
    if (n === 0 || n !== next.trim().length) continue;
    // A word before a number on that line is another field ("Points 14"), unless it is a short capital prefix ("PA 123456").
    const head = v![0].slice(0, n).split(" ")[0];
    if (head.length < n && !/\d/.test(head) && !/^[A-Z]{1,3}(?:-[A-Z]{1,3})?$/.test(head)) continue;
    push(c, start, start + n, kind, priority, m.index);
  }
}

const MERCHANT_GAP = /^(?:[ \t]|<[^<>\n]{0,80}>)*(?:\r?\n[ \t]*)?$/;
/** A merchant's number: mostly digits ("204-7731850-6620913", "88213-C", "3320 8841 77"), not a short code with letters. */
const merchantNumber = (v: string) => (v.match(/\d/g) ?? []).length >= 5 && (v.match(/[A-Za-z]/g) ?? []).length <= 2;

// An invoice's or a receipt's own number is the supplier's, never a reference, wherever else it is printed ("ref
// INV-20931"); it is kept as printed, as the model matches a purchase on it (R-03: receipts, and the label in more
// languages).
const INVOICE_LABEL = labelRe("invoice(?: number| no)?|inv|factura|facture|rechnung(?:snummer)?|fattura|folio|fatura|receipt(?: number| no)?|kvitto(?:nummer|nr)?|kvittering|quittung|beleg(?:nummer|-?nr\\.?)?|bon(?:nummer|-?nr\\.?)|recibo|ricevuta|re[çc]u|fi[şs](?: no)?|nota fiscal|τιμολ[όο]γιο|απ[όο]δειξη");

function refs(c: Ctx) {
  const invoices = new Set<string>();
  for (const m of matches(INVOICE_LABEL, c.text)) {
    let end = m.index + m[0].length;
    const tags = at(MARKUP, c.text, end);
    if (tags) end += tags[0].length;
    const v = at(REF_VALUE, c.text, end);
    if (!v || !/\d/.test(v[0])) continue;
    const value = v[0].replace(/[-/_.,]+$/, "");
    invoices.add(value);
    // Kept unless it is a date, a time or an amount (those are protected anyway) or holds a letter-only word.
    if (!isProtected(c, end, end + value.length) && (value.match(/\d/g) ?? []).length >= 3) push(c, end, end + value.length, "keep", 99);
  }
  // An order, item, parcel or tracking number is the merchant's: kept, so the model can match a later notice. So is a
  // "ref" on a line about a parcel or an order. A booking code with letters ("Order K3WP7D") stays a reference.
  const lineBefore = (i: number) => c.text.slice(Math.max(c.lines.start(c.lines.of(i)), i - 60), i);
  const merchants: [number, number][] = [];
  for (const m of matches(REF_LABEL, c.text)) {
    if (MERCHANT_LABEL.test(m[0]) || (/^(?:ref|reference)\b/i.test(m[0]) && MERCHANT_CONTEXT.test(lineBefore(m.index)))) merchants.push([m.index, m.index + m[0].length]);
  }
  labelled(c, REF_LABEL, REF_VALUE, "ref", (v, colon) => {
    const s = v.replace(/[-/_]+$/, "");
    const digit = /\d/.test(s);
    if (!digit && !(colon && /^[A-Z]{5,10}$/.test(s))) return 0;
    if (/[a-z]/.test(s) && (s.match(/\d/g) ?? []).length < 2) return 0;
    return s.length >= 3 ? s.length : 0;
  });
  // The merchant's numbers: the value right after a merchant label (markup or a line break between) is kept instead.
  for (const f of c.out) {
    if (f.kind !== "ref") continue;
    const owned = merchants.some(([, e]) => e <= f.start && f.start - e <= 400 && MERCHANT_GAP.test(c.text.slice(e, f.start)));
    if (owned && merchantNumber(c.text.slice(f.start, f.end))) { f.kind = "keep"; f.priority = 99; }
    const v = c.text.slice(f.start, f.end);
    if (f.kind === "ref" && (invoices.has(v) || /^INV[-/ ]?\d/i.test(v))) { f.kind = "keep"; f.priority = 99; }
  }
  // Protected values (a date, a time, an amount) never become a reference.
  c.out = c.out.filter((f) => f.kind !== "ref" || !isProtected(c, f.start, f.end));
}

function ids(c: Ctx, codes: boolean) {
  const accept = (v: string) => {
    const chunks = v.split(/(?<=[ -])/);
    // The value starts with a digit-bearing chunk, or a short letter prefix before one ("PA 123456", "u-2024-30715").
    const head = chunks[0].replace(/[ -]$/, "");
    if (!/\d/.test(head) && !(/^(?:[A-Z]{1,3}|[a-z]{1,3})$/.test(head) && /\d/.test(chunks[1] ?? ""))) return 0;
    let n = 0;
    for (const chunk of chunks) {
      const bare = chunk.replace(/[ -]$/, "");
      // A check letter or two after the digits belongs to the value ("4829173 OA"); a word does not ("… 1 is on").
      if (n > 0 && !/\d/.test(bare) && (bare.length > 2 || /\p{Ll}/u.test(bare))) break;
      n += chunk.length;
    }
    const s = v.slice(0, n).replace(/[ -]+$/, "");
    const alnum = s.replace(/[^A-Za-z0-9]/g, "");
    return alnum.length >= 5 && alnum.length <= 20 && /\d/.test(alnum) ? s.length : 0;
  };
  labelled(c, ID_LABEL, ID_VALUE, "id", accept);
  labelled(c, ID_LABEL_CASED, ID_VALUE, "id", accept);
  labelled(c, ID_LABEL_LOOSE, ID_VALUE, "id", accept);
  // A device's IMEI or serial is Luhn-valid as often as not: it outranks the card rule.
  // In the general reading it is a detail of the thing itself: still a placeholder, and put back in the answer.
  labelled(c, DEVICE_LABEL, ID_VALUE, codes ? "number" : "id", accept, 86);
  // A company's tax number, right after its legal form ("Lavandaria Sol, Lda   NIF 501 234 567"), is the company's.
  labelled(c, BUSINESS_TAX, ID_VALUE, "keep", accept, 99);
  vins(c);
  mrz(c);
  opaqueIds(c);
  // A check letter wrapped onto the next line, alone: "PPS 4829173" / "OA".
  for (const f of c.out) {
    if (f.kind !== "id" || !/^\d{7}$/.test(c.text.slice(f.start, f.end)) || !endsLine(c.text, f.end)) continue;
    const ln = c.lines.of(f.start);
    if (ln + 1 >= c.lines.count) continue;
    const next = c.lines.line(ln + 1);
    if (/^[ \t]{0,3}[A-W][A-IW]?[ \t]*$/.test(next)) f.end = c.lines.start(ln + 1) + next.trimEnd().length;
  }
}

const BUSINESS_TAX = rx(`${B0}(?:${ci(L.LEGAL_FORMS)})\\.?,?[ \\t]{1,6}(?<lab>${ci(L.BUSINESS_TAX_LABELS)})${B1}${SEP}`, "dgu");

// A vehicle identification number: 17 characters, no I, O or Q, its check digit (position 9) valid, or after a VIN label.
const VIN = /(?<![A-Za-z0-9])[A-HJ-NPR-Z0-9]{17}(?![A-Za-z0-9])/g;
const VIN_LABEL = rx(`${B0}(?:${ci(L.VIN_LABELS)})${B1}[^\\n]{0,20}$`, "u");
const VIN_VALUES: Record<string, number> = { A: 1, B: 2, C: 3, D: 4, E: 5, F: 6, G: 7, H: 8, J: 1, K: 2, L: 3, M: 4, N: 5, P: 7, R: 9, S: 2, T: 3, U: 4, V: 5, W: 6, X: 7, Y: 8, Z: 9 };
const VIN_WEIGHTS = [8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2];
function vinCheck(v: string): boolean {
  let sum = 0;
  for (let i = 0; i < 17; i++) { const ch = v[i]; sum += (ch >= "0" && ch <= "9" ? ch.charCodeAt(0) - 48 : VIN_VALUES[ch]) * VIN_WEIGHTS[i]; }
  const r = sum % 11;
  return v[8] === (r === 10 ? "X" : String(r));
}
function vins(c: Ctx) {
  for (const m of matches(VIN, c.text)) {
    const v = m[0];
    if ((v.match(/\d/g) ?? []).length < 3 || (v.match(/[A-Z]/g) ?? []).length < 3) continue;
    const before = c.text.slice(Math.max(c.lines.start(c.lines.of(m.index)), m.index - 30), m.index);
    if (vinCheck(v) || VIN_LABEL.test(before)) push(c, m.index, m.index + v.length, "id", 83);
  }
}

// A passport's or an identity card's machine-readable zone: lines of 30 to 44 capitals, digits and "<" (an OCR read
// may add or drop a few, so 28 to 48 count). The first line
// of a passport ("P<UTO…") keeps its document type and country; the names after them are a name. Every other line
// (number, birth date, expiry, personal number) is an id.
const MRZ_LINE = /(?<![^\n])[ \t]{0,3}([A-Z0-9<]{28,48})[ \t]*(?=\r?\n|$)/g;
function mrz(c: Ctx) {
  for (const m of matches(MRZ_LINE, c.text)) {
    const v = m[1];
    if (!/<</.test(v)) continue;
    const s = m.index + m[0].indexOf(v);
    const head = /^[PIACV][A-Z<][A-Z<]{3}/.exec(v);
    if (head && /^[A-Z<]+$/.test(v.slice(5)) && /[A-Z]{2}/.test(v.slice(5))) {
      const names = v.slice(5).replace(/<+$/, "");
      push(c, s + 5, s + 5 + names.length, "name", 85);
    } else if (/\d/.test(v)) {
      push(c, s, s + (v.replace(/<+$/, "").length || v.length), "id", 85);
    } else if (/^[A-Z]{2,}<<[A-Z<]+$/.test(v)) {
      // An identity card's name line: "SURNAME<<GIVEN<NAMES<<<…".
      push(c, s, s + v.replace(/<+$/, "").length, "name", 85);
    }
  }
}

// An opaque token with a letter prefix and an id behind underscores ("bio_tpl_7f3a9c21d0", "cus_8KdP2xq7Lm"): an
// account's, a device's or a biometric record's id.
const OPAQUE = /(?<![\p{L}\p{N}_])[A-Za-z]{2,12}(?:_[A-Za-z0-9]{2,16}){0,3}_([A-Za-z0-9]{8,40})(?![\p{L}\p{N}_])/gu;
function opaqueIds(c: Ctx) {
  for (const m of matches(OPAQUE, c.text)) {
    const tail = m[1];
    if ((tail.match(/\d/g) ?? []).length >= 3 && /[A-Za-z]/.test(tail)) push(c, m.index, m.index + m[0].length, "id", 70);
  }
}

/** An identity document's fields, by their place on it: they win over whatever a line of its own looked like. A name goes
 *  in before `names`, so it is found wherever else it is printed. */
function identity(c: Ctx) {
  for (const f of identityFields(c.text, c.lines)) {
    if (f.kind === "keep") push(c, f.start, f.end, f.kind, 101);
    else (f.kind === "name" ? c.names : c.out).push({ ...f, priority: 101, sharing: true });
  }
}

function dobs(c: Ctx) { labelled(c, DOB_LABEL, DOB_VALUE, "dob", (v) => v.length); }

function plates(c: Ctx) {
  labelled(c, PLATE_LABEL, PLATE_VALUE, "plate", (found) => {
    // A word after it is no part of it: "CW23 KRV as agreed".
    const v = found.replace(/(?:[ -][A-Za-z0-9]*[a-z][A-Za-z0-9]*)+$/, "");
    const alnum = v.replace(/[ -]/g, "");
    return /^[A-Z0-9]+$/.test(alnum) && /[A-Z]/.test(alnum) && /\d/.test(alnum) && alnum.length >= 4 && alnum.length <= 9 ? v.length : 0;
  });
  // The current UK format: two letters, the age identifier, three letters.
  for (const m of matches(/(?<![A-Za-z0-9])[A-HJ-PR-Y][A-HJ-PR-Y](?:0[2-9]|[1-2]\d|5[1-9]|[6-7]\d)[ ]?[A-HJ-PR-Z]{3}(?![A-Za-z0-9])/g, c.text)) {
    push(c, m.index, m.index + m[0].length, "plate", 70);
  }
}

function banks(c: Ctx) {
  labelled(c, SORT_LABEL, SORT_VALUE, "bank", (v) => v.length);
  labelled(c, ACCOUNT_LABEL, ACCOUNT_VALUE, "bank", (v) => v.length);
}

const IPV4 = /(?<![\d.])(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(?:\.(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)){3}(?!\d|\.\d)/g;
const IPV6 = /(?<![0-9A-Fa-f:])[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}(?![0-9A-Fa-f:])/g;
function ips(c: Ctx) {
  for (const m of matches(IPV4, c.text)) push(c, m.index, m.index + m[0].length, "ip", 70);
  for (const m of matches(IPV6, c.text)) {
    const s = m[0];
    const colons = (s.match(/:/g) ?? []).length;
    const double = s.split("::").length - 1;
    if (double > 1 || (double === 0 && colons !== 7) || colons < 2) continue;
    if (!/[A-Fa-f]/.test(s) && double === 0) continue;
    if (s.replace(/:/g, "").length < 2) continue;
    push(c, m.index, m.index + s.length, "ip", 70);
  }
}

// Article 9: health, disability, pregnancy and religion-linked meals.
const HEALTH_PHRASES = rx(`${B0}(?:${Object.values(L.HEALTH).flat().map((s) => ci(s)).join("|")})${B1}`);
const DOSE = `\\d{1,4}(?:[.,]\\d{1,3})?[ \\t]?(?:mg|mcg|µg|μg|g|ml|iu|${ci("units?")}|%)`;
const RX = rx(`${B0}(?:${ci(L.RX_CUES)})${B1}[ \\t]{0,2}[:#-]?[ \\t]{0,2}(?<drug>\\p{L}[\\p{L}-]{2,30})(?:[ \\t]{0,2}${DOSE}(?![\\p{L}\\p{N}]))?`);
// A cue that also means "recipe" takes a medication only with its dose: "Recept: Ritalin 10 mg".
const RX_DOSED = rx(`${B0}(?:${ci(L.RX_CUES_DOSED)})${B1}[ \\t]{0,2}[:#-]?[ \\t]{0,2}\\p{L}[\\p{L}-]{2,30}[ \\t]{0,2}${DOSE}(?![\\p{L}\\p{N}])`);
const DRUG = rx(`${B0}(?<drug>\\p{L}{2,25}(?:${ci(L.DRUG_SUFFIXES)}))[ \\t]{0,2}\\d{1,4}(?:[.,]\\d{1,3})?[ \\t]?(?:mg|mcg|µg|μg|ml|iu|${ci("units?")})(?![\\p{L}\\p{N}])`);

// "my back is bad", "her knee is sore", "a bad hip": a body part and its state.
const BODY = rx(`${B0}(?:(?:${ci("my|his|her|their|our|your")})[ \\t]{1,2}(?:${ci(L.BODY_PARTS)})[ \\t]{1,2}(?:${ci("is|are|was|has been|have been")})[ \\t]{1,2}(?:${ci("really|very|quite|still|a bit")}[ \\t]{1,2})?(?:${ci(L.BODY_STATES)})|(?:${ci("a|my|his|her|their")})[ \\t]{1,2}(?:${ci("bad|dodgy|weak|injured|broken|sore|sprained|fractured")})[ \\t]{1,2}(?:${ci(L.BODY_PARTS)}))${B1}`);

function health(c: Ctx) {
  for (const m of matches(HEALTH_PHRASES, c.text)) push(c, m.index, m.index + m[0].length, "health", 60);
  for (const m of matches(BODY, c.text)) push(c, m.index, m.index + m[0].length, "health", 60);
  for (const m of matches(RX, c.text)) push(c, m.index, m.index + m[0].length, "health", 60);
  for (const m of matches(RX_DOSED, c.text)) push(c, m.index, m.index + m[0].length, "health", 60);
  for (const m of matches(DRUG, c.text)) if (!L.OTC.has(fold(m.groups!.drug))) push(c, m.index, m.index + m[0].length, "health", 60);
}

// ---------------------------------------------------------------- names

// "Guest: …", "Guest 2: …", "Name (as on passport): …", "<b>Guest</b>: …". A label of NAME_LABELS_COLON needs its colon.
const NAME_LABEL = rx(`${B0}(?<label>(?<loose>${ci(L.NAME_LABELS)})|${ci(L.NAME_LABELS_COLON)})${B1}(?:[ \\t]{1,2}#?[ \\t]?\\d{1,2})?[ \\t]{0,3}(?:\\([^()\\n]{1,24}\\)[ \\t]{0,3})?(?:<[^<>\\n]{0,80}>){0,3}(?<colon>[:：]|[–—-](?=[ \\t]))?[ \\t]{0,3}`);
const LOWER_LABEL = rx(`^(?:${ci(L.LOWER_NAME_LABELS)})$`, "u");
const PLURAL_LABEL = /^(?:guests|attendees|travell?ers|passengers|names|people|members|children|party)$/i;
const NAME_PHRASE = rx(`${B0}(?:${ci(L.NAME_PHRASES)})${B1}[ \\t]{0,2}(?<colon>:)?[ \\t]{1,2}`);
// "My name is Ana Ruiz"; "I'm Ana Ruiz, your host" (a weak introduction needs the role after it).
const INTRO = rx(`${B0}(?:(?<strong>${ci(L.INTRO_STRONG)})|${ci(L.INTRO_WEAK)})[ \\t]{1,2}`);
const INTRO_ROLE = rx(`^,?[ \\t]{1,2}(?:${ci("your|the|ihr|votre|ton|tu|su|il tuo|la tua|uw|je")})[ \\t]{1,2}(?:${ci(L.INTRO_ROLES)})${B1}`, "u");
// A thank-you that starts its line: "cheers Ana for the lift", "Thanks Ana!" (as a greeting does).
const THANKS_LINE = rx(`(?<![^\\n])[ \\t]{0,3}(?:${ci("thanks|thank you|cheers|ta|gracias|danke|merci|grazie|bedankt")})[ \\t]{1,2}`);
// A name with a Japanese honorific and a space between its parts: "中村 陽翔 様", with its reading after it.
const CJK_HONORIFIC = /(?<![\p{Script=Han}])[\p{Script=Han}]{1,3}[ \t　][\p{Script=Han}]{1,3}[ \t　]?(?:様|さま|殿)(?:[ \t　]?[(（][\p{Script=Katakana}ー・ \t　]{2,24}[)）])?/gu;
const CJK_VALUE = sticky(CJK_NAME);
const LOWER_VALUE = sticky(LOWER_NAME);
const LIST_JOIN = sticky(`[ \\t]{0,2}(?:,|&|\\+|${ci("and|y|et|und|e|en")}(?![\\p{L}]))[ \\t]{1,2}`);
const COMMA_GIVEN = sticky(`,[ \\t]{1,2}`);
const PET = rx(`^[ \\t]{0,2}[(,][ \\t]{0,2}(?:${ci(L.SPECIES)})${B1}`, "u");
const NEXT_NAME_WORD = sticky(`[ \\t]${NWP}(?![\\p{N}])`);
/** English days and months: names too ("Sunday Adebanjo", "April May") after a label and a colon, when another name
 *  word goes with them and no date follows. */
const SOFT = new Set(["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "january", "february",
  "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"]);
const GREETING = rx(`(?:(?<![^\\n])|(?<=[:.!?][ \\t]{1,2}))[ \\t]{0,3}(?:${ci(L.GREETINGS)})${B1},?[ \\t]{1,2}`);
const HONOR = rx(`${B0}${HONORIFIC}`);
// "Thanks for riding, Priya": a thank-you addressed to someone.
const THANKS = rx(`${B0}(?:${ci("thanks|thank you|cheers|gracias|danke|merci|grazie")})(?:[ \\t]{1,2}${ci("for")}[ \\t]{1,2}[\\p{L}' ]{1,25}?)?,[ \\t]{1,2}`);
const WITH = rx(`${B0}(?:${ci("with|w\\/|con|mit|avec|insieme a")})[ \\t]{1,2}`);
const WITH_BUSINESS = rx(`${B0}(?:${ci(L.WITH_BUSINESS)})(?:[ \\t]{1,2}\\p{Ll}{1,12})?[ \\t]{1,2}$`, "u");
const HEADER = rx(`(?<![^\\n])(?:${ci("from|to|cc|reply-to|sender")})[ \\t]{0,2}:[ \\t]{0,3}`);
const CLOSING = rx(`(?<![^\\n])[ \\t]{0,3}(?:${ci(L.CLOSINGS)})[ \\t]{0,2}[,.!]?[ \\t]{0,3}$`, "gmu");
const AIRLINE_ANY = rx(`(?<![\\p{L}\\p{N}/])${AIRLINE}(?![\\p{L}\\p{N}/])`);
// A boarding pass's bar code text (IATA BCBP): "M1" then the passenger's SURNAME/GIVEN in a 20-character field.
const BCBP = /(?<![A-Z0-9])M[1-4]([A-Z][A-Z'\/ -]{19})[E ]([A-Z0-9]{5,7}) {0,2}(?=[A-Z]{6})/g;
const VALUE = sticky(`(?:${HONORIFIC})?(?:${AIRLINE}|${NAMESEQ})`);
const FIELD_VALUE = sticky(`(?:${HONORIFIC})?${NAMESEQ_SHORTENED}(?=[ \\t]*(?:[,;|(<]|\\r?\\n|$))`);
const SEQ = sticky(NAMESEQ);
const HON_START = rx(`^${HONORIFIC}`, "u");
const TITLED = new RegExp(` (?:${L.PAX_TITLES})$`);
const CONTINUATION = sticky(`\\p{Ll}{1,8}(?:[ \\t]{1,2}${NW}){0,3}[ \\t]*(?=\\n|$)`);
/** Whether only spaces or tabs stand between [i] and the end of its line (256 blanks count as the end). */
function endsLine(text: string, i: number): boolean {
  const stop = Math.min(text.length, i + 256);
  for (let k = i; k < stop; k++) {
    const ch = text[k];
    if (ch === "\n" || ch === "\r") return true;
    if (ch !== " " && ch !== "\t") return false;
  }
  return true;
}

/** A word's key for the word lists: folded, without a trailing full stop, apostrophe or possessive "'s". */
const keyOf = (w: string) => fold(w.trim().replace(/[.'’]+$/, "")).replace(/['’]s$/, "");

/** The name words of [value], cut at the first word that is not a name ("Relations Manager", "Airways"). With [soft],
 *  days and months count as name words. */
function nameLength(value: string, soft = false): number {
  const words = value.split(/(?<=[ \t])/);
  let n = 0;
  for (const w of words) {
    const bare = w.trim().replace(/[.'’]+$/, "");
    const key = fold(bare).replace(/'s$/, "");
    // An initial ("A.") is a name word, whatever word it spells.
    if ((bare.length > 1 && L.NOT_NAMES.has(key) && !(soft && SOFT.has(key))) || /^\d/.test(bare)) break;
    n += w.length;
  }
  return value.slice(0, n).trimEnd().length;
}
const wordsIn = (s: string) => s.trim().split(/[ \t]+/).filter((w) => /\p{L}{2}/u.test(w));

/** Whether the word right after [end] ends a business's name ("Thomas Cook Travel", "Apple Pay", "Cathays Vet Ltd"). */
function businessAfter(text: string, end: number): boolean {
  const m = /^[ \t]{1,2}([\p{L}][\p{L}&'’.-]{0,20})/u.exec(text.slice(end, end + 26));
  return m !== null && L.BUSINESS_WORDS.has(keyOf(m[1]));
}

/** A name at [index] (after an optional honorific), or null: [min] words at least, cut at a non-name word. A name that
 *  runs into a business word ("Wild Wales Adventures") or starts with a car make ("Toyota Prius") is no person. With
 *  [soft] (a labelled field), days and months may be name words ("Guest: Sunday Adebanjo"). */
function nameAt(c: Ctx, index: number, min = 1, soft = false): [number, number] | null {
  const whole = at(VALUE, c.text, index);
  if (!whole) return null;
  // A field's own full stop shortens a name: it goes on to the field's end.
  const m = (soft && /\.$/.test(whole[0]) && at(FIELD_VALUE, c.text, index)) || whole;
  let start = index;
  const hon = HON_START.exec(m[0]);
  if (hon) start += hon[0].length;
  const body = c.text.slice(start, index + m[0].length);
  let n = body.includes("/") ? body.length : nameLength(body, soft);
  // A full stop after a whole word ends the sentence, not an initial: "Your driver was Kwame."
  if (n > 2 && body[n - 1] === "." && /\p{L}{2}\.$/u.test(body.slice(0, n))) n -= 1;
  if (n <= 0) return null;
  const value = body.slice(0, n);
  const words = wordsIn(value);
  if (words.length < min && !value.includes("/")) return null;
  if (!/\p{L}{2}/u.test(value)) return null;
  // Three capital letters alone is a code (an airport, a currency), not a name.
  if (/^\p{Lu}{2,3}$/u.test(value)) return null;
  if (!value.includes("/") && (businessAfter(c.text, start + n) || L.VEHICLES.has(keyOf(words[0] ?? "")))) return null;
  // A street whose type comes first, with its number after it: "Ship to: Odos Athinas 22".
  if (/^,?[ \t]{1,2}\d/.test(c.text.slice(start + n, start + n + 4)) && FIRST_TYPE.test(keyOf(words[0] ?? ""))) return null;
  // A day or a month is a name word only beside another name word, and never before a date ("Guest: Friday 12 March").
  if (soft && words.some((w) => SOFT.has(keyOf(w)))) {
    if (words.length < 2 || /^[ \t]{0,2}\d/.test(c.text.slice(start + n, start + n + 4))) return null;
    if (words.every((w) => SOFT.has(keyOf(w))) && !endsLine(c.text, start + n)) return null;
  }
  return [start, start + n];
}

/** A lower-case name filling a labelled field ("first name: haruto", "Client: ana ruiz  @ana"), or null: every word a
 *  possible name word, and the field ending right after it. */
function lowerNameAt(c: Ctx, index: number): [number, number] | null {
  const m = at(LOWER_VALUE, c.text, index);
  if (!m) return null;
  const words = m[0].split(/[ \t]+/);
  if (words.some((w) => L.NOT_NAMES.has(keyOf(w)) || L.NOT_LOWER_NAMES.has(keyOf(w)) || SOFT.has(keyOf(w)) || letters(w).length < 2)) return null;
  const end = index + m[0].length;
  if (!/^(?:[ \t]*(?:\r?\n|$)|[ \t]*[,;|(<@]|[ \t]{2})/.test(c.text.slice(end, end + 3))) return null;
  return [index, end];
}

/** A name in Han, Kana or Hangul at [index] ("中村 陽翔 様 (ナカムラ ハルト)"), or in a script with no capitals (Arabic,
 *  Hebrew) filling a labelled field, or null. */
function cjkNameAt(c: Ctx, index: number): [number, number] | null {
  const m = at(CJK_VALUE, c.text, index);
  if (m && m[0].trim()) return [index, index + m[0].trimEnd().length];
  const u = at(UNCASED_VALUE, c.text, index);
  return u && /^(?:[ \t]*(?:\r?\n|$)|[ \t]*[,;|(<@]|[ \t]{2})/.test(c.text.slice(index + u[0].length, index + u[0].length + 3)) ? [index, index + u[0].length] : null;
}
/** One to four words in Arabic or Hebrew script. */
const UNCASED_VALUE = sticky(`[\\p{Script=Arabic}\\p{Script=Hebrew}]{2,20}(?:[ \\t][\\p{Script=Arabic}\\p{Script=Hebrew}]{2,20}){0,3}`);

/** [s] moved back over a given name that starts its field ("Ana" before "Ruiz" found from "a.ruiz@…", at a line start
 *  or after "|", ":" or ","), never a business word or a greeting ("Dear", "Thanks"). */
function extendBack(c: Ctx, s: number): number {
  const ls = c.lines.start(c.lines.of(s));
  const m = /(?:^|[|:;,(\t]|[ ]{2})[ \t]{0,3}(\p{Lu}[\p{L}\p{M}'’-]{1,24}) $/u.exec(c.text.slice(Math.max(ls, s - 40), s));
  if (!m) return s;
  const key = keyOf(m[1]);
  if (L.NOT_NAMES.has(key) || L.BUSINESS_WORDS.has(key) || SOFT.has(key) || NOT_A_GIVEN_NAME.test(m[1])) return s;
  return s - m[1].length - 1;
}
const NOT_A_GIVEN_NAME = rx(`^(?:${ci(L.GREETINGS)}|${ci(L.CLOSINGS)}|${ci(L.HONORIFICS)}|${ci("thanks|cheers|ta|ask|call|text|meet|remind|tell|pick|see|from|to|cc|attn")})$`, "u");

/** [e] moved past up to two more name words ("Ana" found, "Ana Ruiz-Vidal's" in the text), never a business word. A
 *  middle initial counts when a name word follows it ("Priya R. Venkataraman"). */
function extendName(c: Ctx, e: number): number {
  const e0 = e;
  const nameWord = (m: RegExpExecArray | null) => {
    if (!m) return false;
    const key = keyOf(m[0]);
    return key.length >= 2 && !L.NOT_NAMES.has(key) && !L.BUSINESS_WORDS.has(key) && !SOFT.has(key);
  };
  for (let k = 0, initials = 0; k < 2;) {
    const m = at(NEXT_NAME_WORD, c.text, e);
    if (!m) break;
    if (/^[ \t]\p{Lu}\.$/u.test(m[0])) {
      if (++initials > 2 || !nameWord(at(NEXT_NAME_WORD, c.text, e + m[0].length))) break;
      e += m[0].length;
      continue;
    }
    if (!nameWord(m)) break;
    e += m[0].length;
    k++;
    // A full stop after a whole word ends the sentence.
    if (/\p{L}{3}\.$/u.test(m[0])) { e--; break; }
  }
  // Words that run into a business word are the business's name ("Prydderch Welsh Tuition"): not taken.
  return e > e0 && businessAfter(c.text, e) ? e0 : e;
}

/** [label]: where the words that name the person begin ("Guest:", "Dear", "Mr"), when there are any. The full stop after
 *  the last word is the sentence's. */
function addName(c: Ctx, start: number, end: number, label?: number) {
  if (/\p{L}{2}\.$/u.test(c.text.slice(Math.max(start, end - 4), end))) end--;
  c.names.push({ start, end, kind: "name", priority: 55, ...(label === undefined ? {} : { label }) });
}

function names(c: Ctx) {
  const text = c.text;
  // Labelled fields: "Guest: …", "Passenger: …"; with no colon only when the label starts the line and the name ends it.
  // At most 20,000 labelled fields (the Inbox takes 100,000 characters, so no real text reaches it): a megabyte of
  // labels in a script that needs folding stays well inside the stage's time.
  let labels = 0;
  for (const m of matches(NAME_LABEL, text)) {
    if (++labels > 20_000) break;
    let end = m.index + m[0].length;
    const colon = m.groups?.colon !== undefined;
    const label = m.groups!.label.toLowerCase().replace(/\s+/g, " ");
    const loose = m.groups?.loose !== undefined;
    const ln = c.lines.of(m.index);
    const lineStart = m.index - c.lines.start(ln) <= 3 && /^[ \t]*$/.test(text.slice(c.lines.start(ln), m.index));
    if (!colon && (!lineStart || !loose)) continue;
    const tags = colon ? at(MARKUP, text, end) : null;
    if (tags) end += tags[0].length;
    let span = nameAt(c, end, 1, colon) ?? (colon ? cjkNameAt(c, end) : null);
    if (!span && colon && LOWER_LABEL.test(label)) span = lowerNameAt(c, end);
    let nextLine = false;
    // "Bill to:" with the name on the next line, alone; or a label alone on its line ("PASSENGER" above the name).
    if (!span && endsLine(text, end) && ln + 1 < c.lines.count) {
      const from = c.lines.start(ln + 1) + /^[ \t]{0,16}/.exec(c.lines.line(ln + 1))![0].length;
      const next = nameAt(c, from, 1, colon) ?? cjkNameAt(c, from);
      if (next && endsLine(text, next[1])) { span = next; nextLine = true; }
    }
    if (!span) continue;
    let [s, e] = span;
    // A pet: "Patient: Biscuit (dog, 3y)".
    if (PET.test(text.slice(e, e + 40))) continue;
    const eol = endsLine(text, e);
    if (!colon && !eol) continue;
    if (colon && !nextLine && wordsIn(text.slice(s, e)).length === 1) {
      // "Guest: Schröder, Matthias": a surname, a comma, the given names, and the field ends.
      const comma = at(COMMA_GIVEN, text, e);
      const given = comma ? nameAt(c, e + comma[0].length, 1, true) : null;
      if (given && wordsIn(text.slice(given[0], given[1])).length <= 2 && /^(?:[ \t]*(?:\r?\n|$)|[ \t]{2}|[ \t]*[(<|])/.test(text.slice(given[1], given[1] + 3))) e = given[1];
    }
    if (nextLine && wordsIn(text.slice(s, e)).length === 1 && c.lines.of(s) + 1 < c.lines.count) {
      // A given name and a surname on lines of their own, under a label that ends its line.
      const after = nameAt(c, c.lines.start(c.lines.of(s) + 1));
      if (after && endsLine(text, after[1]) && wordsIn(text.slice(after[0], after[1])).length <= 2) e = after[1];
    } else if (eol && ln + 1 < c.lines.count) {
      // An OCR line break inside the name: "Customer Siobh" / "án Ní Bhriain".
      const k = at(CONTINUATION, text, c.lines.start(ln + 1));
      if (k && k[0].trim()) e = c.lines.start(ln + 1) + k[0].trimEnd().length;
    }
    addName(c, s, e, m.index);
    // More people in the same field: "Guests: Ana Ruiz and Tom Lee", "Names: Ana Ruiz, Tom Lee".
    for (let k = 0; colon && k < 6; k++) {
      const join = at(LIST_JOIN, text, e);
      if (!join || (join[0].includes(",") && !PLURAL_LABEL.test(label))) break;
      const more = nameAt(c, e + join[0].length, 1, true);
      if (!more) break;
      addName(c, more[0], more[1]);
      e = more[1];
    }
  }
  for (const m of matches(NAME_PHRASE, text)) {
    const phrase = m[0].replace(/[:\s]+$/, "").toLowerCase();
    const end = m.index + m[0].length;
    // "for" and "from" take a full name: "cake for Lemon Drizzle", "received from HMRC" name no one.
    const span = nameAt(c, end, /(?:for|from)$/.test(phrase) ? 2 : 1) ?? (m.groups?.colon ? lowerNameAt(c, end) : null);
    if (span) addName(c, span[0], span[1], m.index);
  }
  for (const m of matches(INTRO, text)) {
    const span = nameAt(c, m.index + m[0].length);
    if (span && (m.groups?.strong !== undefined || INTRO_ROLE.test(text.slice(span[1], span[1] + 40)))) addName(c, span[0], span[1], m.index);
  }
  for (const m of matches(THANKS, text)) {
    const span = nameAt(c, m.index + m[0].length);
    if (span && /^[ \t]*(?:[,!.;]|\r?\n|$)/.test(text.slice(span[1], span[1] + 3))) addName(c, span[0], span[1]);
  }
  for (const m of matches(THANKS_LINE, text)) {
    const span = nameAt(c, m.index + m[0].length);
    if (span && /^(?:[ \t]*(?:[,!.;]|\r?\n|$)|[ \t]{1,2}(?:for|x{1,3})(?![\p{L}]))/iu.test(text.slice(span[1], span[1] + 6))) addName(c, span[0], span[1]);
  }
  for (const m of matches(CJK_HONORIFIC, text)) addName(c, m.index, m.index + m[0].length);
  // A life event: "candles for Ana's birthday", "Tom Lee's wedding".
  for (const m of matches(LIFE_EVENT, text)) {
    const name = m.groups!.name;
    if (!name.split(/[ \t]+/).some((w) => L.NOT_NAMES.has(keyOf(w)) || L.BUSINESS_WORDS.has(keyOf(w)))) addName(c, m.index, m.index + name.length);
  }
  // An account holder beside their bank details: "From: IE29 AIBK … Ana Ruiz", or "To: Ana Ruiz" above "IBAN: …".
  for (const f of c.out) {
    if (f.kind !== "iban" && f.kind !== "bank") continue;
    const after = /^[ \t]{1,6}/.exec(text.slice(f.end, f.end + 6));
    if (after) {
      const span = nameAt(c, f.end + after[0].length, 2);
      if (span && endsLine(text, span[1])) addName(c, span[0], span[1]);
    }
    const ln = c.lines.of(f.start);
    if (ln === 0) continue;
    const above = HOLDER_LINE.exec(c.lines.line(ln - 1));
    if (above) {
      const span = nameAt(c, c.lines.start(ln - 1) + above[0].length, 2);
      if (span && endsLine(text, span[1])) addName(c, span[0], span[1]);
    }
  }
  tables(c);
  for (const m of matches(GREETING, text)) {
    const span = nameAt(c, m.index + m[0].length);
    if (span && /^[ \t]*(?:[,!:;]|\r?\n|$)/.test(text.slice(span[1], span[1] + 3))) addName(c, span[0], span[1], m.index);
  }
  let honoured = -1;
  for (const m of matches(HONOR, text)) {
    // "Dr Ann Lee, Dr Ann Lee": an honorific inside the last name found starts nothing new.
    if (m.index < honoured) continue;
    const s = at(SEQ, text, m.index + m[0].length);
    if (!s) continue;
    const n = nameLength(s[0]);
    if (n > 0 && /\p{L}{2}/u.test(s[0].slice(0, n))) { addName(c, m.index + m[0].length, m.index + m[0].length + n, m.index); honoured = m.index + m[0].length + n; }
  }
  for (const m of matches(WITH, text)) {
    const ln = c.lines.of(m.index);
    // "Thank you for dining with …", "Your order with …": a business writes to its customer about itself.
    if (WITH_BUSINESS.test(text.slice(Math.max(c.lines.start(ln), m.index - 60), m.index))) continue;
    // A menu or receipt line ("Burger with Sweet Potato Fries 12.50") prints an amount: its "with" is food.
    const ls = c.lines.start(ln), le = c.lines.end(ln);
    if (/\d[.,]\d{2}(?!\d)/.test(text.slice(Math.max(ls, m.index - 80), Math.min(le, m.index + 120)))) continue;
    const span = nameAt(c, m.index + m[0].length, 2);
    if (!span || text.slice(span[0], span[1]).includes("/")) continue;
    if (wordsIn(text.slice(span[0], span[1])).some((w) => w.length < 2)) continue;
    addName(c, span[0], span[1]);
  }
  for (const m of matches(HEADER, text)) {
    const s = at(SEQ, text, m.index + m[0].length);
    if (!s) continue;
    const n = nameLength(s[0]);
    if (n < s[0].length && L.BUSINESS_WORDS.has(keyOf(s[0].slice(n).trim().split(/[ \t]/)[0]))) continue;
    const after = text.slice(m.index + m[0].length + n, m.index + m[0].length + n + 3);
    // "From: Ana Ruiz <ana@…>", or a sole trader's own line: "From: Ana Ruiz, maths tutoring (sole trader)".
    const soleTrader = () => /^[ \t]{0,2},/.test(after) && wordsIn(s[0].slice(0, n)).length >= 2 &&
      SOLE_TRADER.test(c.lines.line(c.lines.of(m.index)).slice(0, 300));
    if (n > 0 && (/^[ \t]{0,2}</.test(after) || soleTrader())) addName(c, m.index + m[0].length, m.index + m[0].length + n);
  }
  // A signature: the line after "Best regards," is a name when the whole line is one.
  for (const m of matches(CLOSING, text)) {
    const ln = c.lines.of(m.index);
    if (ln + 1 >= c.lines.count) continue;
    const start = c.lines.start(ln + 1);
    const s = at(SEQ, text, start);
    if (!s) continue;
    const n = nameLength(s[0]);
    // The whole line, or the name then a role: "Ana Ruiz | Front Office", "Ana Ruiz - Bookings".
    const role = /^[ \t]{1,3}[|–—-][ \t]/.test(text.slice(start + n, start + n + 5));
    if (n > 0 && n === s[0].length && (endsLine(text, start + n) || role) && wordsIn(s[0]).length <= 4) addName(c, start, start + n);
  }
  for (const m of matches(BCBP, text)) {
    if (!m[1].includes("/")) continue;
    addName(c, m.index + 2, m.index + 2 + m[1].trimEnd().length);
    const pnr = m.index + 3 + m[1].length;
    push(c, pnr, pnr + m[2].length, "ref", 80);
  }
  // SURNAME/GIVEN: upper case, with a title, or after a name label or phrase (handled above).
  for (const m of matches(AIRLINE_ANY, text)) {
    const s = m[0];
    const [left, right] = s.split("/");
    const upper = s === s.toUpperCase();
    const titled = TITLED.test(s);
    if (!upper && !titled) continue;
    const l = left.replace(/[^\p{L}]/gu, ""), r = right.replace(/ (?:MR|MRS|MS|MISS|MSTR|MX|DR|PROF|CHD|INF)$/, "").replace(/[^\p{L}]/gu, "");
    if (!titled && (l.length + r.length < 5 || (l.length === 3 && r.length === 3))) continue;
    addName(c, m.index, m.index + s.length);
  }
  chats(c);
  ical(c);
  bracketed(c);
  knownNames(c);
}

const SOLE_TRADER = rx(`${B0}(?:${ci(L.SOLE_TRADER)})${B1}`, "u");

// A chat export's speaker: "[14/12/2026, 18:42:07] Ana Ruiz: …" (iOS) or "14/12/2026, 18:42 - Ana Ruiz: …" (Android),
// whatever the name is; and, with no time stamp, a line-start "Ana Ruiz: …" when at least two such speakers each start
// two lines or more (a conversation, not a form's labels).
const CHAT_STAMPED = /(?<![^\n])[ \t]{0,3}\[?\d{1,4}[./-]\d{1,2}[./-]\d{1,4},?[ \t]{1,2}\d{1,2}:\d{2}(?::\d{2})?(?:[ \t]?[AaPp]\.?[Mm]\.?)?\]?[ \t]{0,2}(?:[-–][ \t]{1,2})?([^:\n\[\]]{1,40}?):[ \t]/gu;
const CHAT_PLAIN = rx(`(?<![^\\n])[ \\t]{0,3}(${NAMESEQ}):[ \\t]{1,2}\\S`);
function chats(c: Ctx) {
  for (const m of matches(CHAT_STAMPED, c.text)) {
    const name = m[1].trim();
    if (!/\p{L}/u.test(name) || /^\+?[\d ()-]+$/.test(name)) continue;
    const s = m.index + m[0].indexOf(m[1]) + (m[1].length - m[1].trimStart().length);
    addName(c, s, s + name.length);
  }
  // Each speaker's lines are prose (two lower-case words at least, in half of them or more): "Depart: Tue 12 Jan 07:45
  // London Gatwick" and "Arrive: …" are a form's labels, not two people talking.
  const tags = new Map<string, { at: number[]; prose: number }>();
  let lines = 0;
  for (const m of matches(CHAT_PLAIN, c.text)) {
    if (++lines > 5000) break;
    const tag = m[1];
    if (nameLength(tag) !== tag.length || /^\p{Lu}{2,3}$/u.test(tag) || wordsIn(tag).length > 3) continue;
    const pos = m.index + m[0].indexOf(tag);
    const rest = c.text.slice(pos + tag.length, c.lines.end(c.lines.of(pos))).slice(0, 300);
    const prose = (rest.match(/(?<![\p{L}\p{N}])\p{Ll}{2,}(?![\p{L}\p{N}])/gu) ?? []).length >= 2 ? 1 : 0;
    const t = tags.get(tag);
    if (t) { t.at.push(pos); t.prose += prose; } else if (tags.size < 50) tags.set(tag, { at: [pos], prose });
  }
  const speakers = [...tags].filter(([, t]) => t.at.length >= 2 && t.prose * 2 >= t.at.length);
  if (speakers.length < 2) return;
  for (const [tag, t] of speakers) for (const i of t.at) addName(c, i, i + tag.length);
}

// An iCalendar attendee or organiser: "ATTENDEE;CN=Ana Ruiz;RSVP=TRUE:mailto:…", "ORGANIZER;CN=\"Ruiz, Ana\":mailto:…".
const ICAL = /(?<![^\n])(?:ORGANIZER|ATTENDEE|CONTACT)[;:][^\n]{0,400}/giu;
const ICAL_CN = /;CN=("?)([^;:"\n]{1,80})\1(?=[;:])/giu;
function ical(c: Ctx) {
  for (const m of matches(ICAL, c.text)) {
    for (const p of matches(ICAL_CN, m[0])) {
      const name = p[2].trim();
      if (!/\p{L}/u.test(name)) continue;
      const s = m.index + p.index + 4 + p[1].length + (p[2].length - p[2].trimStart().length);
      addName(c, s, s + name.length);
    }
  }
}

// A name in brackets right after a name: its other script or spelling ("Σπύρος Καλλιγάς (Spyros Kalligas)").
const BRACKET_NAME = sticky(`[ \\t]{0,2}[(（][ \\t]{0,2}(${NAMESEQ})[ \\t]{0,2}[)）]`);
function bracketed(c: Ctx) {
  const found = c.names.slice(0, 200);
  for (const n of found) {
    const m = at(BRACKET_NAME, c.text, n.end);
    if (!m) continue;
    const v = m[1];
    if (nameLength(v) !== v.length || /^\p{Lu}{2,3}$/u.test(v) || !/\p{L}{2}/u.test(v)) continue;
    const s = n.end + m[0].indexOf(v);
    if (!businessAfter(c.text, s + v.length)) addName(c, s, s + v.length);
  }
}

const LIFE_EVENT = rx(`${B0}(?<name>${NW}(?:[ \\t]${NWP})?)['’]s[ \\t]{1,2}(?:${ci("birthday|bday|wedding|hen do|stag do|hen party|stag party|anniversary|funeral|retirement|leaving do|graduation|christening|baptism|baby shower|engagement|memorial|bar mitzvah|bat mitzvah")})${B1}`);
const HOLDER_LINE = rx(`^[ \\t]{0,3}(?:${ci("to|from|payee|beneficiary|recipient|account name|name")})[ \\t]{0,2}:[ \\t]{0,3}`, "u");
const TABLE_NAME = rx(`^(?:${ci("names?|full name|guests?|guest name|passengers?|passenger name|travell?ers?|members?|attendees?|employees?|students?|nombre|nom|nome|naam|vorname|nachname|who")})$`, "u");

/** A table (cells split by "|" or tabs) with a name column: each row's cell in that column is a name. */
function tables(c: Ctx) {
  let column = -1, sep = "";
  for (let ln = 0, rows = 0; ln < c.lines.count && rows < 2000; ln++) {
    const line = c.lines.line(ln);
    const s = line.includes("|") ? "|" : line.includes("\t") ? "\t" : "";
    if (!s || line.split(s).length < 3) { column = -1; continue; }
    rows++;
    const cells = line.split(s);
    const header = cells.findIndex((cell) => TABLE_NAME.test(cell.trim()));
    if (header >= 0) { column = header; sep = s; continue; }
    if (column < 0 || s !== sep || column >= cells.length) continue;
    let start = c.lines.start(ln);
    for (let k = 0; k < column; k++) start += cells[k].length + 1;
    const lead = cells[column].length - cells[column].trimStart().length;
    const span = nameAt(c, start + lead, 1);
    if (span && span[1] - start - lead === cells[column].trim().length) addName(c, span[0], span[1]);
  }
}

/** Accent- and case-insensitive source for one name part: "Jürgensen" also matches "Jurgensen" and "Juergensen". */
function loosePart(part: string): string {
  let out = "";
  for (const ch of part) {
    if (/[-'’\s]/u.test(ch)) { out += "[-'’ ]?"; continue; }
    const base = fold(ch);
    const forms = new Set([ch.toLowerCase(), ch.toUpperCase(), base, base.toUpperCase()]);
    const tr = translit(ch);
    const alts = [...forms].filter((f) => f.length === 1).map((f) => f.replace(/[\\\]\[^-]/g, "\\$&"));
    out += tr !== ch && tr.length > 1 ? `(?:[${alts.join("")}]|${tr}|${tr.toUpperCase()})` : `[${alts.join("")}]`;
  }
  return out;
}

const CAP_WORD = /\p{Lu}[\p{L}\p{M}'’-]{0,30}/gu;

// A person context right before a known name that is also a common word: a name label, a greeting, or one of a few verbs
// and prepositions that take a person.
const PERSON_BEFORE = rx(`${B0}(?:${ci(L.NAME_LABELS)}|${ci(L.NAME_LABELS_COLON)}|${ci(L.GREETINGS)}|${ci("with|w\\/|from|for|ask|remind|call|text|ring|tell|meet|thanks|thank you|cheers")})${B1}[ \\t]{0,3}[:：,–—-]?[ \\t]{0,3}$`, "u");

/** Whether the known name at [start, end) reads as a person: see `L.COMMON_WORD_NAMES`. */
function personContext(c: Ctx, start: number, end: number): boolean {
  const ls = c.lines.start(c.lines.of(start));
  if (PERSON_BEFORE.test(c.text.slice(Math.max(ls, start - 40), start))) return true;
  if (extendName(c, end) > end) return true; // a capitalised surname follows
  const before = c.text.slice(ls, start), after = c.text.slice(end, c.lines.end(c.lines.of(start)));
  return /^[ \t]*$/.test(before) && /^[ \t]{0,2}[,.:!;]?[ \t]*$/.test(after); // the whole line
}

/** Greek and Cyrillic letters in Latin ones (ELOT 743 and BGN, simplified): a member whose name is written "Σπύρος
 *  Καλλιγάς" is found as "Spyros Kalligas" too. */
const GREEK_PAIRS: [RegExp, string][] = [[/ου/g, "ou"], [/αι/g, "ai"], [/ει/g, "ei"], [/οι/g, "oi"], [/αυ/g, "av"], [/ευ/g, "ev"],
  [/γγ/g, "ng"], [/γκ/g, "gk"], [/μπ/g, "mp"], [/ντ/g, "nt"]];
const SCRIPT_LETTERS: Record<string, string> = {
  α: "a", β: "v", γ: "g", δ: "d", ε: "e", ζ: "z", η: "i", θ: "th", ι: "i", κ: "k", λ: "l", μ: "m", ν: "n", ξ: "x", ο: "o",
  π: "p", ρ: "r", σ: "s", ς: "s", τ: "t", υ: "y", φ: "f", χ: "ch", ψ: "ps", ω: "o",
  а: "a", б: "b", в: "v", г: "g", д: "d", е: "e", ё: "yo", ж: "zh", з: "z", и: "i", й: "y", к: "k", л: "l", м: "m", н: "n",
  о: "o", п: "p", р: "r", с: "s", т: "t", у: "u", ф: "f", х: "kh", ц: "ts", ч: "ch", ш: "sh", щ: "shch", ъ: "", ы: "y",
  ь: "", э: "e", ю: "yu", я: "ya", і: "i", ї: "yi", є: "ye", ґ: "g",
};
function latin(name: string): string | null {
  if (!/[\p{Script=Greek}\p{Script=Cyrillic}]/u.test(name)) return null;
  let t = fold(name);
  for (const [re, to] of GREEK_PAIRS) t = t.replace(re, to);
  t = [...t].map((ch) => SCRIPT_LETTERS[ch] ?? ch).join("");
  return /[\p{Script=Greek}\p{Script=Cyrillic}]/u.test(t) ? null : t;
}

function knownNames(c: Ctx) {
  const parts = new Set<string>(), fulls: string[][] = [], tokens = new Set<string>();
  // A name found once (a label, a greeting) is found everywhere else in the text: "Dear Lena Voss" … "(Lena Voss)".
  const seen = new Set<string>();
  for (const n of c.names) {
    if (seen.size >= 50) break;
    const v = c.text.slice(n.start, n.end).replace(TITLED, "");
    if (v.length <= 80) seen.add(v);
  }
  const fromEmail = (email: string, known = false) => {
    const local = email.split("@")[0].split("+")[0].toLowerCase();
    if (L.ROLE_MAILBOXES.has(local)) return;
    const whole = local.replace(/[^\p{L}]/gu, "");
    if (whole.length >= 5) tokens.add(whole);
    for (const t of local.split(/[._-]+/)) if (/^\p{L}{4,}$/u.test(t) && !L.ROLE_MAILBOXES.has(t)) tokens.add(t);
    // A member's own address as an initial and a surname: "mlindqvist@…" spells "Lindqvist".
    if (known && /^\p{L}{6,}$/u.test(local)) tokens.add(local.slice(1));
  };
  const known = (c.context.knownNames ?? []).slice(0, 20).filter((n): n is string => typeof n === "string");
  const latins = known.map((n) => (n.length <= 200 && !n.includes("@") ? latin(n) : null)).filter((n): n is string => n !== null);
  for (const raw of [...known, ...latins, ...seen]) {
    if (typeof raw !== "string" || raw.length > 200) continue;
    if (raw.includes("@")) { fromEmail(raw, known.includes(raw)); continue; }
    const ps = raw.trim().split(/[\s/]+/).filter((p) => /\p{L}/u.test(p)).slice(0, 6);
    if (ps.length >= 2) fulls.push(ps);
    for (const p of ps) if (letters(p).length >= 4 && !L.NOT_NAMES.has(fold(p))) parts.add(p);
  }
  // E-mail addresses in the text name their owners: "s.nibhriain@…" finds "Ní Bhriain" nearby.
  for (const m of matches(EMAIL, c.text)) fromEmail(m[0]);
  const capitalised = (s: number) => /\p{Lu}/u.test(c.text[s] ?? "");
  // One pass for every full name, one for every part (at most 100 of each).
  if (fulls.length) {
    const re = rx(`${B0}(?:${fulls.slice(0, 100).map((ps) => ps.map(loosePart).join("[\\s,/-]{1,3}")).join("|")})${B1}`);
    for (const m of matches(re, c.text)) addName(c, m.index, m.index + m[0].length);
  }
  if (parts.size) {
    // A part found alone takes the name words after it: "Ana" known, "Ana Ruiz-Vidal's guests" in the text.
    const re = rx(`${B0}(?:${[...parts].slice(0, 100).map(loosePart).join("|")})${B1}`);
    for (const m of matches(re, c.text)) {
      if (!capitalised(m.index)) continue;
      const key = fold(m[0]);
      if ((L.COMMON_WORD_NAMES.has(key) || L.PLACE_WORDS.has(key)) && !personContext(c, m.index, m.index + m[0].length)) continue;
      addName(c, m.index, extendName(c, m.index + m[0].length));
    }
  }
  if (tokens.size === 0) return;
  // Runs of up to four capitalised words whose letters spell an e-mail token.
  const words = [...c.text.matchAll(CAP_WORD)].slice(0, 20_000);
  for (let i = 0; i < words.length; i++) {
    let joined = "";
    for (let j = i; j < Math.min(words.length, i + 4); j++) {
      if (j > i && !/^[ \t]{1,2}$/.test(c.text.slice(words[j - 1].index! + words[j - 1][0].length, words[j].index!))) break;
      joined += words[j][0];
      const plain = letters(joined.replace(/['’]s$/u, "")), german = letters(translit(joined));
      if ((tokens.has(plain) || tokens.has(german)) && !L.NOT_NAMES.has(plain)) {
        const end = words[j].index! + words[j][0].length;
        // One word that is also a place or an ordinary word ("r.lisbon@…", "Lisbon long weekend") needs a person context.
        if (j === i && (L.PLACE_WORDS.has(plain) || L.COMMON_WORD_NAMES.has(plain)) && !personContext(c, words[i].index!, end)) continue;
        addName(c, extendBack(c, words[i].index!), extendName(c, end));
      }
    }
  }
}

// ---------------------------------------------------------------- addresses and postcodes

const WORD = "\\p{Lu}[\\p{L}\\p{M}'’.-]{0,30}";
const PART = `(?:${L.PARTICLES}|${ci("de la|de los|de las|des|du|della|delle|dei|degli|das|do|dos|an|na|yr|ar")}|a['’])`;
const TYPE = `(?:${ci(L.STREET_TYPES)})`;
const NUM = "\\d{1,5}[A-Za-z]?(?:[-–/]\\d{1,5}[A-Za-z]?)?";
// A street is found from its type word ("Lane", "Calle", "Weg") or a compound ("Hauptstraße"), then the house number
// and name words around it are checked in a bounded window: no pattern scans far from a type word.
const TYPE_WORD = rx(`${B0}${TYPE}\\.?${B1}`);
const COMPOUND = rx(`${B0}\\p{Lu}[\\p{L}-]{2,40}${B1}`);
const SUFFIX_WORDS = L.STREET_SUFFIXES.replace("stra(?:ß|ss)e", "straße|strasse").split("|");
const hasSuffix = (w: string) => { const l = w.toLowerCase(); return SUFFIX_WORDS.some((x) => l.endsWith(x)); };
const TYPE_ONLY = rx(`^${TYPE}$`, "u");
const FIRST_TYPE = rx(`^(?:${ci(L.FIRST_TYPES)})\\.?$`, "u");
const VIA = /^vi[aá]$/i;
/** A currency or a price right before a number: "£68", "EUR 412", "68.85" is never a house number. */
const CURRENCY_BEFORE = /(?:[£$€¥₹]|\b(?:EUR|GBP|USD|CHF|JPY|eur|gbp|usd))[ \t]?$/;
const WINDOW = 140;
// Before a type word: "14 " (a house number, read from a short slice that ends at it).
const NUM_BEFORE = rx(`(?<![\\p{L}\\p{N}])${NUM},?[ \\t]{1,3}$`, "u");
const WORD_CHAR = /[\p{L}\p{M}'’.-]/u;
/** A street-name character: ASCII by its code, anything else by its Unicode class. */
const isWordChar = (ch: string) => {
  const k = ch.charCodeAt(0);
  if (k < 128) return (k >= 65 && k <= 90) || (k >= 97 && k <= 122) || k === 39 || k === 45 || k === 46;
  return WORD_CHAR.test(ch);
};
const UPPER = /\p{Lu}/u;
const ALNUM = /[\p{L}\p{N}]/u;

/** The starts of up to three capitalised words that end right before [end], each followed by one to three spaces (an OCR
 *  line pads its columns: "Thistle   Mews"), nearest first: "14 Quillfeather Lane" read backwards from "Lane". A plain
 *  scan, no pattern. */
function wordsBefore(text: string, end: number, floor: number): number[] {
  const starts: number[] = [];
  let i = end;
  for (let k = 0; k < 3; k++) {
    let spaces = 0;
    while (i - 1 >= floor && (text[i - 1] === " " || text[i - 1] === "\t") && spaces < 4) { i--; spaces++; }
    if (spaces < 1 || spaces > 3) break;
    let j = i;
    while (j - 1 >= floor && i - (j - 1) <= 31 && isWordChar(text[j - 1])) j--;
    if (j === i || !UPPER.test(text[j]) || (j - 1 >= floor && ALNUM.test(text[j - 1]))) break;
    starts.push(j);
    i = j;
  }
  return starts;
}

/** The start of a house number ending right before [at] (then a space or two), or -1. A date, a time, an amount or a
 *  price is never one ("Total paid: £68.85 via PayPal"). */
function numberBefore(c: Ctx, at: number, floor: number): number {
  const from = Math.max(floor, at - 16);
  const m = NUM_BEFORE.exec(c.text.slice(from, at));
  if (!m) return -1;
  const start = from + m.index;
  const digits = /^\d+/.exec(c.text.slice(start, at))!;
  if (isProtected(c, start, start + digits[0].length) || CURRENCY_BEFORE.test(c.text.slice(Math.max(0, start - 5), start))) return -1;
  return start;
}
// After a type word: " Raspail" (names); " del Membrillo 23" (names then number); " 19" (number).
const NAMES_AFTER = sticky(`[ \\t]{1,2}(?:${PART}[ \\t]{1,2}){0,2}${WORD}(?:[ \\t]{1,2}(?:${PART}[ \\t]{1,2}){0,2}${WORD}){0,2}`);
// A house number may follow "No:" or "Nr." ("Lale Sokak No: 9"); one with "%" after it is a rate ("c/ IVA 21%").
const HOUSE_NO = `(?:${ci("no|nr|n[º°o]")}\\.?[ \\t]{0,2}:?[ \\t]{0,2})?${NUM}(?![\\p{L}\\p{N}%])`;
const NAMES_NUM_AFTER = sticky(`[ \\t]{1,2}(?:${PART}[ \\t]{1,2}){0,2}${WORD}(?:[ \\t]{1,2}(?:${PART}[ \\t]{1,2}){0,2}${WORD}){0,3},?[ \\t]{1,2}${HOUSE_NO}`);
const NUM_AFTER = sticky(`[ \\t]{1,2}${HOUSE_NO}`);

/** The street around a type word at [ts, te), or null: [start, end]. */
function streetAround(c: Ctx, ts: number, te: number, compound: boolean): [number, number] | null {
  const ls = Math.max(c.lines.start(c.lines.of(ts)), ts - WINDOW);
  const words = wordsBefore(c.text, ts, ls);
  const farthest = words.length ? words[words.length - 1] : -1;
  if (compound) {
    const n = at(NUM_AFTER, c.text, te);
    return n ? [farthest >= 0 ? farthest : ts, te + n[0].length] : null;
  }
  // "14 Quillfeather Lane": a number before the names before the type word (the most names that have one).
  for (let k = words.length - 1; k >= 0; k--) {
    const num = numberBefore(c, words[k], ls);
    if (num >= 0) return [num, te];
  }
  // Names after the type word only when the type comes first in its language ("Green Fields Festival 2027" is no street).
  const word = c.text.slice(ts, te);
  if (!FIRST_TYPE.test(word)) {
    if (farthest >= 0) { const n = at(NUM_AFTER, c.text, te); if (n) return [farthest, te + n[0].length]; }
    return null;
  }
  // "45 Boulevard Raspail" (but "Via Roma 12" only: "£68.85 via PayPal" is a payment)
  const num = VIA.test(word) ? -1 : numberBefore(c, ts, ls);
  if (num >= 0) { const a = at(NAMES_AFTER, c.text, te); if (a) return [num, te + a[0].length]; }
  // "Calle del Membrillo 23"
  const b = at(NAMES_NUM_AFTER, c.text, te);
  if (b) return [ts, te + b[0].length];
  // "Kranichsteiner Weg 19"
  if (farthest >= 0) { const n = at(NUM_AFTER, c.text, te); if (n) return [farthest, te + n[0].length]; }
  return null;
}

function streetCandidates(c: Ctx): [number, number][] {
  const out: [number, number][] = [];
  let last = -1;
  const take = (r: [number, number] | null) => {
    if (!r) return;
    const prev = out[out.length - 1];
    // "12 Upper St Martin's Lane": a later type word that extends the street from the same number wins.
    if (prev && r[0] <= prev[0] && r[1] > prev[1]) { out[out.length - 1] = r; last = r[1]; return; }
    if (r[0] >= last) { out.push(r); last = r[1]; }
  };
  const tokens: [number, number, boolean][] = [];
  for (const m of matches(TYPE_WORD, c.text)) tokens.push([m.index, m.index + m[0].length, false]);
  for (const m of matches(COMPOUND, c.text)) if (hasSuffix(m[0]) && !TYPE_ONLY.test(m[0])) tokens.push([m.index, m.index + m[0].length, true]);
  tokens.sort((a, b) => a[0] - b[0]);
  for (const [ts, te, compound] of tokens) {
    if (ts < last) continue;
    take(streetAround(c, ts, te, compound));
  }
  return out;
}

const UNIT = `(?:\\d{1,2}(?:st|nd|rd|th)[ \\t]{1,2}${ci("floor")}|(?:${ci(L.UNITS)})(?![\\p{L}])[ \\t]{0,2}(?:\\p{N}[\\p{L}\\p{N}-]{0,5}|\\p{Lu}(?![\\p{L}]))|\\d{1,2}[ \\t]?[ºª°](?:[ \\t]?(?:\\p{Lu}(?![\\p{L}])|${ci("izq(?:da|uierda)?|dcha|derecha|centro|ctro|esq(?:uerdo)?|dto|direito|frente")}\\.?))?|(?:\\d{1,2}|[PGB])F\\d{1,2}|#[ \\t]?\\d{1,5}\\p{Lu}?)`;
const UNIT_AFTER = sticky(`,?[ \\t]{1,2}${UNIT}`);
const UNIT_BEFORE = rx(`${UNIT},?[ \\t]{1,2}$`, "u");
const ADDRESS_LABEL = rx(`${B0}(?:${ci(L.ADDRESS_LABELS)})${B1}`);
const ADDRESS_LABEL_ANY = rx(`${B0}(?:${ci(L.ADDRESS_LABELS)})${B1}`, "u");
const BUSINESS_LABEL = rx(`${B0}${ci(L.BUSINESS_ADDRESS)}[^:\\n]{0,20}[:：]`, "u");
const BLOCK_LABEL = rx(`^[ \\t]{0,3}(?:${ci(L.ADDRESS_LABELS)}|${ci("bill(?:ed)? to|ship(?:ped)? to|sold to|account holder|customer|card ?holder|guest|name|recipient|addressee|patient|titular|cliente|gast|kunde|client|destinataire|intestatario|liable person|owner|tenant|occupier|employee|student|pupil|member|landlord")}|${ci(L.POSTCODE_LABELS)})${B1}`, "u");
// A business name and a comma right before the street: "Hôtel Lutetia, 45 Boulevard Raspail" (its last word is enough).
const BUSINESS_PREFIX = rx(`(?:^|[\\s(])(?<word>${WORD}|${PART}),[ \\t]{0,2}$`, "du");
const HEADER_LINE = rx(`^[ \\t]{0,3}(?:${ci("title|link|subject|from|to|date|sent|re|fwd")})[ \\t]{0,2}:`, "u");
/** A document's title line: "INVOICE OA-117", "FATURA FT 2026/3471", "Receipt 4471-0089". */
const DOC_TITLE = rx(`^[ \\t]{0,3}(?:${ci("(?:tax )?invoice|receipt|factura|fatura|facture|rechnung|fattura|kvitto|quittung|recibo|ricevuta|τιμολ[όο]γιο|απ[όο]δειξη")})${B1}[^\\n]{0,40}$`, "u");
/** A tax number at the end of a business's line, and a legal form after a comma: both belong to its name. */
const TAX_TAIL = rx(`[ \\t]{1,6}(?:${ci(L.BUSINESS_TAX_LABELS)})${B1}[.:]?[ \\t]{0,3}[A-Z]{0,3}[\\d .-]{5,20}$`, "u");
const LEGAL_TAIL = rx(`,[ \\t]{0,2}(?:${ci(L.LEGAL_FORMS)})\\.?$`, "u");
// A place someone visits, right before the street: "meeting point 1 Castle Street", "museum at 1 Cathedral Road".
const BUSINESS_LEAD = rx(`(?:^|[\\s(,;:])(?<lead>${ci(L.BUSINESS_LEAD)})(?:[ \\t]{1,2}(?:${ci("is|are")}))?(?:[ \\t]{1,2}(?:${ci("at|in|on")}|@))?[ \\t]{0,2}[:,–—-]?[ \\t]{0,3}$`, "du");
const BUSINESS_LEAD_NOT = rx(`${B0}(?:${ci(L.BUSINESS_LEAD_NOT)})${B1}`, "u");
// A practitioner's rooms: "Dr Lemaire, 14 place Bellecour".
const PRACTICE = rx(`(?:^|[\\s(])(?:Dr|Dra|DR|Prof|Dott|Dott\\.ssa|Doctor|Docteur|Doktor|Dottore)\\.?[ \\t]{1,2}${NAMESEQ},[ \\t]{0,2}$`, "u");
// A Japanese address: prefecture, city or ward, district, block numbers, and a building and room.
const JP_ADDRESS = /(?:[\p{Script=Han}]{2,3}[都道府県])?[\p{Script=Han}]{1,6}[市区町村郡][\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}ー]{0,10}\d{1,4}(?:(?:-|丁目|番地?|号)\d{1,4}){1,3}号?(?:[ \t　][\p{Script=Katakana}\p{Script=Han}ーA-Za-z]{1,20}[ \t　]?\d{1,5}(?:号室|号|室)?)?/gu;
const JP_POSTCODE = /〒[ \t　]?\d{3}-?\d{4}(?!\d)/gu;
/** A venue word, capitalised: "Cardiff Airport", "CENTRAL STATION". */
const VENUE = new RegExp(`(?<![\\p{L}])(?:${[...L.VENUE_WORDS].map((w) => `${w[0].toUpperCase()}${w.slice(1)}|${w.toUpperCase()}`).join("|")})(?![\\p{L}])`, "u");

const POSTCODES: [RegExp, "strong" | "weak" | "context"][] = [
  // UK
  [/(?<![A-Za-z0-9])(?:[A-PR-UWYZ][A-HK-Y]?\d[A-Z\d]?)[ ]?\d[ABD-HJLNP-UW-Z]{2}(?![A-Za-z0-9])/g, "strong"],
  // Ireland (Eircode)
  [/(?<![A-Za-z0-9])(?:[AC-FHKNPRTV-Y]\d{2}|D6W)[ ]?[0-9AC-FHKNPRTV-Y]{4}(?![A-Za-z0-9])/g, "strong"],
  // US ZIP+4, and a state with a ZIP (the ZIP is the span)
  [/(?<![\d-])\d{5}-\d{4}(?![\d-])/g, "strong"],
  [/(?<=(?<![A-Za-z])(?:AL|AK|AZ|AR|CA|CO|CT|DE|DC|FL|GA|HI|ID|IL|IN|IA|KS|KY|LA|ME|MD|MA|MI|MN|MS|MO|MT|NE|NV|NH|NJ|NM|NY|NC|ND|OH|OK|OR|PA|RI|SC|SD|TN|TX|UT|VT|VA|WA|WV|WI|WY)[ ]{1,2})\d{5}(?![\d-])/g, "strong"],
  // DE, ES, FR, IT: five digits before a city; NL: four digits and two letters before a city
  [/(?<![\d.,:/-])\d{5}(?=[ \t]{1,2}\p{Lu}\p{Ll})/gu, "weak"],
  [/(?<![\d.,:/-])\d{4}[ ]?[A-Z]{2}(?=[ \t]{1,2}\p{Lu}\p{Ll})/gu, "weak"],
  // R-03. Canada: letter, digit, letter, digit, letter, digit (no D, F, I, O, Q, U)
  [/(?<![A-Za-z0-9])[ABCEGHJ-NPRSTVXY]\d[ABCEGHJ-NPRSTV-Z][ ]?\d[ABCEGHJ-NPRSTV-Z]\d(?![A-Za-z0-9])/g, "strong"],
  // Only on a personal address line, the line under one or a labelled one (a business's or a date's digits elsewhere
  // look the same): Portugal NNNN-NNN, Brazil NNNNN-NNN, Poland NN-NNN, Greece and Sweden NNN NN, five or six digits
  // anywhere on the line (Turkey, Germany, India), four digits before a city (the short Portuguese and Swiss form).
  [/(?<![\d-])\d{4,5}-\d{3}(?![\d-])/g, "context"],
  [/(?<![\d-])\d{2}-\d{3}(?![\d-])/g, "context"],
  [/(?<!\d)(?<!\d[ ])\d{3} \d{2}(?![\d]|[ ]\d)/g, "context"],
];
/** Bare digits that are a postcode only beside a personal street (and never stand for a whole labelled part). */
const LOOSE_POSTCODES: RegExp[] = [/(?<![\d.,:/-])\d{5,6}(?![\d.,-])/g, /(?<![\d.,:/-])\d{4}(?=[ \t]{1,2}\p{Lu}\p{Ll})/gu];

type Street = { start: number; end: number; personal: boolean };

function addresses(c: Ctx) {
  const text = c.text;
  const nameSpans = c.names;
  const streets: Street[] = [];
  /** A business name: short, no digits or colon, every word capitalised but a few connectors. Commas are allowed only
   *  when [commas] ("THE LANGHAM, LONDON"), or before a legal form ("Marques & Filhos, Lda"); a tax number after it is
   *  the business's ("… Lda   NIF 501 234 567"). A " - " ends the name ("Penrhyn Dental Care - appointment reminder"),
   *  unless the part after it is the business ("Appointment confirmed - Riverside Dental Clinic"). */
  const businessName = (raw: string, commas: boolean): boolean => {
    const parts = raw.split(/[ \t]+[-–—|][ \t]+/);
    if (parts.length > 1) {
      const last = parts[parts.length - 1].trim();
      const word = last.split(/[ \t]+/).pop() ?? "";
      if (L.BUSINESS_WORDS.has(keyOf(word)) && businessName(last, commas)) return true;
    }
    const l = parts[0].trim().replace(TAX_TAIL, "").replace(LEGAL_TAIL, "");
    if (!l || /[\d:]/.test(l) || (!commas && l.includes(",")) || l.length > 50) return false;
    return l.split(/[\s,]+/).filter(Boolean).every((w) => /^[\p{Lu}&'’.-]/u.test(w) || /^(?:of|the|and|de|la|le|du|des|del|da|di|y|e|et|und|&)$/i.test(w));
  };
  const nameIn = (s: number, e: number) => c.names.some((n) => n.start < e && s < n.end);
  /** The text before [s] on its line, when the line is short enough to be a letterhead (else ""). */
  const prefixOf = (s: number) => { const ls = c.lines.start(c.lines.of(s)); return c.lines.of(s) <= 2 && s - ls <= 120 ? text.slice(ls, s) : ""; };
  const headerLines = (ln: number, prefix = "") => {
    // A letterhead: the street sits in the first lines, under a business name with no digits and no label, or after
    // one on its own line ("THE LANGHAM, LONDON   1C Portland Place").
    if (ln > 6) return false;
    let real = 0;
    for (let k = 0; k < ln; k++) {
      const l = c.lines.line(k).slice(0, 200);
      // A document's own title ("INVOICE OA-117", "FATURA FT 2026/3471") stands above a letterhead too.
      if (HEADER_LINE.test(l) || DOC_TITLE.test(l) || !l.trim()) continue;
      // A line naming a person is an addressee, not a business ("Frau Ana Ruiz" above her street).
      const ls = c.lines.start(k);
      if (nameIn(ls, ls + l.length) || !businessName(l, false)) return false;
      real++;
    }
    const ls = c.lines.start(ln);
    // The prefix is set apart as a letterhead sets it: a comma in it or at its end, a wide gap or a dash after it, or two
    // capitalised words ("THE LANGHAM, LONDON   1C …"; not "Order K7Q2ZP").
    const apart = /(?:,|[ \t]{2,}|[ \t][-–—|])[ \t]*$/.test(prefix) || prefix.includes(",") || (prefix === prefix.toUpperCase() && wordsIn(prefix).length >= 2);
    if (prefix.trim() && ln <= 2 && apart && businessName(prefix, true) && !nameIn(ls, ls + prefix.length)) real++;
    return real >= 1 && real <= 3;
  };
  /** A place someone visits right before [s] on its line, not "my"/"our"/a person's. */
  const businessLead = (s: number) => {
    const before = lineBefore(s, 80);
    const m = BUSINESS_LEAD.exec(before);
    if (!m) return false;
    const [ls] = m.indices!.groups!.lead!;
    return !BUSINESS_LEAD_NOT.test(before.slice(Math.max(0, ls - 25), ls + m.groups!.lead.length));
  };
  /** A business name and a comma right before [s], when that name is not a person's. */
  const businessPrefix = (s: number) => {
    const before = lineBefore(s);
    const m = BUSINESS_PREFIX.exec(before);
    if (!m) return false;
    const [ws, we] = m.indices!.groups!.word!;
    const base = s - before.length;
    return !nameIn(base + ws, base + we);
  };
  /** A venue word earlier on [s]'s line ("Cardiff Airport, Rhoose, CF62 3BD"), with no person named before it. */
  const venueBefore = (s: number) => {
    if (!VENUE.test(lineBefore(s, 80))) return false;
    const ls = c.lines.start(c.lines.of(s));
    return !(namesByLine.get(c.lines.of(s)) ?? []).some((n) => n.start >= ls && n.end <= s);
  };
  const blockOpen = (ln: number) => {
    for (let k = ln - 1; k >= Math.max(0, ln - 2); k--) if (BLOCK_LABEL.test(c.lines.line(k).slice(0, 80))) return true;
    return false;
  };
  /** Up to 60 characters of [s]'s line before it: where a label or a business name stands. */
  const lineBefore = (s: number, n = 60) => text.slice(Math.max(c.lines.start(c.lines.of(s)), s - n), s);
  const personalLabelBefore = (s: number) => ADDRESS_LABEL_ANY.test(lineBefore(s));
  const namesByLine = new Map<number, Found[]>();
  for (const n of nameSpans) { const k = c.lines.of(n.start); const list = namesByLine.get(k); if (list) list.push(n); else namesByLine.set(k, [n]); }
  for (const [s0, e0] of streetCandidates(c)) {
    let s = s0, e = e0;
    const ln = c.lines.of(s);
    // Units before or after: "3F2, 41 Gilmore Wynd", "2290 Larkspur Terrace, Apt 4B", "Calle del Membrillo 23, 4º B".
    let unit = false;
    const after = at(UNIT_AFTER, text, e);
    if (after) { e += after[0].length; unit = true; }
    const before = text.slice(Math.max(c.lines.start(ln), s - 24), s);
    const u = UNIT_BEFORE.exec(before);
    if (u) { s -= before.length - u.index; unit = true; }
    const prefix = lineBefore(s);
    let personal: boolean;
    if (personalLabelBefore(s) || unit) personal = true;
    else if (BUSINESS_LABEL.test(prefix) || businessLead(s)) personal = false;
    else if (blockOpen(ln)) personal = true;
    else if (businessPrefix(s) || PRACTICE.test(prefix)) personal = false;
    else if ((namesByLine.get(ln) ?? []).some((n) => n.end <= s)) personal = true;
    else personal = !(headerLines(ln, prefixOf(s)) || venueBefore(s));
    streets.push({ start: s, end: e, personal });
  }
  // A name alone on the line above a personal address is its addressee: "Ana Ruiz" / "12 Elm Road, Leeds".
  const addressees = new Set<string>();
  for (const st of streets) {
    const ln = c.lines.of(st.start);
    if (!st.personal || ln === 0 || addressees.size >= 10) continue;
    const ls = c.lines.start(ln - 1), line = c.lines.line(ln - 1);
    const lead = line.length - line.trimStart().length;
    const seq = at(SEQ, text, ls + lead);
    if (!seq || seq[0].trimEnd().length !== line.trim().length || HEADER_LINE.test(line)) continue;
    const words = wordsIn(seq[0]);
    if (words.length < 2 || words.length > 4 || nameLength(seq[0]) !== seq[0].trimEnd().length || businessAfter(text, ls + lead + seq[0].length)) continue;
    addressees.add(seq[0].trimEnd());
  }
  for (const v of addressees) {
    for (let i = text.indexOf(v), k = 0; i !== -1 && k < 50; i = text.indexOf(v, i + v.length), k++) {
      if (!/[\p{L}\p{N}]/u.test(text[i - 1] ?? " ") && !/[\p{L}\p{N}]/u.test(text[i + v.length] ?? " ")) push(c, i, i + v.length, "name", 55);
    }
  }
  // Japanese addresses: personal unless a letterhead.
  for (const m of matches(JP_ADDRESS, text)) {
    const ln = c.lines.of(m.index);
    const personal = !headerLines(ln, prefixOf(m.index)) || personalLabelBefore(m.index) || blockOpen(ln);
    streets.push({ start: m.index, end: m.index + m[0].length, personal });
  }
  for (const st of streets) push(c, st.start, st.end, st.personal ? "address" : "keep", st.personal ? 50 : 98);

  const streetsByLine = new Map<number, Street[]>();
  for (const st of streets) { const k = c.lines.of(st.start); const list = streetsByLine.get(k); if (list) list.push(st); else streetsByLine.set(k, [st]); }

  // Labelled lines with no street type ("Address: 5 The Paddocks, Ely"): each comma part holding a digit is the address.
  for (const m of matches(ADDRESS_LABEL, text)) {
    const ln = c.lines.of(m.index);
    const lineEnd = Math.min(c.lines.end(ln), m.index + m[0].length + 200);
    let p = m.index + m[0].length;
    const sep = /^[ \t]{0,3}[:：-]?[ \t]{0,3}/.exec(text.slice(p, p + 8));
    p += sep ? sep[0].length : 0;
    if ((streetsByLine.get(ln) ?? []).some((st) => st.start >= p && st.end <= lineEnd)) continue;
    let partStart = p;
    for (const part of text.slice(p, lineEnd).split(",")) {
      const ps = partStart, pe = partStart + part.length;
      partStart = pe + 1;
      const trimmed = part.trim();
      if (!trimmed || !/\d/.test(trimmed)) continue;
      if (POSTCODES.some(([re]) => { re.lastIndex = 0; const x = re.exec(trimmed); return x !== null && x[0].length === trimmed.length; })) continue;
      // A postcode and its city ("105 63 Athens", "Toronto M4Y 1B9"): the postcode is the postcode rule's, the city stays.
      if (POSTCODES.some(([re]) => { re.lastIndex = 0; const x = re.exec(trimmed); return x !== null && !/\d/.test(trimmed.slice(0, x.index) + trimmed.slice(x.index + x[0].length)); })) continue;
      const lead = part.length - part.trimStart().length;
      push(c, ps + lead, pe - (part.length - part.trimEnd().length), "address", 50, m.index);
    }
  }

  // Postcodes: personal on a personal address line or block; kept on a business line or a letterhead; else a full
  // UK, Irish or US code is personal and a five-digit city code is kept.
  for (const [re, strength] of [...POSTCODES, ...LOOSE_POSTCODES.map((re) => [re, "context"] as const)]) {
    for (const m of matches(re, text)) {
      const s = m.index, e = m.index + m[0].length;
      const ln = c.lines.of(s);
      const onLine = streetsByLine.get(ln) ?? [];
      let personal: boolean;
      // The line under a personal street ends the same address: "9 rue des Tisserands" / "69001 Lyon, France".
      const under = () => onLine.length === 0 && (streetsByLine.get(ln - 1) ?? []).some((st) => st.personal) && !venueBefore(s);
      if (strength === "context") {
        // Only beside a personal street, at the start of the line under one, or after an address label; never a year
        // or a date's day; never pushed otherwise.
        if (isProtected(c, s, e) || /^(?:19|20)\d{2}$/.test(m[0]) || STRICT_MONTH.test(text.slice(Math.max(0, s - 16), s))) continue;
        const nearStreet = onLine.some((st) => st.personal) || (under() && s - c.lines.start(ln) <= 40) || personalLabelBefore(s);
        if (nearStreet) push(c, s, e, "postcode", 49);
        continue;
      }
      if (onLine.some((st) => st.personal) || personalLabelBefore(s) || blockOpen(ln) || under()) personal = true;
      else if (onLine.length > 0 || headerLines(ln, prefixOf(s))) personal = false;
      else personal = strength === "strong" && !BUSINESS_LABEL.test(lineBefore(s)) && !venueBefore(s);
      push(c, s, e, personal ? "postcode" : "keep", personal ? 50 : 98);
    }
  }
  for (const m of matches(JP_POSTCODE, text)) {
    const ln = c.lines.of(m.index);
    const onLine = streetsByLine.get(ln) ?? [];
    const personal = onLine.some((st) => st.personal) || !(onLine.length > 0 || headerLines(ln, prefixOf(m.index)));
    push(c, m.index, m.index + m[0].length, personal ? "postcode" : "keep", personal ? 50 : 98);
  }
}

// ---------------------------------------------------------------- strict mode (R-03)

// A sensitive document the person chose to send anyway (a clinic's letter, a pharmacy's message, an identity check on
// parse-receipt's booking path): what the rules above leave is cut down to what a booking needs. Every run of two or
// more capitalised name words (not a business's, a street's, a day or a month), every number that is not a date, a
// time, a price, a flight or train number or a venue's room, gate or seat, and every word that names a medical
// specialty is a placeholder too. Their priority is below every other rule's and every kept span's, so a business
// street or a merchant's number the rules kept stays. Everything is restored in the reply but secrets and cards.

const STRICT_RUN = rx(`${B0}${NAMESEQ}`);
const STRICT_NUMBER = /(?<![\p{L}\p{N}])[\p{L}]{0,4}\d[\p{L}\p{N}]{0,20}(?![\p{L}\p{N}])/gu;
const STRICT_MONTH = rx(`(?:${MONTH})\\.?[ \\t]{1,2}(?:${ci("of")}[ \\t]{1,2})?$`, "u");
const STRICT_MONTH_AFTER = rx(`^(?:st|nd|rd|th|º)?\\.?[ \\t]{1,2}(?:${ci("of")}[ \\t]{1,2})?(?:${MONTH})${B1}`, "u");
const STRICT_DAY = rx(`(?:${ci("monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun")})\\.?,?[ \\t]{1,2}$`, "u");
const STRICT_CURRENCY = /(?:[£$€¥₹₺₽]|\b(?:EUR|GBP|USD|CHF|CAD|AUD|SEK|NOK|DKK|TRY|TL|JPY|INR|AED|Rs|kr|zł)\.?)[ \t]?$/u;
const STRICT_CURRENCY_AFTER = /^[ \t]?(?:[£$€¥₹₺₽%]|(?:EUR|GBP|USD|CHF|CAD|AUD|SEK|NOK|DKK|TRY|TL|JPY|INR|AED|kr|zł|lei)(?![\p{L}]))/u;
/** Words before a number that names a place in a venue or a service, not a person: "Room 14", "Gate B22", "Train 9026". */
const STRICT_KEEP_BEFORE = rx(`${B0}(?:${ci("room|rm|suite|floor|level|storey|ward|wing|block|building|gate|platform|pl|terminal|seat|seats|row|coach|car|carriage|berth|deck|cabin|stand|zone|track|pier|bay|desk|counter|window|hall|screen|studio|door|entrance|exit|flight|flights|train|trains|bus|tram|line|route|service|ferry|vessel|sailing|no\\.? of|x|qty|aisle|table")})\\.?[ \\t]{0,2}[:#]?[ \\t]{0,2}$`, "u");
const FLIGHT_CODE = /^(?:[A-Z][A-Z0-9]|[A-Z0-9][A-Z])\d{1,4}[A-Z]?$/;
const STRICT_HEALTH = rx(`${B0}(?:${ci("psychiatr(?:y|ic|ist)|psycholog(?:y|ist|ical)|psychotherap(?:y|ist)|counsell?(?:ing|or)|oncolog(?:y|ist)|chemotherapy|radiotherapy|sexual health|gum clinic|fertility|abortion|termination of pregnancy|addiction|rehab(?:ilitation)?|detox|substance (?:use|misuse)|memory clinic|gender (?:identity )?clinic|eating disorders?|medication review|diagnos(?:is|ed|tic)|disorder|syndrome")})${B1}`);

function strictMode(c: Ctx) {
  const text = c.text;
  for (const m of matches(STRICT_HEALTH, text)) push(c, m.index, m.index + m[0].length, "health", 59);
  for (const m of matches(STRICT_RUN, text)) {
    const v = m[0];
    const n = nameLength(v);
    if (n <= 0) continue;
    const words = wordsIn(v.slice(0, n));
    if (words.length < 2 || /^\p{Lu}{2,3}$/u.test(v.slice(0, n)) || words.some((w) => SOFT.has(keyOf(w)))) continue;
    if (businessAfter(text, m.index + n) || L.VEHICLES.has(keyOf(words[0]))) continue;
    // A label at the start of its line ("Reason For Visit:") is no name.
    if (/^[ \t]{0,2}:/.test(text.slice(m.index + n, m.index + n + 3))) continue;
    push(c, m.index, m.index + n, "name", 30);
  }
  for (const m of matches(STRICT_NUMBER, text)) {
    const s = m.index, e = m.index + m[0].length, v = m[0];
    if (isProtected(c, s, e) || /^\d{1,7}(?:[.,]\d{3}){0,3}[.,]\d{1,2}$/.test(v)) continue;
    const before = text.slice(Math.max(0, s - 24), s), after = text.slice(e, e + 16);
    // A year, or a day beside a month or a weekday: a date.
    if (/^(?:19|20)\d{2}$/.test(v)) continue;
    if (/^\d{1,2}(?:st|nd|rd|th|º)?$/.test(v) && (STRICT_MONTH.test(before) || STRICT_MONTH_AFTER.test(after) || STRICT_DAY.test(before))) continue;
    // A price, a rate.
    if (/^\d/.test(v) && (STRICT_CURRENCY.test(before) || STRICT_CURRENCY_AFTER.test(after))) continue;
    // A flight or train number, a venue's room, gate or seat.
    if (FLIGHT_CODE.test(v) || STRICT_KEEP_BEFORE.test(before)) continue;
    push(c, s, e, "number", 30);
  }
}

// ---------------------------------------------------------------- values a line break splits

// A narrow screen, a chat bubble or a small receipt breaks a long line anywhere, so half a value ends one line and the
// other half starts the next. The detectors above read a value on one line. Here they read the text again with its lines
// put back together, and only what crosses a join is taken. A break stands for one of three things, so there are three
// readings:
//   glued: a line that ends in a hyphen, a slash or an underscore goes on with the next one ("30-" / "94-57"). A mark
//     like that never ends a value, so whatever the joined line shows is believed as it would be on one line.
//   spaced: the break stood for a space ("943 476" / "5919").
//   tight: it stood for nothing, in the middle of a word or a number ("203.0.1" / "13.42"), a hyphen added there left out.
// Numbers also simply stand under each other, and sentences end, so the last two need a reason: a label, check digits or a
// shape that ask for more than the first line gives, or a first line that ran to the edge (`ranToEdge`). Names, streets,
// postcodes and health words are read the same way: the words of a list or a form stand under each other too.
// An empty line is never crossed.

/** A line break between two lines with something on them: from the end of line [line] to where the next one starts. */
type Break = { line: number; end: number; start: number };
/** Lines put back together: `from[i]` is where unit i of `text` was; each join is where the next line begins, or the space
 *  put there. `hyphen`: a hyphen at the line's end was left out. */
type Join = { at: number; brk: Break; hyphen: boolean };
type View = { text: string; from: Int32Array; joins: Join[]; by: "" | " " };

const blank = (code: number) => code === 32 || code === 9 || code === 13;

class Breaks {
  readonly list: Break[] = [];
  readonly #c: Ctx;
  readonly #width: Int32Array;
  readonly #edge: Int8Array;
  readonly #widest: Int32Array;
  constructor(c: Ctx) {
    const { text, lines } = c;
    this.#c = c;
    this.#width = new Int32Array(lines.count);
    this.#edge = new Int8Array(lines.count);
    this.#widest = new Int32Array(lines.count).fill(-1);
    let end = -1;
    for (let n = 0; n < lines.count; n++) {
      let a = lines.start(n), b = lines.end(n);
      while (a < b && blank(text.charCodeAt(a))) a++;
      while (b > a && blank(text.charCodeAt(b - 1))) b--;
      this.#width[n] = b - a;
      if (end >= 0 && b > a) this.list.push({ line: n - 1, end, start: a });
      end = b > a ? b : -1;
    }
  }
  /** The width of the widest line near line [n], without it. */
  #near(n: number): number {
    if (this.#widest[n] < 0) {
      let widest = 0;
      for (let k = Math.max(0, n - 4); k <= Math.min(this.#width.length - 1, n + 5); k++) if (k !== n) widest = Math.max(widest, this.#width[k]);
      this.#widest[n] = widest;
    }
    return this.#widest[n];
  }
  /** Whether line [n] is about as wide as a line can be here: letters differ in width, so not to the letter. */
  isFull(n: number): boolean { return this.#width[n] >= 0.8 * this.#near(n); }
  /** Whether line [n] ran to the edge: the next line's first word would have made it longer than every line near it. */
  ranToEdge(n: number): boolean {
    if (this.#edge[n] === 0) {
      const word = /^[ \t]{0,64}(\S{1,80})/.exec(this.#c.lines.line(n + 1).slice(0, 144))?.[1].length ?? 0;
      this.#edge[n] = this.#width[n] + 1 + word > this.#near(n) ? 1 : -1;
    }
    return this.#edge[n] === 1;
  }
}

/** Which breaks one reading joins. Lines are joined two by two, the first with the second or (`odd`) the second with the
 *  third: every line starts a line in one of the two, so a label is found at its start and a value's rest doesn't run into
 *  the line under it. `long`: as many lines as a long value takes: one unbroken run cut where each line was full (a
 *  wallet's address, a link), under its label too; or, for words, every line that ran to the edge. */
type Pairs = "even" | "odd" | "long";
function pairs(c: Ctx, breaks: Breaks, which: Pairs, joins: (b: Break) => boolean): (b: Break) => boolean {
  if (which !== "long") return (b) => (b.line % 2 === 1) === (which === "odd") && joins(b);
  const run = (n: number) => { const l = c.lines.line(n).trim(); return l.length >= 8 && l.length <= 200 && !/\s/.test(l) && /[\d._/@:=&?%+-]/.test(l); };
  // The line's last word is the beginning of a run, not the word before one ("Device" / "086efabb-428e-").
  const begins = (b: Break) => {
    const w = /\S{1,80}$/.exec(c.text.slice(Math.max(c.lines.start(b.line), b.end - 80), b.end))?.[0] ?? "";
    return /[\d._/@:=&?%+-]/.test(w.slice(0, -1)) || /[\d_/@:=&?%+-]$/.test(w);
  };
  return (b) => (run(b.line) || run(b.line + 1)) && begins(b) && (breaks.isFull(b.line) || c.text[b.end - 1] === ":") && joins(b);
}

/** The text with each break [joins] takes put back together by [by]. A hyphen a word or a number was broken with is left
 *  out of the tight reading. */
function joinLines(c: Ctx, breaks: Breaks, by: "" | " ", joins: (b: Break) => boolean, hyphens = by === ""): View | null {
  const { text } = c;
  const taken = breaks.list.filter(joins);
  if (taken.length === 0) return null;
  const from = new Int32Array(text.length + 1), out: Join[] = [], parts: string[] = [];
  let at = 0, n = 0;
  const copy = (end: number) => { parts.push(text.slice(at, end)); for (; at < end; at++) from[n++] = at; };
  for (const brk of taken) {
    const hyphen = hyphens && brokenByHyphen(text, brk);
    copy(brk.end - (hyphen ? 1 : 0));
    out.push({ at: n, brk, hyphen });
    if (by) { parts.push(by); from[n++] = brk.end; }
    at = brk.start;
  }
  copy(text.length);
  return { text: parts.join(""), from, joins: out, by };
}
const LETTER_OR_DIGIT = /[\p{L}\p{N}]/u;
const brokenByHyphen = (text: string, b: Break) => text[b.end - 1] === "-" && LETTER_OR_DIGIT.test(text[b.end - 2] ?? "") && LETTER_OR_DIGIT.test(text[b.start]);

/** The first of [joins] (in order) in [start, end), or null. */
function joinIn(joins: readonly Join[], start: number, end: number): Join | null {
  let lo = 0, hi = joins.length;
  while (lo < hi) { const mid = (lo + hi) >> 1; if (joins[mid].at < start) lo = mid + 1; else hi = mid; }
  return lo < joins.length && joins[lo].at < end ? joins[lo] : null;
}

const viewCtx = (c: Ctx, view: View): Ctx => ({ text: view.text, lines: new Lines(view.text), mask: protectedMask(view.text, c.context.wide), out: [], names: [], joined: [], context: c.context });

/** Takes from [found], what was read in [view], what crosses a join as far as [takes] says (0: not at all). */
function takeJoined(c: Ctx, view: View, found: readonly Found[], takes: (f: Found, inside: Join | null) => number) {
  for (const f of found) {
    if (!joinIn(view.joins, f.label ?? f.start + 1, f.end)) continue;
    const end = takes(f, joinIn(view.joins, f.start + 1, f.end));
    if (end > f.start) c.joined.push({ start: view.from[f.start], end: view.from[end - 1] + 1, kind: f.kind, priority: f.priority, sharing: true });
  }
}

/** Adds what was read across lines: a value's whole beats the halves of it that were found on its lines. */
function addJoined(c: Ctx) {
  const all = [...c.out, ...c.names, ...c.joined].filter((f) => f.kind !== "keep").sort((a, b) => a.start - b.start);
  const firstAt = (i: number) => { let lo = 0, hi = all.length; while (lo < hi) { const mid = (lo + hi) >> 1; if (all[mid].start < i) lo = mid + 1; else hi = mid; } return lo; };
  // Shorter ones first, so a whole is compared with what its parts became.
  for (const f of [...c.joined].sort((a, b) => (a.end - a.start) - (b.end - b.start))) {
    if (f.kind !== "keep") {
      for (let k = firstAt(f.start), seen = 0; k < all.length && all[k].start < f.end && seen < 64; k++, seen++) {
        const part = all[k];
        if (part.end <= f.end && part.end - part.start < f.end - f.start) f.priority = Math.max(f.priority, part.priority >= 100 ? part.priority + 1 : Math.min(97, part.priority + 1));
      }
    }
    c.out.push(f);
  }
}

/** The rest of a value alone on its line, and no column of numbers under it. */
const REST = /^[A-Z0-9][A-Z0-9 -]{1,11}$/;
function restAlone(c: Ctx, n: number, rest: string): boolean {
  const lone = (k: number) => k < c.lines.count && REST.test(c.lines.line(k).trim()) && /\d/.test(c.lines.line(k));
  return c.lines.line(n).trim() === rest.trim() && lone(n) && !YEAR.test(rest.trim()) && !lone(n + 1);
}

function gluedLines(c: Ctx, breaks: Breaks) {
  const { text } = c;
  const view = joinLines(c, breaks, "", (b) => {
    const last = text[b.end - 1], next = text[b.start];
    return LETTER_OR_DIGIT.test(next) ? /[-/_]/.test(last) && LETTER_OR_DIGIT.test(text[b.end - 2] ?? "") : /[-/]/.test(next) && /\d/.test(last) && /\d/.test(text[b.start + 1] ?? "");
  }, false);
  if (!view) return;
  const v = viewCtx(c, view), groups = groupsOf(v);
  for (const m of matches(UUID, v.text)) push(v, m.index, m.index + m[0].length, "id", 100);
  emails(v); ibans(v); cards(v, groups); phones(v, groups); nationalIds(v); wallets(v); secrets(v); refs(v); ids(v, c.context.codes === true); dobs(v); banks(v); plates(v); ips(v); numbers(v, groups);
  if (c.context.codes) codes(v);
  takeJoined(c, view, v.out, (f, inside) => !inside ? 0 : f.kind === "email" ? emailEnd(v, f, inside, view) : f.end);
}

/** Where each value of its own that the first reading found ends, and how many letters and digits it has: one that is
 *  whole there needs a better reason to go on. */
const wholes = (c: Ctx) => new Map(c.out.filter((f) => f.priority >= 75).map((f) => [f.end, c.text.slice(f.start, Math.min(f.end, f.start + 40)).replace(/[^\p{L}\p{N}]/gu, "").length]));

function spacedLines(c: Ctx, breaks: Breaks) {
  const { text } = c;
  const view = joinLines(c, breaks, " ", (b) => /[\p{L}\p{N}:.#,)]/u.test(text[b.end - 1]) && /[\p{L}\p{N}(+]/u.test(text[b.start]));
  if (!view) return;
  const v = viewCtx(c, view), groups = groupsOf(v), ends = wholes(c);
  nationalIds(v); ibans(v); phones(v, groups); secrets(v); refs(v); ids(v, c.context.codes === true); dobs(v); banks(v); plates(v); numbers(v, groups);
  if (c.context.codes) codes(v);
  takeJoined(c, view, v.out, codeEnd(c, breaks, view, v, ends));
}

function tightView(c: Ctx, breaks: Breaks, which: Pairs): View | null {
  const { text } = c;
  return joinLines(c, breaks, "", pairs(c, breaks, which, (b) => {
    const next = text[b.start];
    // An item of a list starts with a mark and a space.
    return LETTER_OR_DIGIT.test(next) || (/[-.@_/=&?%+:#!]/.test(next) && !/\s/.test(text[b.start + 1] ?? " "));
  }));
}

function tightLines(c: Ctx, breaks: Breaks, view: View) {
  const v = viewCtx(c, view), ends = wholes(c);
  for (const m of matches(UUID, v.text)) push(v, m.index, m.index + m[0].length, "id", 100);
  nationalIds(v); ibans(v); wallets(v); secrets(v); refs(v); ids(v, c.context.codes === true); dobs(v); banks(v); plates(v);
  takeJoined(c, view, v.out, codeEnd(c, breaks, view, v, ends));
}

/** Whether the groups of [value] come out even only with what follows [head]: "535 9" / "02", "7517-988" / "1-9827". */
function evenGroups(value: string, head: string): boolean {
  if (value.length > 40) return false;
  const groups = value.split(/[ -]/), size = groups[0].length;
  return groups.length >= 2 && size >= 3 && groups.every((g) => g.length === size && !YEAR.test(g)) && head.split(/[ -]/).pop()!.length % size !== 0;
}

/** "12 January", "3rd of May": the line begins with a day. */
const DAY_AND_MONTH = sticky(`\\d{1,2}(?:st|nd|rd|th|º|er)?\\.?[ \\t]{1,2}(?:(?:${ci("of|de")})[ \\t]{1,2})?(?:${MONTH})(?![\\p{L}\\p{N}])`);
const SORT_WORD = rx(`(?:${ci(L.SORT_CODE_LABELS)})`, "u");
/** Where a number or a code read across a join ends, or 0 when the join is only two things under each other. */
function codeEnd(c: Ctx, breaks: Breaks, view: View, v: Ctx, ends: ReadonlyMap<number, number>) {
  const { text } = c;
  const named = new Set(v.out.filter((f) => f.label !== undefined).map((f) => f.start));
  return (f: Found, inside: Join | null): number => {
    const value = v.text.slice(f.start, f.end), tight = view.by === "";
    if (!inside) {
      if (tight) return 0;
      const join = joinIn(view.joins, f.label!, f.end)!.at, splitLabel = join < f.start - 1;
      // The label is what is split, or the value begins the line under its label. A bank's number and a birth date have a
      // shape of their own; any other label's words also end sentences, so there the label is split or ends in a colon.
      if (f.kind === "dob" || (f.kind === "bank" && (/^\d{2}-\d{2}-\d{2}$/.test(value) || !isProtected(v, f.start, f.end)))) return f.end;
      if (isProtected(v, f.start, f.end) || YEAR.test(value)) return 0;
      if (!(splitLabel || /[:=#]/.test(v.text[join - 1]))) {
        // No colon: the label's line ran to the edge, and the value looks like nothing else (a flight, a count). But for a
        // PIN or an entry code, the label starts its line or "is" follows it: its words also end sentences.
        const is = /(?<!\p{L})(?:is|was|es|ist|est|è)$/iu.test(v.text.slice(f.label, join));
        if (!is && !breaks.ranToEdge(joinIn(view.joins, f.label!, f.end)!.brk.line)) return 0;
        if (f.kind === "secret") return /^[#*]?\d{4,8}[#*]?$|^\d+[ -]\d/.test(value) ? f.end : 0;
        const from = view.from[f.label!];
        if (/\S/.test(text.slice(c.lines.start(c.lines.of(from)), from)) && !is) return 0;
        return /^(?=.*[A-Z])(?=.*\d)[A-Z0-9/_ -]{6,}$/.test(value) && !FLIGHT_CODE.test(value.replace(/[ -]/g, "")) || (f.kind === "id" && /^(?:\d[ -]?){8,}$/.test(value)) ? f.end : 0;
      }
      return f.kind === "ref" && !/^(?=.*[A-Z])(?=.*\d)[A-Z0-9/_-]{5,}$|\d{6}/.test(value) ? 0 : f.end;
    }
    const n = inside.brk.line, second = inside.at + view.by.length;
    const edge = () => breaks.ranToEdge(n);
    const alone = () => edge() && restAlone(c, n + 1, v.text.slice(second, f.end));
    // An IBAN of a country this file knows: its length is settled, so its check digits aren't tried on every length.
    if (f.kind === "iban") return Object.hasOwn(IBAN_LENGTHS, value.slice(0, 2).toUpperCase()) ? f.end : 0;
    // A birth date's year may be what is broken: only into a year somebody alive was born in.
    if (f.kind === "dob") return tight && !/(?:19|20)\d{2}$|^(?:19|20)\d{2}/.test(value) ? 0 : f.end;
    if (f.kind === "bank" && f.label === undefined) return f.end;
    if (f.label === undefined) {
      // Known by its shape or its check digits alone: digits by themselves pass one time in ten by chance, unless there are
      // so many (`nationalIds` gives those 81) or a label stands before them.
      const known = f.kind !== "phone" && f.kind !== "number" && f.kind !== "keep";
      if (known && (f.priority >= 81 || named.has(f.start))) return f.end;
      if (f.kind === "number" && evenGroups(value, v.text.slice(f.start, inside.at))) return f.end;
      // Three groups of four or more after a word, over one line that ran to the edge, are one number; a table has the same
      // number of them in each row, and a column a row for each.
      const rows = () => {
        const [a, b] = [v.text.slice(f.start, inside.at), v.text.slice(second, f.end)].map((x) => x.trim().split(/[ -]/).length);
        return a === b && c.lines.line(n + 1).trim() === v.text.slice(second, f.end).trim();
      };
      if (f.kind === "number" && !joinIn(view.joins, inside.at + 1, f.end) && !rows() && /^\d{4,}(?:[ -]\d{4,}){2,}$/.test(value)
        && value.split(/[ -]/).every((g) => !YEAR.test(g)) && edge() && /\p{L}/u.test(text.slice(c.lines.start(n), view.from[f.start]))) return f.end;
      if (f.kind === "phone" && value[0] === "+" && edge()) return f.end;
      // A year ends a line as often as a number does, and a code that begins with its letters is a code of its own.
      if (YEAR.test(/\d*$/.exec(v.text.slice(f.start, inside.at))![0]) || (f.kind === "number" && /^\p{L}/u.test(v.text.slice(second, second + 1)))) return 0;
      if (f.kind === "plate") return edge() || inside.hyphen ? f.end : 0;
      return known && (inside.hyphen || /[A-Za-z]/.test(value)) || alone() ? f.end : 0;
    }
    // A sort code has six digits, however they break; another number may follow.
    if (f.kind === "bank" && /^(?:\d{2}[- ]?){2}\d{2}$/.test(value)) return f.end;
    if (f.kind === "bank" && SORT_WORD.test(v.text.slice(f.label, f.start)) && /^(?:\d{2}[- ]?){2}\d{2}$/.test(v.text.slice(f.start, inside.at))) return 0;
    // The value takes the groups its second line begins with until it is seven long: what follows may be a number of its own.
    const stop = Math.min(f.end, joinIn(view.joins, second + 1, f.end)?.at ?? f.end);
    const word = /^[A-Za-z0-9-]+/.exec(v.text.slice(second, stop))?.[0] ?? "";
    let end = word ? second + word.length : stop;
    while (end < stop && v.text.slice(f.start, end).replace(/[^A-Za-z0-9]/g, "").length < 7) {
      const next = /^[^A-Za-z0-9]+[A-Za-z0-9-]+/.exec(v.text.slice(end, stop));
      if (!next) break;
      end += next[0].length;
    }
    const head = v.text.slice(f.start, inside.at);
    // Fifteen digits that pass the check of a device's number are one, wherever they break.
    if (/^(?:\d[ -]?){14}\d$/.test(value) && luhn(value.replace(/\D/g, ""))) return f.end;
    // In the middle of a word, the second half is written as the first: capitals and digits go on in capitals and digits,
    // and a word ("… reference is" / "HB-457725") is no half of a code.
    if (tight && f.kind !== "secret") {
      if (/^\p{Ll}{2,}$/u.test(head) || !/\p{Ll}/u.test(head) && /\p{Ll}/u.test(word)) return 0;
      if (!/\d/.test(v.text.slice(second, end)) && !(word && (f.kind === "plate" || inside.hyphen || c.lines.line(n + 1).trim() === word))) return 0;
    }
    if (alone() || (/^[\d -]+$/.test(value) && evenGroups(value, head))) return f.end;
    if (isProtected(v, second, end) || YEAR.test(word) || at(DAY_AND_MONTH, v.text, second)) return 0;
    // Half a reference has a digit or is all capitals; a plain word at a line's end is only the sentence's last word.
    if (f.kind === "ref" && !/\d|^[A-Z]{2,}[-/]?$/.test(head) && !(tight && /^[A-Z]$/.test(head))) return 0;
    if (f.kind === "keep") return 0;
    if (f.kind === "secret") return secretEnd(c, n, head, v.text.slice(second, stop), edge()) ? stop : 0;
    if (inside.hyphen) return end;
    const whole = ends.get(inside.brk.end);
    // Whole on its first line for all its label asks, but short, and the line ran to the edge with more of it below.
    if (whole === undefined && f.kind === "ref" && /^[A-Z]{1,3}[-/]?$/.test(head) && /[:=#][ \t]*$/.test(v.text.slice(f.label, f.start)) && /^(?=.*\d)[A-Z\d]/.test(v.text.slice(second, end))) return end;
    // A last digit by itself goes on with a number only when nothing else is on its line.
    if (whole === undefined && f.kind !== "ref") return end;
    const more = /\d{2}|(?=.*\d).*[A-Z]/.test(v.text.slice(second, end)) || (f.kind === "plate" && /^[A-Z]{1,3}$/.test(word))
      || (f.kind !== "ref" && /^\d$/.test(c.lines.line(n + 1).trim()));
    // Six is the length of most booking references: "QX7RTZ" over "BA0117 to Porto" is one of those, and a flight.
    return more && (whole ?? 0) < (f.kind === "ref" ? 6 : 8) && edge() ? end : 0;
  };
}

/** Whether [rest], on line [n] + 1, goes on with the secret [head] ends the line with. A secret is never put back, so one
 *  that reads as whole goes on only when nothing else stands on the next line. */
function secretEnd(c: Ctx, n: number, head: string, rest: string, edge: boolean): boolean {
  // A PIN or an entry code has four digits at least.
  if (/^[#*]?[\d -]+$/.test(head)) return /^[-\d ]+[#*]?$/.test(rest) && (head.replace(/\D/g, "").length < 4 || /-$/.test(head) || rest[0] === "-");
  if (!/[^\p{L}]/u.test(head + rest)) return false;
  const whole = head.length >= 4 && /[^\p{L}]/u.test(head);
  if (!edge || !whole) return edge;
  // A word that begins in small letters and ends in digits, or a long one with both, is no ordinary word.
  return /[^\p{L}]/u.test(rest) && c.lines.line(n + 1).trim() === rest || /^\p{Ll}+\d|^(?=.*\d)(?=.*\p{L}{3})\S{5,}$/u.test(rest);
}

/** E-mail and web addresses, links, handles and IP addresses, broken anywhere. */
function tightMarks(c: Ctx, breaks: Breaks, view: View) {
  const v = viewCtx(c, view);
  const before = new Map(c.out.filter((f) => f.kind !== "keep" && f.kind !== "email").sort((a, b) => b.start - a.start).map((f) => [f.end, f.start]));
  emails(v); queries(v); handles(v); ips(v);
  takeJoined(c, view, v.out, (f, inside) => {
    if (f.kind === "query") return queryEnd(v, f, view);
    // A website under its label.
    if (!inside) return f.priority === 89 && joinIn(view.joins, f.label!, f.end)!.at === f.start ? f.end : 0;
    if (f.kind === "email") {
      // An address under a phone's or an account's number is whole on its line: it doesn't begin with that number's last digits.
      const own = LETTER_OR_DIGIT.test(v.text[inside.at]) && v.text.slice(inside.at, f.end).includes("@");
      return own && (before.get(inside.brk.end) ?? Infinity) <= view.from[f.start] ? 0 : emailEnd(v, f, inside, view);
    }
    const head = v.text.slice(f.start, inside.at), rest = v.text.slice(inside.at, f.end);
    // Numbers under each other ("1." / "2.") are no address: one break only, and never four single digits.
    if (f.kind === "ip") return !joinIn(view.joins, inside.at + 1, f.end) && (/:/.test(head + rest) || /\d{2}/.test(head + rest)) ? f.end : 0;
    const stop = joinIn(view.joins, inside.at + 1, f.end)?.at ?? f.end;
    const goes = inside.hyphen || /[_./-]$/.test(head) || /^[_./-]/.test(rest);
    const alone = breaks.ranToEdge(inside.brk.line) && c.lines.line(inside.brk.line + 1).trim() === rest;
    if (f.priority === 88) return goes || /_|\p{L}\d/u.test(rest.slice(0, stop - inside.at)) || (alone && /^\d{1,4}$/.test(rest)) ? stop : 0;
    return websiteEnd(c, breaks, v, f, view);
  });
}

/** Where the website [f] ends: each line goes on with it while it has no ending yet, or with more of its path. */
function websiteEnd(c: Ctx, breaks: Breaks, v: Ctx, f: Found, view: View): number {
  let end = 0;
  for (let j = joinIn(view.joins, f.start + 1, f.end); j; j = joinIn(view.joins, j.at + 1, f.end)) {
    const stop = joinIn(view.joins, j.at + 1, f.end)?.at ?? f.end;
    const head = v.text.slice(f.start, j.at), rest = v.text.slice(j.at, stop), edge = breaks.ranToEdge(j.brk.line);
    const alone = edge && c.lines.line(j.brk.line + 1).trim() === rest;
    if (!j.hyphen && !/[_./-]$/.test(head) && !/^[_./-]/.test(rest) && /\.\p{L}{2,}/u.test(head) && !(edge && /[/.]/.test(rest)) && !(alone && /[^/]\/[^/]/.test(head) && /^[\p{Ll}\d-]+$/u.test(rest))) break;
    end = stop;
  }
  return end;
}

/** A label right before an e-mail address. */
const EMAIL_CUE = /(?<![\p{L}\p{N}])(?:e-?mail|mail|mailto|correo|courriel|posta)(?:[ \t]{1,2}(?:address|adresse))?[ \t]{0,2}[:：]?[ \t]{0,3}$/iu;
/** Words that stand between such a label and an address: never the first half of one. */
const NOT_LOCAL = /^(?:address(?:es)?|adresse|me|us|him|her|them|you|at|to|is|or|and|the|your|our|my|here|now|today|contact|an|a|for|on|by|via|using|from)$/i;

/** Where the e-mail address [f], read across [inside], ends, or 0. */
function emailEnd(v: Ctx, f: Found, inside: Join, view: View): number {
  const value = v.text.slice(f.start, f.end), at = value.indexOf("@");
  // Spelled out ("name [at] host"): its own rule read it.
  if (at < 0 || /\s/.test(value)) return 0;
  const head = v.text.slice(f.start, inside.at), rest = v.text.slice(inside.at, f.end);
  const stop = joinIn(view.joins, inside.at + 1, f.end)?.at ?? f.end;
  if (inside.at - f.start <= at) {
    // The next line may hold an address of its own: this line's last word begins it when it is written as half of one.
    if (inside.hyphen || !LETTER_OR_DIGIT.test(rest[0]) || /[\p{N}._%+-]/u.test(head.slice(0, -1)) || /[_%+-]$/.test(head)) return f.end;
    const bare = head.replace(/\.$/, "");
    return !NOT_LOCAL.test(bare) && EMAIL_CUE.test(v.text.slice(Math.max(v.lines.start(v.lines.of(f.start)), f.start - 40), f.start)) ? f.end : 0;
  }
  const known = (s: string) => WEB_TLD.test(s.split(".").pop() ?? "");
  const host = head.slice(at + 1), whole = v.text.slice(f.start + at + 1, stop);
  if (rest[0] === ".") return stop;
  // The line gives a whole address, unless its ending goes on into another one ("example.co" / "m").
  if (host.includes(".") && !host.endsWith(".")) return known(whole) && (!known(host) || stop - inside.at === 1) ? stop : 0;
  if (host.endsWith(".")) return known(whole) ? stop : 0;
  return whole.includes(".") || stop < f.end ? (whole.includes(".") ? stop : f.end) : 0;
}

/** Where the query [f] of a link broken over lines ends, or 0. Each line goes on with the link only when it is written as
 *  part of one: a mark or a digit in its first word, or a mark at the end of the line before. */
function queryEnd(v: Ctx, f: Found, view: View): number {
  let end = 0;
  for (let j = joinIn(view.joins, f.label! + 1, f.end); j; j = joinIn(view.joins, j.at + 1, f.end)) {
    const stop = joinIn(view.joins, j.at + 1, f.end)?.at ?? f.end;
    const word = /^\S*/.exec(v.text.slice(j.at, stop))![0];
    if (!j.hyphen && !/[=&?/%_.~#-]$/.test(v.text.slice(f.label, j.at)) && !/[=&?/%_~#\d]/.test(word)) return end;
    end = j.at + word.length > f.start ? Math.min(f.end, j.at + word.length) : 0;
  }
  return end;
}

/** The next line is a field of its own ("Phone: …") or an item of a list: the line before it ended. */
const FIELD = /^[ \t]{0,64}(?:[-–•*|·]|\p{L}[\p{L}\p{M} .'’/-]{0,28}[:：])/u;

function wordsView(c: Ctx, breaks: Breaks, by: "" | " ", which: Pairs): View | null {
  const { text } = c;
  const joins = (b: Break) => {
    const last = text[b.end - 1], next = text[b.start];
    if (FIELD.test(text.slice(c.lines.start(b.line + 1), b.start + 40))) return false;
    if (by) return /[\p{L}\p{N},.:'’]/u.test(last) && /[\p{L}\p{N}#(]/u.test(next);
    return /[\p{L}\p{N}/]/u.test(last) && /[\p{L}\p{N}/]/u.test(next) || brokenByHyphen(text, b);
  };
  return joinLines(c, breaks, by, which === "long" ? (b) => breaks.ranToEdge(b.line) && joins(b) : pairs(c, breaks, which, joins));
}

const POSTCODE_BEFORE = rx(`${B0}(?:${ci(L.POSTCODE_LABELS)})${B1}[^\\n]{0,4}$`, "u");
const HONORIFIC_ONLY = rx(`^(?:${L.HONORIFICS})\\.?$`, "u");
/** Words that stand after a name, never the rest of one: "Mr Smith" / "and Anna". */
const NOT_THE_REST = /^(?:from|or|is|was|has|will|who|that|et|und|y|e|i|con|mit|avec|via|per|as|but|if|so|we|he|she|they|are|were|then|when)$/i;

/** Names, streets, postcodes and health words read across lines, when the line ran to the edge or a label asks for them. */
function takeWords(c: Ctx, breaks: Breaks, view: View, v: Ctx) {
  const wholeStreets = new Set(c.out.filter((f) => (f.kind === "address" && f.label === undefined) || f.priority === 98).map((f) => f.end));
  const isName = (w: string) => { const k = keyOf(w); return !L.NOT_NAMES.has(k) && !L.BUSINESS_WORDS.has(k) && !L.PLACE_WORDS.has(k) && !L.VEHICLES.has(k) && !SOFT.has(k); };
  takeJoined(c, view, [...v.names, ...v.out], (f, inside) => {
    const value = v.text.slice(f.start, f.end);
    if (f.kind === "name") {
      // A passenger's name broken at its slash needs no label.
      if (f.label === undefined) return inside && value.includes("/") && value === value.toUpperCase() && (inside.hyphen || v.text[inside.at - 1] === "/" || v.text[inside.at] === "/") ? f.end : 0;
      // The words that name a person end the line, and a whole name starts the next.
      // "Hello," is whole by itself, and what stands under it may be a heading.
      if (!inside) {
        const join = joinIn(view.joins, f.label!, f.end)!.at, before = v.text[join - 1], after = v.text.slice(f.end, f.end + 2);
        if (!view.by || wordsIn(value).length < 2 || !wordsIn(value).every(isName)) return 0;
        if (before === ":") return f.end;
        return /[\p{L}.]/u.test(before) && (!/^[ \t]?(?:\n|$)/.test(after) || HONORIFIC_ONLY.test(v.text.slice(f.label, join))) ? f.end : 0;
      }
      const head = v.text.slice(f.start, inside.at), rest = v.text.slice(inside.at, f.end).trimStart();
      if (inside.hyphen) return f.end;
      // A given name ends the line and the surname starts the next. Two names are a whole name.
      const capitals = /^\p{Lu}{2,}$/u;
      if (view.by) {
        if (!breaks.ranToEdge(inside.brk.line) || (capitals.test(head.trim()) && !wordsIn(rest).every((w) => capitals.test(w)))) return 0;
        return wordsIn(head).length <= 1 && wordsIn(rest).length <= 2 && wordsIn(rest).every(isName) && !/[.,]$/.test(head.trim()) ? f.end : 0;
      }
      if (value.includes("/")) return /\/$/.test(head) || !head.includes("/") ? f.end : 0;
      // In the middle of a word: its rest starts the line, and either ends there or goes on into another name.
      const word = /^\p{Ll}[\p{L}\p{M}'’]*/u.exec(rest)?.[0] ?? "";
      if (!word || L.NOT_NAMES.has(keyOf(word)) || L.NOT_LOWER_NAMES.has(keyOf(word)) || NOT_THE_REST.test(word)) return 0;
      return word.length < rest.length || (breaks.ranToEdge(inside.brk.line) && /^[ \t]*(?:[,.;:!?]|\r?\n|$)/.test(v.text.slice(f.end, f.end + 3))) || /(?:^|\s)\p{Lu}$/u.test(head) ? f.end : 0;
    }
    if (!inside) return 0;
    const second = inside.at + view.by.length, last = v.text[inside.at - 1], next = v.text[second];
    const before = v.text.slice(Math.max(v.lines.start(v.lines.of(f.start)), f.start - 40), f.start), edge = inside.hyphen || breaks.ranToEdge(inside.brk.line);
    if (f.kind === "address") {
      // "44 Wheelwright Av" / "enue": the street's own word goes on.
      const kindOf = !view.by && TYPE_ONLY.test((/\p{L}*$/u.exec(v.text.slice(f.start, inside.at))![0]) + (/^\p{L}*/u.exec(v.text.slice(inside.at, f.end))![0]));
      if (wholeStreets.has(inside.brk.end) && !(kindOf && /\p{Ll}/u.test(next))) {
        const number = /\d/.test(last) && /^\d{1,3}\p{L}?$/u.test(c.lines.line(inside.brk.line + 1).trim());
        return number && edge && !view.by && ADDRESS_LABEL_ANY.test(before) ? f.end : 0;
      }
      // A labelled address with no street word in it ("Address: 5" / "The Paddocks") goes on in capitalised words.
      if (f.label !== undefined) {
        const more = /^(?:\p{Lu}[\p{L}'’-]*(?:[ \t]{1,2}(?=\p{Lu}))?){1,3}/u.exec(v.text.slice(second, f.end));
        return view.by && more && /^\d{1,5}\p{L}?$/u.test(v.text.slice(f.start, inside.at)) ? second + more[0].trimEnd().length : 0;
      }
      if (ADDRESS_LABEL_ANY.test(before)) return f.end;
      // With no label: never a date's year above a street, nor two numbers under each other.
      if (/[/.,:-]$/.test(before) || /^(?:19|20)\d{2}$/.test(v.text.slice(f.start, inside.at)) || (/\d/.test(last) && /\d/.test(next))) return 0;
      return view.by ? (edge ? f.end : 0) : inside.hyphen || /\d/.test(last) || /[\p{Ll}\d]/u.test(next) ? f.end : 0;
    }
    // "Gate B12" / "3RD floor" has a postcode's shape.
    if (f.kind === "postcode") {
      if (POSTCODE_BEFORE.test(before) || ADDRESS_LABEL_ANY.test(before)) return f.end;
      return !edge || /\d(?:ST|ND|RD|TH)$/.test(value) || STRICT_KEEP_BEFORE.test(before) || /^[.,]\d/.test(v.text.slice(f.end, f.end + 2)) ? 0 : f.end;
    }
    // The next line of a list begins with a capital: "Dairy" / "Free delivery".
    if (f.kind === "health") return inside.hyphen || (!view.by || edge) && !/\p{Lu}/u.test(next) || value === value.toUpperCase() ? f.end : 0;
    return 0;
  });
}

/** The stages that read the text with its lines put back together, each timed on its own. */
function joinedStages(c: Ctx): [string, () => void][] {
  let breaks: Breaks;
  const tight = (which: Pairs): [string, () => void][] => {
    let view: View | null = null;
    return [
      [`${which} tight lines`, () => { view = tightView(c, breaks, which); if (view) tightLines(c, breaks, view); }],
      [`${which} tight marks`, () => { if (view) tightMarks(c, breaks, view); }],
    ];
  };
  const words = (by: "" | " ", which: Pairs): [string, () => void][] => {
    let view: View | null = null, v: Ctx;
    const name = `${which} ${by ? "wrapped" : "broken"}`;
    return [
      [`${name} names`, () => { view = wordsView(c, breaks, by, which); if (view) { v = viewCtx(c, view); names(v); } }],
      [`${name} addresses`, () => { if (view) { addresses(v); health(v); } }],
      [`${name} words`, () => { if (view) takeWords(c, breaks, view, v); }],
    ];
  };
  return [
    ["spaced lines", () => { breaks = new Breaks(c); spacedLines(c, breaks); }],
    ["glued lines", () => gluedLines(c, breaks)],
    ...tight("even"), ...tight("odd"), ...tight("long"),
    ...words(" ", "even"), ...words(" ", "odd"), ...words(" ", "long"), ...words("", "even"), ...words("", "odd"),
    ["joined", () => addJoined(c)],
  ];
}

// ---------------------------------------------------------------- putting it together

/** The personal values in [text], as non-overlapping spans in order. [timings], when given, gets each stage's time in
 *  milliseconds by [clock] (the ReDoS bound is tested per stage, on CPU time). */
/** A value found once (a reference, an id, a wallet, a handle, a website's host) is the same value wherever else it is
 *  printed: "Reference: K8DPQ2" … "https://hotel.example/b/K8DPQ2". At most 50 values; exact text, whole words. */
function repeats(c: Ctx) {
  const values = new Map<string, PiiKind>();
  for (const f of c.out) {
    if (values.size >= 50) break;
    if (f.kind !== "ref" && f.kind !== "id" && f.kind !== "bank" && !(f.kind === "name" && c.text[f.start] === "@")) continue;
    let v = c.text.slice(f.start, f.end);
    if (f.kind === "name") v = v.slice(1);
    // A website: its host, wherever it is printed bare.
    else if (/^(?:https?:\/\/)?(?:www\.)?[\p{L}\p{N}-]+(?:\.[\p{L}\p{N}-]+)+/iu.test(v) && /\.\p{L}{2,}/u.test(v)) v = v.replace(/^[a-z]+:\/\//i, "").replace(/^www\./i, "").split("/")[0];
    if (v.length < 5 || v.length > 80 || /\s/.test(v) || (!/\d/.test(v) && f.kind !== "name" && !v.includes("."))) continue;
    if (!values.has(v)) values.set(v, f.kind as PiiKind);
  }
  for (const [v, kind] of values) {
    let hits = 0;
    for (let i = c.text.indexOf(v); i !== -1 && hits < 200; i = c.text.indexOf(v, i + v.length)) {
      const before = c.text[i - 1] ?? " ", after = c.text[i + v.length] ?? " ";
      if (/[\p{L}\p{N}_]/u.test(before) || /[\p{L}\p{N}_]/u.test(after)) continue;
      push(c, i, i + v.length, kind, 45);
      hits++;
    }
  }
}

export function detect(original: string, context: PiiContext = {}, timings?: Record<string, number>, clock: () => number = () => performance.now()): Span[] {
  if (typeof original !== "string" || original.length === 0) return [];
  const t0 = timings ? clock() : 0;
  // Fullwidth digits, zero-width characters and the like are folded first; spans map back to the original's indices.
  const folded = context.wide ? widen(original, normalise(original)) : normalise(original);
  const text = folded ? folded.text : original;
  const c: Ctx = { text, lines: new Lines(text), mask: protectedMask(text, context.wide), out: [], names: [], joined: [], context };
  let groups: Group[] = [];
  const stages: [string, () => void][] = [
    ["ids", () => { for (const m of matches(UUID, text)) push(c, m.index, m.index + m[0].length, "id", 100); }],
    ["queries", () => queries(c)], ["emails", () => emails(c)], ["ibans", () => ibans(c)], ["groups", () => { groups = groupsOf(c); }],
    ["cards", () => { cards(c, groups); if (context.wide) wideCards(c); }], ["phones", () => phones(c, groups)], ["nationalIds", () => nationalIds(c)],
    ["wallets", () => wallets(c)], ["handles", () => handles(c)], ["access", () => secrets(c)],
    ["refs", () => refs(c)], ["documents", () => ids(c, context.codes === true)], ["dobs", () => dobs(c)], ["banks", () => banks(c)],
    ["plates", () => plates(c)], ["ips", () => ips(c)], ["health", () => health(c)], ["identity", () => identity(c)], ["names", () => names(c)],
    ["addresses", () => addresses(c)], ["numbers", () => { numbers(c, groups); if (context.codes) codes(c); }], ...(text.includes("\n") ? joinedStages(c) : []), ["repeats", () => repeats(c)],
    ["strict", () => { if (context.strict === true) strictMode(c); }],
  ];
  if (timings) timings.setup = clock() - t0;
  for (const [name, run] of stages) {
    const start = timings ? clock() : 0;
    run();
    if (timings) timings[name] = clock() - start;
  }
  for (const n of c.names) c.out.push(n);
  const tr = timings ? clock() : 0;

  // `wide`: nothing is kept as a business detail where a card, an IBAN or an e-mail address was read.
  if (context.wide) {
    const sure = new Uint8Array(text.length);
    for (const f of c.out) if (f.kind === "card" || f.kind === "iban" || f.kind === "email") sure.fill(1, f.start, f.end);
    c.out = c.out.filter((f) => f.kind !== "keep" || !sure.subarray(f.start, f.end).includes(1));
  }
  // The strongest claim wins an overlap: priority, then length, then position.
  const sorted = c.out.sort((a, b) => b.priority - a.priority || (b.end - b.start) - (a.end - a.start) || a.start - b.start);
  const claimed = new Uint8Array(text.length);
  const taken: Found[] = [];
  const claim = (f: Found, start: number, end: number) => { claimed.fill(f.sharing ? 2 : 1, start, end); taken.push(f.start === start && f.end === end ? f : { ...f, start, end }); };
  for (const f of sorted) {
    let by = 0;
    for (let i = f.start; i < f.end && by !== 1; i++) by = claimed[i] || by;
    if (by === 0) claim(f, f.start, f.end);
    else if (by === 2 && f.kind !== "keep") {
      for (let i = f.start; i < f.end; i++) {
        if (claimed[i]) continue;
        let end = i;
        while (end < f.end && !claimed[end]) end++;
        const rest = text.slice(i, end), lead = rest.length - rest.trimStart().length;
        if (LETTER_OR_DIGIT.test(rest)) claim(f, i + lead, i + rest.trimEnd().length);
        i = end;
      }
    }
  }
  const spans = taken.filter((f) => f.kind !== "keep").sort((a, b) => a.start - b.start) as (Found & { kind: PiiKind })[];
  // Neighbouring name spans ("Nguyễn" "Minh Khai" across a space) are one name.
  const merged: (Found & { kind: PiiKind })[] = [];
  for (const s of spans) {
    const last = merged[merged.length - 1];
    if (last && last.kind === "name" && s.kind === "name" && /^[ \t-]{0,2}$/.test(text.slice(last.end, s.start))) last.end = s.end;
    else merged.push({ ...s });
  }
  if (timings) timings.resolve = clock() - tr;
  if (!folded) return merged.map((s) => ({ start: s.start, end: s.end, kind: s.kind, value: text.slice(s.start, s.end) }));
  return merged.map((s) => {
    const start = folded.start[s.start], end = folded.end[s.end - 1];
    return { start, end, kind: s.kind, value: original.slice(start, end) };
  });
}
