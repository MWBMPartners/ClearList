// What a quote prints, in any language the runtime knows (ClearList V2, the general reading; understand.ts): days, months,
// times and currencies, whatever the phone's own language is. Every name, numeral, order and sign comes from the runtime's
// calendar and currency data (Intl), never from a list written here, but for how each currency is cut short (currencies.ts). A form that can be read two ways is settled by the
// content (the weekday beside it, another date, the country it shows) or said to be two ways: it is never guessed. V1's
// readers keep schemas.ts `dateInQuote`, which goes by the phone's region. Pure TypeScript: no logs.

import { decimalToMinor, validCurrency } from "../money.ts";
import { digitOf } from "../pii/detect.ts";
import { NEWER, SHORT_FORMS, USED_IN, USUAL } from "./currencies.ts";
import { norm } from "./prompts.ts";
import { blocksOf, prints, wider } from "./quotes.ts";
import { amountInQuote, currencyEvidenced, escapeRe, LIMITS, monthNames, type Page, SYMBOLS, timeInQuote } from "./schemas.ts";

/** What else the content says that settles a form with two readings. */
export type Setting = {
  /** The whole content, or for a picture every quote of the reply. */
  text: string;
  /** The country the content shows (ISO 3166), or null. */
  country: string | null;
  /** The phone's. */
  locale: string;
};
/** A date as printed: null when it isn't, else `other` when the same words can also be that one. `rather`: the other is the
 *  likelier of the two, going by the content, else by the phone's region. */
export type Printed = { other?: string; rather?: true } | null;

const lazy = <T>(make: () => T) => { let made: T | undefined; return () => made ??= make(); };

/** `norm`, with nothing that prints nothing, and any script's digits as 0 to 9 with their decimal and thousands marks. */
export const plainDigits = (raw: string): string =>
  norm(raw).replace(/\p{Cf}/gu, "").replace(/٫/g, ".").replace(/٬/g, ",").replace(/(?![0-9])\p{Nd}/gu, (c) => digitOf(c.codePointAt(0)!));

// ---------------------------------------------------------------- the runtime's languages and their words

const LETTERS = Array.from("abcdefghijklmnopqrstuvwxyz");
/** Every language with a two-letter code that the runtime has dates for. */
const languages = lazy(() => Intl.DateTimeFormat.supportedLocalesOf(LETTERS.flatMap((a) => LETTERS.map((b) => a + b))));
/** Countries that say months in other words than their language does elsewhere ("Jänner"): the languages alone don't give those.
 *  One for each set of words; found by comparing every language in every country, which takes too long to do while reading. */
const elsewhere = lazy(() => Intl.DateTimeFormat.supportedLocalesOf(["ar-DZ", "ar-LB", "ar-MA", "ar-MR", "bn-IN", "de-AT", "fa-AF", "fr-CA", "kk-CN", "pa-PK", "sd-IN", "uz-AF"]));
const formatter = (locale: string, options: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat(locale, { timeZone: "UTC", calendar: "gregory", ...options });
const language = (locale: string) => locale.split(/[_-]/)[0].toLowerCase();

/** A word, what it can mean, and the languages it means that in. */
type Words = Map<string, Map<number, Set<string>>>;
/** The words `options` give for `part` on each of `days`, alone and beside a day (many languages inflect the month there). */
function wordsOf(part: "month" | "weekday", days: number[], styles: readonly ("long" | "short")[] = ["long", "short"]): Words {
  const out: Words = new Map();
  for (const locale of [...languages(), ...(part === "month" ? elsewhere() : [])]) {
    const lang = language(locale);
    for (const style of styles) {
      for (const beside of [{}, { day: "numeric" }] as const) {
        const f = formatter(locale, { [part]: style, ...beside });
        days.forEach((day, i) => {
          const word = plainDigits(f.formatToParts(day).find((p) => p.type === part)?.value ?? "").replace(/\.$/, "");
          if (!/\p{L}/u.test(word)) return;
          const means = out.get(word) ?? new Map<number, Set<string>>();
          means.set(i, (means.get(i) ?? new Set()).add(lang));
          out.set(word, means);
        });
      }
    }
  }
  return out;
}
/** Months from 1. */
const months = lazy(() => wordsOf("month", [0, ...Array.from({ length: 12 }, (_, i) => Date.UTC(2000, i, 15))]));
const WEEK = Array.from({ length: 7 }, (_, i) => Date.UTC(2023, 0, 1 + i));
const allWeekdays = lazy(() => wordsOf("weekday", WEEK));
/** Weekdays from Sunday, 0; not the shortest forms, which are other words too. */
const weekdays = lazy(() => new Map([...allWeekdays()].filter(([w]) => w.length >= (UNSPACED.test(w) ? 2 : 3))));

/** Weekdays by their full names, but for any that is a month somewhere too. */
const fullWeekdays = lazy(() => new Map([...wordsOf("weekday", WEEK, ["long"])].filter(([w]) => !months().has(w))));

/** Scripts that write no spaces between words. */
const UNSPACED = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}\p{Script=Thai}\p{Script=Lao}\p{Script=Khmer}\p{Script=Myanmar}]/u;
const LETTER = /\p{L}/u, DIGIT = /\d/;

