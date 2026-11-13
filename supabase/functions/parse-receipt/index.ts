/**
 * parse-receipt — Supabase Edge Function
 * =======================================
 * Accepts a receipt image (base64) + a Supabase user JWT, validates the user,
 * reserves one of its 4 AI scans for the calendar month (UTC), then calls
 * Claude Vision directly (image-based, not OCR text).
 * Falls back to OCR text if imageBase64 is not provided (backwards compat).
 * Every failure gives back what was reserved. Handler: ./handler.ts.
 *
 * The Anthropic API key is a server secret (`supabase secrets set
 * ANTHROPIC_API_KEY=...`). It NEVER touches the client app binary.
 *
 * REQUEST  (POST /functions/v1/parse-receipt)
 *   Authorization: Bearer <supabase_jwt>
 *   { "imageBase64": "<base64 JPEG>", "ocrText": "optional OCR text" }
 *   or { "ocrText": "TESCO\n26/03/2026\nGreek Yogurt 500g  £1.50\n..." }
 *
 *   or { "mode": "bill", "imageBase64": "…" | "ocrText": "…", "currencyHint": "GBP" }  (restaurant bill to split)
 *       any other "mode" is 422 "Unsupported mode"; the bill takes one of the same 4 scans, refunded on failure.
 *
 *   or { "mode": "booking", exactly one of "text" (20..20000 UTF-16 units) | "imageBase64" (JPEG) | "pdfBase64",
 *        "today": "YYYY-MM-DD" (required), "locale"?: "en-GB", "tripStart"?/"tripEnd"?: "YYYY-MM-DD" (together) }
 *       (a booking, ticket or confirmation email to add to a trip; one of the same 4 scans, refunded on failure)
 *
 * RESPONSE 200
 *   { "receipt": { ... },
 *     "scansUsedToday": <AI scans this month>, "scansRemaining": 3,
 *     "freeScansRemaining": 3, "freeScansPerMonth": 4,
 *     "resetsAt": "2026-11-01T00:00:00Z" }
 *   bill mode: { "bill": { merchant, date, currency, currencyFromReceipt, lines: [{ name, quantity,
 *     unitPriceMinor, totalMinor }], subtotalMinor, serviceMinor, tipMinor, taxMinor, taxIncludedMinor,
 *     discountMinor, totalMinor }, "freeScansRemaining", "freeScansPerMonth", "resetsAt" }
 *   booking mode: { "booking": { entries: [{ kind, title, number, reference, start: { date, time, place } | null,
 *     end: { date, time, place } | null, costMinor, currency, details }], truncated },
 *     "freeScansRemaining", "freeScansPerMonth", "resetsAt" }  (place: { name, address, city, country, code, timeZone };
 *     every optional value is null when absent; at most 20 entries; no links, international phone numbers, emails or card numbers)
 *
 * ERRORS
 *   401 missing or invalid JWT
 *   402 the month's scans are used: { error, code: "scan_limit",
 *       freeScansRemaining: 0, freeScansPerMonth: 4, resetsAt }
 *   403 account unavailable (deletion pending or deleted)
 *   413/422 invalid request (before any reservation)
 *   413 booking mode: a PDF over 100,000 input tokens, code PDF_TOO_LONG (refunded)
 *   422 Claude declined to read the receipt, or found no bill lines or booking in it (refunded)
 *   429 20 failed attempts in a rolling 24 h
 *   502/504 Anthropic error or unusable reply (refunded)
 *   500 unexpected internal error
 */

import { serviceAdapter } from "../_shared/supabase.ts";
import { createReceiptHandler, supabaseReceiptStore } from "./handler.ts";

Deno.serve(createReceiptHandler(supabaseReceiptStore(serviceAdapter), { anthropicKey: Deno.env.get("ANTHROPIC_API_KEY") ?? "" }));
