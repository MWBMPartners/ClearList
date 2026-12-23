// The codes a page prints that a thing could go by, found by their shape alone (ClearList V2 UNI). What a page calls its code
// ("we have you under", "mention … at the desk") is its own affair, so no label is looked for. Nothing says what such a code is,
// so it is weaker than a reference with a label: reconcile.ts and same.ts use one only with something else in common, and only where two
// pages print the same one. Pure.

import { detect } from "../pii/detect.ts";
import { saysChange } from "./happened.ts";
import { suspectLine } from "./prompts.ts";

/** A day in numbers, or with its month's name in capitals. */
const DATE = /^(?:\d{1,4}[-/.]\d{1,2}(?:[-/.]\d{1,4})?|\d{1,2}[-/.]\d{4}|\d{0,2}-?(?:JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)[A-Z]*-?\d{0,4})$/i;
/** A number that says it is the person's own, the firm's or a payment's: every page from that sender prints it. */
const NOT_ITS_OWN = /(?<!\p{L})(?:customer|client|member(?:ship)?|loyalty|account|policy|payment|supplier|tax|vat|employee|staff|patient|student|case|claim|registration|registered|company|charity|licen[cs]e|passport|insurance|iban|bic|swift|sort code|phone|tel|fax|mobile|whatsapp|sms|(?:kund|mitglied|steuer|telefon|klant|medlem|zákazn)\p{L}*|ust|cliente|soci[oa]|sóci[oa]|membre|siret|siren|tva|nif|cif|p\.? ?iva|kvk|btw|lid|klient|nip|regon|org|müşteri|üye|vergi)(?!\p{L})/iu;
/** What gives something off: a line that calls it so, or a word with one or two digits after it ("SAVE20"). */
const VOUCHER = /(?<!\p{L})(?:voucher|coupon|gift|discount|promo\p{L}*|gutschein\p{L}*|rabat\p{L}*|bon|remise|vale|cup[oó]n|cupom|descuento|desconto|buono|sconto|korting\p{L}*|tegoed\p{L}*|kupon\p{L}*|kup[oó]n|bony?|sleva|poukaz|indirim|hediye|tillgodo\p{L}*|gavekort|presentkort|offer|offre|angebot|erbjudande|oferta|offerta|aanbieding)(?!\p{L})/iu;
const SAVE20 = /^[A-Z]{4,}[ -]?\d{1,2}$/;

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

/** `code` as two readings of one print agree on it: no marks, no capitals, and the letters a camera takes for digits. */
export const fold = (code: string): string => code.normalize("NFKC").toUpperCase().replace(/[^A-Z0-9]/g, "").replace(/[OQ]/g, "0").replace(/[IL]/g, "1").replace(/S/g, "5");

/** `code`, folded, and the longer run on the same page that it begins or ends: a reading may write down the half that its line had. */
export const wholeOf = (code: string, tokens: readonly string[]): string[] => [code, ...tokens.filter((t) => t !== code && partOf(code, t))];
/** Whether one of two folded codes is the other cut short, at least five characters of it. */
export const partOf = (a: string, b: string): boolean => { const [x, y] = a.length < b.length ? [a, b] : [b, a]; return x.length >= 5 && (y.startsWith(x) || y.endsWith(x)); };