/** The words of `table` in `q`, longest first where two overlap. A word of four letters or more may have an ending on it. */
function mentions(q: string, table: Words): Map<number, Set<string>>[] {
  const found: { from: number; to: number; means: Map<number, Set<string>> }[] = [];
  for (const [word, means] of table) {
    for (let at = q.indexOf(word); at >= 0; at = q.indexOf(word, at + 1)) {
      const before = q[at - 1] ?? " ", after = q.slice(at + word.length), first = word[0], last = word[word.length - 1];
      if (DIGIT.test(first) ? DIGIT.test(before) : !UNSPACED.test(first) && LETTER.test(before)) continue;
      if (DIGIT.test(last) && DIGIT.test(after[0] ?? "")) continue;
      const ending = UNSPACED.test(last) || !LETTER.test(last) ? 0 : /^\p{L}*/u.exec(after)![0].length;
      if (ending > (word.length >= 4 ? 3 : 0)) continue;
      found.push({ from: at, to: at + word.length, means });
    }
  }
  return found.filter((a) => !found.some((b) => b.from <= a.from && b.to >= a.to && b.to - b.from > a.to - a.from)).map((f) => f.means);
}

// ---------------------------------------------------------------- numeric dates

type Order = "dmy" | "mdy";
/** The order a locale writes a date in numbers, with the mark between them, or null when the runtime doesn't know it. */
function numericForm(locale: string): { order: string; mark: string } | null {
  if (Intl.DateTimeFormat.supportedLocalesOf(locale).length === 0) return null;
  const parts = formatter(locale, { year: "numeric", month: "numeric", day: "numeric" }).formatToParts(0);
  return {
    order: parts.map((p) => ({ year: "y", month: "m", day: "d" } as Record<string, string>)[p.type] ?? "").join(""),
    mark: plainDigits(parts.find((p) => p.type === "literal")?.value ?? "").trim(),
  };
}
/** What a country's most used language is, as a locale of that country: "CA" is "en-CA". */
const localeOf = (country: string): string | null => {
  try { return `${new Intl.Locale(`und-${country}`).maximize().language}-${country}`; } catch { return null; }
};
/** The marks that say the order by themselves: many languages write dates with one, and all of them in this order. */
const settledMarks = lazy(() => {
  const marks = new Map<string, string[]>();
  for (const lang of languages()) {
    const form = numericForm(lang);
    if (form?.order.endsWith("y")) marks.set(form.mark, [...(marks.get(form.mark) ?? []), form.order]);
  }
  return new Map([...marks].filter(([, orders]) => orders.length * 4 >= languages().length && new Set(orders).size === 1).map(([mark, orders]) => [mark, orders[0] as Order]));
});

