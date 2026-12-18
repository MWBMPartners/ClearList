/** Validates a booking request and Claude's booking JSON (docs/plans/designs/M9b-bookings-ics-offline.md 1.4, 1.6). */
import { decimalToMinor, exponent, validCurrency } from "../_shared/money.ts";
import { cleanText, cutCodePoints } from "../_shared/notice-text.ts";
import { BOOKING_KINDS } from "./booking.ts";
import { MAX_OCR_CHARS, readRedaction, type Redaction, RequestValidationError } from "./validation.ts";
import { base64Of, epochDay, isObject, modelJson } from "../_shared/json.ts";

export interface BookingBody {
  mode: "booking"; text?: string; imageBase64?: string; pdfBase64?: string; today: string;
  locale?: string; tripStart?: string; tripEnd?: string;
  /** A redacted photo's OCR text (docs/gdpr/IMAGE_REDACTION.md): only with `imageBase64` and `redaction`. */
  ocrText?: string; redaction?: Redaction;
}

const MAX_TEXT_CHARS = 20_000;
const MIN_TEXT_CHARS = 20;
const MAX_IMAGE_CHARS = 6_900_000;
const MAX_PDF_CHARS = 6_000_000;
const MAX_TRIP_DAYS = 400;

// Default-ignorable code points cleanText keeps (a payload can ride on them). VS16 (U+FE0F) stays: emoji need it.
const HIDDEN = /[\u034F\u17B4\u17B5\u180B-\u180D\u180F\uFE00-\uFE0E\u{1BCA0}-\u{1BCA3}\u{1D173}-\u{1D17A}\u{E0100}-\u{E01EF}]/gu;
// The design 1.3 device removal set (TAB and LF stay), applied to text on the server too.
const DEVICE_HIDDEN =
  /[\u0000-\u0008\u000B-\u001F\u007F-\u009F\u00AD\u200B\u200E\u200F\u202A-\u202E\u2060-\u2064\u2066-\u206F\uFEFF\u{E0000}-\u{E007F}]/gu;

