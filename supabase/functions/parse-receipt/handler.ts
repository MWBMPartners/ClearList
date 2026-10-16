import { readRequestBody, parseReceiptJson, RequestValidationError, type ParsedReceipt, type RequestBody } from "./validation.ts";
import { ANTHROPIC_URL, MODEL, readReply, receiptRequest, type ProviderReply } from "./anthropic.ts";
import { json, preflight } from "../_shared/http.ts";

/** clearlist_reserve_receipt_scan result (see 20261016120000_receipt_scan_billing). */
export interface ScanQuota {
  allowed: boolean;
  reason: "scan_limit" | "attempts" | "account_unavailable" | null;
  reservation_id: string | null;
  source: "free" | "credit" | null;
  free_remaining: number;
  free_per_month: number;
  credits: number;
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
  user(jwt: string): Promise<{ id: string } | null>;
  reserve(userID: string): Promise<ScanQuota>;
  /** Records the outcome once; a failure gives back the free slot or credit. */
  finish(reservationID: string, userID: string, outcome: ScanOutcome): Promise<void>;
}

export interface ServiceClient {
  getUser(jwt: string): Promise<{ data: { user: { id: string } | null }; error: unknown }>;
  rpc(fn: string, args: Record<string, unknown>): PromiseLike<{ data: unknown; error: unknown }>;
}

const int = (value: unknown): value is number => typeof value === "number" && Number.isSafeInteger(value) && value >= 0;

function quota(value: unknown): ScanQuota {
  const q = (value !== null && typeof value === "object" ? value : {}) as Record<string, unknown>;
  const reason = q.reason === "scan_limit" || q.reason === "attempts" || q.reason === "account_unavailable" ? q.reason : null;
  const counted = int(q.free_remaining) && int(q.free_per_month) && int(q.credits) && int(q.used) && typeof q.resets_at === "string";
  if (q.allowed === true) {
    if (typeof q.reservation_id !== "string" || (q.source !== "free" && q.source !== "credit") || !counted) {
      throw new Error("Invalid scan reservation");
    }
  } else if (q.allowed !== false || !reason || (reason === "scan_limit" && !counted)) {
    throw new Error("Invalid scan reservation");
  }
  return {
    allowed: q.allowed,
    reason,
    reservation_id: typeof q.reservation_id === "string" ? q.reservation_id : null,
    source: q.source === "free" || q.source === "credit" ? q.source : null,
    free_remaining: int(q.free_remaining) ? q.free_remaining : 0,
    free_per_month: int(q.free_per_month) ? q.free_per_month : 0,
    credits: int(q.credits) ? q.credits : 0,
    used: int(q.used) ? q.used : 0,
    resets_at: typeof q.resets_at === "string" ? q.resets_at : null,
  };
}

export function supabaseReceiptStore(client: ServiceClient): ReceiptStore {
  return {
    async user(jwt) {
      const { data, error } = await client.getUser(jwt);
      return error || !data?.user ? null : { id: data.user.id };
    },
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
  };
}

const UNEXPECTED_FORMAT = "Receipt parsing returned an unexpected format. Please try a clearer photo.";

function jsonError(status: number, message: string): Response {
  return json({ error: message }, status);
}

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
    scanCredits: q.credits,
    freeScansPerMonth: q.free_per_month,
    resetsAt: q.resets_at,
  }, 402);
}

export interface ReceiptConfig { anthropicKey: string }