type Numbers = { a: number; b: number; year: string | null; mark: string; yearFirst: boolean };
/** The dates in numbers in `q`: "14/3/27", "2027-03-14", "14. 3. 2027". */
function numbers(q: string): Numbers[] {
  const out: Numbers[] = [];
  for (const m of q.matchAll(/(?<![\d:])(\d{1,4})( ?)([./-])( ?)(\d{1,2})(?: ?\3 ?(\d{1,4}))?(?![\d:])/g)) {
    const [, first, before, mark, after, second, third] = m;
    // Only a full stop has spaces round it in a date.
    if ((before || after) && mark !== ".") continue;
    if (first.length === 4 && third && third.length <= 2) out.push({ a: Number(second), b: Number(third), year: first, mark, yearFirst: true });
    else if (first.length <= 2 && (!third || third.length === 2 || third.length === 4)) out.push({ a: Number(first), b: Number(second), year: third ?? null, mark, yearFirst: false });
  }
  return out;
}

const two = (n: number) => String(n).padStart(2, "0");
const isDay = (y: number, m: number, d: number) => m >= 1 && m <= 12 && d >= 1 && d <= new Date(Date.UTC(y, m, 0)).getUTCDate();

/** The order the content itself shows: by the only one its other dates can have, by the country's, or by the mark. */
function orderIn(s: Setting, mark: string): Order | null {
  const shown = new Set(numbers(plainDigits(s.text)).filter((n) => n.year && !n.yearFirst && (n.a > 12) !== (n.b > 12)).map((n): Order => n.a > 12 ? "dmy" : "mdy"));
  if (shown.size === 1) return [...shown][0];
  const locale = s.country && localeOf(s.country), order = locale ? numericForm(locale)?.order : undefined;
  if (order === "dmy" || order === "mdy") return order;
  return shown.size === 0 ? settledMarks().get(mark) ?? null : null;
}

// ---------------------------------------------------------------- what is printed

/** Calendars whose months and days are the usual ones and whose years aren't, where they are written. */
const OTHER_YEARS = [["th", "buddhist"], ["ja", "japanese"], ["zh-TW", "roc"]] as const;
/** Whether `q` (`plainDigits`) prints the year of `iso`: in full, as the last part of a date in numbers, or as another calendar counts it. */
function yearIn(iso: string, q: string): boolean {
  const y = iso.slice(0, 4), short = y.slice(2);
  if (new RegExp(`(?<!\\d)${y}(?!\\d)|\\d ?[./-] ?\\d{1,2} ?[./-] ?${short}(?!\\d)|(?<!\\d)${short}[./-]\\d{1,2}[./-]\\d{1,2}(?!\\d)|'${short}(?!\\d)`).test(q)) return true;
  const day = Date.parse(iso.length === 10 ? iso : `${iso.slice(0, 7).padEnd(7, "-01")}-01`);
  return OTHER_YEARS.some(([locale, calendar]) => {
    const parts = formatter(locale, { calendar, year: "numeric", era: "short" }).formatToParts(day);
    const get = (type: string) => plainDigits(parts.find((p) => p.type === type)?.value ?? "");
    const year = get("year"), era = get("era");
    return new RegExp(`(?<!\\d)${year}(?!\\d)`).test(q) && (year.length === 4 || (era !== "" && q.includes(era + year)));
  });
}

/** Words of three letters or more that no language has as a month, and begin one ("Sept"): what they begin. */
function cutShort(q: string): Map<number, Set<string>>[] {
  return (q.match(/\p{L}{3,}/gu) ?? []).filter((t) => !months().has(t)).map((t) => {
    const means = new Map<number, Set<string>>();
    for (const [name, of] of months()) if (name.startsWith(t) && !DIGIT.test(name)) for (const [month, langs] of of) means.set(month, new Set([...means.get(month) ?? [], ...langs]));
    return means;
  });
}

