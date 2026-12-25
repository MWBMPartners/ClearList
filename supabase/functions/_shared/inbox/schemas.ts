// Typed, bounded JSON schemas for the slice domains, and the validation every draft passes, whether a model or a
// deterministic parser produced it (docs/universal-inbox/PLAN.md §7, §8; ACCEPTANCE §3.25, §5.12). The schemas go to
// structured outputs; they can't carry length or number bounds, so the validators below enforce them, along with an
// allowlist of fields (an unknown field rejects the reply). Every printed value must rest on evidence found in the
// source text: a text value must appear there as printed, and a date, a time, an amount or a currency must appear in
// an exact quote that is itself in the source. A value without evidence is dropped and listed as abstained; nothing
// is filled in. Totals must add up, currencies are ISO 4217, dates are real days in a plausible window, zones are
// IANA zones tied to an evidenced place. Model text is untrusted: links, e-mail addresses, phone and card numbers,
// ids and markup are refused (trip-ai's `incoming`, parse-receipt's `scrubbed`). Pure TypeScript: no logs.

import { epochDay, isObject, modelJson } from "../json.ts";
import { decimalToMinor, exponent, validCurrency } from "../money.ts";
import { cleanText } from "../notice-text.ts";
import { nullable } from "../../parse-receipt/anthropic.ts";
import { scrubbed } from "../../parse-receipt/booking-validation.ts";
import { incoming } from "../../trip-ai/sanitize.ts";
import {
  type AbstainReason, type Adjustment, ADJUSTMENT_KINDS, type AdjustmentKind, BOOKING_KINDS, type BookingDraft, type BookingItem,
  type DomainDraft, type Endpoint, type EvidenceMap, EXTRACT_DOMAINS, type ExtractDomain, type Flag, type InvoiceDraft, type IssueCode,
  type LinkDraft, type Money, type ReceiptDraft, type RecipeDraft, SENSITIVE_CLASSES, type ShoppingListDraft, type Validated,
  type Validation,
} from "./adapter.ts";
import { PLACE_CATEGORIES, type PlaceCategory } from "./contract.ts";
import { DATE_ROLES, LOOKS } from "./facts.ts";
import { type GuidedTask, norm, type PromptTask, suspectLine, unwrappedLines } from "./prompts.ts";

/** v3 (S2-09): receipts read adjustments and a kind, places a category, and the shopping-list and invoice schemas. */
export const SCHEMA_VERSION = "inbox-schemas-v3";
/** The general reading's own (prompts.ts `UNDERSTAND_PROMPT_VERSION` says why). */
export const UNDERSTAND_SCHEMA_VERSION = "understand-schema-v3";
/** A reply longer than this is refused unread. */
export const MAX_REPLY_CHARS = 64_000;
export const LIMITS = { bookings: 20, receiptItems: 200, recipeLines: 200, quoteChars: 300, adjustments: 10, listItems: 100 } as const;

// ---------------------------------------------------------------- schemas

type Schema = Record<string, unknown>;
const obj = (properties: Record<string, Schema>): Schema => ({ type: "object", additionalProperties: false, required: Object.keys(properties), properties });
/** Keys added in a later version of a schema (S2-09). The model is asked for every key (they are all `required`), but a
 *  reply recorded against the earlier version, which doesn't have them, still conforms; the validators read a missing
 *  one as "none read". */
const LATER_KEYS = new WeakMap<Schema, ReadonlySet<string>>();
const objWith = (properties: Record<string, Schema>, later: Record<string, Schema>): Schema => {
  const schema = obj({ ...properties, ...later });
  LATER_KEYS.set(schema, new Set(Object.keys(later)));
  return schema;
};
/** `schema` with `over` in place of its own, its later keys still later ones. */
export const extended = (schema: Schema, over: Schema): Schema => {
  const out = { ...schema, ...over }, later = LATER_KEYS.get(schema);
  if (later) LATER_KEYS.set(out, later);
  return out;
};
const orNull = (schema: Schema): Schema => ({ anyOf: [schema, { type: "null" }] });
const STR: Schema = { type: "string" };
const NUM = nullable({ type: "number" });
const INT = nullable({ type: "integer" });
const enumOf = (values: readonly string[]): Schema => ({ type: "string", enum: [...values] });
const ENDPOINT = obj({ date: STR, time: STR, quote: STR, place: STR, time_zone: STR });

const CLASS_FIELDS = {
  domain: enumOf([...EXTRACT_DOMAINS, "unknown"]), booking_kind: enumOf([...BOOKING_KINDS, "none"]), sensitive: enumOf(["none", ...SENSITIVE_CLASSES]),
};
export const CLASSIFY_SCHEMA = obj({ ...CLASS_FIELDS, evidence: STR });
export const BOOKING_SCHEMA = obj({
  bookings: { type: "array", items: obj({
    kind: enumOf(BOOKING_KINDS), title: STR, reference: STR, number: STR, start: ENDPOINT, end: ENDPOINT,
    price: obj({ amount: NUM, currency: STR, quote: STR }),
  }) },
});
export const RECEIPT_SCHEMA = objWith({
  merchant: STR, date: obj({ value: STR, quote: STR }), currency: STR, total: obj({ amount: NUM, quote: STR }),
  savings: obj({ amount: NUM, quote: STR }),
  items: { type: "array", items: obj({ name: STR, quantity: INT, amount: NUM, quote: STR }) },
}, {
  // S2-09: a restaurant bill or a shop's receipt, and the lines that change the total without being a purchase.
  kind: enumOf(["shop", "restaurant"]),
  adjustments: { type: "array", items: obj({ kind: enumOf(ADJUSTMENT_KINDS), amount: NUM, quote: STR }) },
});
export const RECIPE_SCHEMA = obj({
  title: STR, servings: obj({ value: INT, quote: STR }), ingredients: { type: "array", items: STR }, steps: { type: "array", items: STR },
});
export const LINK_SCHEMA = obj({
  kind: enumOf(["link", "place"]), title: STR, description: STR,
  place: objWith({ name: STR, address: STR, city: STR, country: STR }, { category: enumOf([...PLACE_CATEGORIES]) }),
});
/** A shopping list (S2-09): its heading and items as printed. Validated by `validateShoppingList`. */
export const SHOPPING_LIST_SCHEMA = obj({
  title: STR, items: { type: "array", items: obj({ name: STR, quantity: NUM, unit: STR, quote: STR }) },
});
/** An invoice (S2-09): who issued it, its number and dates, what it totals and what is still to pay, and whether it says
 *  it is paid. Validated by `validateInvoice`. */
export const INVOICE_SCHEMA = obj({
  supplier: STR, reference: STR, issued: obj({ value: STR, quote: STR }), due: obj({ value: STR, quote: STR }), currency: STR,
  total: obj({ amount: NUM, quote: STR }), amount_due: obj({ amount: NUM, quote: STR }), status: enumOf(["due", "paid", "unknown"]),
  status_quote: STR,
});
/** What it is and its draft, in one pass: for a file with no text, and (S2-09) for text the rules couldn't settle. Only
 *  the object `domain` names is read; the others are null (or, as the slice wrote them, empty). A shopping list or an
 *  invoice is only classified here: its draft is read by a second call with its own schema, so this one stays small
 *  enough for an image under the ceiling. */
export const COMBINED_SCHEMA = obj({
  ...CLASS_FIELDS, booking: orNull(BOOKING_SCHEMA), receipt: orNull(RECEIPT_SCHEMA), recipe: orNull(RECIPE_SCHEMA), link: orNull(LINK_SCHEMA),
});
/** A notice about something the person already has (S2-03): an amendment, a cancellation (with any refund it states)
 *  or a refund, the references it prints and the sentence that says so. Validated by `validateChange`. */
