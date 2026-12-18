/** The trip-ai function's refusals: `{error, code, ...extra}` with the contract's status (API_CONTRACT §3.30). Every
 *  message is fixed text: nothing from the request, the trip or a provider is ever echoed or logged. */

import { error as plainError, fail } from "../_shared/http.ts";

/** Each code's status and message. */
const CODES: Record<string, [number, string]> = {
  account_unavailable: [403, "Account unavailable"],
  forbidden: [403, "You can't do this on this trip."],
  consent_required: [403, "Allow AI planning for this trip first."],
  run_active: [409, "Suggestions are already being made for this trip."],
  conflict: [409, "Some suggestions can't be added as they are."],
  trip_changed: [409, "The trip changed meanwhile. Try again."],
  invalid_request: [422, "That request isn't valid."],
  invalid_snapshot: [422, "The trip's details couldn't be read."],
  snapshot_required: [422, "This trip's details are needed."],
  snapshot_not_allowed: [422, "Trip details can't be sent with this request."],
  invalid_preferences: [422, "Those preferences aren't valid."],
  run_not_found: [422, "That planning session wasn't found."],
  scope_invalid: [422, "Choose stops and days of this trip."],
  trip_incomplete: [422, "Some stops need dates and a place first."],
  checks_required: [422, "Some travel times couldn't be checked."],
  rate_limited: [429, "Too many requests. Please try again later."],
  generation_unavailable: [503, "AI planning isn't available right now."],
  budget_exhausted: [503, "AI planning is busy today. Please try again later."],
};

/** Whether [code] is one of the function's refusals. */
export const isRefusal = (code: string): boolean => Object.hasOwn(CODES, code);

/** A refusal: the handler answers it as `{error, code, ...extra}` with its status; `extra.retryAfter` also goes in a
 *  Retry-After header. */
export class TripAIError extends Error {
  code: string;
  status: number;
  extra: Record<string, unknown>;
  constructor(code: string, extra: Record<string, unknown> = {}) {
    const [status, message] = CODES[code] ?? [500, "Internal server error"];
    super(message);
    this.name = "TripAIError";
    this.code = code;
    this.status = status;
    this.extra = extra;
  }
}

/** The reply for anything a request ended with: a refusal as the contract says, anything else a 500 `{error}` (as
 *  postHandler's) after a log line that names only the error's class. */
export function respond(e: unknown): Response {
  if (e instanceof TripAIError && isRefusal(e.code)) {
    const res = fail(e.status, e.code, e.message, e.extra);
    if (typeof e.extra.retryAfter === "number") res.headers.set("Retry-After", String(e.extra.retryAfter));
    return res;
  }
  console.error("Trip AI request failed:", e instanceof Error ? e.name : "unknown");
  return plainError(500, "Internal server error");
}