/** The month `m` by its name in `q`: `others` are what the same word means in other languages, when nothing says which. */
function namedMonth(m: number, q: string, s: Setting): { others: number[] } | null {
  const mine = [...mentions(q, months()), ...cutShort(q)].filter((means) => means.has(m));
  if (mine.length === 0) {
    // The spellings of one country.
    const local = [s.locale, s.country && localeOf(s.country)].flatMap((l) => l ? monthNames(m, l) : []);
    return mentions(q, new Map(local.map((n) => [n, new Map()]))).length ? { others: [] } : null;
  }
  const spoken = mentions(q, weekdays()).map((means) => new Set([...means.values()].flatMap((l) => [...l])));
  const likely = mine.map((means) => {
    const kept = [...means].filter(([, langs]) => spoken.every((w) => [...langs].some((l) => w.has(l))));
    const left = new Map(kept.some(([month]) => month === m) ? kept : means), langs = left.get(m)!, own = language(s.locale);
    // The word of one language in a hundred doesn't make everybody else's word unclear.
    return langs.has(own) ? [...left].filter(([month, l]) => month !== m && l.has(own)) : [...left].filter(([month, l]) => month !== m && l.size * 4 > langs.size);
  });
  return { others: likely.reduce((a, b) => b.length < a.length ? b : a).map(([month]) => month) };
}

/** Whether `q` (`plainDigits`) names a month in any language. */
export const namesMonth = (q: string): boolean => mentions(q, months()).length + cutShort(q).filter((means) => means.size > 0).length > 0;

/** Whether `quote` prints a day or a month in a way this file can read. */
export const printsDate = (quote: string): boolean => { const q = plainDigits(quote); return namesMonth(q) || numbers(q).length > 0; };

/** How `quote` prints a day (`YYYY-MM-DD`, or `--MM-DD` when it gives no year). */
export function dayIn(text: string, quote: string, s: Setting): Printed {
  const q = plainDigits(quote), bare = text.startsWith("--"), [m, d] = text.slice(-5).split("-").map(Number);
  // A leap year, so 29 February is a day.
  const y = bare ? 2000 : Number(text.slice(0, 4)), write = (year: number, month: number, day: number) => `${bare ? "-" : String(year).padStart(4, "0")}-${two(month)}-${two(day)}`;
  if (!isDay(y, m, d)) return null;
  if (bare ? /(?<!\d)(?:19|20)\d{2}(?!\d)/.test(q) : !yearIn(text, q)) return null;
  const weekday = (year: number, month: number, day: number) => new Date(Date.UTC(year, month - 1, day)).getUTCDay();
  const said = new Set(mentions(q, weekdays()).flatMap((means) => [...means.keys()]));
  /** Whether the weekday beside it is this day's and not the other's. */
  const byWeekday = (o: [number, number, number]) => !bare && said.has(weekday(y, m, d)) && !said.has(weekday(...o));
  let other: string | undefined, rather = false;
  const unsure = (o: [number, number, number]) => { if (byWeekday(o)) return true; other ??= write(...o); return false; };

  const named = namedMonth(m, q, s);
  if (named && new RegExp(`(?<![\\d:])0?${d}(?![\\d:])`).test(q)) {
    const others = named.others.filter((month) => isDay(y, month, d));
    if (others.length === 0 || unsure([y, others[0], d])) return {};
  }
  for (const n of numbers(q)) {
    if (n.yearFirst) { if (Number(n.year) === y && n.a === m && n.b === d) return {}; continue; }
    const sameYear = n.year === null || (n.year.length === 2 ? Number(n.year) === y % 100 : Number(n.year) === y);
    if (bare ? n.year !== null : !sameYear) {
      // "27/03/14", the year first and cut short: "27 March 2014" is as good a reading.
      if (!bare && n.year?.length === 2 && n.a === y % 100 && n.b === m && Number(n.year) === d) {
        if (!isDay(2000 + d, m, n.a) || unsure([2000 + d, m, n.a])) return {};
      }
      continue;
    }
    const order: Order | null = n.a === d && n.b === m ? "dmy" : n.a === m && n.b === d ? "mdy" : null;
    if (order === null) continue;
    const usual = orderIn(s, n.mark);
    if (d === m || !isDay(y, d, m) || usual === order || unsure([y, d, m])) return {};
    const likely = usual ?? numericForm(s.locale.replace(/_/g, "-"))?.order;
    rather = likely !== order && (likely === "dmy" || likely === "mdy");
  }
  return other === undefined ? null : { other, ...(rather ? { rather } : {}) };
}