export const CHANGE_SCHEMA = obj({
  kind: enumOf(["amendment", "cancellation", "refund", "none"]),
  references: { type: "array", items: STR },
  statement: STR,
  cancellation: obj({ scope: enumOf(["all", "part", "unknown"]), numbers: { type: "array", items: STR } }),
  refund: obj({ amount: NUM, currency: STR, quote: STR, date: obj({ value: STR, quote: STR }) }),
});
export const SUBJECT_ACTIONS = ["save", "remind", "calendar", "to_do", "new_list", "ask"] as const;
/** The kinds of value the general reading may give a detail (facts.ts `FactField`; `choice` is the app's). */
export const READ_KINDS = ["text", "number", "money", "flag", "date", "link", "place"] as const;
const BASIS = enumOf(["printed", "seen", "guessed"]);
/** Any capture (docs/clearlist-v2/ARCHITECTURE.md A12). Every value is a string, amounts included, so nothing passes through a
 *  floating-point number; "" is none. understand.ts reads it and sets the bounds. */
export const UNDERSTAND_SCHEMA = objWith({
  sensitive: CLASS_FIELDS.sensitive, helper: enumOf(["none", ...EXTRACT_DOMAINS]),
  subjects: { type: "array", items: objWith({
    title: STR, type: STR, look: enumOf(LOOKS), concepts: { type: "array", items: STR }, summary: STR,
    fields: { type: "array", items: obj({ label: STR, kind: enumOf(READ_KINDS), value: STR, unit: STR, per: STR, basis: BASIS, said: STR }) },
    dates: { type: "array", items: obj({ role: enumOf(DATE_ROLES), start: STR, end: STR, zone: STR, repeats: STR, basis: BASIS, said: STR }) },
    places: { type: "array", items: obj({ role: enumOf(["event", "shows"]), name: STR, address: STR, basis: BASIS, said: STR }) },
    links: { type: "array", items: STR },
    missing: { type: "array", items: STR }, contradictions: { type: "array", items: STR },
    actions: { type: "array", items: enumOf(SUBJECT_ACTIONS) },
  }, {
    // What a person would keep it under, to choose a list by. Not one of its details.
    belongs: { type: "array", items: STR },
  }) },
}, {
  // The country the content shows, and the words that show it: it settles a date's order and a sign several countries share.
  country: obj({ code: STR, said: STR }),
  // Whether it is a notice that something booked is different now, and the number that says which (happened.ts).
  change: obj({ what: enumOf(["none", "changed", "cancelled"]), said: STR, reference: STR }),
});
const DOMAIN_SCHEMAS: Readonly<Record<ExtractDomain, Schema>> = {
  booking: BOOKING_SCHEMA, receipt: RECEIPT_SCHEMA, recipe: RECIPE_SCHEMA, link: LINK_SCHEMA, shopping_list: SHOPPING_LIST_SCHEMA,
  invoice: INVOICE_SCHEMA,
};
/** A guided one-pass read (S2-09): the classification, and the guessed domain's draft or null. */
const guidedSchema = (d: ExtractDomain): Schema => obj({ ...CLASS_FIELDS, [d]: orNull(DOMAIN_SCHEMAS[d]) });
export const SCHEMAS: Readonly<Record<PromptTask, Schema>> = {
  classify: CLASSIFY_SCHEMA, combined: COMBINED_SCHEMA, change: CHANGE_SCHEMA, understand: UNDERSTAND_SCHEMA, ...DOMAIN_SCHEMAS,
  ...Object.fromEntries(EXTRACT_DOMAINS.map((d) => [`combined_${d}`, guidedSchema(d)])) as Record<GuidedTask, Schema>,
};

/** Where `value` leaves `schema` (the subset these schemas use), or null when it conforms. */
export function conforms(value: unknown, schema: Schema, path = "$"): { code: IssueCode; path: string } | null {
  if (Array.isArray(schema.anyOf)) return (schema.anyOf as Schema[]).some((s) => conforms(value, s, path) === null) ? null : { code: "shape", path };
  switch (schema.type) {
    case "object": {
      if (!isObject(value)) return { code: "shape", path };
      const props = schema.properties as Record<string, Schema>;
      for (const key of Object.keys(value)) if (!Object.hasOwn(props, key)) return { code: "unexpected_field", path: `${path}.${key}` };
      const later = LATER_KEYS.get(schema);
      for (const key of schema.required as string[]) if (!Object.hasOwn(value, key) && !later?.has(key)) return { code: "shape", path: `${path}.${key}` };
      // A later key an earlier reply doesn't have has nothing to check.
      for (const key of Object.keys(props)) { if (!Object.hasOwn(value, key)) continue; const r = conforms(value[key], props[key], `${path}.${key}`); if (r) return r; }
      return null;
    }
    case "array": {
      if (!Array.isArray(value)) return { code: "shape", path };
      for (let i = 0; i < value.length; i++) { const r = conforms(value[i], schema.items as Schema, `${path}[${i}]`); if (r) return r; }
      return null;
    }
    case "string": return typeof value === "string" && (!Array.isArray(schema.enum) || schema.enum.includes(value)) ? null : { code: "shape", path };
    case "number": return typeof value === "number" && Number.isFinite(value) ? null : { code: "shape", path };
    case "integer": return typeof value === "number" && Number.isSafeInteger(value) ? null : { code: "shape", path };
    case "boolean": return typeof value === "boolean" ? null : { code: "shape", path };
    case "null": return value === null ? null : { code: "shape", path };
    default: return { code: "shape", path };
  }
}

/** A reply's JSON for `task`, conforming to its schema, or the issue that rejects it. */
export function parseReply(task: PromptTask, text: unknown, schema: Schema = SCHEMAS[task]): { ok: true; raw: unknown } | { ok: false; issue: { code: IssueCode; path?: string } } {
  let raw: unknown;
  try { raw = modelJson(text, MAX_REPLY_CHARS, "reply"); } catch { return { ok: false, issue: { code: "shape" } }; }
  const bad = conforms(raw, schema);
  return bad ? { ok: false, issue: bad } : { ok: true, raw };
}

// ---------------------------------------------------------------- validation context and collector

export type ValidationContext = {
  /** The normalised evidence text (prompts.ts `PreparedSource.evidence`, or a deterministic result's), or null when
   *  the source has no text to check against (an image or a PDF without a sidecar): fields are then kept unverified. */
  haystack: string | null;
  locale: string;
  /** The capture's local day, YYYY-MM-DD: dates are checked against a window around it. */
  capturedDay: string | null;
  /** The shared link, already validated by the contract. */
  url: string | null;
  flags: Flag[];
  /** On the general reading's path (V2 UNI), how a quote is looked for and a currency known (printed.ts, quotes.ts). Absent for
   *  V1, whose checks stay as they were. */
  page?: Page;
};
export type Page = {
  prints(text: string): boolean;
  /** The quote, then the text round it that its value can go on into. */
  wider(quote: string): string[];
  /** The currency of `amount` as `quote` prints it, when the content settles it. `code`: the reply's, "" for none. */
  currency(code: string, quote: string, amount: string): string | null;
};

