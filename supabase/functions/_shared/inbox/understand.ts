// The general reading (ClearList V2; docs/clearlist-v2/ARCHITECTURE.md A12, android/docs/API_CONTRACT.md §19): what a capture
// of anything at all is, as up to five subjects with their details. The prompt and the schema are in prompts.ts and
// schemas.ts beside the others. This file decides what of the reply is kept, and the model has no say in that: a printed
// value needs its quote in the source and has to be in it, a date is only as exact as printed, an amount or an address
// of a page that fails is dropped and never corrected, and nothing about a person is kept. There is no code here for any
// one kind of thing, and there must never be. Pure TypeScript: no logs.

import { choiceSaid, type Fit } from "../ai/menu.ts";
import { isObject } from "../json.ts";
import { decimalToMinor, exponent } from "../money.ts";
import { cleanText } from "../notice-text.ts";
import { detect, type PiiKind } from "../pii/detect.ts";
import { PLACEHOLDER, type PiiMap, restore } from "../pii/tokenise.ts";
import { incoming } from "../../trip-ai/sanitize.ts";
import { EXTRACT_DOMAINS, type ExtractDomain, SENSITIVE_CLASSES, type SensitiveClass } from "./adapter.ts";
import { type Basis, DATE_ROLES, EXACT, type FactDate, type FactField, type FactLink, type FactPlace, type FactsSource, type ItemFacts, LOOKS, REPEAT_UNITS, type When } from "./facts.ts";
import { norm } from "./prompts.ts";
import { amountAt, amountsIn, clockIn, currencyIn, dayIn, isoCurrency, monthOrYearIn, namesMonth, otherWeekday, plainDigits, printsDate, type Setting, signFits, signIn, yearByWeekday } from "./printed.ts";
import { blocksOf, prints, wider } from "./quotes.ts";
import { amountInQuote, ianaZone, SUBJECT_ACTIONS } from "./schemas.ts";

export type Subject = { title: string | null; facts: ItemFacts; missing: string[]; contradictions: string[]; actions: (typeof SUBJECT_ACTIONS)[number][]; belongs?: string[]; choice?: Choice };
/** Which of the person's own lists a subject fits, by id (API_CONTRACT §20.6). "none" has no list. */
export type Choice = { list: string | null; also: string[]; fit: Fit };
/** What `inbox_understandings` keeps and the apps read (API_CONTRACT §19.4). No subjects: nothing was recognised. */
export type Understanding = { helper: ExtractDomain | null; subjects: Subject[]; /** The reply was cut off: the page may hold more than this. */ more?: true };

/** API_CONTRACT §19.1 and §19.4. */
export const BOUNDS = {
  subjects: 5, title: 200, type: 60, summary: 280, concepts: 12, concept: 40, fields: 24, label: 40, text: 500, unit: 20, dates: 8, places: 4, placeName: 200,
  address: 300, links: 5, url: 2048, said: 200, missing: 6, contradictions: 4, contradiction: 160, belongs: 6,
  /** Compact JSON, in bytes: under the column's 16,384 as Postgres counts it, with room for what the person adds. */
  factsBytes: 12_000,
} as const;

/** A number of a coordinate with at least `places` decimals, in any script's digits, and what may stand between the two of a pair. */
const degrees = (places: number) => String.raw`\p{Nd}{1,3}[.,٫]\p{Nd}{${places},}`;
const GAP = String.raw`(?:[^\p{L}\p{Nd}]|%2C|%20|[NSEWO](?!\p{L})|!4d){1,12}`;
const LABEL = String.raw`(?<!\p{L})m?(?:lat(?:itud\p{L}*)?|lng|lon(?:gitud\p{L}*)?)(?!\p{L})`;
/** Two months are written like a pair with four decimals each. */
const MONTHS = String.raw`(?:0?[1-9]|1[0-2])\.(?:19|20)\d{2}(?!\p{Nd})`;
/** A place's coordinates in shared text or a link: a geo: address, a labelled number, a pair (exact, or signed, or after an @),
 *  degrees with a compass letter or with minutes, a plus code, and a three-word address. */
