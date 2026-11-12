/** parse-receipt `mode: "booking"` (docs/plans/designs/M9b-bookings-ics-offline.md 1.6): the shared scan flow with the booking request and parser. */
import type { ReceiptStore, ScanQuota } from "./handler.ts";
import { bookingRequest } from "./booking.ts";
import { BookingParseError, parseBookingJson, type BookingBody } from "./booking-validation.ts";
import { scanWithMode, type ModeSpec } from "./mode-scan.ts";

const UNREADABLE = "Couldn't read the booking's details. Please try again.";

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
};

/** Calls Claude for a reserved booking scan. Every path out records the outcome, and every failure gives the reserved scan back. */
export const scanBooking = (store: ReceiptStore, userID: string, q: ScanQuota, body: BookingBody, apiKey: string,
  fetcher: typeof fetch): Promise<Response> => scanWithMode(store, userID, q, body, apiKey, fetcher, BOOKING_MODE);