type Collector = {
  ctx: ValidationContext;
  evidence: EvidenceMap;
  abstained: { path: string; reason: AbstainReason }[];
  issues: { code: IssueCode; path?: string }[];
};
const collector = (ctx: ValidationContext): Collector => ({ ctx, evidence: {}, abstained: [], issues: [] });
const found = (c: Collector, text: string) => { const n = norm(text); return n.length > 0 && (c.ctx.haystack === null || (c.ctx.page ? c.ctx.page.prints(text) : c.ctx.haystack.includes(n))); };
const keep = (c: Collector, path: string, quote: string) => { c.evidence[path] = { quote, verified: c.ctx.haystack !== null }; };
const abstain = (c: Collector, path: string, reason: AbstainReason): null => { c.abstained.push({ path, reason }); return null; };
const blank = (v: unknown) => v === null || v === undefined || (typeof v === "string" && v.trim() === "");

/** Moves a list entry's findings into the parent under `prefix` (the entry's index in the draft). */
function merge(into: Collector, from: Collector, prefix: string) {
  for (const [k, v] of Object.entries(from.evidence)) into.evidence[`${prefix}.${k}`] = v;
  for (const a of from.abstained) into.abstained.push({ ...a, path: `${prefix}.${a.path}` });
  for (const i of from.issues) into.issues.push({ ...i, path: i.path ? `${prefix}.${i.path}` : prefix });
}

/** A printed text value: clean plain text (no link, e-mail, phone or card number, id or markup), found as printed. */
function verbatim(c: Collector, path: string, value: unknown, max: number): string | null {
  if (blank(value)) return null;
  const text = incoming(value, 1, max);
  if (text === null) return abstain(c, path, "unsafe_text");
  if (!found(c, text)) return abstain(c, path, "no_evidence");
  keep(c, path, text);
  return text;
}

/** A reference or a flight or train number: letters, digits, spaces, "-" and "/", never a card, phone or e-mail. */
function code(c: Collector, path: string, value: unknown, max: number): string | null {
  if (blank(value)) return null;
  const text = cleanText(String(value)).replace(/\s+/g, " ");
  if (text.length > max || !/^[A-Za-z0-9](?:[A-Za-z0-9 /-]*[A-Za-z0-9])?$/.test(text) || scrubbed(text)) return abstain(c, path, "unsafe_text");
  if (!found(c, text)) return abstain(c, path, "no_evidence");
  keep(c, path, text);
  return text;
}

/** An exact quote from the source, at most 300 characters; null when it isn't one. */
function quoteOf(c: Collector, value: unknown): string | null {
  if (typeof value !== "string") return null;
  const q = cleanText(value);
  return q.length > 0 && q.length <= LIMITS.quoteChars && found(c, q) ? q : null;
}

/** `quote`, or the text round it on the page when only that prints the value (`has`). */
const whole = (c: Collector, quote: string, has: (text: string) => boolean): string | null =>
  has(quote) ? quote : c.ctx.page?.wider(quote).find(has) ?? null;

// ---------------------------------------------------------------- dates, times, amounts, currencies, zones

const MONTH_FIRST_REGIONS = new Set(["US", "PH", "FM", "MH", "PW", "GU", "AS", "MP", "VI", "UM"]);
const region = (locale: string) => /^[A-Za-z]{2,3}[_-]([A-Za-z]{2})\b/.exec(locale)?.[1].toUpperCase() ?? null;

export function monthNames(month: number, locale: string): string[] {
  const names = new Set<string>();
  for (const loc of [locale.replace(/_/g, "-"), "en"]) {
    for (const style of ["long", "short"] as const) {
      try {
        const n = norm(new Intl.DateTimeFormat(loc, { month: style, timeZone: "UTC" }).format(new Date(Date.UTC(2000, month - 1, 15)))).replace(/\.$/, "");
        if (n.length >= 3 && !/\d/.test(n)) names.add(n);
      } catch { /* an unknown locale: English names only */ }
    }
  }
  return [...names];
}
export const escapeRe = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

/** Whether `quote` prints the day `iso` (YYYY-MM-DD): as ISO, as numbers in the locale's order, or as a day and a
 *  month name. A year printed in the quote must be the same year. */
export function dateInQuote(iso: string, quote: string, locale: string): boolean {
  const [y, m, d] = iso.split("-").map(Number);
  const q = norm(quote);
  if (q.includes(iso)) return true;
  const years = (q.match(/(?<!\d)(?:19|20)\d{2}(?!\d)/g) ?? []).map(Number);
  if (years.length && !years.includes(y)) return false;
  const monthFirst = MONTH_FIRST_REGIONS.has(region(locale) ?? "");
  for (const mt of q.matchAll(/(?<![\d:])(\d{1,4})[./-](\d{1,2})(?:[./-](\d{2,4}))?(?![\d:])/g)) {
    const [a, b, z] = [Number(mt[1]), Number(mt[2]), mt[3]];
    const yearOk = (t: string | undefined) => t === undefined || Number(t) === y || (t.length === 2 && Number(t) === y % 100);
    if (mt[1].length === 4) { if (a === y && b === m && z !== undefined && Number(z) === d) return true; continue; }
    if (!yearOk(z)) continue;
    const ambiguous = a <= 12 && b <= 12 && a !== b;
    const dayFirst = a === d && b === m, monFirst = a === m && b === d;
    if (ambiguous ? (monthFirst ? monFirst : dayFirst) : dayFirst || monFirst) return true;
  }
  const hasMonth = monthNames(m, locale).some((n) => new RegExp(`(?:^|[^\\p{L}])${escapeRe(n)}`, "u").test(q));
  const hasDay = new RegExp(`(?:^|[^\\d:])0?${d}(?:st|nd|rd|th|er|e|\\.)?(?=[^\\d:]|$)`, "u").test(q);
  return hasMonth && hasDay;
}

/** Whether `quote` prints the 24-hour time `hhmm`, as 24-hour or 12-hour text. */
export function timeInQuote(hhmm: string, quote: string): boolean {
  const [h, m] = hhmm.split(":").map(Number);
  const q = norm(quote);
  const at = (H: number, M: number, ap: string | undefined) => {
    const hour = ap ? (H % 12) + (ap.startsWith("p") ? 12 : 0) : H;
    return hour === h && M === m;
  };
  for (const t of q.matchAll(/(?<!\d)(\d{1,2})\s*[:.h]\s*(\d{2})(?!\d)\s*(a\.?\s?m\.?|p\.?\s?m\.?)?/g)) if (at(Number(t[1]), Number(t[2]), t[3])) return true;
  for (const t of q.matchAll(/(?<!\d)(\d{1,2})\s*(a\.?\s?m\.?|p\.?\s?m\.?)/g)) if (at(Number(t[1]), 0, t[2])) return true;
  return false;
}