/** Whether the weekday `quote` names is another than the day's (`YYYY-MM-DD`): one of the two was misread or misprinted. */
export function otherWeekday(day: string, quote: string): boolean {
  const said = mentions(plainDigits(quote), fullWeekdays());
  return said.length > 0 && !said.some((means) => means.has(new Date(`${day}T00:00:00Z`).getUTCDay()));
}

/** The weekdays `q` (`plainDigits`) names beside a day of `month`; not the word that names the month itself ("3 mar"). One
 *  character is a weekday where it stands in brackets: "6月6日(日)"; two are one right before the day, in a language that calls
 *  the month what `q` does: "Sa., 5. Juni". */
function weekdaysBeside(q: string, month: number): Set<number> {
  const plain = new Map([...weekdays()].filter(([w]) => !months().get(w)?.has(month)));
  const marked = [...q.matchAll(/\(\s*(\p{L})\s*\)/gu)].flatMap(([, c]) => UNSPACED.test(c) ? [...allWeekdays().get(c)?.keys() ?? []] : []);
  const spoken = new Set(mentions(q, months()).flatMap((means) => [...means.get(month) ?? []]));
  const before = [...q.matchAll(/(?<![\p{L}\p{N}])(\p{L}{2})[.,]{0,2} ?(?=\d)/gu)].flatMap(([, w]) =>
    [...allWeekdays().get(w) ?? []].filter(([, langs]) => [...langs].some((l) => spoken.has(l))).map(([day]) => day));
  return new Set([...mentions(q, plain).flatMap((means) => [...means.keys()]), ...marked, ...before]);
}

/** The year of `day` (`--MM-DD`) that the weekday beside it in `quote` settles: the one of its two turns nearest `today`
 *  (`YYYY-MM-DD`), before and after, that falls on it. The two never fall on the same weekday. Null when the quote names no
 *  weekday, or neither turn is on it. */
export function yearByWeekday(day: string, quote: string, today: string): number | null {
  const [m, d] = day.slice(2).split("-").map(Number), said = weekdaysBeside(plainDigits(quote), m);
  const next = Number(today.slice(0, 4)) + (day.slice(1) < today.slice(4) ? 1 : 0);
  return [next, next - 1].find((y) => isDay(y, m, d) && said.has(new Date(Date.UTC(y, m - 1, d)).getUTCDay())) ?? null;
}

/** How `quote` prints a month (`YYYY-MM`) or a year (`YYYY`). */
export function monthOrYearIn(text: string, quote: string, s: Setting): Printed {
  const q = plainDigits(quote), [year, month] = text.split("-");
  if (month === undefined) return yearIn(text, q) ? {} : null;
  const m = Number(month);
  if (m < 1 || m > 12) return null;
  const cut = new RegExp(`(?<![\\d./-])0?${m}[./-]${year.slice(2)}(?![\\d./-])`).test(q);
  if (new RegExp(`(?<!\\d)0?${m} ?[./-] ?${year}(?!\\d)|(?<!\\d)${year} ?[./-] ?${month}(?!\\d)`).test(q)) return {};
  const named = yearIn(text, q) ? namedMonth(m, q, s) : null;
  if (named) return named.others.length ? { other: `${year}-${two(named.others[0])}` } : {};
  // "05/41" can only be a month and a year; "05/27" is a day as well.
  const day = Number(year.slice(2));
  return !cut ? null : day >= 1 && day <= 31 ? { other: `--${two(m)}-${two(day)}` } : {};
}