/** Everything here happens before any reservation. [body] already has mode "booking". */
export function validateBookingBody(body: Record<string, unknown>): BookingBody {
  for (const key of ["text", "imageBase64", "pdfBase64"]) {
    if (body[key] !== undefined && typeof body[key] !== "string") throw new RequestValidationError(422, `${key} must be a string`);
  }
  const raw = { text: body.text as string | undefined, image: body.imageBase64 as string | undefined, pdf: body.pdfBase64 as string | undefined };
  // The same hidden-character removal the device does, so a client that skips it can't smuggle text or pad the minimum.
  const text = raw.text?.replace(DEVICE_HIDDEN, "").replace(HIDDEN, "").trim() || undefined;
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
    // The receipt image rules (grocery and bill share them through base64Of).
    if (raw.image!.length > MAX_IMAGE_CHARS) throw new RequestValidationError(413, "Booking photo is too large.");
    if (!base64Of(imageBase64, "/9j/")) {
      throw new RequestValidationError(422, "Booking photo must be a base64-encoded JPEG.");
    }
  }
  if (pdfBase64 !== undefined) {
    if (raw.pdf!.length > MAX_PDF_CHARS) throw new RequestValidationError(413, "Booking PDF is too large.");
    if (!base64Of(pdfBase64, "JVBERi0")) {
      throw new RequestValidationError(422, "Booking file must be a base64-encoded PDF.");
    }
  }
  // A redacted photo comes with its OCR text, from which the server rebuilds the placeholders drawn on it. Without a
  // redaction, ocrText is ignored, as it always was.
  let redacted: { ocrText: string; redaction: Redaction } | undefined;
  if (body.redaction !== undefined) {
    if (body.ocrText !== undefined && typeof body.ocrText !== "string") throw new RequestValidationError(422, "ocrText must be a string");
    if (typeof body.ocrText === "string" && body.ocrText.length > MAX_OCR_CHARS) throw new RequestValidationError(413, "Booking text is too long.");
    const ocrText = (body.ocrText as string | undefined)?.trim() || undefined;
    const redaction = readRedaction(body.redaction, imageBase64, ocrText)!;
    redacted = { ocrText: ocrText!, redaction };
  }
  const today = body.today;
  const todayDay = epochDay(today);
  if (todayDay === null || Number((today as string).slice(0, 4)) < 2000 || Number((today as string).slice(0, 4)) > 2100) {
    throw new RequestValidationError(422, "today must be a date (YYYY-MM-DD).");
  }
  const locale = typeof body.locale === "string" && /^[a-z]{2,3}(-[A-Z]{2})?$/.test(body.locale) ? body.locale : undefined;
  const start = epochDay(body.tripStart);
  const end = epochDay(body.tripEnd);
  const inYears = (value: unknown) => Number((value as string).slice(0, 4)) >= 2000 && Number((value as string).slice(0, 4)) <= 2100;
  const trip = start !== null && end !== null && start <= end && end - start <= MAX_TRIP_DAYS && inYears(body.tripStart) && inYears(body.tripEnd);
  return {
    mode: "booking",
    ...(text !== undefined ? { text } : {}),
    ...(imageBase64 !== undefined ? { imageBase64 } : {}),
    ...(pdfBase64 !== undefined ? { pdfBase64 } : {}),
    today: today as string,
    ...(locale ? { locale } : {}),
    ...(trip ? { tripStart: body.tripStart as string, tripEnd: body.tripEnd as string } : {}),
    ...redacted,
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

const MAX_RAW_CHARS = 100_000;
const MAX_ENTRIES = 20;
const MAX_MINOR = 1_000_000_000;
const PAST_DAYS = 400;
const FUTURE_DAYS = 1_100;

const EMAIL = /[^\s@]+@[^\s@]+\.[^\s@]{2,}/u;
// Digit groups joined by one space, ".", "-" or a Unicode hyphen/dash, with single spaces around it.
const DIGIT_RUN = /\d(?: ?[.\-\u2010-\u2015]? ?\d)*/gu;
// D7: no links or dialable numbers reach a plan (scheme URLs, www. hosts, a host with a path, script-like schemes).
const LINK = /\b[a-z][a-z0-9+.-]*:\/\/|\bwww\.|\b[a-z0-9-]+(?:\.[a-z0-9-]+)+\/\S|\b(?:javascript|vbscript|data|tel|sms|mailto):\S/iu;
// International numbers only, so flight numbers, PNRs and references survive.
const PHONE = /\+\d[\d ().-]{6,}\d/u;

function luhn(digits: string): boolean {
  let sum = 0;
  for (let i = 0; i < digits.length; i++) {
    let d = digits.charCodeAt(digits.length - 1 - i) - 48;
    if (i % 2 === 1) { d *= 2; if (d > 9) d -= 9; }
    sum += d;
  }
  return sum % 10 === 0;
}

/** Email-like text, a link, an international phone number, or a 13-19 digit run (see DIGIT_RUN) that passes the Luhn check. */
export function scrubbed(raw: string): boolean {
  // NFKC folds fullwidth digits and "＠"; the invisibles can't hide a separator.
  const value = raw.normalize("NFKC").replace(HIDDEN, "").replace(/\uFE0F/g, "");
  if (EMAIL.test(value) || LINK.test(value) || PHONE.test(value)) return true;
  for (const run of value.match(DIGIT_RUN) ?? []) {
    const digits = run.replace(/\D/g, "");
    if (digits.length >= 13 && digits.length <= 19 && luhn(digits)) return true;
  }
  return false;
}

/** A string, cleaned, cut at a grapheme boundary and trimmed; null when it isn't one, is empty, or matches a scrub. */
function clean(value: unknown, max: number): string | null {
  if (typeof value !== "string") return null;
  const full = cleanText(value.replace(HIDDEN, ""));
  const text = cutCodePoints(full, max).trim();
  // Scrub 64 code points past the cut too (a 19-digit card, or an email the cut split), never the whole string:
  // EMAIL backtracks quadratically.
  return text && !scrubbed(cutCodePoints(full, max + 64)) ? text : null;
}

function zone(value: unknown): string | null {
  const id = clean(value, 64);
  if (!id || !/^[A-Za-z][A-Za-z0-9_+-]*(\/[A-Za-z0-9_+-]+){0,2}$/.test(id)) return null;
  try {
    return new Intl.DateTimeFormat("en-US", { timeZone: id }).resolvedOptions().timeZone;
  } catch {
    return null;
  }
}

function place(value: unknown): BookingPlace | null {
  if (!isObject(value)) return null;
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
  const dict = modelJson(raw, MAX_RAW_CHARS, "Invalid booking response");
  if (!isObject(dict) || !Array.isArray(dict.entries)) throw new Error("Invalid booking entries");
  const todayDay = epochDay(today)!;

  const entries: BookingEntry[] = [];
  for (const item of dict.entries) {
    if (!isObject(item)) throw new Error("Invalid booking entry");
    const kind = String(item.kind).toLowerCase();
    const number = clean(item.number, 20);
    const start = endpoint(item.startDate, item.startTime, item.startPlace, todayDay);
    const end = endpoint(item.endDate, item.endTime, item.endPlace, todayDay);
    const title = clean(item.title, 200) ?? number ?? start?.place?.name ?? end?.place?.name ?? null;
    if (title === null) continue;
    const paid = price(item.priceAmount, item.priceCurrency);
    entries.push({
      kind: BOOKING_KINDS.includes(kind) ? kind : "other", title, number, reference: clean(item.reference, 200),
      start, end, costMinor: paid?.costMinor ?? null, currency: paid?.currency ?? null, details: clean(item.details, 300),
    });
  }
  if (entries.length === 0) throw new BookingParseError("NO_BOOKINGS");
  return { entries: entries.slice(0, MAX_ENTRIES), truncated: entries.length > MAX_ENTRIES };
}