const COORDINATES = [
  /\bgeo:[^\s"'<>]+/giu,
  /\b(?:ll|sll|daddr|saddr)\b["']?\s*(?:[:=]|%3D)\s*["']?-?\d{1,3}\.\d{2,}(?:\s*(?:,|%2C)\s*-?\d{1,3}\.\d{2,})?/giu,
  new RegExp(String.raw`${LABEL}(?:[^\p{L}\p{Nd}]|%3D){1,8}${degrees(2)}`, "giu"),
  new RegExp(String.raw`(?<![\p{Nd}.,])(?!${MONTHS}${GAP}${MONTHS})[-+−]?${degrees(4)}${GAP}${degrees(4)}`, "giu"),
  new RegExp(String.raw`(?<![\p{Nd}.,])(?:[-−]${degrees(3)}\s*[,;]\s*[-−]?|${degrees(3)}\s*[,;]\s*[-−])${degrees(3)}`, "gu"),
  /@-?\d{1,3}\.\d+,\s*-?\d{1,3}\.\d+/gu,
  /\d{1,3}[.,]\d{2,}\s?[°º]\s?(?:[NSEWO]|north|south|east|west)(?!\p{L})/giu,
  /\d{1,3}\s?[°º]\s?\d{1,2}(?:[.,]\d+)?\s?['′’](?:\s?\d{1,2}(?:[.,]\d+)?\s?(?:["″”]|''))?/gu,
  /(?<![\p{L}\p{Nd}])(?=[2-9]*[CFGHJMPQRVWX])[2-9CFGHJMPQRVWX]{4,8}\+[2-9CFGHJMPQRVWX]{2,3}(?![\p{L}\p{Nd}+])/gu,
  /\b(?:plus\.codes|what3words\.com|w3w\.co)\/[^\s"'<>]+/giu,
  /(?<![:/])\/\/\/\p{L}+\.\p{L}+\.\p{L}+/gu,
];
/** `text` with every coordinate blanked out: on this path a request never says where somebody is (A12, "Location"). */
export const withoutCoordinates = (text: string): string => COORDINATES.reduce((t, re) => t.replace(re, "…"), text);

/** Personal kinds that are never kept in a detail. An address, a postcode, a reference or a number is what a detail is for. */
const PERSONAL: ReadonlySet<PiiKind> = new Set(["name", "email", "phone", "dob", "id", "bank", "iban", "card", "health", "plate", "ip", "secret"]);
const KEPT_LABELS: ReadonlySet<string> = new Set(["ADDRESS", "POSTCODE", "REF", "NUM", "QUERY"]);
/** Whether `raw`, a part of a reply, has a placeholder of something about a person: a phone, a passport, an account. */
export const holdsPersonal = (raw: string): boolean => [...raw.matchAll(PLACEHOLDER)].some((m) => !KEPT_LABELS.has(m[1]));

export type ReadContext = {
  /** The source as evidence (prompts.ts `PreparedSource.evidence`), or null for a picture or a PDF with no text of its own. */
  haystack: string | null;
  /** Its lines as they follow each other (quotes.ts), to look on from a quote that stops where its line does. */
  blocks: readonly string[][];
  /** What settles a date or a sign that can be read two ways (printed.ts). */
  setting: Setting;
  map: PiiMap;
  knownNames?: readonly string[];
  /** The link that was shared, already checked by the contract. */
  url: string | null;
  /** The list behind each code of the menu the reading was made with, null for one it may no longer name. Absent without a menu. */
  menu?: readonly (string | null)[];
  /** When it was captured (ISO). What a day with no year is counted from, when a weekday settles the year. */
  capturedAt?: string;
};

/** A quote: what a value is held to, and what of it is kept. */
type Quote = { check: string; keep?: string };

/** One subject's reader: what the model said, as it may be kept. */
class Reader {
  private readonly ctx: ReadContext;
  constructor(ctx: ReadContext) { this.ctx = ctx; }

  /** `raw` with the values its placeholders stand for, or null when one of them is about a person. */
  private restored(raw: unknown): string | null {
    if (typeof raw !== "string" || holdsPersonal(raw)) return null;
    const text = restore(raw, this.ctx.map);
    return /[⟦⟧]/u.test(text) ? null : text;
  }
  /** Whether `text` holds something of a person that the request had a placeholder for. */
  private replaced(text: string): boolean {
    const n = norm(text);
    return this.ctx.map.some((label, value) => !KEPT_LABELS.has(label) && (n.includes(norm(value)) || norm(value).includes(n)));
  }
  private personal(text: string, label = ""): boolean {
    const found = (said: string) => detect(said, { knownNames: this.ctx.knownNames, codes: true }).filter((s) => PERSONAL.has(s.kind) && s.end > said.length - text.length);
    if (found(text).length > 0) return true;
    // The label is the reply's own word. Words the content prints were read there, beside what really stands next to them, and
    // a person's name found there would be a placeholder here: "Seller" doesn't make a shop a person.
    return label !== "" && found(`${label}: ${text}`).some((s) => s.kind !== "name" || !this.printed(text) || this.replaced(text));
  }
  /** One line of plain words with nothing personal, no link and no markup; null when it isn't that. Too long is cut. */
  words(raw: unknown, max: number, label = ""): string | null {
    const text = incoming(this.restored(raw), 1, max);
    return text === null || this.personal(text, label) ? null : text;
  }
  /** Whether the content prints `text`. */
  printed(text: string): boolean {
    return this.ctx.haystack !== null && prints(this.ctx.haystack, text);
  }
  /** Whether `text` uses a word of the content's own, of four letters or more: said from what was read, not made up for it. */
  echoes(text: string | null): boolean {
    const hay = this.ctx.haystack;
    return text !== null && hay !== null && (norm(text).match(/\p{L}{4,}/gu) ?? []).some((w) => hay.includes(w));
  }
  /** The quote behind a printed value: `check` to hold the value to (it may name a person), `keep` to store. Null when the
   *  content has text and the quote isn't in it. A picture's quote can't be checked, so its value is `seen`. */
  quote(raw: unknown): Quote | null {
    if (typeof raw !== "string") return null;
    const check = cleanText(restore(raw, this.ctx.map).replace(/\s+/gu, " "));
    if (check === "" || Array.from(check).length > BOUNDS.said || (this.ctx.haystack !== null && !this.printed(check))) return null;
    const keep = this.restored(raw);
    return { check, ...(keep !== null && !this.personal(check) ? { keep: check } : {}) };
  }
  /** `q`, or the words round it on the page when only those print the whole value: a line that ran out of room goes on in the
   *  next. `has` says how much of the value a text has, 0 for none of it; the shortest text that has the most is taken. */
  whole(q: Quote, most: number, has: (text: string) => number): Quote {
    let best = q, much = has(q.check);
    if (much >= most) return q;
    for (const check of wider(this.ctx.blocks, q.check, BOUNDS.said).slice(1)) {
      const n = has(check);
      if (n <= much) continue;
      // What stands beside a quote may be about a person: then the quote is kept as it was given.
      best = { check, ...(this.personal(check) || this.replaced(check) ? (q.keep ? { keep: q.keep } : {}) : { keep: check }) };
      if ((much = n) >= most) break;
    }
    return best;
  }
  /** `whole` for a date: its start, printed as exactly as it is given, counts for more than its end. */
  private wholeDate(q: Quote, start: unknown, end: unknown): Quote {
    const { setting } = this.ctx, until = !blank(end);
    return this.whole(q, until ? 4 : 3, (t) => (moment(start, t, setting) ? 3 : asPrinted(start, t, setting) ? 1 : 0) + (until && moment(end, t, setting) ? 1 : 0));
  }
  /** What an amount is counted in: `raw` if `quote` prints it, else the short form printed after the amount ("p/h" for an
   *  hour, "mins" for minutes), else nothing: the amount is right without it. */
  counted(raw: unknown, quote: string, amounts: RegExpMatchArray[]): string {
    const unit = blank(raw) ? null : this.words(raw, BOUNDS.unit);
    if (unit === null) return "";
    if (norm(quote).includes(norm(unit))) return unit;
    const beside = amounts.map((a) => /^[ /]{0,3}\p{Sc}?[ /]{0,3}((?:\p{L}+\/)?\p{L}+)(?![\p{L}\p{N}])/u.exec(quote.slice(a.index! + a[0].length))?.[1] ?? "");
    return beside.find((b) => b !== "" && (shortFor(b, unit) || (/^p/iu.test(b) && shortFor(b.slice(1), unit)))) ?? "";
  }
  /** How a value with a quote is known. */
  get basis(): Basis { return this.ctx.haystack === null ? "seen" : "printed"; }
  known(q: { keep?: string }): { basis: Basis; said?: string } { return { basis: this.basis, ...(q.keep ? { said: q.keep } : {}) }; }

  /** The moment(s) `raw` gives, as exactly as `quote` prints them; null when it doesn't. `or` when its words can mean another. */
  when(start: unknown, end: unknown, zone: unknown, repeats: unknown, quote: string): When | null {
    const { setting } = this.ctx;
    let from = asPrinted(start, quote, setting);
    if (!from) return null;
    let to = blank(end) ? null : asPrinted(end, quote, setting);
    // A time at one end only: the days are the range.
    if (to && to.exact !== from.exact && dayOf(to).exact === dayOf(from).exact) [from, to] = [dayOf(from), dayOf(to)];
    // An end that isn't printed as exactly, or comes before the start, isn't one. The start is still what it was.
    if (to && (to.exact !== from.exact || (from.exact !== "dayNoYear" && to.start < from.start))) to = null;
    const out: When = { start: from.start, exact: from.exact, ...(from.time ? { time: from.time } : {}) };
    let or = from.other === undefined ? undefined : { start: from.other } as NonNullable<When["or"]>;
    if (to) {
      if (to.start !== from.start) out.end = to.start;
      if (from.time && to.time && (out.end || to.time !== from.time)) out.endTime = to.time;
      if (out.end && (or || to.other !== undefined)) {
        or = { start: from.other ?? from.start, end: to.other ?? to.start };
        // Read the other way it would end before it begins: so it isn't.
        if (from.exact !== "dayNoYear" && or.end! < or.start) or = undefined;
      }
    }
    // The likelier reading first.
    if (or && (from.rather || to?.rather)) {
      [out.start, or.start] = [or.start, out.start];
      if (out.end) [out.end, or.end] = [or.end!, out.end];
    }
    if (or) out.or = or;
    const tz = from.exact === "minute" || from.time ? ianaZone(zone) : null;
    if (tz) out.zone = tz;
    const every = typeof repeats === "string" ? /^(\d{1,3}) (day|week|month|year)s?$/.exec(repeats.trim()) : null;
    if (every && Number(every[1]) > 0) out.repeats = { every: Number(every[1]), unit: every[2] as (typeof REPEAT_UNITS)[number] };
    return out;
  }
  /** `when` with the year its weekday settles ("Sat 17 April"). As it was when nothing does, or its words can mean two days. */
  private inYear(when: When, quote: string): When {
    if (when.exact !== "dayNoYear" || when.or || !this.ctx.capturedAt) return when;
    const year = yearByWeekday(when.start, quote, this.ctx.capturedAt.slice(0, 10));
    if (year === null) return when;
    const { time, endTime, ...rest } = when, start = `${year}${when.start.slice(1)}`;
    let end = when.end && `${year + (when.end < when.start ? 1 : 0)}${when.end.slice(1)}`;
    if (!time) return { ...rest, start, exact: "day", ...(end ? { end } : {}) };
    // The days are the range when only the first has a time. "22:00 to 02:00" ends the next morning.
    if (end && !endTime) return { ...rest, start, exact: "day", end };
    if (endTime) end ??= endTime > time ? start : new Date(Date.parse(start) + 86_400_000).toISOString().slice(0, 10);
    return { ...rest, start: `${start}T${time}`, exact: "minute", ...(end ? { end: `${end}T${endTime}` } : {}) };
  }
  /** `known`, or a guess for a date whose words can mean two, or whose weekday is another day's: nothing acts on it until the
   *  person has looked. */
  dated(when: When, q: { check: string; keep?: string }): { basis: Basis; said?: string } {
    const unsure = when.or || (!when.end && /^\d{4}-\d{2}-\d{2}/.test(when.start) && otherWeekday(when.start.slice(0, 10), q.check));
    return { ...this.known(q), ...(unsure ? { basis: "guessed" as const } : {}) };
  }

  field(raw: Record<string, unknown>, id: string): FactField | null {
    const label = this.words(raw.label, BOUNDS.label);
    if (label === null) return null;
    const kind = raw.kind;
    let q = this.quote(raw.said);
    if (kind === "text" || kind === "place") {
      const text = this.words(raw.value, BOUNDS.text, label);
      if (text === null) return null;
      if (raw.basis === "printed") {
        if (!q) return null;
        // Words that aren't in the content are the model's own wording of the quote: shown, but as a guess.
        return { id, label, kind, text, ...this.known(q), ...(this.ctx.haystack !== null && !this.printed(text) ? { basis: "guessed" as const } : {}) };
      }
      return { id, label, kind, text, basis: raw.basis === "seen" && this.ctx.haystack === null ? "seen" : "guessed" };
    }
    if (kind === "flag") {
      if (raw.value !== "yes" && raw.value !== "no") return null;
      if (raw.basis === "printed") return q ? { id, label, kind, flag: raw.value === "yes", ...this.known(q) } : null;
      return { id, label, kind, flag: raw.value === "yes", basis: raw.basis === "seen" && this.ctx.haystack === null ? "seen" : "guessed" };
    }
    if (kind === "link") {
      const url = this.link(raw.value);
      return url === null ? null : { id, label, kind, url, basis: this.basis };
    }
    // Everything below is a value to act on: it is printed, or it isn't there.
    if (!q || raw.basis === "guessed") return null;
    if (kind === "date") {
      q = this.wholeDate(q, raw.value, "");
      const when = this.when(raw.value, "", "", "", q.check);
      return when ? { id, label, kind, ...when, ...this.dated(when, q) } : this.unread(raw.said, label, id);
    }
    const value = typeof raw.value === "string" ? raw.value.trim() : "";
    const digits = /^(-?)(\d{1,12})(?:\.(\d{1,6}))?$/.exec(value);
    if (!digits || this.personal(value, label)) return null;
    const places = digits[3]?.length ?? 0;
    if (kind === "number") {
      const size = value.replace("-", "");
      q = this.whole(q, 1, (t) => amountsIn(size, t).length || amountInQuote(decimalToMinor(size, places), places, plainDigits(t)) ? 1 : 0);
      const shown = amountsIn(size, q.check);
      if (!shown.length && !amountInQuote(decimalToMinor(size, places), places, plainDigits(q.check))) return null;
      if (digits[1] && !/-\s?\d/.test(norm(q.check))) return null;
      const unit = this.counted(raw.unit, q.check, shown);
      return { id, label, kind, number: value, ...(unit ? { unit } : {}), ...this.known(q) };
    }
    if (kind === "money") {
      if (digits[1]) return null;
      q = this.whole(q, 1, (t) => amountsIn(value, t).length ? 1 : 0);
      const { check } = q, at = amountsIn(value, check), per = this.counted(raw.per, check, at), said = isoCurrency(raw.unit), shown = at.map((t) => amountAt(t, check, said));
      const printed = shown.find((a) => a.sign !== null) ?? shown[0];
      // The sign of another currency than the one it says, or no such amount.
      if (!printed || (said && !signFits(said, printed.sign))) return null;
      const currency = currencyIn(said, printed.sign ?? (said ? null : signIn(raw.unit, this.ctx.setting)), this.ctx.setting);
      // Nothing settles whose money it is: the amount as printed, for the person to say.
      if (!currency) return { id, label, kind: "text", text: per ? `${printed.text} / ${per}` : printed.text, amount: value, ...this.known(q) };
      const e = exponent(currency);
      if ((digits[3] ?? "").replace(/0+$/, "").length > e) return null;
      const minor = decimalToMinor(value, e);
      return minor > MAX_MINOR ? null : { id, label, kind, minor: Number(minor), currency, ...(per ? { per } : {}), ...this.known(q) };
    }
    return null;
  }

  /** A date printed in a way nothing here can read: its words, as the content has them, so that it isn't lost. Nothing acts on
   *  words. Null when there is no number in them, nothing to compare them with, or they print another date than the reply's. */
  unread(said: unknown, label: string, id: string): FactField | null {
    const text = this.ctx.haystack === null ? null : this.words(said, BOUNDS.text, label);
    return text !== null && /\p{Nd}/u.test(text) && this.printed(text) && !printsDate(text) ? { id, label, kind: "text", text, basis: "printed" } : null;
  }

  date(raw: Record<string, unknown>, id: string): FactDate | null {
    let q = this.quote(raw.said);
    if (!q || raw.basis === "guessed") return null;
    q = this.wholeDate(q, raw.start, raw.end);
    const when = this.when(raw.start, raw.end, raw.zone, raw.repeats, q.check);
    return when && { id, role: raw.role as (typeof DATE_ROLES)[number], ...this.inYear(when, q.check), ...this.dated(when, q) };
  }

  place(raw: Record<string, unknown>, id: string): FactPlace | null {
    const role = raw.role === "event" ? "event" : "shows", guess = raw.basis === "guessed";
    // An address nobody printed is a guess at where something is: never kept. A name may be one, and says so.
    const part = (value: unknown, max: number, may: boolean) => {
      const text = this.words(value, max);
      return text !== null && (may || this.ctx.haystack === null || this.printed(text)) ? text : null;
    };
    const name = part(raw.name, BOUNDS.placeName, guess), address = guess ? null : part(raw.address, BOUNDS.address, false);
    if (name === null && address === null) return null;
    const q = this.quote(raw.said);
    return { id, role, ...(name ? { name } : {}), ...(address ? { address } : {}), basis: guess ? "guessed" : this.basis, ...(q?.keep && !guess ? { said: q.keep } : {}) };
  }

  /** An http or https address the content prints (or a picture shows). It is never opened, here or by itself in an app. */
  link(raw: unknown): string | null {
    const text = this.restored(raw)?.trim() ?? "";
    if (text === "" || text.length > BOUNDS.url || /[\s\p{Cc}\p{Cf}]/u.test(text)) return null;
    // An address printed without its scheme is still that address.
    const url = httpUrl(/^[a-z][a-z0-9+.-]*:/iu.test(text) && !/^[^/]+\.[^/]+:\d/u.test(text) ? text : `https://${text}`);
    if (url === null) return null;
    const bare = text.replace(/^https?:\/\//iu, "").replace(/\/$/, "");
    return this.ctx.haystack === null || this.printed(bare) ? url : null;
  }
}

const MAX_MINOR = 1_000_000_000_000n;
const blank = (v: unknown) => typeof v !== "string" || v.trim() === "";

function httpUrl(text: string): string | null {
  try {
    const u = new URL(text);
    return (u.protocol === "http:" || u.protocol === "https:") && !u.username && !u.password && u.hostname.includes(".") ? text : null;
  } catch { return null; }
}

type Moment = { start: string; exact: (typeof EXACT)[number]; time?: string; other?: string; rather?: true };
/** One moment as printed: how exact it is, and what else its words can mean; null when `quote` doesn't print it that exactly. */
function moment(raw: unknown, quote: string, setting: Setting): Moment | null {
  if (typeof raw !== "string") return null;
  const m = /^(\d{4}|(?:\d{4}|-)-\d{2}(?:-\d{2}(?:T((?:[01]\d|2[0-3]):[0-5]\d))?)?)$/.exec(raw.trim());
  if (!m || /^--\d{2}$/.test(m[1])) return null;
  const time = m[2], start = time ? m[1].slice(0, -6) : m[1], bare = start.startsWith("--");
  if (!bare && Number(start.slice(0, 4)) < 1000) return null;
  const printed = bare || start.length === 10 ? dayIn(start, quote, setting) : monthOrYearIn(start, quote, setting);
  if (!printed || (time && !clockIn(time, quote))) return null;
  // A date with no year has no room for a time, so it goes beside it.
  return { ...printed, start: bare || !time ? start : m[1], ...(time && bare ? { time } : {}), ...(printed.other && time && !bare ? { other: `${printed.other}T${time}` } : {}),
    exact: bare ? "dayNoYear" : start.length === 4 ? "year" : start.length === 7 ? "month" : time ? "minute" : "day" };
}

/** `m` without its time. */
const dayOf = (m: Moment): Moment => m.exact !== "minute" ? m : { ...m, start: m.start.slice(0, 10), exact: "day", ...(m.other ? { other: m.other.slice(0, 10) } : {}) };
const YEAR = /(?<!\d)(?:1\d|2[0-5])\d{2}(?!\d)/, NUMBER = /\d/;
/** `raw` as exactly as `quote` prints it: what the words don't say at all (a time, a year, a day) is left off, never put right. */
function asPrinted(raw: unknown, quote: string, setting: Setting): Moment | null {
  const whole = moment(raw, quote, setting);
  if (whole || typeof raw !== "string") return whole;
  const [day, time] = raw.trim().split("T"), q = plainDigits(quote);
  const forms = time ? [day] : [];
  if (/^\d{4}-\d{2}-\d{2}$/.test(day) && !YEAR.test(q)) forms.push(...(time ? [`-${day.slice(4)}T${time}`] : []), `-${day.slice(4)}`);
  // With no number but the year's there is no day, and no month in numbers.
  if (/^\d{4}-\d{2}/.test(day) && !NUMBER.test(q.replace(YEAR, ""))) forms.push(day.slice(0, 7), ...(namesMonth(q) ? [] : [day.slice(0, 4)]));
  for (const form of forms) { const m = form === raw ? null : moment(form, quote, setting); if (m) return m; }
  return null;
}
/** Whether `short`, as printed, is how `full` is cut short: its letters in order, from the first. */
function shortFor(short: string, full: string): boolean {
  const letters = norm(short).replace(/[^\p{L}]/gu, ""), word = norm(full);
  let at = -1;
  return letters !== "" && word.startsWith(letters[0]) && [...letters].every((l) => (at = word.indexOf(l, at + 1)) >= 0);
}

const strings = (v: unknown): unknown[] => Array.isArray(v) ? v : [];
/** Each of `raw` that `read` keeps, at most `max`, with ids `<letter>1`, `<letter>2`…. */
function entries<T>(raw: unknown, max: number, letter: string, read: (r: Record<string, unknown>, id: string) => T | null): T[] {
  const out: T[] = [];
  for (const r of strings(raw)) {
    if (out.length === max) break;
    const kept = isObject(r) ? read(r, `${letter}${out.length + 1}`) : null;
    if (kept) out.push(kept);
  }
  return out;
}
/** Short plain phrases, each once. */
function phrases(r: Reader, raw: unknown, count: number, max: number): string[] {
  const out = new Map<string, string>();
  for (const v of strings(raw)) { const t = r.words(v, max); if (t !== null && !out.has(norm(t))) out.set(norm(t), t); if (out.size === count) break; }
  return [...out.values()];
}

/** A choice as the phone may use it: a code that isn't on the menu, or is there twice, counts for nothing; without its list it is no choice. */
function choiceOf(raw: Record<string, unknown>, menu: readonly (string | null)[]): Choice {
  const said = choiceSaid(raw), id = (code: string) => { const m = /^L([1-9]\d?)$/.exec(code.trim()); return m ? menu[Number(m[1]) - 1] ?? null : null; };
  const list = id(said.list);
  return said.fit === "none" || list === null ? { list: null, also: [], fit: "none" }
    : { list, also: [...new Set(said.also.map(id))].filter((l) => l !== null && l !== list).slice(0, 2) as string[], fit: said.fit };
}

const bytes = (v: unknown) => new TextEncoder().encode(JSON.stringify(v)).length;

function readSubject(raw: Record<string, unknown>, ctx: ReadContext): Subject | null {
  const r = new Reader(ctx);
  const title = r.words(raw.title, BOUNDS.title), type = r.words(raw.type, BOUNDS.type), summary = r.words(raw.summary, BOUNDS.summary);
  const concepts = phrases(r, raw.concepts, BOUNDS.concepts, BOUNDS.concept);
  const lost: Record<string, unknown>[] = [];
  const dates = entries(raw.dates, BOUNDS.dates, "d", (d, id) => r.date(d, id) ?? (d.basis === "printed" && lost.push(d), null)), places = entries(raw.places, BOUNDS.places, "p", (p, id) => r.place(p, id));
  const fields = entries([...strings(raw.fields), ...lost], BOUNDS.fields, "f", (f, id) => lost.includes(f) ? r.unread(f.said, "Date", id) : r.field(f, id));
  // What it has of its own: something the content prints or dates or places, not only how the reply describes its look.
  const own = fields.filter((f) => f.said !== undefined || (f.basis !== "seen" && f.basis !== "guessed")).length + dates.length + places.length;
  const named = title !== null && r.printed(title), described = fields.length > 0;
  // It wasn't recognised when nothing of it held and the reply itself can't say what it is, or says it isn't clear enough to
  // act on and names it in no word of the content's. A name the reply made up for that ("a blurred picture", "a note")
  // doesn't change it, nor does what it looks like.
  const unsure = !described && strings(raw.actions).includes("ask") && !r.echoes(title) && !r.echoes(type);
  if (!named && own === 0 && (type === null || unsure)) return null;
  const urls = new Map<string, FactLink["from"]>();
  if (ctx.url && httpUrl(ctx.url) && ctx.url.length <= BOUNDS.url) urls.set(ctx.url, "shared");
  for (const l of strings(raw.links)) { const url = r.link(l); if (url && !urls.has(url)) urls.set(url, "printed"); }
  const links = [...urls].slice(0, BOUNDS.links).map(([url, from], i) => ({ id: `l${i + 1}`, url, from }));
  const facts: ItemFacts = {
    v: 1, ...(type ? { type } : {}), look: raw.look as (typeof LOOKS)[number], ...(concepts.length ? { concepts } : {}), ...(summary ? { summary } : {}),
    ...(fields.length ? { fields } : {}), ...(dates.length ? { dates } : {}), ...(places.length ? { places } : {}), ...(links.length ? { links } : {}),
  };
  // The last details go first when it is too much for one item.
  while (bytes(facts) > BOUNDS.factsBytes && facts.fields?.length) { facts.fields.pop(); if (!facts.fields.length) delete facts.fields; }
  while (bytes(facts) > BOUNDS.factsBytes && facts.links?.length) { facts.links.pop(); if (!facts.links.length) delete facts.links; }
  const belongs = phrases(r, raw.belongs, BOUNDS.belongs, BOUNDS.concept);
  const coming = dates.some((d) => d.exact === "day" || d.exact === "minute"), day = coming || dates.some((d) => d.exact === "dayNoYear");
  // Not clear enough to act on, and nothing the reader would remind of: its dates are for the person to say (facts.ts `ask`).
  const said = strings(raw.actions);
  if (said.includes("ask") && !said.includes("remind")) for (const d of dates) d.ask = true;
  return {
    title, facts,
    missing: phrases(r, raw.missing, BOUNDS.missing, BOUNDS.label), contradictions: phrases(r, raw.contradictions, BOUNDS.contradictions, BOUNDS.contradiction),
    actions: SUBJECT_ACTIONS.filter((a) => strings(raw.actions).includes(a) && (a !== "calendar" || coming) && (a !== "remind" || day)),
    ...(belongs.length ? { belongs } : {}), ...(ctx.menu ? { choice: choiceOf(raw, ctx.menu) } : {}),
  };
}

/** The country the reply says the content shows, if the words that show it are there. */
function countryOf(raw: unknown, haystack: string | null, map: PiiMap): string | null {
  if (!isObject(raw) || typeof raw.code !== "string" || typeof raw.said !== "string" || !/^[A-Z]{2}$/.test(raw.code)) return null;
  const said = norm(restore(raw.said, map));
  return said !== "" && (haystack === null || prints(haystack, said)) ? raw.code : null;
}

/** A reply that ran out of room, as if it had ended after the last subject it finished: what it was in the middle of is left
 *  out whole. Null when it finished none. */
export function finishedSubjects(text: string): string | null {
  const open: string[] = [];
  let quoted = false, end = -1;
  for (let i = text.indexOf("{"); i >= 0 && i < text.length; i++) {
    const c = text[i];
    if (quoted) { if (c === "\\") i++; else if (c === '"') quoted = false; continue; }
    if (c === '"') quoted = true;
    else if (c === "{" || c === "[") open.push(c);
    else if (c === "}" || c === "]") { open.pop(); if (open.join("") === "{[" && c === "}") end = i + 1; if (!open.length) return text.slice(0, i + 1); }
  }
  if (end < 0) return null;
  try {
    // The country comes after the subjects, so it is one of the things it never got to.
    const reply = JSON.parse(`${text.slice(text.indexOf("{"), end)}]}`);
    return JSON.stringify({ ...reply, country: reply.country ?? { code: "", said: "" } });
  } catch { return null; }
}

/** What of a reply is kept. `raw` conforms to UNDERSTAND_SCHEMA (with `menu`, to MENU_SCHEMA) and still holds its placeholders. A sensitive one keeps nothing. */
export function readUnderstanding(raw: unknown, given: Omit<ReadContext, "setting" | "blocks"> & { locale: string; /** The source with its lines, when it has text. */ text?: string }): { sensitive: SensitiveClass | null; understanding: Understanding } {
  const reply = raw as { sensitive: string; helper: string; country?: unknown; subjects: Record<string, unknown>[] };
  const sensitive = SENSITIVE_CLASSES.find((c) => c === reply.sensitive) ?? null;
  if (sensitive) return { sensitive, understanding: { helper: null, subjects: [] } };
  const said = () => reply.subjects.flatMap((s) => [s.fields, s.dates, s.places].flatMap(strings)).map((e) => isObject(e) && typeof e.said === "string" ? e.said : "").join("\n");
  const ctx: ReadContext = { ...given, blocks: given.haystack !== null && given.text ? blocksOf(given.text) : [], setting: { text: given.haystack ?? restore(said(), given.map), country: countryOf(reply.country, given.haystack, given.map), locale: given.locale } };
  const subjects: Subject[] = [];
  for (const s of reply.subjects) { if (subjects.length === BOUNDS.subjects) break; const kept = readSubject(s, ctx); if (kept) subjects.push(kept); }
  // A thing the reply names in words of its own and says nothing about, beside one it describes, is what stands behind or
  // around that one (the room, the page's own headings): not an item. Alone, it is what the capture is of; and a name the
  // content prints is a thing's own.
  const r = new Reader(ctx), told = (s: Subject) => (s.facts.fields?.length ?? 0) + (s.facts.dates?.length ?? 0) + (s.facts.places?.length ?? 0) > 0 || (s.title !== null && r.printed(s.title));
  const things = subjects.some(told) ? subjects.filter(told) : subjects;
  return { sensitive: null, understanding: { helper: EXTRACT_DOMAINS.find((d) => d === reply.helper) ?? null, subjects: things } };
}

/** A stored understanding, or null when it isn't one (an older row, or emptied with the capture's text). */
export function storedUnderstanding(raw: unknown): Understanding | null {
  return isObject(raw) && Array.isArray(raw.subjects) && raw.subjects.length <= BOUNDS.subjects
    && raw.subjects.every((s) => isObject(s) && isObject(s.facts) && s.facts.v === 1) ? raw as Understanding : null;
}

/** What an `item.save` carries for subject `index` of `u`, or for a capture nobody could name (no such subject). */
export function savedSubject(u: Understanding | null, index: number, source: Omit<FactsSource, "subject">): { title?: string; facts: ItemFacts & { source: FactsSource } } {
  const s = u?.subjects[index];
  return { ...(s?.title ? { title: s.title } : {}), facts: { ...(s?.facts ?? { v: 1 }), source: { ...source, subject: index } } };
}