/** Words that stand for morning and afternoon, and what follows an hour ("Uhr", "時"), in every language. */
const clock = lazy(() => {
  const periods = new Map<string, "am" | "pm">(), marks = new Set<string>();
  for (const lang of languages()) {
    for (const [hour, period] of [[7, "am"], [19, "pm"]] as const) {
      const word = plainDigits(formatter(lang, { hour: "numeric", hour12: true }).formatToParts(hour * 3_600_000).find((p) => p.type === "dayPeriod")?.value ?? "");
      if (/\p{L}/u.test(word)) periods.set(word, period);
    }
    const after = formatter(lang, { hour: "numeric", hourCycle: "h23" }).formatToParts(19 * 3_600_000).filter((p) => p.type === "literal").map((p) => plainDigits(p.value).replace(/\.$/, "")).join("");
    if (/^\p{L}+$/u.test(after)) marks.add(after);
  }
  return { periods, marks: [...marks].sort((a, b) => b.length - a.length).join("|") };
});

/** Whether `quote` prints the 24-hour time `hhmm`, by the clock of any language. */
export function clockIn(hhmm: string, quote: string): boolean {
  const q = plainDigits(quote);
  if (timeInQuote(hhmm, q)) return true;
  const { periods, marks } = clock(), [h, m] = hhmm.split(":").map(Number);
  for (const t of q.matchAll(new RegExp(`(?<!\\d)(\\d{1,2}) ?(?:(?:([:.h])|(${marks}))(?: ?(\\d{2})(?!\\d))?)?`, "gu"))) {
    const minute = t[4] === undefined ? 0 : Number(t[4]);
    if (t[4] === undefined && t[2]) continue;
    const before = q.slice(0, t.index).trimEnd(), after = q.slice(t.index + t[0].length).trimStart();
    const period = [...periods].find(([w]) => (after.startsWith(w) && !(LETTER.test(w[w.length - 1]) && !UNSPACED.test(w) && LETTER.test(after[w.length] ?? ""))) || (UNSPACED.test(w) && before.endsWith(w)))?.[1];
    // An hour alone needs its word: "19 Uhr", "午後7時".
    if (!period && t[4] === undefined && !t[3]) continue;
    const hour = Number(t[1]);
    if ((period && hour <= 12 ? hour % 12 + (period === "pm" ? 12 : 0) : hour) === h && minute === m) return true;
  }
  return false;
}

// ---------------------------------------------------------------- currencies

const signOf = (locale: string, currency: string, currencyDisplay: "symbol" | "narrowSymbol") =>
  plainDigits(new Intl.NumberFormat(locale, { style: "currency", currency, currencyDisplay }).formatToParts(1).find((p) => p.type === "currency")!.value);
const plainSign = (s: string) => plainDigits(s).trim();
/** Each sign and short form, and the currencies written with it. */
const signs = lazy(() => {
  const out = new Map<string, Set<string>>(), add = (s: string, c: string) => { if (s !== c.toLowerCase()) out.set(s, (out.get(s) ?? new Set()).add(c)); };
  for (const c of Intl.supportedValuesOf("currency")) { add(signOf("en", c, "narrowSymbol"), c); add(signOf("en-001", c, "symbol"), c); }
  for (const [c, own] of Object.entries(SYMBOLS)) for (const s of own) add(s, c);
  for (const [c, own] of Object.entries(SHORT_FORMS)) for (const s of own) add(plainSign(s), c);
  return out;
});
/** The forms that only count in capitals: those that are written in no other way. */
const capitals = lazy(() => {
  const forms = Object.values(SHORT_FORMS).flat(), loud = (s: string) => /^[A-Z.]{2,}$/.test(s), small = new Set(forms.filter((s) => !loud(s)).map(plainSign));
  return new Set(forms.filter(loud).map(plainSign).filter((s) => !small.has(s)));
});
const usual = lazy(() => new Map(Object.entries(USUAL).map(([s, c]) => [plainSign(s), c])));
/** The one currency the whole world reads a sign as ("£", "€", "US$"), or null for a sign that several countries share, and for a
 *  single letter: beside a number that is as often a unit or a page ("12 p", "R 4"), so a code, a name or a country must say so. */
