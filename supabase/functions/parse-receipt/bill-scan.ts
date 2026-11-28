/** parse-receipt `mode: "bill"` (docs/plans/designs/M7-bills.md 3.4): its request, parser and messages for the shared scan flow. */
import { billRequest } from "./bill.ts";
import { BillParseError, parseBillJson } from "./bill-validation.ts";
import { UNEXPECTED_FORMAT, type ModeSpec } from "./mode-scan.ts";
import type { BillBody } from "./validation.ts";

export const BILL_MODE: ModeSpec<BillBody> = {
  name: "bill",
  request: billRequest,
  parse: (text, body) => parseBillJson(text, body.currencyHint),
  replyKey: "bill",
  messages: {
    network: "Receipt parsing timed out. Please try again.",
    unavailable: "Receipt parsing temporarily unavailable",
    format: UNEXPECTED_FORMAT,
    refusal: "Couldn't read this bill.",
    maxTokens: "This bill is too long to read in one scan.",
  },
  parseErrors: error => error instanceof BillParseError
    ? error.code === "NO_LINES"
      ? [422, "Couldn't find any items on this bill.", "NO_LINES"]
      : [422, "This bill is too large to split.", "TOO_LARGE"]
    : null,
};