/** Decimal readings of a printed number: "1,234.50", "1.234,50", "1 234,50", "12,50", "1,250" (both ways). */
function readings(token: string): string[] {
  const out = new Set<string>();
  const one = (t: string) => {
    const dot = t.lastIndexOf("."), comma = t.lastIndexOf(",");
    if (dot >= 0 && comma >= 0) { const dec = Math.max(dot, comma); out.add(t.slice(0, dec).replace(/[.,]/g, "") + "." + t.slice(dec + 1)); return; }
    const sep = dot >= 0 ? "." : comma >= 0 ? "," : null;
    if (!sep) { out.add(t); return; }
    const parts = t.split(sep);
    if (parts.length === 2) { out.add(`${parts[0]}.${parts[1]}`); if (parts[1].length === 3) out.add(parts.join("")); }
    else if (parts.slice(1).every((p) => p.length === 3)) out.add(parts.join(""));
  };
  one(token.replace(/[' ]/g, ""));
  for (const piece of token.split(" ")) if (piece) one(piece.replace(/'/g, ""));
  return [...out].filter((r) => /^\d+(?:\.\d+)?$/.test(r));
}

/** Whether `quote` prints the amount `minor` at exponent `e`. */
export function amountInQuote(minor: bigint, e: number, quote: string): boolean {
  for (const t of norm(quote).matchAll(/\d(?:[\d.,' ]*\d)?/g)) {
    for (const r of readings(t[0])) {
      const frac = r.split(".")[1] ?? "";
      if (frac.replace(/0+$/, "").length <= e && decimalToMinor(r, e) === minor) return true;
    }
  }
  return false;
}

export const SYMBOLS: Readonly<Record<string, readonly string[]>> = {
  GBP: ["£"], EUR: ["€"], INR: ["₹"], KRW: ["₩"], TRY: ["₺"], ILS: ["₪"], NGN: ["₦"], PHP: ["₱"], UAH: ["₴"], VND: ["₫"],
  THB: ["฿"], PLN: ["zł"], USD: ["us$"], AUD: ["a$", "au$"], CAD: ["c$", "ca$"], NZD: ["nz$"], HKD: ["hk$"], SGD: ["s$"],
  BRL: ["r$"], MXN: ["mx$"],
};
const BY_REGION: Record<string, Record<string, string>> = {
  "$": { US: "USD", CA: "CAD", AU: "AUD", NZ: "NZD", SG: "SGD", HK: "HKD", MX: "MXN" },
  "¥": { JP: "JPY", CN: "CNY" },
  "kr": { SE: "SEK", NO: "NOK", DK: "DKK", IS: "ISK" },
};

/** Whether the source shows the currency: its ISO code, an unambiguous symbol, or a shared symbol ("$", "¥", "kr")
 *  that the locale's region settles. */
export function currencyEvidenced(currency: string, haystack: string | null, locale: string): boolean {
  if (haystack === null) return true;
  if (new RegExp(`(?:^|[^a-z])${currency.toLowerCase()}(?:[^a-z]|$)`).test(haystack)) return true;
  if ((SYMBOLS[currency] ?? []).some((s) => haystack.includes(s))) return true;
  const r = region(locale);
  for (const [symbol, map] of Object.entries(BY_REGION)) {
    const shown = symbol === "kr" ? /(?:^|[^a-z])kr\.?(?:[^a-z]|$)/.test(haystack) : haystack.includes(symbol);
    if (shown && r && map[r] === currency) return true;
  }
  return false;
}

/** A canonical IANA zone, or null (as parse-receipt's booking validation reads one). */
export function ianaZone(value: unknown): string | null {
  if (typeof value !== "string") return null;
  const id = value.trim();
  if (id.length > 64 || !/^[A-Za-z][A-Za-z0-9_+-]*(?:\/[A-Za-z0-9_+-]+){0,2}$/.test(id)) return null;
  try { return new Intl.DateTimeFormat("en-US", { timeZone: id }).resolvedOptions().timeZone; } catch { return null; }
}

/** The UTC instant of a local date and time in `zone`, in ms. */
function instant(date: string, time: string, zone: string): number {
  const local = Date.parse(`${date}T${time}:00Z`);
  const parts = new Intl.DateTimeFormat("en-GB", { timeZone: zone, hourCycle: "h23", year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit" })
    .formatToParts(new Date(local));
  const g = (t: string) => parts.find((p) => p.type === t)?.value ?? "00";
  const shown = Date.parse(`${g("year")}-${g("month")}-${g("day")}T${g("hour")}:${g("minute")}:00Z`);
  return local - (shown - local);
}

// ---------------------------------------------------------------- field readers

type Window = [number, number] | null;
function windowAround(capturedDay: string | null, before: number, after: number): Window {
  const day = capturedDay ? epochDay(capturedDay) : null;
  return day === null ? null : [day - before, day + after];
}

function dateField(c: Collector, path: string, value: unknown, quote: unknown, window: Window): string | null {
  if (blank(value)) return null;
  const day = epochDay(typeof value === "string" ? value.trim() : null);
  if (day === null) return abstain(c, path, "invalid");
  if (window && (day < window[0] || day > window[1])) return abstain(c, path, "out_of_range");
  const said = quoteOf(c, quote);
  if (said === null) return abstain(c, path, "no_evidence");
  const iso = (value as string).trim(), q = whole(c, said, (t) => dateInQuote(iso, t, c.ctx.locale));
  if (q === null) return abstain(c, path, "inconsistent");
  keep(c, path, q);
  return iso;
}

function timeField(c: Collector, path: string, value: unknown, quote: unknown): string | null {
  if (blank(value)) return null;
  const t = typeof value === "string" ? value.trim() : "";
  if (!/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(t)) return abstain(c, path, "invalid");
  const said = quoteOf(c, quote);
  if (said === null) return abstain(c, path, "no_evidence");
  const q = whole(c, said, (text) => timeInQuote(t, text));
  if (q === null) return abstain(c, path, "inconsistent");
  keep(c, path, q);
  return t;
}

function currencyField(c: Collector, path: string, value: unknown, printed: { amount?: unknown; quote?: unknown } = {}): string | null {
  const settled = settledCurrency(c, value, printed);
  if (settled) { keep(c, path, settled); return settled; }
  if (blank(value)) return null;
  const code = typeof value === "string" && /^[A-Za-z]{3}$/.test(value.trim()) ? validCurrency(value) : null;
  if (!code) return abstain(c, path, "invalid");
  if (!currencyEvidenced(code, c.ctx.haystack, c.ctx.locale)) return abstain(c, path, "no_evidence");
  keep(c, path, code);
  return code;
}

/** The currency by what is printed beside the amount, which V1 doesn't look at. */
function settledCurrency(c: Collector, value: unknown, { amount, quote }: { amount?: unknown; quote?: unknown }): string | null {
  const { page } = c.ctx;
  if (!page || typeof value !== "string" || typeof amount !== "number" || !Number.isFinite(amount) || amount <= 0 || String(amount).includes("e")) return null;
  const said = quoteOf(c, quote);
  return said && page.currency(value, said, String(amount));
}

const MAX_MINOR = 1_000_000_000n;
function amountField(c: Collector, path: string, amount: unknown, quote: unknown, e: number | null): number | null {
  if (amount === null || amount === undefined) return null;
  if (typeof amount !== "number" || !Number.isFinite(amount) || amount < 0 || String(amount).includes("e")) return abstain(c, path, "invalid");
  if (e === null) return abstain(c, path, "inconsistent");
  const minor = decimalToMinor(String(amount), e);
  if (minor > MAX_MINOR) return abstain(c, path, "out_of_range");
  const said = quoteOf(c, quote);
  if (said === null) return abstain(c, path, "no_evidence");
  const q = whole(c, said, (t) => amountInQuote(minor, e, t));
  if (q === null) return abstain(c, path, "inconsistent");
  keep(c, path, q);
  return Number(minor);
}

function finish<D>(c: Collector, draft: D | null): Validated<D> {
  const flags = [...new Set<Flag>([...c.ctx.flags, ...(c.ctx.haystack === null ? ["unverifiable_source" as Flag] : [])])];
  const level: Validation["level"] = draft === null ? "none" : c.ctx.haystack === null ? "unverifiable"
    : c.abstained.length === 0 && c.issues.length === 0 ? "verified" : "partial";
  const totals = (c as Collector & { totals?: "ok" | "mismatch" | "unchecked" }).totals;
  return { draft, evidence: draft === null ? {} : c.evidence, validation: { level, abstained: c.abstained, issues: c.issues, checks: totals ? { totals } : {}, flags } };
}

/** A draft rejected whole (a reply that isn't JSON of the schema, a tool call, a cut-off reply): nothing is kept. */
export const rejected = <D>(ctx: ValidationContext, issue: { code: IssueCode; path?: string }): Validated<D> => {
  const c = collector(ctx);
  c.issues.push(issue);
  return finish<D>(c, null);
};

// ---------------------------------------------------------------- domains

const BOOKING_PAST_DAYS = 400, BOOKING_FUTURE_DAYS = 1100;

function endpoint(c: Collector, raw: Record<string, unknown>, window: Window): Endpoint | null {
  const date = dateField(c, "date", raw.date, raw.quote, window);
  // A printed time stands on its own quote: an arrival often prints its time and not its date.
  const time = timeField(c, "time", raw.time, raw.quote);
  const place = verbatim(c, "place", raw.place, 300);
  let zone: string | null = null;
  if (!blank(raw.time_zone)) {
    zone = ianaZone(raw.time_zone);
    if (zone === null) abstain(c, "time_zone", "invalid");
    else if (place === null) zone = abstain(c, "time_zone", "no_evidence");
    else keep(c, "time_zone", place);
  }
  // S2-10: a deterministic parser may print a time's UTC offset; it is kept only on a quote that prints it (a model's reply
  // can't carry one: its schema has no such key).
  let utc_offset: string | undefined;
  if (time !== null && typeof raw.offset === "string" && raw.offset !== "") {
    const q = quoteOf(c, raw.quote);
    if (UTC_OFFSET.test(raw.offset) && q !== null && norm(q).includes(norm(raw.offset))) { utc_offset = raw.offset; keep(c, "utc_offset", q); }
    else abstain(c, "utc_offset", q === null ? "no_evidence" : "invalid");
  }
  if (date === null && time === null && place === null && zone === null) return null;
  return utc_offset ? { date, time, place, time_zone: zone, utc_offset } : { date, time, place, time_zone: zone };
}

const UTC_OFFSET = /^[+-](?:[01]\d|2[0-3]):[0-5]\d$/;
/** The offset in "+01:00" form as minutes east of UTC. */
const offsetMinutes = (o: string) => (o.startsWith("-") ? -1 : 1) * (Number(o.slice(1, 3)) * 60 + Number(o.slice(4, 6)));
/** A raw booking draft without the parsers' `offset` keys, which the model's schema doesn't have. */
function withoutOffsets(raw: unknown): unknown {
  if (!isObject(raw) || !Array.isArray(raw.bookings)) return raw;
  const strip = (e: unknown) => { if (!isObject(e) || !("offset" in e)) return e; const { offset: _offset, ...rest } = e; return rest; };
  return { ...raw, bookings: raw.bookings.map((b) => (isObject(b) ? { ...b, start: strip(b.start), end: strip(b.end) } : b)) };
}

function bookingItem(c: Collector, raw: Record<string, unknown>, window: Window): BookingItem | null {
  const kind = raw.kind as BookingItem["kind"];
  const title = verbatim(c, "title", raw.title, 200);
  const reference = code(c, "reference", raw.reference, 40);
  const number = code(c, "number", raw.number, 12);
  const sc = collector(c.ctx), ec = collector(c.ctx);
  const start = endpoint(sc, raw.start as Record<string, unknown>, window);
  let end = endpoint(ec, raw.end as Record<string, unknown>, window);
  merge(c, sc, "start");
  merge(c, ec, "end");
  const p = raw.price as Record<string, unknown>;
  const currency = currencyField(c, "price.currency", p.currency, p);
  const amount = amountField(c, "price.amount_minor", p.amount, p.quote, currency ? exponent(currency) : null);
  const price: Money | null = currency !== null && amount !== null ? { amount_minor: amount, currency } : null;
  if (!price && (currency !== null || amount !== null)) {
    delete c.evidence["price.currency"]; delete c.evidence["price.amount_minor"];
    abstain(c, "price", "inconsistent");
  }
  if (!(reference || number || (title && start?.date))) return null;
  if (start?.date && end?.date) {
    let before = end.date < start.date;
    if (!before && start.time && end.time) {
      if (start.utc_offset && end.utc_offset) {
        before = Date.parse(`${end.date}T${end.time}:00Z`) - offsetMinutes(end.utc_offset) * 60_000
          < Date.parse(`${start.date}T${start.time}:00Z`) - offsetMinutes(start.utc_offset) * 60_000;
      } else if (start.time_zone && end.time_zone) before = instant(end.date, end.time, end.time_zone) < instant(start.date, start.time, start.time_zone);
      else if (kind !== "flight" && end.date === start.date) before = end.time < start.time;
    }
    if (before) {
      c.issues.push({ code: "end_before_start", path: "end" });
      for (const k of Object.keys(c.evidence)) if (k.startsWith("end.")) delete c.evidence[k];
      end = null;
    }
  }
  return { kind, title, reference, number, start, end, price };
}

function validateBooking(raw: Record<string, unknown>, ctx: ValidationContext): Validated<BookingDraft> {
  const c = collector(ctx);
  let entries = raw.bookings as Record<string, unknown>[];
  if (entries.length > LIMITS.bookings) { c.issues.push({ code: "too_many", path: "bookings" }); entries = entries.slice(0, LIMITS.bookings); }
  const window = windowAround(ctx.capturedDay, BOOKING_PAST_DAYS, BOOKING_FUTURE_DAYS);
  const bookings: BookingItem[] = [];
  for (const entry of entries) {
    const ic = collector(ctx);
    const item = bookingItem(ic, entry, window);
    if (!item) { c.abstained.push({ path: "bookings", reason: "low_evidence" }); continue; }
    merge(c, ic, `bookings[${bookings.length}]`);
    bookings.push(item);
  }
  return finish(c, bookings.length ? { bookings } : null);
}

const RECEIPT_PAST_DAYS = 730, RECEIPT_FUTURE_DAYS = 1;

function validateReceipt(raw: Record<string, unknown>, ctx: ValidationContext): Validated<ReceiptDraft> {
  const c = collector(ctx) as Collector & { totals?: "ok" | "mismatch" | "unchecked" };
  const merchant = verbatim(c, "merchant", raw.merchant, 200);
  const date = raw.date as Record<string, unknown>;
  const purchased_on = dateField(c, "purchased_on", date.value, date.quote, windowAround(ctx.capturedDay, RECEIPT_PAST_DAYS, RECEIPT_FUTURE_DAYS));
  const currency = currencyField(c, "currency", raw.currency, raw.total as Record<string, unknown>);
  const e = currency ? exponent(currency) : null;
  const total = raw.total as Record<string, unknown>, savings = raw.savings as Record<string, unknown>;
  const total_minor = amountField(c, "total_minor", total.amount, total.quote, e);
  const savings_minor = amountField(c, "savings_minor", savings.amount, savings.quote, e);

  let lines = raw.items as Record<string, unknown>[];
  if (lines.length > LIMITS.receiptItems) { c.issues.push({ code: "too_many", path: "items" }); lines = lines.slice(0, LIMITS.receiptItems); }
  const items: ReceiptDraft["items"] = [];
  for (const line of lines) {
    const ic = collector(ctx);
    const q = quoteOf(ic, line.quote);
    const name = q === null ? abstain(ic, "name", "no_evidence") : verbatim(ic, "name", line.name, 300);
    // The name must be on the quoted line too, so a name and a price from different lines can't pair up.
    const named = name !== null && q !== null && norm(q).includes(norm(name)) ? name : name === null ? null : abstain(ic, "name", "inconsistent");
    const amount = q === null ? null : amountField(ic, "total_minor", line.amount, q, e);
    if (named === null || amount === null) { c.abstained.push({ path: "items", reason: amount === null && named !== null ? "no_evidence" : "low_evidence" }); continue; }
    let quantity: number | null = null;
    if (line.quantity !== null) {
      const n = line.quantity as number;
      if (n >= 1 && n <= 999 && new RegExp(`(?<![\\d.,])${n}(?![\\d.,])`).test(norm(q!))) quantity = n; else abstain(ic, "quantity", "no_evidence");
    }
    if (quantity !== null) keep(ic, "quantity", q!);
    merge(c, ic, `items[${items.length}]`);
    items.push({ name: named, quantity, total_minor: amount });
  }

  const adjustments = readAdjustments(c, raw.adjustments, e);
  if (total_minor !== null && items.length > 0) {
    c.totals = totalsAddUp(total_minor, items, savings_minor, adjustments) ? "ok" : "mismatch";
    if (c.totals === "mismatch") c.issues.push({ code: "totals_mismatch", path: "total_minor" });
  } else c.totals = "unchecked";

  // A restaurant bill or a shop's receipt: the model's reading, made a restaurant bill by an evidenced service charge or tip.
  let kind: ReceiptDraft["kind"] = raw.kind === "shop" || raw.kind === "restaurant" ? raw.kind : undefined;
  if (adjustments.some((a) => a.kind === "service" || a.kind === "tip")) kind = "restaurant";

  const anchored = [merchant !== null, purchased_on !== null, total_minor !== null, items.length > 0].filter(Boolean).length >= 2;
  const draft: ReceiptDraft = { merchant, purchased_on, currency, total_minor, savings_minor, items };
  if (kind) draft.kind = kind;
  if (adjustments.length) draft.adjustments = adjustments;
  return finish(c, anchored ? draft : null);
}

// ---------------------------------------------------------------- receipt adjustments (S2-09)

/** The words a printed adjustment line must hold for its kind, on normalised text: a total line can't pass as a service
 *  charge, nor a purchase as a discount. */
export const ADJUSTMENT_CUES: Readonly<Record<AdjustmentKind, RegExp>> = {
  service: /\b(?:service|serv\.? ch(?:a?r?ge?)?|servizio|servicio|bedienung)\b/u,
  tip: /\b(?:tip|tips|gratuity|gratuities|pourboire|trinkgeld|propina|mancia)\b/u,
  tax_added: /\b(?:tax|taxes|vat|tva|iva|mwst|gst|hst|pst|sales tax)\b/u,
  tax_included: /\b(?:tax|taxes|vat|tva|iva|mwst|gst|hst|pst)\b/u,
  fee: /\b(?:fee|fees|charge|surcharge|cover|covers|deposit|bag|bags|delivery|packaging|container|corkage)\b/u,
  discount: /\b(?:discount|discounts|promo|promotion|offer|voucher|coupon|saving|savings|reduction|off|deal)\b/u,
  rounding: /\b(?:round|rounding|rounded|rnd)\b/u,
};
/** The largest rounding a receipt prints: under one major unit (99p; 99 for a currency without minor units). */
const maxRounding = (e: number) => 10 ** Math.max(e, 2) - 1;

/** The printed adjustment lines, each with an exact quote that names its kind and prints its amount. Only a rounding may
 *  be negative, and only when the quote prints the minus. A line without evidence is dropped and listed as abstained. */
function readAdjustments(c: Collector, raw: unknown, e: number | null): Adjustment[] {
  if (!Array.isArray(raw)) return [];
  let list = raw as Record<string, unknown>[];
  if (list.length > LIMITS.adjustments) { c.issues.push({ code: "too_many", path: "adjustments" }); list = list.slice(0, LIMITS.adjustments); }
  const out: Adjustment[] = [];
  for (const a of list) {
    const ac = collector(c.ctx);
    const kind = a.kind as AdjustmentKind;
    const q = quoteOf(ac, a.quote);
    if (q === null) { c.abstained.push({ path: "adjustments", reason: "no_evidence" }); continue; }
    if (!ADJUSTMENT_CUES[kind].test(norm(q))) { c.abstained.push({ path: "adjustments", reason: "inconsistent" }); continue; }
    const negative = typeof a.amount === "number" && a.amount < 0;
    const minus = /-\s*\p{Sc}?\s*\d/u.test(norm(q));
    if (negative && (kind !== "rounding" || !minus)) { c.abstained.push({ path: "adjustments", reason: "invalid" }); continue; }
    // A rounding printed with a minus takes money off: read as a positive amount, it would add it.
    if (kind === "rounding" && !negative && minus) { c.abstained.push({ path: "adjustments", reason: "inconsistent" }); continue; }
    const amount = amountField(ac, "amount_minor", negative ? -(a.amount as number) : a.amount, q, e);
    if (amount === null) { c.abstained.push({ path: "adjustments", reason: ac.abstained[0]?.reason ?? "no_evidence" }); continue; }
    if (kind === "rounding" && amount > maxRounding(e ?? 2)) { c.abstained.push({ path: "adjustments", reason: "out_of_range" }); continue; }
    merge(c, ac, `adjustments[${out.length}]`);
    out.push({ kind, amount_minor: negative ? -amount : amount });
  }
  return out;
}

/**
 * Whether a receipt's lines add up to its printed total: the items, less the savings, plus a service charge, a tip, tax
 * added on top and any fee, less a discount on the whole receipt, plus or minus a rounding. Tax already inside the prices
 * changes nothing. A discount printed both as savings and as a discount line is counted once.
 */
export function totalsAddUp(total: number, items: { total_minor: number }[], savings: number | null, adjustments: Adjustment[]): boolean {
  const lines = items.reduce((s, i) => s + i.total_minor, 0) - (savings ?? 0);
  let added = 0, discounts = 0;
  for (const a of adjustments) {
    if (a.kind === "discount") discounts += a.amount_minor;
    else if (a.kind !== "tax_included") added += a.amount_minor;
  }
  if (lines + added - discounts === total) return true;
  return savings !== null && discounts > 0 && savings === discounts && lines + added === total;
}

function validateRecipe(raw: Record<string, unknown>, ctx: ValidationContext): Validated<RecipeDraft> {
  const c = collector(ctx);
  const title = verbatim(c, "title", raw.title, 300);
  const s = raw.servings as Record<string, unknown>;
  let servings: number | null = null;
  if (s.value !== null) {
    const n = s.value as number;
    const q = quoteOf(c, s.quote);
    if (n < 1 || n > 1000) abstain(c, "servings", "out_of_range");
    else if (q === null) abstain(c, "servings", "no_evidence");
    else if (!new RegExp(`(?<!\\d)${n}(?!\\d)`).test(norm(q))) abstain(c, "servings", "inconsistent");
    else { servings = n; keep(c, "servings", q); }
  }
  const lines = (field: "ingredients" | "steps") => {
    let list = raw[field] as string[];
    if (list.length > LIMITS.recipeLines) { c.issues.push({ code: "too_many", path: field }); list = list.slice(0, LIMITS.recipeLines); }
    const out: string[] = [];
    for (const v of list) {
      const lc = collector(ctx);
      const kept = verbatim(lc, "x", v, 2000);
      if (kept === null) { if (!blank(v)) c.abstained.push({ path: field, reason: lc.abstained[0]?.reason ?? "no_evidence" }); continue; }
      keep(c, `${field}[${out.length}]`, kept);
      out.push(kept);
    }
    return out;
  };
  const ingredients = lines("ingredients"), steps = lines("steps");
  return finish(c, title !== null && (ingredients.length > 0 || steps.length > 0) ? { title, servings, ingredients, steps } : null);
}

function validateLink(raw: Record<string, unknown>, ctx: ValidationContext): Validated<LinkDraft> {
  const c = collector(ctx);
  const title = verbatim(c, "title", raw.title, 500);
  const description = verbatim(c, "description", raw.description, 500);
  const p = raw.place as Record<string, unknown>;
  let kind = raw.kind as LinkDraft["kind"];
  let place: LinkDraft["place"] = null;
  if (kind === "place") {
    const name = verbatim(c, "place.name", p.name, 200);
    const address = verbatim(c, "place.address", p.address, 500), city = verbatim(c, "place.city", p.city, 100), country = verbatim(c, "place.country", p.country, 100);
    // S2-09: the kind of place, a label (not a printed value), kept only with the place.
    const category = typeof p.category === "string" && (PLACE_CATEGORIES as readonly string[]).includes(p.category) ? p.category as PlaceCategory : null;
    if (name !== null) place = category ? { name, address, city, country, category } : { name, address, city, country };
    else {
      for (const k of Object.keys(c.evidence)) if (k.startsWith("place.")) delete c.evidence[k];
      if (address !== null || city !== null || country !== null) abstain(c, "place", "low_evidence");
      kind = "link";
    }
  } else if (["name", "address", "city", "country"].some((k) => !blank(p[k]))) abstain(c, "place", "inconsistent");
  return finish(c, title !== null || place !== null ? { kind, url: ctx.url, title, description, place } : null);
}

// ---------------------------------------------------------------- the remaining domains (S2-09)

/** Whether `quote` prints the number `n` ("12", "1.5", "1,5"). */
function numberInQuote(n: number, quote: string): boolean {
  for (const t of norm(quote).matchAll(/(?<![\d.,])\d+(?:[.,]\d+)?(?![\d.,]*\d)/g)) if (Number(t[0].replace(",", ".")) === n) return true;
  return false;
}

/**
 * A shopping list: each item's name as printed. A quantity or a unit is kept only when the item's own printed line (its
 * quote, which holds the name) prints it. The same name twice (case and accents aside) is kept once, so the device's
 * dedupe against the target list starts from a clean list.
 */
function validateShoppingList(raw: Record<string, unknown>, ctx: ValidationContext): Validated<ShoppingListDraft> {
  const c = collector(ctx);
  const title = verbatim(c, "title", raw.title, 200);
  let list = raw.items as Record<string, unknown>[];
  if (list.length > LIMITS.listItems) { c.issues.push({ code: "too_many", path: "items" }); list = list.slice(0, LIMITS.listItems); }
  const items: ShoppingListDraft["items"] = [];
  const seen = new Set<string>();
  for (const it of list) {
    const ic = collector(ctx);
    const name = verbatim(ic, "name", it.name, 200);
    if (name === null) { if (!blank(it.name)) c.abstained.push({ path: "items", reason: ic.abstained[0]?.reason ?? "no_evidence" }); continue; }
    if (seen.has(norm(name))) continue;
    seen.add(norm(name));
    const q = quoteOf(ic, it.quote);
    const line = q !== null && norm(q).includes(norm(name)) ? q : null;
    let quantity: number | null = null;
    if (it.quantity !== null) {
      const n = it.quantity as number;
      if (line !== null && n > 0 && n <= 9999 && numberInQuote(n, line)) { quantity = n; keep(ic, "quantity", line); }
      else abstain(ic, "quantity", line === null ? "no_evidence" : "inconsistent");
    }
    let unit: string | null = null;
    if (!blank(it.unit)) {
      const u = cleanText(String(it.unit)).trim();
      if (line !== null && u.length <= 20 && /^[\p{L}.]+$/u.test(u) && new RegExp(`(?:^|[^\\p{L}])${escapeRe(norm(u))}(?:[^\\p{L}]|$)`, "u").test(norm(line))) {
        unit = u; keep(ic, "unit", line);
      } else abstain(ic, "unit", line === null ? "no_evidence" : "inconsistent");
    }
    merge(c, ic, `items[${items.length}]`);
    items.push({ name, quantity, unit });
  }
  return finish(c, items.length ? { title, items } : null);
}

const INVOICE_PAST_DAYS = 730, INVOICE_FUTURE_DAYS = 1, DUE_PAST_DAYS = 400, DUE_FUTURE_DAYS = 400;
/** A printed line that says an invoice is settled. "To be paid", "unpaid" and "please pay" are not. */
const PAID = /\b(?:paid in full|fully paid|payment received|received with thanks|thank you for your payment|status:? paid|invoice paid|paid on|paid by|paid with|settled)\b|^paid\b/u;
const NOT_PAID = /\b(?:unpaid|not paid|not yet paid|to be paid|please pay|payable|overdue|outstanding)\b/u;

/**
 * An invoice: its supplier as printed, its number, dates and amounts each on an exact quote. `paid` needs a printed line
 * that says so (and nothing left to pay); `due` needs an amount to pay or a due date; anything else is `unknown`, which
 * the policy reviews like any invoice.
 */
function validateInvoice(raw: Record<string, unknown>, ctx: ValidationContext): Validated<InvoiceDraft> {
  const c = collector(ctx);
  const supplier = verbatim(c, "supplier", raw.supplier, 200);
  const reference = code(c, "reference", raw.reference, 40);
  const issued = raw.issued as Record<string, unknown>, due = raw.due as Record<string, unknown>;
  const issued_on = dateField(c, "issued_on", issued.value, issued.quote, windowAround(ctx.capturedDay, INVOICE_PAST_DAYS, INVOICE_FUTURE_DAYS));
  const due_on = dateField(c, "due_on", due.value, due.quote, windowAround(ctx.capturedDay, DUE_PAST_DAYS, DUE_FUTURE_DAYS));
  const currency = currencyField(c, "currency", raw.currency, raw.total as Record<string, unknown>);
  const e = currency ? exponent(currency) : null;
  const total = raw.total as Record<string, unknown>, owed = raw.amount_due as Record<string, unknown>;
  const total_minor = amountField(c, "total_minor", total.amount, total.quote, e);
  const amount_due_minor = amountField(c, "amount_due_minor", owed.amount, owed.quote, e);
  let status: InvoiceDraft["status"] = "unknown";
  if (raw.status === "paid") {
    const q = quoteOf(c, raw.status_quote);
    if (q !== null && PAID.test(norm(q)) && !NOT_PAID.test(norm(q)) && !(amount_due_minor !== null && amount_due_minor > 0)) { status = "paid"; keep(c, "status", q); }
    else abstain(c, "status", q === null ? "no_evidence" : "inconsistent");
  } else if (raw.status === "due") {
    if ((amount_due_minor !== null && amount_due_minor > 0) || due_on !== null) status = "due";
    else abstain(c, "status", "no_evidence");
  }
  const anchored = supplier !== null && (total_minor !== null || amount_due_minor !== null);
  return finish(c, anchored ? { supplier, reference, issued_on, due_on, currency, total_minor, amount_due_minor, status } : null);
}

const VALIDATORS: { [K in ExtractDomain]: (raw: Record<string, unknown>, ctx: ValidationContext) => Validated<DomainDraft> } = {
  booking: validateBooking, receipt: validateReceipt, recipe: validateRecipe, link: validateLink,
  shopping_list: validateShoppingList, invoice: validateInvoice,
};

/** Validates a raw draft (a model's reply, already parsed, or a deterministic parser's output) for `domain`. */
export function validateDraft(domain: ExtractDomain, raw: unknown, ctx: ValidationContext): Validated<DomainDraft> {
  const bad = conforms(domain === "booking" ? withoutOffsets(raw) : raw, SCHEMAS[domain]);
  if (bad) return rejected(ctx, bad);
  return VALIDATORS[domain](raw as Record<string, unknown>, ctx);
}

// ---------------------------------------------------------------- change notices (S2-03, reconcile.ts)

export const CHANGE_KINDS = ["amendment", "cancellation", "refund"] as const;
export type ChangeKind = (typeof CHANGE_KINDS)[number];
/** A validated change notice. `statement` is the printed sentence that says what happened (it holds a cue of `kind`);
 *  every reference, number, amount and date rests on evidence like any other field. */
export type ChangeDraft = {
  kind: ChangeKind;
  references: string[];
  statement: string;
  cancellation: { scope: "all" | "part" | "unknown"; numbers: string[] } | null;
  refund: { amount_minor: number; currency: string; refunded_on: string | null } | null;
};

/**
 * Printed words that say a booking or an order was changed, cancelled or refunded, matched on normalised text (`norm`).
 * Narrow on purpose: a confirmation's "free cancellation until", "cancellation policy", "change your booking online",
 * "non-refundable" or "return within 28 days for a refund" is not a notice.
 */
export const CHANGE_CUES: Readonly<Record<ChangeKind, RegExp>> = {
  cancellation: new RegExp([
    String.raw`\b(?:has|have) been cancell?ed\b`,
    String.raw`\b(?:is|was|are|were) (?:now )?cancell?ed\b`,
    String.raw`\b(?:booking|reservation|ticket|tickets|order|flight|train|journey|stay|event|performance|trip) (?:is |was |has been )?cancell?ed\b`,
    String.raw`\bcancell?ation (?:confirm(?:ed|ation)|notice)\b`,
    String.raw`\bwe(?: have|'ve)? cancell?ed\b`,
    String.raw`\bwill not (?:go ahead|take place|run)\b`,
  ].join("|"), "u"),
  refund: new RegExp([
    String.raw`\brefund(?:ed)?\s*(?::|of\b|amount\b|total\b)`,
    String.raw`\b(?:has|have) been refunded\b`,
    String.raw`\brefunded in full\b`,
    String.raw`\bwe(?: have|'ve)? refunded\b`,
    String.raw`\brefund (?:issued|processed|confirm(?:ed|ation)|due)\b`,
    String.raw`\b(?:full|partial) refund\b`,
  ].join("|"), "u"),
  amendment: new RegExp([
    String.raw`\b(?:booking|reservation|itinerary|schedule|flight|train|journey|stay|event|performance|order|time|times|date|dates) (?:has been |have been |was |were |is )?(?:amended|changed|updated|rescheduled|moved)\b`,
    String.raw`\b(?:has|have) been (?:amended|changed|updated|rescheduled|moved)\b`,
    String.raw`\bamend(?:ed|ment)\b`,
    String.raw`\bschedule change\b`,
    String.raw`\breplaces? your (?:earlier|previous|original)\b`,
    String.raw`\bnew (?:departure|arrival|check-?in|check-?out|start) (?:time|date)\b`,
    String.raw`\brescheduled\b`,
  ].join("|"), "u"),
};

/** A condition: "if your event is" / "cancelled" is what may happen, and only the two lines together say so. */
const CONDITION = /\b(?:if|unless|should|when|whenever|once|until|may|might|can|could|in case)\b/u;

/** The lines of `text` a cue is looked for in: each as printed, then the sentences that run over several (prompts.ts
 *  `unwrappedLines`), but for conditions. Lines that read as instructions to a model are skipped: an injected line can't
 *  make a notice. */
export function noticeLines(text: string | null): string[] {
  const lines = (text ?? "").split(/\r\n|\r|\n|\f/u).map((l) => l.trim()).filter((l) => l && !suspectLine(l));
  const printed = new Set(lines);
  return [...lines, ...unwrappedLines(text).filter((l) => !printed.has(l) && !CONDITION.test(norm(l)))];
}

/** The change kinds `text` prints a cue for, strongest first (a cancellation, then a refund, then an amendment). */
export function changeCues(text: string | null): ChangeKind[] {
  const lines = noticeLines(text).map(norm);
  return (["cancellation", "refund", "amendment"] as const).filter((k) => lines.some((l) => CHANGE_CUES[k].test(l)));
}

const REFUND_PAST_DAYS = 730, REFUND_FUTURE_DAYS = 1;

/**
 * Validates a change notice (a model's `change` reply, or reconcile.ts's deterministic reading of one). Nothing is kept
 * without evidence: the statement must be an exact quote from the source that holds a cue of its kind, so a notice
 * whose wording doesn't say it was changed, cancelled or refunded is no notice (draft null). References and flight or
 * train numbers must be printed; a refund's amount and currency must be in a printed refund line.
 */
export function validateChange(raw: unknown, ctx: ValidationContext): Validated<ChangeDraft> {
  const bad = conforms(raw, CHANGE_SCHEMA);
  if (bad) return rejected(ctx, bad);
  const r = raw as Record<string, unknown>;
  const c = collector(ctx);
  if (r.kind === "none") return finish<ChangeDraft>(c, null);
  const kind = r.kind as ChangeKind;
  const statement = quoteOf(c, r.statement);
  if (statement === null) { abstain(c, "statement", "no_evidence"); return finish<ChangeDraft>(c, null); }
  if (!CHANGE_CUES[kind].test(norm(statement))) { abstain(c, "statement", "inconsistent"); return finish<ChangeDraft>(c, null); }
  keep(c, "statement", statement);

  const references: string[] = [];
  for (const v of (r.references as unknown[]).slice(0, 10)) {
    const ref = code(c, `references[${references.length}]`, v, 40);
    if (ref !== null && !references.includes(ref)) references.push(ref);
  }

  const cx = r.cancellation as { scope: "all" | "part" | "unknown"; numbers: unknown[] };
  let cancellation: ChangeDraft["cancellation"] = null;
  if (kind === "cancellation") {
    const numbers: string[] = [];
    for (const v of cx.numbers.slice(0, 20)) {
      const n = code(c, `cancellation.numbers[${numbers.length}]`, v, 12);
      if (n !== null && !numbers.includes(n)) numbers.push(n);
    }
    cancellation = { scope: cx.scope, numbers };
  } else if (cx.scope !== "unknown" || cx.numbers.length > 0) abstain(c, "cancellation", "inconsistent");

  const rf = r.refund as Record<string, unknown>;
  let refund: ChangeDraft["refund"] = null;
  const printed = !blank(rf.amount) || !blank(rf.currency) || !blank(rf.quote);
  if (printed && kind === "amendment") abstain(c, "refund", "inconsistent");
  else if (printed) {
    const quote = quoteOf(c, rf.quote);
    if (quote === null) abstain(c, "refund", "no_evidence");
    else if (!CHANGE_CUES.refund.test(norm(quote))) abstain(c, "refund", "inconsistent");
    else {
      const currency = currencyField(c, "refund.currency", rf.currency);
      const amount = amountField(c, "refund.amount_minor", rf.amount, quote, currency ? exponent(currency) : null);
      const d = rf.date as Record<string, unknown>;
      const refunded_on = dateField(c, "refund.refunded_on", d.value, d.quote, windowAround(ctx.capturedDay, REFUND_PAST_DAYS, REFUND_FUTURE_DAYS));
      if (currency !== null && amount !== null && amount > 0) refund = { amount_minor: amount, currency, refunded_on };
      else {
        for (const k of Object.keys(c.evidence)) if (k.startsWith("refund.")) delete c.evidence[k];
        abstain(c, "refund", "inconsistent");
      }
    }
  }
  return finish(c, { kind, references, statement, cancellation, refund });
}
