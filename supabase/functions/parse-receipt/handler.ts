import { readRequestBody, parseReceiptJson, RequestValidationError, type GroceryBody, type RequestBody } from "./validation.ts";
import { receiptRequest } from "./anthropic.ts";
import { error as jsonError, fail, json, postHandler } from "../_shared/http.ts";
import { PlanLimiter, redactionDigest, redactPlan } from "./redact-plan.ts";
import { BILL_MODE } from "./bill-scan.ts";
import { BOOKING_MODE } from "./booking-scan.ts";
import { scanWithMode, UNEXPECTED_FORMAT, type ModeSpec } from "./mode-scan.ts";
import { authenticate, jwtUserWithNames, type ServiceClient } from "../_shared/auth.ts";
import { isObject } from "../_shared/json.ts";
import { reportAccountRefused } from "../_shared/ai/account.ts";

/** clearlist_reserve_receipt_scan result (see 20261016120000_receipt_scan_allowance). */
export interface ScanQuota {
  allowed: boolean;
  reason: "scan_limit" | "attempts" | "account_unavailable" | null;
  reservation_id: string | null;
  free_remaining: number;
  free_per_month: number;
  /** AI scans this calendar month, including this one. */
  used: number;
  resets_at: string | null;
}

export interface ScanOutcome {
  success: boolean;
  errorCode: string | null;
  model: string;
  inputTokens: number;
  outputTokens: number;
  latencyMs: number;
}

// Structural dependency boundary: the production handler and store adapter
// run in tests without remote SDK imports. index.ts supplies the real client.
export interface ReceiptStore {
  /** The caller; `knownNames` (their display name and e-mail, from Auth) help the placeholders find them (G-D1). */
  user(jwt: string): Promise<{ id: string; knownNames?: string[] } | null>;
  reserve(userID: string): Promise<ScanQuota>;
  /** Records the outcome once; a failure gives the scan back. */
  finish(reservationID: string, userID: string, outcome: ScanOutcome): Promise<void>;
  /** The provider turned the account away (its key, its credit): the operator is told. Never throws. */
  accountRefused?(): Promise<void>;
}

const int = (value: unknown): value is number => typeof value === "number" && Number.isSafeInteger(value) && value >= 0;

function quota(value: unknown): ScanQuota {
  const q: Record<string, unknown> = isObject(value) ? value : {};
  const reason = q.reason === "scan_limit" || q.reason === "attempts" || q.reason === "account_unavailable" ? q.reason : null;
  const counted = int(q.free_remaining) && int(q.free_per_month) && int(q.used) && typeof q.resets_at === "string";
  if (q.allowed === true) {
    if (typeof q.reservation_id !== "string" || !counted) {
      throw new Error("Invalid scan reservation");
    }
  } else if (q.allowed !== false || !reason || (reason === "scan_limit" && !counted)) {
    throw new Error("Invalid scan reservation");
  }
  return {
    allowed: q.allowed,
    reason,
    reservation_id: typeof q.reservation_id === "string" ? q.reservation_id : null,
    free_remaining: int(q.free_remaining) ? q.free_remaining : 0,
    free_per_month: int(q.free_per_month) ? q.free_per_month : 0,
    used: int(q.used) ? q.used : 0,
    resets_at: typeof q.resets_at === "string" ? q.resets_at : null,
  };
}

export function supabaseReceiptStore(client: ServiceClient): ReceiptStore {
  return {
    user: jwt => jwtUserWithNames(client, jwt),
    async reserve(userID) {
      const { data, error } = await client.rpc("clearlist_reserve_receipt_scan", { p_user: userID });
      if (error) throw new Error("Scan reservation failed");
      return quota(data);
    },
    async finish(reservationID, userID, outcome) {
      const { error } = await client.rpc("clearlist_finish_receipt_scan", {
        p_reservation: reservationID, p_user: userID, p_success: outcome.success,
        p_error_code: outcome.errorCode, p_model: outcome.model, p_input_tokens: outcome.inputTokens,
        p_output_tokens: outcome.outputTokens, p_latency_ms: outcome.latencyMs,
      });
      if (error) throw new Error("Scan outcome was not recorded");
    },
    accountRefused: () => reportAccountRefused((fn, args) => client.rpc(fn, args), "parse-receipt"),
  };
}

