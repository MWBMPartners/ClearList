/** parse-receipt `mode: "bill"` (docs/plans/designs/M7-bills.md 3.4): the shared scan flow with the bill request and parser. */
import type { ReceiptStore, ScanQuota } from "./handler.ts";
import { billRequest } from "./bill.ts";
import { BillParseError, parseBillJson } from "./bill-validation.ts";
import { scanWithMode, type ModeSpec } from "./mode-scan.ts";
import type { BillBody } from "./validation.ts";

const UNEXPECTED_FORMAT = "Receipt parsing returned an unexpected format. Please try a clearer photo.";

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

/** Calls Claude for a reserved bill scan. Every path out records the outcome, and every failure gives the reserved scan back. */
export const scanBill = (store: ReceiptStore, userID: string, q: ScanQuota, body: BillBody, apiKey: string,
  fetcher: typeof fetch): Promise<Response> => scanWithMode(store, userID, q, body, apiKey, fetcher, BILL_MODE);
