/** parse-receipt `mode: "booking"` (docs/plans/designs/M9b-bookings-ics-offline.md 1.6): the shared scan flow with the booking request and parser. */
import { bookingPayload, bookingRequest } from "./booking.ts";
import { COUNT_TOKENS_URL } from "./anthropic.ts";
import { BookingParseError, parseBookingJson, type BookingBody } from "./booking-validation.ts";
import type { ModeSpec } from "./mode-scan.ts";
import { sensitiveGate } from "../_shared/inbox/classify.ts";

const UNREADABLE = "Couldn't read the booking's details. Please try again.";

export const MAX_PDF_INPUT_TOKENS = 100_000;
const COUNT_TOKENS_TIMEOUT_MS = 5_000;

/** Design 1.3 PDF rule, enforced here: the free count_tokens call refuses a PDF over 100,000 input tokens. Any failure carries on. */
async function pdfPreflight(body: BookingBody, apiKey: string, fetcher: typeof fetch): Promise<[number, string, string] | null> {
  if (body.pdfBase64 === undefined) return null;
  try {
    const { model, system, messages } = bookingPayload(body);
    const res = await fetcher(COUNT_TOKENS_URL, {
      method: "POST",
      signal: AbortSignal.timeout(COUNT_TOKENS_TIMEOUT_MS),
      headers: { "x-api-key": apiKey, "anthropic-version": "2023-06-01", "content-type": "application/json" },
      body: JSON.stringify({ model, system, messages }),
    });
    if (!res.ok) { await res.body?.cancel(); return null; }
    const tokens = (await res.json())?.input_tokens;
    return typeof tokens === "number" && tokens > MAX_PDF_INPUT_TOKENS ? [413, "This PDF is too long to read in one scan.", "PDF_TOO_LONG"] : null;
  } catch {
    return null;
  }
}

export const BOOKING_MODE: ModeSpec<BookingBody> = {
  name: "booking",
  request: bookingRequest,
  parse: (text, body) => parseBookingJson(text, body.today),
  replyKey: "booking",
  messages: {
    network: "Reading the booking timed out. Please try again.",
    unavailable: "Booking reading is temporarily unavailable.",
    format: UNREADABLE,
    refusal: "Couldn't read this booking.",
    maxTokens: "This booking is too long to read in one scan.",
  },
  parseErrors: error => error instanceof BookingParseError ? [422, "Couldn't find a booking in this.", error.code] : null,
  preflight: pdfPreflight,
  readTimeoutIsNetwork: true,
  // R-03: a booking the person imports on purpose may be a clinic's letter or a pharmacy's message. The Inbox's gate
  // stops such a document; here it is read in strict mode instead, so the appointment's date, time, clinic and city are
  // still read and everything else that could name or describe the person is a placeholder (docs/gdpr/PII_LAYER.md).
  sensitive: (original, placeholdered) => sensitiveGate(original, placeholdered) !== null,
};
