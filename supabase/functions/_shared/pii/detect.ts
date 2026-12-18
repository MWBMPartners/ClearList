// The personal-data detector (decision G-D1; docs/gdpr/PII_LAYER.md). `detect` returns the personal values in a text as
// character ranges, so the same spans can blank text (trip-ai), become placeholders (tokenise.ts) or, later, redact
// image regions on a device. Indices are UTF-16 code units of the input, as JavaScript, Kotlin and Swift's `utf16`
// view count them.
//
// Every detector is general: labels, shapes, checksums and a bounded Article 9 lexicon, in English, Spanish, German,
// French and Italian. None knows any person. Business details a feature needs are kept: a hotel's own phone, a
// restaurant's street, a city or country, dates, times, amounts, flight and train numbers, seats and currencies.
// Every pattern is bounded (no unbounded repetition), so a megabyte of hostile text stays linear. Pure TypeScript: no
// Deno or Node API, no network, no logs.

import * as L from "./lexicon.ts";

export type PiiKind =
  | "email" | "phone" | "card" | "iban" | "bank" | "id" | "dob" | "ip" | "plate" | "ref" | "name" | "address" | "postcode"
  | "query" | "health" | "number";
export type Span = { start: number; end: number; kind: PiiKind; value: string };
/** `knownNames`: names (or e-mail addresses) the caller knows belong to people here: the account's own display name
 *  and e-mail, trip and list members. Each is found however it is spaced, cased or accented. */
export type PiiContext = { knownNames?: readonly string[] };

type Found = { start: number; end: number; kind: PiiKind | "keep"; priority: number };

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
/** One to five name words, with lowercase particles between them ("José Ángel Martínez Ruiz", "Ludwig van Beethoven"). */
const NAMESEQ = `${NW}(?:[ \\t]{1,2}(?:(?:${L.PARTICLES})[ \\t]{1,2}){0,2}${NW}){0,4}`;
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
const fold = (s: string) => ascii(s) ? s.toLowerCase() : s.normalize("NFKD").replace(/\p{M}/gu, "").toLowerCase();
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

function protectedMask(text: string): Uint8Array {
  const mask = new Uint8Array(text.length);
  for (const re of PROTECTED) for (const m of matches(re, text)) mask.fill(1, m.index, m.index + m[0].length);
  return mask;
}

// ---------------------------------------------------------------- checksums