export function createReceiptHandler(store: ReceiptStore, config: ReceiptConfig, fetcher: typeof fetch = fetch) {
  return async (req: Request): Promise<Response> => {
    if (req.method === "OPTIONS") return preflight();
    if (req.method !== "POST") return jsonError(405, "Method not allowed");

    try {
      // ── 1. Authenticate ────────────────────────────────────────────────
      const authHeader = req.headers.get("Authorization");
      if (!authHeader?.startsWith("Bearer ")) {
        return jsonError(401, "Missing or malformed Authorization header");
      }
      const user = await store.user(authHeader.slice(7));
      if (!user) return jsonError(401, "Invalid or expired JWT");

      // ── 2. Validate the request before reserving anything ──────────────
      let body: RequestBody;
      try {
        body = await readRequestBody(req);
      } catch (error) {
        if (error instanceof RequestValidationError) return jsonError(error.status, error.message);
        return jsonError(400, "Could not read receipt request");
      }
      if (!config.anthropicKey) {
        return jsonError(500, "ANTHROPIC_API_KEY is not configured on the server");
      }

      // ── 3. Reserve: monthly free scan, else one credit (atomic) ────────
      let q: ScanQuota;
      try {
        q = await store.reserve(user.id);
      } catch {
        console.error("Scan reservation failed");
        return jsonError(500, "Could not check rate limit");
      }
      if (!q.allowed) return denied(q);

      return await scan(store, user.id, q, body, config.anthropicKey, fetcher);
    } catch (err) {
      console.error("Unhandled error:", err instanceof Error ? err.name : "unknown");
      return jsonError(500, "Internal server error");
    }
  };
}

/** Calls Claude for a reserved scan. Every path out records the outcome, and
 *  every failure (network, HTTP, refusal, truncation, bad output, crash)
 *  gives back the reserved free slot or credit. */
async function scan(store: ReceiptStore, userID: string, q: ScanQuota, body: RequestBody, apiKey: string,
  fetcher: typeof fetch): Promise<Response> {
  const reservation = q.reservation_id!;
  const started = Date.now();
  let finished = false;
  const finish = async (success: boolean, errorCode: string | null, reply?: ProviderReply) => {
    finished = true;
    try {
      await store.finish(reservation, userID, {
        success, errorCode, model: reply?.model ?? MODEL, inputTokens: reply?.inputTokens ?? 0,
        outputTokens: reply?.outputTokens ?? 0, latencyMs: Date.now() - started,
      });
    } catch {
      // Non-fatal. An unrecorded reservation is released after 15 minutes.
      console.error("Failed to record receipt scan outcome");
    }
  };
  const fail = async (status: number, message: string, errorCode: string, reply?: ProviderReply) => {
    await finish(false, errorCode, reply);
    return jsonError(status, message);
  };

  try {
    // ── 4. Call Anthropic ──────────────────────────────────────────────
    let res: Response;
    try {
      res = await fetcher(ANTHROPIC_URL, receiptRequest(body, apiKey));
    } catch {
      console.error("Anthropic request failed");
      return await fail(504, "Receipt parsing timed out. Please try again.", "NETWORK");
    }
    if (!res.ok) {
      // Do not log provider bodies; they can contain receipt content.
      console.error(`Anthropic API error ${res.status}`);
      await res.body?.cancel();
      return await fail(502, "Receipt parsing temporarily unavailable", `HTTP_${res.status}`);
    }

    // ── 5. Branch on stop_reason, then validate before returning 200 ───
    let reply: ProviderReply;
    try {
      reply = readReply(await res.json());
    } catch {
      return await fail(502, UNEXPECTED_FORMAT, "JSON_PARSE_ERROR");
    }
    if (reply.stopReason === "refusal") {
      return await fail(422, "Couldn't read this receipt.", "REFUSAL", reply);
    }
    if (reply.stopReason === "max_tokens") {
      return await fail(502, "This receipt is too long to read in one scan.", "MAX_TOKENS", reply);
    }
    if (reply.stopReason !== "end_turn" && reply.stopReason !== "stop_sequence") {
      return await fail(502, UNEXPECTED_FORMAT, "UNEXPECTED_STOP", reply);
    }
    let receipt: ParsedReceipt;
    try {
      receipt = parseReceiptJson(reply.text as string);
    } catch {
      console.error("Receipt provider returned an invalid response");
      return await fail(502, UNEXPECTED_FORMAT, "JSON_PARSE_ERROR", reply);
    }

    // ── 6. Record success ──────────────────────────────────────────────
    await finish(true, null, reply);
    return json({
      receipt,
      // Older app builds decode only these two.
      scansUsedToday: q.used,
      scansRemaining: q.free_remaining + q.credits,
      freeScansRemaining: q.free_remaining,
      freeScansPerMonth: q.free_per_month,
      scanCredits: q.credits,
      resetsAt: q.resets_at,
    });
  } finally {
    if (!finished) await finish(false, "INTERNAL");
  }
}