/** What is somebody's and no booking's, whatever a page calls it. A phone number only when it is written as one. */
const personal = (page: string) => detect(page, { codes: true }).filter((s) => ["card", "iban", "email", "dob", "secret"].includes(s.kind)
  || (s.kind === "phone" && /^[+(]|^0(?:\D?\d){9}/.test(s.value.trim())));
/** Whether `code` is one of those by its own look. */
export const looksPersonal = (code: string): boolean => personal(code).length > 0;

/** One group of a code printed with spaces ("QD4 7RX", "518 224 903"): not an hour's half of the day or a month. */
const GROUP = /^(?!(?:AM|PM|JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)$)(?:[A-Z]{1,8}|(?=.*\d)[A-Z0-9]{1,5})$/;

/** Whether groups with a space between are long enough, and digits enough, to be one code ("Row 14 B2" isn't). */
const grouped = (run: string) => / /.test(run) && run.length > 6 && (run.match(/\d/g) ?? []).length > (run.split(" ").every((g) => /\d/.test(g)) ? 1 : 2);

/**
 * Everything the page prints that is distinctive enough to know it by, folded: a run with a digit in it, five characters or more, in
 * any case, put together where a space, a mark or the end of a line parts it. What it is isn't asked: a code, a voucher, a number
 * nobody explains. So one in common says nothing by itself (reconcile.ts and same.ts want something else to agree). `own`: those
 * that the page says are the person's or the firm's, which every page from that sender prints, and vouchers. `whole`: those of `tokens`
 * that stand on one line, which nobody has put together. The likeliest first.
 */
export function tokensOf(text: string | null): { tokens: string[]; own: string[]; whole: string[] } {
  const tokens = new Set<string>(), own = new Set<string>(), across = new Set<string>();
  const page = joined((text ?? "").split(/\r\n|\r|\n|\f/u).filter((l) => !suspectLine(l)).join("\n")).replace(/(?<=[A-Za-z0-9][-/])[ \t]*\n[ \t]*(?=[A-Za-z0-9])/gu, "");
  const taken = personal(page), lines = page.split("\n");
  const add = (raw: string, from: number, to: number, line: string, at: number, above: string, into = tokens) => {
    const plain = raw.replace(/[^\p{L}\p{N}]/gu, "");
    if (!/\d/.test(plain) || plain.length < 5 || plain.length > 20 || DATE.test(raw.trim()) || /^\d+[.,]\d+$|^\d+(?:[a-z]{1,3}|ML|MG|KG|KM|MM|CM|KWH)$|^\d{1,2}(?:AM|PM)?-\d{1,2}(?:AM|PM)$|[a-z\d]\.[a-z]{2,}(?:[/.]|$)/.test(raw)) return;
    if (taken.some((s) => s.start < to && from < s.end)) return;
    // Its label is before it on its line, or alone on the line above.
    // Only what stands near it is read, so a page that is one endless line takes no longer than another.
    const before = line.slice(Math.max(0, at - 200), at).trim() || (/\d/.test(above) ? "" : above.slice(-200));
    (NOT_ITS_OWN.test(before.slice(-40)) || VOUCHER.test(before) || SAVE20.test(raw) ? own : into).add(fold(raw));
  };
  let from = 0;
  lines.forEach((line, i) => {
    let run: { raw: string; at: number; end: number } | null = null;
    const close = () => { if (run && grouped(run.raw)) add(run.raw, from + run.at, from + run.end, line, run.at, lines[i - 1] ?? ""); };
    for (const m of line.matchAll(/(?<![\p{L}\p{N}@]|\d:)[A-Za-z0-9]+(?:[-/._][A-Za-z0-9]+)*(?![\p{L}\p{N}@]|:\d)/gu)) {
      const price = /\p{Sc} ?$/u.test(line.slice(0, m.index)) || /^(?:[.,]\d{2}(?!\d))? ?(?:\p{Sc}|%)/u.test(line.slice(m.index + m[0].length)), end = m.index + m[0].length;
      if (price || !GROUP.test(m[0])) { close(); run = null; if (!price) add(m[0], from + m.index, from + end, line, m.index, lines[i - 1] ?? ""); }
      else {
        if (run && /^ {1,2}$/.test(line.slice(run.end, m.index))) { run.raw += ` ${m[0]}`; run.end = end; } else { close(); run = { raw: m[0], at: m.index, end }; }
        add(m[0], from + m.index, from + end, line, m.index, lines[i - 1] ?? "");
      }
    }
    close();
    if (run && (run as { end: number }).end >= line.trimEnd().length) {
      const r = run as { raw: string; at: number };
      // The other half of one that the line's end cut in two.
      const more = /^\s*((?:[A-Z0-9]{1,5}(?: (?=[A-Z0-9]))?){1,4})(?![\p{L}\p{N}:/-]|[.,]\d)/u.exec(lines[i + 1] ?? "")?.[1]?.trim();
      if (more && grouped(`${r.raw} ${more}`) && more.split(" ").every((g) => GROUP.test(g))) add(`${r.raw} ${more}`, from + r.at, from + line.length + 1 + more.length, line, r.at, lines[i - 1] ?? "", across);
    }
    from += line.length + 1;
  });
  const whole = [...tokens].filter((t) => !own.has(t));
  for (const x of across) tokens.add(x);
  return { whole, tokens: [...tokens].filter((t) => !own.has(t)).slice(0, 16), own: [...own] };
}

/** What `tokensOf` found on a page, with what its reading says is a voucher or the person's own (by the label it put it under) among `own`. */
export function withRead(found: ReturnType<typeof tokensOf>, u: { subjects: { facts: { fields?: { kind: string; label: string; text?: string }[] } }[] } | null | undefined): ReturnType<typeof tokensOf> {
  const said = tokensOf((u?.subjects ?? []).flatMap((s) => s.facts.fields ?? []).flatMap((f) => f.kind === "text" && f.text ? [`${f.label}: ${f.text}`] : []).join("\n")).own.filter((c) => !found.own.includes(c));
  return said.length === 0 ? found : { tokens: found.tokens.filter((c) => !said.includes(c)), whole: found.whole.filter((c) => !said.includes(c)), own: [...found.own, ...said] };
}

/** What on the page has the shape of a short code or one of only letters: any word in capitals, any four characters with a digit that
 *  aren't a year or a number with its unit. Most are neither, so these are only ever held against codes that an earlier capture called its reference. */
export function mayBeCodes(text: string | null): string[] {
  const out = new Set<string>(), lines = (text ?? "").split(/\r\n|\r|\n|\f/u), taken = personal(lines.join("\n"));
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

/** Of what `mayBeCodes` found on the page, what is more likely a code than a word: it has a digit, or hardly a letter that makes it sayable,
 *  or stands in capitals after words that don't ("Your number is …"), and isn't what the page says happened ("Status: CANCELLED"). */
export const unsayable = (text: string | null, codes: string[]): string[] => codes.filter((c) => /\d/.test(c) || (c.match(/[AEIOUY]/g) ?? []).length * 4 <= c.length
  || (!saysChange(c) && (text ?? "").split(/\r\n|\r|\n|\f/u).some((l) => { const at = l.search(new RegExp(`(?<![\\p{L}\\p{N}])${c}(?![\\p{L}\\p{N}])`, "u")); return at > 0 && /\p{Ll}{2}/u.test(l.slice(Math.max(0, at - 200), at)); })));

/** Whether `page` has most of the words of `name`: two readings of one page call a thing by nearly the same words. */
export function mostOf(name: readonly string[], page: ReadonlySet<string>): boolean {
  const words = new Set(name), said = [...words].filter((w) => page.has(w)).length;
  return said > 0 && (said === words.size || (said > 1 && said * 3 >= words.size * 2));
}