/** Grocery, the mode without a `mode` field. */
const GROCERY_MODE: ModeSpec<GroceryBody> = {
  name: "receipt",
  request: receiptRequest,
  parse: text => parseReceiptJson(text),
  replyKey: "receipt",
  // Older app builds decode only these two.
  extra: q => ({ scansUsedToday: q.used, scansRemaining: q.free_remaining }),
  messages: {
    network: "Receipt parsing timed out. Please try again.",
    unavailable: "Receipt parsing temporarily unavailable",
    format: UNEXPECTED_FORMAT,
    refusal: "Couldn't read this receipt.",
    maxTokens: "This receipt is too long to read in one scan.",
  },
  parseErrors: () => null,
};

/** No paid call happens: why, in the contract's shape. */
function denied(q: ScanQuota): Response {
  if (q.reason === "account_unavailable") return jsonError(403, "Account unavailable");
  if (q.reason === "attempts") {
    return jsonError(429, "Receipt scan attempt limit reached. Please try again after the rolling 24-hour window.");
  }
  return json({
    error: `You've used your ${q.free_per_month} free AI scans this month.`,
    code: "scan_limit",
    freeScansRemaining: q.free_remaining,
    freeScansPerMonth: q.free_per_month,
    resetsAt: q.resets_at,
  }, 402);
}

export interface ReceiptConfig {
  anthropicKey: string;
  /** The redaction plans' abuse limit (a fresh one per handler when absent). */
  planLimiter?: PlanLimiter;
}

export function createReceiptHandler(store: ReceiptStore, config: ReceiptConfig, fetcher: typeof fetch = fetch) {
  const planLimiter = config.planLimiter ?? new PlanLimiter();
  return postHandler(async req => {
    // ── 1. Authenticate ──────────────────────────────────────────────────
    const user = await authenticate(req, jwt => store.user(jwt));
    if (user instanceof Response) return user;

    // ── 2. Validate the request before reserving anything ────────────────
    let body: RequestBody;
    try {
      body = await readRequestBody(req);
    } catch (error) {
      if (error instanceof RequestValidationError) return jsonError(error.status, error.message);
      return jsonError(400, "Could not read receipt request");
    }
    // The caller's names help the placeholders find them; a plan and its scan use the same (G-D1).
    const pii = { knownNames: user.knownNames };

    // ── A redaction plan (docs/gdpr/IMAGE_REDACTION.md): no model, no scan used; nothing logged or stored ──
    if (body.mode === "redact-plan") {
      const wait = planLimiter.take(user.id);
      if (wait !== null) {
        const res = fail(429, "rate_limited", "Too many redaction requests. Please try again shortly.", { retryAfter: wait });
        res.headers.set("Retry-After", String(wait));
        return res;
      }
      return json(await redactPlan(body.lines, pii));
    }
    // A redacted photo's labels are trusted only when this server places the same ones in its OCR text; otherwise
    // the device plans again (a deploy between the two calls, or other text). Before any reservation: nothing is used.
    if (body.redaction && await redactionDigest(body.ocrText!, pii) !== body.redaction.digest) {
      return fail(409, "REDACTION_STALE", "The photo's redaction is out of date. Please try again.");
    }
    if (!config.anthropicKey) {
      return jsonError(500, "ANTHROPIC_API_KEY is not configured on the server");
    }

    // ── 3. Reserve one of the month's scans (atomic) ─────────────────────
    let q: ScanQuota;
    try {
      q = await store.reserve(user.id);
    } catch {
      console.error("Scan reservation failed");
      return jsonError(500, "Could not check rate limit");
    }
    if (!q.allowed) return denied(q);

    const run = <B>(spec: ModeSpec<B>, mode: B) =>
      scanWithMode(store, user.id, q, mode, config.anthropicKey, fetcher, spec, pii);
    if (body.mode === "bill") return await run(BILL_MODE, body);
    if (body.mode === "booking") return await run(BOOKING_MODE, body);
    return await run(GROCERY_MODE, body);
  });
}
