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
/** A number that says it is the person's own, the firm's or a payment's: every page from that sender prints it. */
const NOT_ITS_OWN = /(?<!\p{L})(?:customer|client|member(?:ship)?|loyalty|account|policy|payment|supplier|tax|vat|employee|staff|patient|student|case|claim|registration|registered|company|charity|licen[cs]e|iban|bic|swift|sort code|phone|tel|fax|mobile|call|text|(?:kunden?|mitglied|steuer|klant|medlem)\p{L}*|ust|cliente|soci[oa]|sóci[oa]|membre|siret|siren|tva|nif|cif|p\.? ?iva|kvk|btw|lid|klient|nip|regon|org|müşteri|üye|vergi)(?!\p{L})/iu;
/** A page with more than this many is a list or a statement: which of them is its own isn't said. */
const MOST = 4;

/** `text` with a code that a scan or a narrow line parted beside its slash or hyphen ("GL/ 4234") put together. A mark with room on
 *  both sides stands between two things. */
export const joined = (text: string): string => text.replace(/(?<=[\p{Lu}\p{N}])(?:([-/])[ \t]{1,2}|[ \t]{1,2}([-/]))(?=[\p{Lu}\p{N}])/gu, (_, a, b) => a ?? b);

/** The page's codes, letters and digits only, or none when there are too many to tell. */
export function pageCodes(text: string | null): string[] {
  if (!text) return [];
  const out = new Set<string>(), lines = joined(text).split(/\r\n|\r|\n|\f/u);
  const page = lines.join("\n"), taken = detect(page, { codes: true }).filter((s) => s.kind !== "ref" && s.kind !== "number" && s.kind !== "name");
  let at = 0;
  lines.forEach((line, i) => {
    const from = at;
    at += line.length + 1;
    if (suspectLine(line)) return;
    for (const m of line.matchAll(SHAPE)) {
      const code = m[0].replace(/[-/]/g, ""), start = from + m.index, end = start + m[0].length;
      if (!/\d/.test(code) || code.length < 5 || code.length > 20 || (!/[A-Z]/.test(code) && code.length < 7) || DATE.test(m[0]) || OTHER.test(m[0])) continue;
      if (taken.some((s) => s.start < end && start < s.end)) continue;
      // Its label is before it on its line, or alone on the line above.
      const before = line.slice(0, m.index).trim() || (/\d/.test(lines[i - 1] ?? "") ? "" : lines[i - 1] ?? "");
      // One group of a longer number ("1234567 8901").
      if (/\d[ \t]$/.test(line.slice(0, m.index)) || /^[ \t]\d/.test(line.slice(m.index + m[0].length))) continue;
      if (!NOT_ITS_OWN.test(before.slice(-40))) out.add(code);
    }
  });
  return out.size <= MOST ? [...out] : [];
}

/** Whether `page` has most of the words of `name`: two readings of one page call a thing by nearly the same words. */
export function mostOf(name: readonly string[], page: ReadonlySet<string>): boolean {
  const words = new Set(name), said = [...words].filter((w) => page.has(w)).length;
  return said > 0 && (said === words.size || (said > 1 && said * 3 >= words.size * 2));
}
