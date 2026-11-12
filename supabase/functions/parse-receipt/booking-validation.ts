/** Validates a booking request and Claude's booking JSON (docs/plans/designs/M9b-bookings-ics-offline.md 1.4, 1.6). */
import { decimalToMinor, exponent, validCurrency } from "../_shared/money.ts";
import { cleanText, cutCodePoints } from "../_shared/notice-text.ts";
import { RequestValidationError } from "./validation.ts";

export interface BookingBody {
  mode: "booking"; text?: string; imageBase64?: string; pdfBase64?: string; today: string;
  locale?: string; tripStart?: string; tripEnd?: string;
}

const MAX_TEXT_CHARS = 20_000;
const MIN_TEXT_CHARS = 20;
const MAX_IMAGE_CHARS = 6_900_000;
const MAX_PDF_CHARS = 6_000_000;
const MAX_TRIP_DAYS = 400;

export const object = (value: unknown): value is Record<string, unknown> =>
  value !== null && typeof value === "object" && !Array.isArray(value);

/** A real Gregorian YYYY-MM-DD as epoch days, else null. */
export function epochDay(value: unknown): number | null {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return null;
  const parsed = new Date(`${value}T00:00:00Z`);
  return Number.isFinite(parsed.getTime()) && parsed.toISOString().slice(0, 10) === value ? parsed.getTime() / 86_400_000 : null;
}

/** Everything here happens before any reservation. [body] already has mode "booking". */
export function validateBookingBody(body: Record<string, unknown>): BookingBody {
  for (const key of ["text", "imageBase64", "pdfBase64"]) {
    if (body[key] !== undefined && typeof body[key] !== "string") throw new RequestValidationError(422, `${key} must be a string`);
  }
  const raw = { text: body.text as string | undefined, image: body.imageBase64 as string | undefined, pdf: body.pdfBase64 as string | undefined };
  const text = raw.text?.trim() || undefined;
  const imageBase64 = raw.image?.trim() || undefined;
  const pdfBase64 = raw.pdf?.trim() || undefined;
  if ([text, imageBase64, pdfBase64].filter(v => v !== undefined).length !== 1) {
    throw new RequestValidationError(422, "Send one of text, imageBase64 or pdfBase64.");
  }
  if (text !== undefined) {
    if (raw.text!.length > MAX_TEXT_CHARS) throw new RequestValidationError(413, "Booking text is too long.");
    if (text.length < MIN_TEXT_CHARS) throw new RequestValidationError(422, "Booking text is too short.");
  }
  if (imageBase64 !== undefined) {
    // The receipt image rules, copied from validation.ts (grocery and bill) so that file stays untouched.
    if (raw.image!.length > MAX_IMAGE_CHARS) throw new RequestValidationError(413, "Booking photo is too large.");
    if (!imageBase64.startsWith("/9j/") || imageBase64.length % 4 !== 0 || !/^[A-Za-z0-9+/]+={0,2}$/.test(imageBase64)) {
      throw new RequestValidationError(422, "Booking photo must be a base64-encoded JPEG.");
    }
  }
  if (pdfBase64 !== undefined) {
    if (raw.pdf!.length > MAX_PDF_CHARS) throw new RequestValidationError(413, "Booking PDF is too large.");
    if (!pdfBase64.startsWith("JVBERi0") || pdfBase64.length % 4 !== 0 || !/^[A-Za-z0-9+/]+={0,2}$/.test(pdfBase64)) {
      throw new RequestValidationError(422, "Booking file must be a base64-encoded PDF.");
    }
  }
  const today = body.today;
  const todayDay = epochDay(today);
  if (todayDay === null || Number((today as string).slice(0, 4)) < 2000 || Number((today as string).slice(0, 4)) > 2100) {
    throw new RequestValidationError(422, "today must be a date (YYYY-MM-DD).");
  }
  const locale = typeof body.locale === "string" && /^[a-z]{2,3}(-[A-Z]{2})?$/.test(body.locale) ? body.locale : undefined;
  const start = epochDay(body.tripStart);
  const end = epochDay(body.tripEnd);
  const trip = start !== null && end !== null && start <= end && end - start <= MAX_TRIP_DAYS;
  return {
    mode: "booking",
    ...(text !== undefined ? { text } : {}),
    ...(imageBase64 !== undefined ? { imageBase64 } : {}),
    ...(pdfBase64 !== undefined ? { pdfBase64 } : {}),
    today: today as string,
    ...(locale ? { locale } : {}),
    ...(trip ? { tripStart: body.tripStart as string, tripEnd: body.tripEnd as string } : {}),
  };
}

// ── Claude's reply ───────────────────────────────────────────────────────────

export class BookingParseError extends Error {
  code: "NO_BOOKINGS";
  constructor(code: "NO_BOOKINGS") { super(code); this.code = code; }
}

export interface BookingPlace {
  name: string; address: string | null; city: string | null; country: string | null; code: string | null; timeZone: string | null;
}
export interface BookingEndpoint { date: string | null; time: string | null; place: BookingPlace | null }
export interface BookingEntry {
  kind: string; title: string; number: string | null; reference: string | null;
  start: BookingEndpoint | null; end: BookingEndpoint | null;
  costMinor: number | null; currency: string | null; details: string | null;
}
export interface ParsedBooking { entries: BookingEntry[]; truncated: boolean }