const only = (sign: string): string | null => {
  const known = usual().get(sign);
  if (known) return known;
  const of = [...signs().get(sign) ?? []], world = of.filter((c) => currencyEvidenced(c, sign, "") && !of.some((o) => o !== c && currencyEvidenced(o, sign, "")));
  return of.length === 1 && !/^\p{L}$/u.test(sign) ? of[0] : world[0] ?? null;
};

/** `value` as an ISO 4217 code, else null. */
export const isoCurrency = (value: unknown): string | null =>
  validCurrency(value) ?? (typeof value === "string" ? NEWER.find((c) => c === value.trim().toUpperCase()) ?? null : null);

const EDGE = /[\p{L}\p{N}]/u;
/** What `printed` is as a sign, or null when it is none. */
function signOfText(printed: string): string | null {
  const s = plainSign(printed), known = signs().has(s) ? s : s.replace(/\.$/, "");
  return signs().has(known) && (!capitals().has(known) || printed === printed.toUpperCase()) ? known : null;
}
/** The longest sign at the end of `text` (`before` a number) or at its start, a space away at most; not a piece of a word. */
function signBeside(text: string, before: boolean): { sign: string; text: string } | null {
  const chars = Array.from(before ? text.slice(-24) : text.slice(0, 24));
  for (let n = Math.min(chars.length, 10); n > 0; n--) {
    const part = (before ? chars.slice(-n) : chars.slice(0, n)).join(""), next = (before ? chars.at(-n - 1) : chars[n]) ?? " ", own = before ? part[0] : part[part.length - 1];
    if (!(before ? /^\S+(?: \S+)* ?$/u : /^ ?\S+(?: \S+)*$/u).test(part) || (EDGE.test(own) && EDGE.test(next))) continue;
    const sign = signOfText(part.trim());
    if (sign !== null) return { sign, text: part };
  }
  return null;
}

/** The sign beside the number `value` in `quote`, and the two as printed; the sign is null when the number stands alone. Of one on
 *  each side it is the one that `code` can be written with, else the one before. */
export function amountAt(value: RegExpMatchArray, quote: string, code: string | null = null): { sign: string | null; text: string } {
  const from = value.index!, to = from + value[0].length, before = signBeside(quote.slice(0, from), true), after = signBeside(quote.slice(to), false);
  const beside = before && after && code !== null && !signFits(code, before.sign) && signFits(code, after.sign) ? after : before ?? after;
  return !beside ? { sign: null, text: value[0] } : { sign: beside.sign, text: beside === before ? quote.slice(from - before.text.length, to) : quote.slice(from, to + beside.text.length) };
}
/** The sign that `unit` is, when the content prints it away from the number, as the head of a column does; null otherwise. */
export function signIn(unit: unknown, s: Setting): string | null {
  const sign = typeof unit === "string" ? signOfText(unit.trim()) : null;
  return sign !== null && !/^\p{L}$/u.test(sign) && new RegExp(`(?<![\\p{L}\\p{N}])${escapeRe(sign)}(?!\\p{L})`, "u").test(plainDigits(s.text)) ? sign : null;
}

/** A currency's full names, for one of them and for several ("Canadian dollar", "Canadian dollars"), in every language. */
const NAMES = new Map<string, Set<string>>();
function namesOf(currency: string): Set<string> {
  let names = NAMES.get(currency);
  if (names) return names;
  names = new Set(languages().flatMap((lang) => {
    const f = new Intl.NumberFormat(lang, { style: "currency", currency, currencyDisplay: "name" });
    return [1, 2, 5].map((n) => plainDigits(f.formatToParts(n).find((p) => p.type === "currency")?.value ?? ""));
  }).filter((name) => name !== "" && name !== currency.toLowerCase()));
  NAMES.set(currency, names);
  return names;
}

