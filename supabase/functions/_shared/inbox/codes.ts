// The codes a page prints that a thing could go by, found by their shape alone (ClearList V2 UNI). What a page calls its code
// ("we have you under", "mention … at the desk") is its own affair, so no label is looked for. Nothing says what such a code is,
// so it is weaker than a reference with a label: reconcile.ts and same.ts use one only with something else in common. Pure.

import { detect } from "../pii/detect.ts";
import { suspectLine } from "./prompts.ts";

/** Letters in upper case and digits, with hyphens and slashes inside. */
const SHAPE = /(?<![\p{L}\p{N}.,:_/@#&=+\p{Sc}-]|\p{Sc} )[A-Z0-9]+(?:[-/][A-Z0-9]+)*(?![\p{L}\p{N}_@%\p{Sc}/-]| \p{Sc}|[.,:]\p{N}|\.\p{L})/gu;
const DATE = /^(?:\d{1,4}[-/]\d{1,2}(?:[-/]\d{1,4})?|\d{1,2}[-/]\d{4}|\d{0,2}-?(?:JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)[A-Z]*-?\d{0,4})$/;
/** A number with its unit, a flight or a train, a long postcode, a range of hours. */
const OTHER = /^(?:\d+(?:AM|PM|H|KG|G|MG|LB|ML|CL|L|KM|M|CM|MM|KW|KWH|W|V|MB|GB|TB|K|P|PX)|[A-Z0-9]{2}-?\d{1,4}|\d{5}-\d{4}|\d{1,2}(?:AM|PM)?-\d{1,2}(?:AM|PM))$/;
const LEG = /^[A-Z]{2}-?\d{3,4}$/;
/** A number that says it is the person's own, the firm's or a payment's: every page from that sender prints it. */
const NOT_ITS_OWN = /(?<!\p{L})(?:customer|client|member(?:ship)?|loyalty|account|policy|payment|supplier|tax|vat|employee|staff|patient|student|case|claim|registration|registered|company|charity|licen[cs]e|iban|bic|swift|sort code|phone|tel|fax|mobile|call|text|(?:kunden?|mitglied|steuer|klant|medlem)\p{L}*|ust|cliente|soci[oa]|sóci[oa]|membre|siret|siren|tva|nif|cif|p\.? ?iva|kvk|btw|lid|klient|nip|regon|org|müşteri|üye|vergi)(?!\p{L})/iu;
/** A page with more than this many is a list or a statement: which of them is its own isn't said. */
const MOST = 4;

/** `text` with a code that a scan or a narrow line parted beside its slash or hyphen ("GL/ 4234") put together. A mark with room on
 *  both sides stands between two things. */
export const joined = (text: string): string => text.replace(/(?<=[\p{Lu}\p{N}])(?:([-/])[ \t]{1,2}|[ \t]{1,2}([-/]))(?=[\p{Lu}\p{N}])/gu, (_, a, b) => a ?? b);

/** `raw` without the words a reading copied along with a code ("sheet 4471", "4471 Harbour Office"): those at its ends that aren't in
 *  capitals, when another part has a digit or is a word in capitals. */
export function bareCode(raw: string): string {
  const parts = raw.normalize("NFKC").trim().split(/\s+/u), word = (s: string) => !/\d/.test(s) && !/^[A-Z]+$/.test(s);
  if (parts.every(word)) return parts.join(" ");
  while (word(parts[0])) parts.shift();
  while (word(parts[parts.length - 1])) parts.pop();
  return parts.join(" ");
}
/** How much a code that something calls a reference says by itself: "strong" with five or more characters and a digit; "weak" when it
 *  is short, or only capitals ("a word" to any rule), so that something else has to agree; null for anything else. */
export function strengthOf(code: string): "strong" | "weak" | null {
  const plain = code.replace(/[^\p{L}\p{N}]+/gu, "");
  if (/\d/.test(plain)) return plain.length >= 5 ? "strong" : plain.length >= 3 ? "weak" : null;
  return /^[A-Z]{5,12}$/.test(plain) ? "weak" : null;
}

/** Groups of capitals and digits with a space between ("QD4 7RX", "518 224 903"), alone on the line or after words: one code. */
const SPACED = /(?<![\p{L}\p{N}.,:/@#&+\p{Sc}-]|[A-Z0-9\p{Sc}] )(?:[A-Z0-9]{1,5} ){1,3}[A-Z0-9]{2,5}(?![\p{L}\p{N}_@%\p{Sc}/:-]| [A-Z0-9\p{Sc}]|[.,]\p{N})/gu;

/** The page's codes, letters and digits only, or none when there are too many to tell. */
export function pageCodes(text: string | null): string[] {
  const codes = codesIn(text, false);
  return codes.length <= MOST ? codes : [];
}
/** Whether the page prints anything that may be a code, however many there are and though it may as well be a flight ("KD-7719"): a page
 *  that does is about what goes by that. */
export const printsCode = (text: string | null): boolean => codesIn(text, true).length > 0;

/** What the detector knows for something else: a phone number, an account, an address. */
const notCodes = (page: string) => detect(page, { codes: true }).filter((s) => s.kind !== "ref" && s.kind !== "number" && s.kind !== "name");

/** What on the page has the shape of a short code or one of only letters: any word in capitals, any four characters with a digit that
 *  aren't a year or a number with its unit. Most are neither, so these are only ever held against codes that an earlier capture called its reference. */
export function mayBeCodes(text: string | null): string[] {
  const out = new Set<string>(), lines = (text ?? "").split(/\r\n|\r|\n|\f/u), taken = notCodes(lines.join("\n"));
  let at = 0;
  for (const line of lines) {
    const from = at;
    at += line.length + 1;
    if (suspectLine(line)) continue;
    for (const m of line.matchAll(/(?<![\p{L}\p{N}.,:/@#&=+\p{Sc}-]|\p{Sc} )(?:[A-Z]{5,12}|[A-Z0-9]{4})(?![\p{L}\p{N}@%\p{Sc}:/-]|[.,]\p{N}| \p{Sc})/gu)) {
      if ((m[0].length === 4 && (!/\d/.test(m[0]) || /^(?:19|20)\d\d$|^\d+[A-Z]+$/.test(m[0]))) || NOT_ITS_OWN.test(line.slice(0, m.index).slice(-40))) continue;
      if (taken.some((s) => s.start < from + m.index + m[0].length && from + m.index < s.end)) continue;
      if (out.size < 12) out.add(m[0]);
    }
  }
  return [...out];
}

function codesIn(text: string | null, any: boolean): string[] {
  if (!text) return [];
  const out = new Set<string>(), lines = joined(text).split(/\r\n|\r|\n|\f/u);
  const taken = notCodes(lines.join("\n"));
  let at = 0;
  lines.forEach((line, i) => {
    const from = at;
    at += line.length + 1;
    if (suspectLine(line)) return;
    for (const m of line.matchAll(SHAPE)) {
      const code = m[0].replace(/[-/]/g, ""), start = from + m.index, end = start + m[0].length;
      if (!/\d/.test(code) || code.length < 5 || code.length > 20 || (!/[A-Z]/.test(code) && code.length < 7) || DATE.test(m[0]) || (OTHER.test(m[0]) && !(any && LEG.test(m[0])))) continue;
      if (taken.some((s) => s.start < end && start < s.end)) continue;
      // Its label is before it on its line, or alone on the line above.
      const before = line.slice(0, m.index).trim() || (/\d/.test(lines[i - 1] ?? "") ? "" : lines[i - 1] ?? "");
      // One group of a longer number ("1234567 8901").
      if (/\d[ \t]$/.test(line.slice(0, m.index)) || /^[ \t]\d/.test(line.slice(m.index + m[0].length))) continue;
      if (!NOT_ITS_OWN.test(before.slice(-40))) out.add(code);
    }
    for (const m of line.matchAll(SPACED)) {
      const groups = m[0].split(" "), code = groups.join(""), start = from + m.index, end = start + m[0].length;
      const before = line.slice(0, m.index).trim() || (/\d/.test(lines[i - 1] ?? "") ? "" : lines[i - 1] ?? "");
      // Groups of digits alone are a number when they are of one length; a word in capitals, an hour or a month isn't part of a code.
      if (code.length < 6 || code.length > 20 || (code.match(/\d/g) ?? []).length < 2 || (/^\d+$/.test(code) && (code.length < 7 || new Set(groups.map((g) => g.length)).size > 1))) continue;
      if (groups.some((g) => /^[A-Z]{3,}$/.test(g) || /^(?:AM|PM|\d+(?:AM|PM))$/.test(g)) || taken.some((s) => s.start < end && start < s.end) || NOT_ITS_OWN.test(before.slice(-40))) continue;
      out.add(code);
    }
  });
  return [...out];
}

/** Whether `page` has most of the words of `name`: two readings of one page call a thing by nearly the same words. */
export function mostOf(name: readonly string[], page: ReadonlySet<string>): boolean {
  const words = new Set(name), said = [...words].filter((w) => page.has(w)).length;
  return said > 0 && (said === words.size || (said > 1 && said * 3 >= words.size * 2));
}