const KINDS = ["flight", "train", "bus", "ferry", "hotel", "car", "event", "restaurant", "other"];
const MAX_RAW_CHARS = 100_000;
const MAX_ENTRIES = 20;
const MAX_MINOR = 1_000_000_000;
const PAST_DAYS = 400;
const FUTURE_DAYS = 1_100;

const EMAIL = /[^\s@]+@[^\s@]+\.[^\s@]{2,}/u;
const DIGIT_RUN = /\d(?:[ -]?\d)*/g;

function luhn(digits: string): boolean {
  let sum = 0;
  for (let i = 0; i < digits.length; i++) {
    let d = digits.charCodeAt(digits.length - 1 - i) - 48;
    if (i % 2 === 1) { d *= 2; if (d > 9) d -= 9; }
    sum += d;
  }
  return sum % 10 === 0;
}

/** Email-like text, or a 13-19 digit run (single spaces or hyphens between digits) that passes the Luhn check. */
export function scrubbed(value: string): boolean {
  if (EMAIL.test(value)) return true;
  for (const run of value.match(DIGIT_RUN) ?? []) {
    const digits = run.replace(/[ -]/g, "");
    if (digits.length >= 13 && digits.length <= 19 && luhn(digits)) return true;
  }
  return false;
}

/** A string, cleaned, cut at a grapheme boundary and trimmed; null when it isn't one, is empty, or matches a scrub. */
function clean(value: unknown, max: number): string | null {
  if (typeof value !== "string") return null;
  const text = cutCodePoints(cleanText(value), max).trim();
  return text && !scrubbed(text) ? text : null;
}

function zone(value: unknown): string | null {
  const id = clean(value, 64);
  if (!id || !/^[A-Za-z][A-Za-z0-9_+-]*(\/[A-Za-z0-9_+-]+){0,2}$/.test(id)) return null;
  try {
    new Intl.DateTimeFormat("en-US", { timeZone: id });
    return id;
  } catch {
    return null;
  }
}

function place(value: unknown): BookingPlace | null {
  if (!object(value)) return null;
  const city = clean(value.city, 100);
  const name = clean(value.name, 200) ?? city;
  if (!name) return null;
  const rawCode = clean(value.code, 10)?.toUpperCase() ?? null;
  return {
    name, address: clean(value.address, 500), city, country: clean(value.country, 100),
    code: rawCode && /^[A-Z0-9]{2,5}$/.test(rawCode) ? rawCode : null, timeZone: zone(value.timeZone),
  };
}

function endpoint(dateValue: unknown, timeValue: unknown, placeValue: unknown, today: number): BookingEndpoint | null {
  const raw = typeof dateValue === "string" ? dateValue.trim() : "";
  const day = epochDay(raw);
  const date = day !== null && day >= today - PAST_DAYS && day <= today + FUTURE_DAYS ? raw : null;
  const rawTime = typeof timeValue === "string" ? timeValue.trim() : "";
  const time = date && /^([01][0-9]|2[0-3]):[0-5][0-9]$/.test(rawTime) ? rawTime : null;
  const where = place(placeValue);
  return date === null && time === null && where === null ? null : { date, time, place: where };
}

function price(amount: unknown, currencyValue: unknown): { costMinor: number; currency: string } | null {
  const currency = validCurrency(currencyValue);
  if (!currency || typeof amount !== "number" || !Number.isFinite(amount) || amount < 0) return null;
  const text = String(amount);
  if (text.includes("e")) return null;
  const minor = decimalToMinor(text, exponent(currency));
  return minor <= BigInt(MAX_MINOR) ? { costMinor: Number(minor), currency } : null;
}

/** [today] is the validated request date (YYYY-MM-DD). */
export function parseBookingJson(raw: string, today: string): ParsedBooking {
  if (typeof raw !== "string" || raw.length > MAX_RAW_CHARS) throw new Error("Invalid booking response");
  const dict: unknown = JSON.parse(raw.trim().replace(/^```(?:json)?\s*/i, "").replace(/\s*```$/, ""));
  if (!object(dict) || !Array.isArray(dict.entries)) throw new Error("Invalid booking entries");
  const todayDay = epochDay(today)!;

  const entries: BookingEntry[] = [];
  for (const item of dict.entries) {
    if (!object(item)) throw new Error("Invalid booking entry");
    const kind = String(item.kind).toLowerCase();
    const number = clean(item.number, 20);
    const start = endpoint(item.startDate, item.startTime, item.startPlace, todayDay);
    const end = endpoint(item.endDate, item.endTime, item.endPlace, todayDay);
    const title = clean(item.title, 200) ?? number ?? start?.place?.name ?? end?.place?.name ?? null;
    if (title === null) continue;
    const paid = price(item.priceAmount, item.priceCurrency);
    entries.push({
      kind: KINDS.includes(kind) ? kind : "other", title, number, reference: clean(item.reference, 200),
      start, end, costMinor: paid?.costMinor ?? null, currency: paid?.currency ?? null, details: clean(item.details, 300),
    });
  }
  if (entries.length === 0) throw new BookingParseError("NO_BOOKINGS");
  return { entries: entries.slice(0, MAX_ENTRIES), truncated: entries.length > MAX_ENTRIES };
}