/** Whether an amount printed with `sign` could be in `code`: "£" is Egypt's too, and never the euro. */
export const signFits = (code: string, sign: string | null): boolean =>
  sign === null || (signs().get(sign)?.has(code) ?? false) || [...signs()].some(([s, of]) => of.has(code) && /\p{Sc}/u.test(sign) && s.includes(sign));

/** The currency of an amount printed with `sign` that the reply calls `code` (null: it gave none, or only the sign), or null
 *  when nothing settles it. A sign that several countries share is settled by a code or name in the content, by the country the
 *  content shows, else by the phone's own. With no code from the reply, one of the sign's currencies must be left: it goes by
 *  codes and countries only, since reading every currency's name in every language takes a second. */
export function currencyIn(code: string | null, sign: string | null, s: Setting): string | null {
  // The country the content shows writes it so: a sign the world reads as one currency is there its own.
  const theirs = code === null && sign !== null && s.country !== null ? [...(signs().get(sign) ?? [])].filter((c) => usedIn(c, s.country!)) : [];
  if (theirs.length === 1) return theirs[0];
  const one = sign === null ? null : only(sign);
  if (one !== null && (code === null || code === one)) return one;
  if (code !== null) return signFits(code, sign) && (coded(code, s) || named(code, s) || settledBy(code, sign, s)) ? code : null;
  const all = sign === null ? [] : [...(signs().get(sign) ?? [])], said = all.filter((c) => coded(c, s));
  const left = said.length === 1 ? said : (said.length ? said : all).filter((c) => settledBy(c, sign, s));
  return left.length === 1 ? left[0] : null;
}

/** Where `text` prints the amount `value`, a plain decimal. */
export function amountsIn(value: string, text: string): RegExpMatchArray[] {
  const places = value.split(".")[1]?.length ?? 0;
  return [...text.matchAll(/\p{Nd}(?:[\p{Nd}.,٫٬'’ ]*\p{Nd})?/gu)].filter((t) => amountInQuote(decimalToMinor(value, places), places, plainDigits(t[0])));
}

/** What schemas.ts checks a reader's quotes and amounts by on the general reading's path. `text`: the source's lines. */
export function pageOf(text: string, evidence: string, locale: string): Page {
  const blocks = blocksOf(text), setting: Setting = { text: evidence, country: null, locale };
  return {
    prints: (t) => prints(evidence, t),
    wider: (quote) => wider(blocks, quote, LIMITS.quoteChars),
    currency: (raw, quote, amount) => {
      const code = isoCurrency(raw), beside = amountsIn(amount, quote).map((t) => amountAt(t, quote, code).sign);
      return currencyIn(code, beside.find((s) => s !== null) ?? (code ? null : signIn(raw, setting)), setting);
    },
  };
}

const coded = (code: string, s: Setting): boolean => new RegExp(`(?<!\\p{L})${code.toLowerCase()}(?!\\p{L})`, "u").test(plainDigits(s.text));

/** Its full name is in the content. */
function named(code: string, s: Setting): boolean {
  const text = plainDigits(s.text);
  return [...namesOf(code)].some((word) => text.includes(word) && new RegExp(`${UNSPACED.test(word) ? "" : "(?<!\\p{L})"}${escapeRe(word)}`, "u").test(text));
}

/** Whether `code` is the currency of `country`: most codes begin with it. */
const usedIn = (code: string, country: string): boolean => code.startsWith(country) || (USED_IN[code]?.includes(country) ?? false);

/** The country the content shows, else the phone's, writes `code` with this sign. */
function settledBy(code: string, sign: string | null, s: Setting): boolean {
  if (sign === null) return false;
  const region = s.country ?? /^[A-Za-z]{2,3}[_-](?:[A-Za-z]{4}[_-])?([A-Za-z]{2})\b/.exec(s.locale)?.[1].toUpperCase(), home = region ? localeOf(region) : null;
  return home !== null && (usedIn(code, region!) || signOf(home, code, "symbol").replace(/\.$/, "") === sign || currencyEvidenced(code, sign, home));
}
