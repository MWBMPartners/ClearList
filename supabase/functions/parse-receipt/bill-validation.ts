/** Validates and converts Claude's bill JSON to integer minor units (docs/plans/designs/M7-bills.md §3.4). */
import { decimalToMinor, exponent, knownCurrency, NO_MINOR_UNIT } from "../_shared/money.ts";
import { cleanText, cutCodePoints } from "../_shared/notice-text.ts";

export type BillErrorCode = "NO_LINES" | "TOO_LARGE";
export class BillParseError extends Error {
  code: BillErrorCode;
  constructor(code: BillErrorCode) { super(code); this.code = code; }
}

export interface BillLine { name: string; quantity: number; unitPriceMinor: number | null; totalMinor: number }
export interface ParsedBill {
  merchant: string | null; date: string | null; currency: string; currencyFromReceipt: boolean;
  lines: BillLine[];
  subtotalMinor: number | null; serviceMinor: number | null; tipMinor: number | null; taxMinor: number | null;
  taxIncludedMinor: number | null; discountMinor: number | null; totalMinor: number | null;
}

const MAX_MINOR = 1_000_000_000;
const MAX_LINES = 300;
const MAX_RAW_CHARS = 100_000;
// bills.merchant and bill_lines.name: 1–200 code points (bills_merchant_length, bill_lines_name_length).
const MAX_TEXT = 200;
// bills_bill_date_range starts at 1970-01-01 (the four-digit pattern stops at 9999).
const MIN_YEAR = 1970;

const object = (value: unknown): value is Record<string, unknown> =>
  value !== null && typeof value === "object" && !Array.isArray(value);

/** Minor units of a finite number, half up beyond the exponent; null when it isn't a number. */
function toMinor(value: unknown, e: number): number | null {
  if (typeof value !== "number" || !Number.isFinite(value)) return null;
  const text = String(Math.abs(value));
  if (text.includes("e")) {
    if (Math.abs(value) >= 1) throw new BillParseError("TOO_LARGE");
    return 0;   // too small to register in any currency
  }
  const minor = Number(decimalToMinor(text, e));
  if (minor > MAX_MINOR) throw new BillParseError("TOO_LARGE");
  return minor;
}

const nonNegative = (value: unknown, e: number): number | null =>
  typeof value === "number" && value >= 0 ? toMinor(value, e) : null;

/** A display-only amount (a unit price, the subtotal, the printed total): over the cap it's dropped, not fatal. */
function shown(value: unknown, e: number): number | null {
  try {
    return nonNegative(value, e);
  } catch (error) {
    if (error instanceof BillParseError) return null;
    throw error;
  }
}

/** Cleaned, cut to the table's 200 code points at a grapheme boundary, trimmed again. */
const bounded = (raw: string): string => cutCodePoints(cleanText(raw), MAX_TEXT).trim();

function validCurrency(value: unknown): string | null {
  if (typeof value !== "string") return null;
  const code = value.trim().toUpperCase();
  return /^[A-Z]{3}$/.test(code) && !NO_MINOR_UNIT.has(code) && knownCurrency(code) ? code : null;
}

function realDate(value: unknown): string | null {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value) || Number(value.slice(0, 4)) < MIN_YEAR) return null;
  const parsed = new Date(`${value}T00:00:00Z`);
  return Number.isFinite(parsed.getTime()) && parsed.toISOString().slice(0, 10) === value ? value : null;
}

export function parseBillJson(raw: string, hint?: string): ParsedBill {
  if (typeof raw !== "string" || raw.length > MAX_RAW_CHARS) throw new Error("Invalid bill response");
  const dict: unknown = JSON.parse(raw.trim().replace(/^```(?:json)?\s*/i, "").replace(/\s*```$/, ""));
  if (!object(dict) || !Array.isArray(dict.lines)) throw new Error("Invalid bill lines");

  const fromBill = validCurrency(dict.currency);
  const currency = fromBill ?? validCurrency(hint) ?? "GBP";
  const e = exponent(currency);

  let discount = 0;
  const lines: BillLine[] = [];
  for (const item of dict.lines) {
    if (!object(item)) throw new Error("Invalid bill line");
    if (typeof item.totalPrice !== "number" || !Number.isFinite(item.totalPrice)) throw new Error("Invalid bill amount");
    const total = toMinor(item.totalPrice, e)!;
    if (item.totalPrice < 0) { discount += total; continue; }   // a stray negative line is a discount
    const name = typeof item.name === "string" ? bounded(item.name) : "";
    if (!name) continue;
    const q = item.quantity;
    const quantity = typeof q === "number" && Number.isInteger(q) && q >= 1 ? Math.min(q, 999) : 1;
    let unitPriceMinor = shown(item.unitPrice, e);
    if (unitPriceMinor === null && total % quantity === 0) unitPriceMinor = total / quantity;
    lines.push({ name, quantity, unitPriceMinor, totalMinor: total });
  }
  // Counted once promotions and nameless lines are gone: what the bill would hold (bill_lines_guard's 300).
  if (lines.length > MAX_LINES) throw new BillParseError("TOO_LARGE");

  const serviceMinor = nonNegative(dict.serviceCharge, e);
  const tipMinor = nonNegative(dict.tip, e);
  const taxIncluded = dict.taxIncluded === true;
  // Included VAT is information only (already inside the line prices); tax on top is part of the bill.
  const tax = taxIncluded ? shown(dict.tax, e) : nonNegative(dict.tax, e);
  if (typeof dict.discount === "number") discount += toMinor(dict.discount, e)!;

  // What the bill adds up to: the lines, service, tip and tax on top.
  const linesTotal = lines.reduce((sum, l) => sum + l.totalMinor, 0);
  if (linesTotal + (serviceMinor ?? 0) + (tipMinor ?? 0) + (taxIncluded ? 0 : tax ?? 0) > MAX_MINOR) throw new BillParseError("TOO_LARGE");
  discount = Math.min(discount, linesTotal);
  if (lines.length === 0) throw new BillParseError("NO_LINES");

  const merchant = typeof dict.merchant === "string" ? bounded(dict.merchant) || null : null;
  return {
    merchant, date: realDate(dict.date), currency, currencyFromReceipt: fromBill !== null, lines,
    subtotalMinor: shown(dict.subtotal, e), serviceMinor, tipMinor,
    taxMinor: taxIncluded ? null : tax, taxIncludedMinor: taxIncluded ? tax : null,
    discountMinor: discount > 0 ? discount : null, totalMinor: shown(dict.total, e),
  };
}