/** [r], the remainder so far, with one more IBAN character: a letter counts as two digits (A = 10). */
function mod97Append(r: number, ch: string): number {
  const v = ch >= "A" && ch <= "Z" ? ch.charCodeAt(0) - 55 : ch.charCodeAt(0) - 48;
  return v > 9 ? (r * 100 + v) % 97 : (r * 10 + v) % 97;
}
const IBAN_LENGTHS: Record<string, number> = {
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

type Ctx = { text: string; lines: Lines; mask: Uint8Array; out: Found[]; names: Found[]; context: PiiContext };
const push = (c: Ctx, start: number, end: number, kind: Found["kind"], priority: number) => {
  if (end > start) c.out.push({ start, end, kind, priority });
};
const isProtected = (c: Ctx, start: number, end: number) => { for (let i = start; i < end; i++) if (c.mask[i]) return true; return false; };

// Ids: a UUID, hyphenated or not. First, so no digit rule takes part of one.
const UUID = /(?<![0-9a-f])[0-9a-f]{8}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{12}(?![0-9a-f])/giu;

// A link's query and fragment: scheme, host and path stay.
const URL_QUERY = /(?<![\p{L}\p{N}@./])(?:https?:\/\/|www\.)[^\s?#<>"'`]{1,2000}([?#][^\s<>"'`]{0,4000})/dgiu;

const EMAIL = /(?<![\p{L}\p{N}._%+-])[\p{L}\p{N}._%+-]{1,64}@(?:[\p{L}\p{N}-]{1,63}\.){1,8}\p{L}{2,24}(?![\p{L}\p{N}-])/gu;
// "name [at] host [dot] org", "name(at)host(dot)org", "name at host dot org".
const EMAIL_OBFUSCATED = rx(`(?<![\\p{L}\\p{N}._%+-])[\\p{L}\\p{N}._%+-]{1,64}[ \\t]{0,2}(?:[\\[({<][ \\t]{0,2}(?:${ci("at")}|@)[ \\t]{0,2}[\\])}>]|[ \\t]${ci("at")}[ \\t])[ \\t]{0,2}[\\p{L}\\p{N}-]{1,63}(?:[ \\t]{0,2}(?:[\\[({<][ \\t]{0,2}(?:${ci("dot")}|\\.)[ \\t]{0,2}[\\])}>]|[ \\t]${ci("dot")}[ \\t]|\\.)[ \\t]{0,2}[\\p{L}\\p{N}-]{1,63}){1,6}`);
const TLD = /^(?:com|org|net|edu|gov|io|co|uk|ie|es|de|fr|it|nl|eu|info|biz|me|us|ca|au|example|test)$/i;

function emails(c: Ctx) {
  for (const m of matches(EMAIL, c.text)) push(c, m.index, m.index + m[0].length, "email", 90);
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
    if (q.length > 1) push(c, qs, qs + q.length, "query", 95);
  }
}

const IBAN = /(?<![A-Za-z0-9])[A-Za-z]{2}\d{2}(?:[ ]?[A-Za-z0-9]){11,30}/g;
function ibans(c: Ctx) {
  for (const m of matches(IBAN, c.text)) {
    const raw = m[0];
    const alnum = raw.replace(/ /g, "").toUpperCase();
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
      for (; end < raw.length && seen < n; end++) if (raw[end] !== " ") seen++;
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

const CARD_SEP = /^(?:[ \t]{1,3}|[ \t]{0,2}\r?\n[ \t]{0,2}|[ \t]?[-.][ \t]?)$/;
const DOUBLED = [0, 2, 4, 6, 8, 1, 3, 5, 7, 9];
function cards(c: Ctx, groups: Group[]) {
  for (const run of runs(c, groups, (s) => s.length <= 6 && CARD_SEP.test(s))) {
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

const PHONE_SEP = /^(?:[ \t]{1,2}|[ \t]?[-.–][ \t]?|[ \t]?\([ \t]?|[ \t]?\)[ \t]?(?:[-.][ \t]?)?)$/;
const PHONE_WRAP = /^[ \t]{0,2}\r?\n[ \t]{0,2}$/;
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
  for (const run of runs(c, groups, (s) => s.length <= 6 && (PHONE_SEP.test(s) || PHONE_WRAP.test(s)))) {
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
        push(c, start, run[best].end, label === "business" ? "keep" : "phone", label === "business" ? 99 : 65);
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
}

// Labelled values: the label is case-insensitive, the value keeps its case rules (sticky, at the label's end).
const SEP = `\\.?[ \\t]{0,3}(?:\\([^()\\n]{1,24}\\)[ \\t]{0,3})?(?:(?:${ci("no|nr|n[º°o]|num|number|code|id")})\\.?[ \\t]{1,2})?(?<colon>[:：#=–—-]{1,2})?[ \\t]{0,3}(?:(?:${ci("is|was|es|ist|est|è")})[ \\t]{1,2})?`;
const labelRe = (labels: string) => rx(`${B0}(?:${ci(labels)})${B1}${SEP}`, "dgu");

const REF_LABEL = labelRe(L.REF_LABELS);
const REF_VALUE = sticky(`(?:[A-Z]{2,3}[ ](?=\\d))?[A-Za-z0-9][A-Za-z0-9/_-]{1,29}(?:[ ]\\d{2,6}){0,3}`);
const ID_LABEL = labelRe(L.ID_LABELS);
const ID_VALUE = sticky(`[A-Za-z0-9]{1,16}(?:[ -][A-Za-z0-9]{1,8}){0,4}`);
const DOB_LABEL = labelRe(L.DOB_LABELS);
const MONTH = ci(L.MONTHS);
const DOB_VALUE = sticky(`(?:\\d{1,2}[./-]\\d{1,2}[./-]\\d{2,4}|\\d{4}[./-]\\d{1,2}[./-]\\d{1,2}|\\d{1,2}(?:st|nd|rd|th|º|er)?\\.?[ \\t]{1,2}(?:${ci("of")}[ \\t]{1,2})?(?:${ci("de")}[ \\t]{1,2})?(?:${MONTH})\\.?,?[ \\t]{1,2}(?:${ci("de")}[ \\t]{1,2})?\\d{4}|(?:${MONTH})\\.?[ \\t]{1,2}\\d{1,2}(?:st|nd|rd|th)?,?[ \\t]{1,2}\\d{4})(?![\\p{L}\\p{N}])`);
const PLATE_LABEL = labelRe(L.PLATE_LABELS);
const PLATE_VALUE = sticky(`[A-Za-z0-9]{1,8}(?:[ -][A-Za-z0-9]{1,4}){0,2}(?![\\p{L}\\p{N}])`);
const SORT_LABEL = labelRe(L.SORT_CODE_LABELS);
const SORT_VALUE = sticky(`\\d{2}[- ]?\\d{2}[- ]?\\d{2}(?:\\d{3})?(?!\\d)`);
const ACCOUNT_LABEL = labelRe(L.ACCOUNT_LABELS);
const ACCOUNT_VALUE = sticky(`\\d(?:[ -]?\\d){5,11}(?![\\d])`);

function labelled(c: Ctx, label: RegExp, value: RegExp, kind: PiiKind, accept: (v: string, colon: boolean) => number) {
  for (const m of matches(label, c.text)) {
    const end = m.index + m[0].length;
    const colon = m.groups?.colon !== undefined;
    if (colon || /[ \t]$/.test(m[0])) {
      const v = at(value, c.text, end);
      const n = v ? accept(v[0], colon) : 0;
      if (n > 0) { push(c, end, end + n, kind, 80); continue; }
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
    const n = v ? accept(v[0], colon) : 0;
    if (n === 0 || n !== next.trim().length) continue;
    // A word before a number on that line is another field ("Points 14"), unless it is a short capital prefix ("PA 123456").
    const head = v![0].slice(0, n).split(" ")[0];
    if (head.length < n && !/\d/.test(head) && !/^[A-Z]{1,3}$/.test(head)) continue;
    push(c, start, start + n, kind, 80);
  }
}

function refs(c: Ctx) {
  labelled(c, REF_LABEL, REF_VALUE, "ref", (v, colon) => {
    const s = v.replace(/[-/_]+$/, "");
    const digit = /\d/.test(s);
    if (!digit && !(colon && /^[A-Z]{5,10}$/.test(s))) return 0;
    if (/[a-z]/.test(s) && (s.match(/\d/g) ?? []).length < 2) return 0;
    return s.length >= 3 ? s.length : 0;
  });
  // Protected values (a date, a time, an amount) never become a reference.
  c.out = c.out.filter((f) => f.kind !== "ref" || !isProtected(c, f.start, f.end));
}

function ids(c: Ctx) {
  labelled(c, ID_LABEL, ID_VALUE, "id", (v) => {
    const chunks = v.split(/(?<=[ -])/);
    // The value starts with a digit-bearing chunk, or a short capital prefix before one ("PA 123456"); never a word.
    const head = chunks[0].replace(/[ -]$/, "");
    if (!/\d/.test(head) && !(/^[A-Z]{1,3}$/.test(head) && /\d/.test(chunks[1] ?? ""))) return 0;
    let n = 0;
    for (const chunk of chunks) {
      const bare = chunk.replace(/[ -]$/, "");
      if (n > 0 && !/\d/.test(bare) && bare.length > 2) break;
      n += chunk.length;
    }
    const s = v.slice(0, n).replace(/[ -]+$/, "");
    const alnum = s.replace(/[^A-Za-z0-9]/g, "");
    return alnum.length >= 5 && alnum.length <= 20 && /\d/.test(alnum) ? s.length : 0;
  });
}

function dobs(c: Ctx) { labelled(c, DOB_LABEL, DOB_VALUE, "dob", (v) => v.length); }

function plates(c: Ctx) {
  labelled(c, PLATE_LABEL, PLATE_VALUE, "plate", (v) => {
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
const DRUG = rx(`${B0}(?<drug>\\p{L}{2,25}(?:${ci(L.DRUG_SUFFIXES)}))[ \\t]{0,2}\\d{1,4}(?:[.,]\\d{1,3})?[ \\t]?(?:mg|mcg|µg|μg|ml|iu|${ci("units?")})(?![\\p{L}\\p{N}])`);

function health(c: Ctx) {
  for (const m of matches(HEALTH_PHRASES, c.text)) push(c, m.index, m.index + m[0].length, "health", 60);
  for (const m of matches(RX, c.text)) push(c, m.index, m.index + m[0].length, "health", 60);
  for (const m of matches(DRUG, c.text)) if (!L.OTC.has(fold(m.groups!.drug))) push(c, m.index, m.index + m[0].length, "health", 60);
}

// ---------------------------------------------------------------- names

const NAME_LABEL = rx(`${B0}(?:${ci(L.NAME_LABELS)})${B1}[ \\t]{0,3}(?:\\([^()\\n]{1,24}\\)[ \\t]{0,3})?(?<colon>[:：–—-])?[ \\t]{0,3}`);
const NAME_PHRASE = rx(`${B0}(?:${ci(L.NAME_PHRASES)})${B1}[ \\t]{1,2}`);
const GREETING = rx(`(?<![^\\n])[ \\t]{0,3}(?:${ci(L.GREETINGS)})${B1},?[ \\t]{1,2}`);
const HONOR = rx(`${B0}${HONORIFIC}`);
// "Thanks for riding, Priya": a thank-you addressed to someone.
const THANKS = rx(`${B0}(?:${ci("thanks|thank you|cheers|gracias|danke|merci|grazie")})(?:[ \\t]{1,2}${ci("for")}[ \\t]{1,2}[\\p{L}' ]{1,25}?)?,[ \\t]{1,2}`);
const WITH = rx(`${B0}(?:${ci("with|w\\/|con|mit|avec|insieme a")})[ \\t]{1,2}`);
const HEADER = rx(`(?<![^\\n])(?:${ci("from|to|cc|reply-to|sender")})[ \\t]{0,2}:[ \\t]{0,3}`);
const CLOSING = rx(`(?<![^\\n])[ \\t]{0,3}(?:${ci(L.CLOSINGS)})[ \\t]{0,2}[,.!]?[ \\t]{0,3}$`, "gmu");
const AIRLINE_ANY = rx(`(?<![\\p{L}\\p{N}/])${AIRLINE}(?![\\p{L}\\p{N}/])`);
// A boarding pass's bar code text (IATA BCBP): "M1" then the passenger's SURNAME/GIVEN in a 20-character field.
const BCBP = /(?<![A-Z0-9])M[1-4]([A-Z][A-Z'\/ -]{19})[E ]([A-Z0-9]{5,7}) {0,2}(?=[A-Z]{6})/g;
const VALUE = sticky(`(?:${HONORIFIC})?(?:${AIRLINE}|${NAMESEQ})`);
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

/** The name words of [value], cut at the first word that is not a name ("Relations Manager", "Airways"). */
function nameLength(value: string): number {
  const words = value.split(/(?<=[ \t])/);
  let n = 0;
  for (const w of words) {
    const bare = w.trim().replace(/[.'’]+$/, "");
    const key = fold(bare).replace(/'s$/, "");
    // An initial ("A.") is a name word, whatever word it spells.
    if ((bare.length > 1 && L.NOT_NAMES.has(key)) || /^\d/.test(bare)) break;
    n += w.length;
  }
  return value.slice(0, n).trimEnd().length;
}
const wordsIn = (s: string) => s.trim().split(/[ \t]+/).filter((w) => /\p{L}{2}/u.test(w));

/** A name at [index] (after an optional honorific), or null: [min] words at least, cut at a non-name word. */
function nameAt(c: Ctx, index: number, min = 1): [number, number] | null {
  const m = at(VALUE, c.text, index);
  if (!m) return null;
  let start = index;
  const hon = HON_START.exec(m[0]);
  if (hon) start += hon[0].length;
  const body = c.text.slice(start, index + m[0].length);
  let n = body.includes("/") ? body.length : nameLength(body);
  // A full stop after a whole word ends the sentence, not an initial: "Your driver was Kwame."
  if (n > 2 && body[n - 1] === "." && /\p{L}{2}\.$/u.test(body.slice(0, n))) n -= 1;
  if (n <= 0) return null;
  const value = body.slice(0, n);
  if (wordsIn(value).length < min && !value.includes("/")) return null;
  if (!/\p{L}{2}/u.test(value)) return null;
  // Three capital letters alone is a code (an airport, a currency), not a name.
  if (/^\p{Lu}{2,3}$/u.test(value)) return null;
  return [start, start + n];
}

function addName(c: Ctx, start: number, end: number) {
  c.names.push({ start, end, kind: "name", priority: 55 });
}

function names(c: Ctx) {
  const text = c.text;
  // Labelled fields: "Guest: …", "Passenger: …"; with no colon only when the label starts the line and the name ends it.
  for (const m of matches(NAME_LABEL, text)) {
    const end = m.index + m[0].length;
    const colon = m.groups?.colon !== undefined;
    const ln = c.lines.of(m.index);
    const lineStart = m.index - c.lines.start(ln) <= 3 && /^[ \t]*$/.test(text.slice(c.lines.start(ln), m.index));
    if (!colon && !lineStart) continue;
    let span = nameAt(c, end);
    // "Bill to:" with the name on the next line, alone; or a label alone on its line ("PASSENGER" above the name).
    if (!span && endsLine(text, end) && ln + 1 < c.lines.count) {
      const next = nameAt(c, c.lines.start(ln + 1));
      if (next && endsLine(text, next[1])) span = next;
    }
    if (!span) continue;
    let [s, e] = span;
    const eol = endsLine(text, e);
    if (!colon && !eol) continue;
    // An OCR line break inside the name: "Customer Siobh" / "án Ní Bhriain".
    if (eol && ln + 1 < c.lines.count) {
      const k = at(CONTINUATION, text, c.lines.start(ln + 1));
      if (k && k[0].trim()) e = c.lines.start(ln + 1) + k[0].trimEnd().length;
    }
    addName(c, s, e);
  }
  for (const m of matches(NAME_PHRASE, text)) {
    const phrase = m[0].trim().toLowerCase();
    const span = nameAt(c, m.index + m[0].length, /for$/.test(phrase) ? 2 : 1);
    if (span) addName(c, span[0], span[1]);
  }
  for (const m of matches(THANKS, text)) {
    const span = nameAt(c, m.index + m[0].length);
    if (span && /^[ \t]*(?:[,!.;]|\r?\n|$)/.test(text.slice(span[1], span[1] + 3))) addName(c, span[0], span[1]);
  }
  for (const m of matches(GREETING, text)) {
    const span = nameAt(c, m.index + m[0].length);
    if (span && /^[ \t]*(?:[,!:;]|\r?\n|$)/.test(text.slice(span[1], span[1] + 3))) addName(c, span[0], span[1]);
  }
  let honoured = -1;
  for (const m of matches(HONOR, text)) {
    // "Dr Ann Lee, Dr Ann Lee": an honorific inside the last name found starts nothing new.
    if (m.index < honoured) continue;
    const s = at(SEQ, text, m.index + m[0].length);
    if (!s) continue;
    const n = nameLength(s[0]);
    if (n > 0 && /\p{L}{2}/u.test(s[0].slice(0, n))) { addName(c, m.index + m[0].length, m.index + m[0].length + n); honoured = m.index + m[0].length + n; }
  }
  for (const m of matches(WITH, text)) {
    const ln = c.lines.of(m.index);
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
    if (n > 0 && /^[ \t]{0,2}</.test(text.slice(m.index + m[0].length + n, m.index + m[0].length + n + 3))) {
      addName(c, m.index + m[0].length, m.index + m[0].length + n);
    }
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
  knownNames(c);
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

function knownNames(c: Ctx) {
  const parts = new Set<string>(), fulls: string[][] = [], tokens = new Set<string>();
  // A name found once (a label, a greeting) is found everywhere else in the text: "Dear Lena Voss" … "(Lena Voss)".
  const seen = new Set<string>();
  for (const n of c.names) {
    if (seen.size >= 50) break;
    const v = c.text.slice(n.start, n.end).replace(TITLED, "");
    if (v.length <= 80) seen.add(v);
  }
  const fromEmail = (email: string) => {
    const local = email.split("@")[0].split("+")[0].toLowerCase();
    if (L.ROLE_MAILBOXES.has(local)) return;
    const whole = local.replace(/[^\p{L}]/gu, "");
    if (whole.length >= 5) tokens.add(whole);
    for (const t of local.split(/[._-]+/)) if (/^\p{L}{4,}$/u.test(t) && !L.ROLE_MAILBOXES.has(t)) tokens.add(t);
  };
  for (const raw of [...(c.context.knownNames ?? []).slice(0, 20), ...seen]) {
    if (typeof raw !== "string" || raw.length > 200) continue;
    if (raw.includes("@")) { fromEmail(raw); continue; }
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
    const re = rx(`${B0}(?:${[...parts].slice(0, 100).map(loosePart).join("|")})${B1}`);
    for (const m of matches(re, c.text)) if (capitalised(m.index)) addName(c, m.index, m.index + m[0].length);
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
        addName(c, words[i].index!, words[j].index! + words[j][0].length);
      }
    }
  }
}

// ---------------------------------------------------------------- addresses and postcodes

const WORD = "\\p{Lu}[\\p{L}\\p{M}'’.-]{0,30}";
const PART = `(?:${L.PARTICLES}|${ci("de la|de los|de las|des|du|della|delle|dei|degli|das|do|dos")})`;
const TYPE = `(?:${ci(L.STREET_TYPES)})`;
const NUM = "\\d{1,5}[A-Za-z]?(?:[-–/]\\d{1,5}[A-Za-z]?)?";
// A street is found from its type word ("Lane", "Calle", "Weg") or a compound ("Hauptstraße"), then the house number
// and name words around it are checked in a bounded window: no pattern scans far from a type word.
const TYPE_WORD = rx(`${B0}${TYPE}\\.?${B1}`);
const COMPOUND = rx(`${B0}\\p{Lu}[\\p{L}-]{2,40}${B1}`);
const SUFFIX_WORDS = L.STREET_SUFFIXES.replace("stra(?:ß|ss)e", "straße|strasse").split("|");
const hasSuffix = (w: string) => { const l = w.toLowerCase(); return SUFFIX_WORDS.some((x) => l.endsWith(x)); };
const TYPE_ONLY = rx(`^${TYPE}$`, "u");
const WINDOW = 140;
// Before a type word: "14 " (a house number, read from a short slice that ends at it).
const NUM_BEFORE = rx(`(?<![\\p{L}\\p{N}])${NUM},?[ \\t]{1,2}$`, "u");
const WORD_CHAR = /[\p{L}\p{M}'’.-]/u;
/** A street-name character: ASCII by its code, anything else by its Unicode class. */
const isWordChar = (ch: string) => {
  const k = ch.charCodeAt(0);
  if (k < 128) return (k >= 65 && k <= 90) || (k >= 97 && k <= 122) || k === 39 || k === 45 || k === 46;
  return WORD_CHAR.test(ch);
};
const UPPER = /\p{Lu}/u;
const ALNUM = /[\p{L}\p{N}]/u;

/** The starts of up to three capitalised words that end right before [end], each followed by one or two spaces, nearest
 *  first: "14 Quillfeather Lane" read backwards from "Lane". A plain scan, no pattern. */
function wordsBefore(text: string, end: number, floor: number): number[] {
  const starts: number[] = [];
  let i = end;
  for (let k = 0; k < 3; k++) {
    let spaces = 0;
    while (i - 1 >= floor && (text[i - 1] === " " || text[i - 1] === "\t") && spaces < 3) { i--; spaces++; }
    if (spaces < 1 || spaces > 2) break;
    let j = i;
    while (j - 1 >= floor && i - (j - 1) <= 31 && isWordChar(text[j - 1])) j--;
    if (j === i || !UPPER.test(text[j]) || (j - 1 >= floor && ALNUM.test(text[j - 1]))) break;
    starts.push(j);
    i = j;
  }
  return starts;
}

/** The start of a house number ending right before [at] (then a space or two), or -1. */
function numberBefore(text: string, at: number, floor: number): number {
  const from = Math.max(floor, at - 16);
  const m = NUM_BEFORE.exec(text.slice(from, at));
  return m ? from + m.index : -1;
}
// After a type word: " Raspail" (names); " del Membrillo 23" (names then number); " 19" (number).
const NAMES_AFTER = sticky(`[ \\t]{1,2}(?:${PART}[ \\t]{1,2}){0,2}${WORD}(?:[ \\t]{1,2}(?:${PART}[ \\t]{1,2}){0,2}${WORD}){0,2}`);
const NAMES_NUM_AFTER = sticky(`[ \\t]{1,2}(?:${PART}[ \\t]{1,2}){0,2}${WORD}(?:[ \\t]{1,2}(?:${PART}[ \\t]{1,2}){0,2}${WORD}){0,3},?[ \\t]{1,2}${NUM}(?![\\p{L}\\p{N}])`);
const NUM_AFTER = sticky(`[ \\t]{1,2}${NUM}(?![\\p{L}\\p{N}])`);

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
    const num = numberBefore(c.text, words[k], ls);
    if (num >= 0) return [num, te];
  }
  // "45 Boulevard Raspail"
  const num = numberBefore(c.text, ts, ls);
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

const UNIT = `(?:(?:${ci(L.UNITS)})(?![\\p{L}])[ \\t]{0,2}(?:\\p{N}[\\p{L}\\p{N}-]{0,5}|\\p{Lu}(?![\\p{L}]))|\\d{1,2}[ \\t]?[ºª°](?:[ \\t]?(?:\\p{Lu}(?![\\p{L}])|${ci("izq(?:da|uierda)?|dcha|derecha|centro|ctro|esq(?:uerdo)?|dto|direito|frente")}\\.?))?|(?:\\d{1,2}|[PGB])F\\d{1,2}|#[ \\t]?\\d{1,5}\\p{Lu}?)`;
const UNIT_AFTER = sticky(`,?[ \\t]{1,2}${UNIT}`);
const UNIT_BEFORE = rx(`${UNIT},?[ \\t]{1,2}$`, "u");
const ADDRESS_LABEL = rx(`${B0}(?:${ci(L.ADDRESS_LABELS)})${B1}`);
const ADDRESS_LABEL_ANY = rx(`${B0}(?:${ci(L.ADDRESS_LABELS)})${B1}`, "u");
const BUSINESS_LABEL = rx(`${B0}${ci(L.BUSINESS_ADDRESS)}[^:\\n]{0,20}[:：]`, "u");
const BLOCK_LABEL = rx(`^[ \\t]{0,3}(?:${ci(L.ADDRESS_LABELS)}|${ci("bill(?:ed)? to|ship(?:ped)? to|sold to|account holder|customer|card ?holder|guest|name|recipient|addressee|patient|titular|cliente|gast|kunde|client|destinataire|intestatario")})${B1}`, "u");
// A business name and a comma right before the street: "Hôtel Lutetia, 45 Boulevard Raspail" (its last word is enough).
const BUSINESS_PREFIX = rx(`(?:^|[\\s(])(?:${WORD}|${PART}),[ \\t]{0,2}$`, "u");
const HEADER_LINE = rx(`^[ \\t]{0,3}(?:${ci("title|link|subject|from|to|date|sent|re|fwd")})[ \\t]{0,2}:`, "u");

const POSTCODES: [RegExp, "strong" | "weak"][] = [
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
];

type Street = { start: number; end: number; personal: boolean };

function addresses(c: Ctx) {
  const text = c.text;
  const nameSpans = c.names;
  const streets: Street[] = [];
  const headerLines = (ln: number) => {
    // A letterhead: the street sits in the first lines, under a business name with no digits and no label.
    if (ln > 6) return false;
    let real = 0;
    for (let k = 0; k < ln; k++) {
      const l = c.lines.line(k).slice(0, 200);
      if (HEADER_LINE.test(l) || !l.trim()) continue;
      // A business name: short, no digits, colon or comma, every word capitalised but a few connectors.
      if (/[\d:,]/.test(l) || l.length > 50 || l.trim().split(/\s+/).some((w) => !/^[\p{Lu}&'’.-]/u.test(w) && !/^(?:of|the|and|de|la|le|du|des|del|da|di|y|e|et|und|&)$/i.test(w))) return false;
      real++;
    }
    return real >= 1 && real <= 3;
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
    if (personalLabelBefore(s) || unit || blockOpen(ln)) personal = true;
    else if (BUSINESS_LABEL.test(prefix)) personal = false;
    else if ((namesByLine.get(ln) ?? []).some((n) => n.end <= s)) personal = true;
    else personal = !(BUSINESS_PREFIX.test(prefix) || headerLines(ln));
    streets.push({ start: s, end: e, personal });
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
      const lead = part.length - part.trimStart().length;
      push(c, ps + lead, pe - (part.length - part.trimEnd().length), "address", 50);
    }
  }

  // Postcodes: personal on a personal address line or block; kept on a business line or a letterhead; else a full
  // UK, Irish or US code is personal and a five-digit city code is kept.
  for (const [re, strength] of POSTCODES) {
    for (const m of matches(re, text)) {
      const s = m.index, e = m.index + m[0].length;
      const ln = c.lines.of(s);
      const onLine = streetsByLine.get(ln) ?? [];
      let personal: boolean;
      if (onLine.some((st) => st.personal) || personalLabelBefore(s) || blockOpen(ln)) personal = true;
      else if (onLine.length > 0 || headerLines(ln)) personal = false;
      else personal = strength === "strong" && !BUSINESS_LABEL.test(lineBefore(s));
      push(c, s, e, personal ? "postcode" : "keep", personal ? 50 : 98);
    }
  }
}

// ---------------------------------------------------------------- putting it together

/** The personal values in [text], as non-overlapping spans in order. [timings], when given, gets each stage's time in
 *  milliseconds by [clock] (the ReDoS bound is tested per stage, on CPU time). */
export function detect(text: string, context: PiiContext = {}, timings?: Record<string, number>, clock: () => number = () => performance.now()): Span[] {
  if (typeof text !== "string" || text.length === 0) return [];
  const t0 = timings ? clock() : 0;
  const c: Ctx = { text, lines: new Lines(text), mask: protectedMask(text), out: [], names: [], context };
  let groups: Group[] = [];
  const stages: [string, () => void][] = [
    ["ids", () => { for (const m of matches(UUID, text)) push(c, m.index, m.index + m[0].length, "id", 100); }],
    ["queries", () => queries(c)], ["emails", () => emails(c)], ["ibans", () => ibans(c)], ["groups", () => { groups = groupsOf(c); }],
    ["cards", () => cards(c, groups)], ["phones", () => phones(c, groups)], ["nationalIds", () => nationalIds(c)],
    ["refs", () => refs(c)], ["documents", () => ids(c)], ["dobs", () => dobs(c)], ["banks", () => banks(c)],
    ["plates", () => plates(c)], ["ips", () => ips(c)], ["health", () => health(c)], ["names", () => names(c)],
    ["addresses", () => addresses(c)], ["numbers", () => numbers(c, groups)],
  ];
  if (timings) timings.setup = clock() - t0;
  for (const [name, run] of stages) {
    const start = timings ? clock() : 0;
    run();
    if (timings) timings[name] = clock() - start;
  }
  for (const n of c.names) c.out.push(n);
  const tr = timings ? clock() : 0;

  // The strongest claim wins an overlap: priority, then length, then position.
  const sorted = c.out.sort((a, b) => b.priority - a.priority || (b.end - b.start) - (a.end - a.start) || a.start - b.start);
  const claimed = new Uint8Array(text.length);
  const taken: Found[] = [];
  for (const f of sorted) {
    let free = true;
    for (let i = f.start; i < f.end; i++) if (claimed[i]) { free = false; break; }
    if (!free) continue;
    claimed.fill(1, f.start, f.end);
    taken.push(f);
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
  return merged.map((s) => ({ start: s.start, end: s.end, kind: s.kind, value: text.slice(s.start, s.end) }));
}
