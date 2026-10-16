/**
 * parse-receipt — Supabase Edge Function
 * =======================================
 * Accepts a receipt image (base64) + a Supabase user JWT, validates the user,
 * enforces a per-user daily rate limit, then calls Claude Vision directly
 * (image-based, not OCR text) for best accuracy.
 *
 * Falls back to OCR text if imageBase64 is not provided (backwards compat).
 *
 * The Anthropic API key is stored as a Deno environment variable (set via
 * `supabase secrets set ANTHROPIC_API_KEY=sk-ant-...`). It NEVER touches the
 * client app binary.
 *
 * v4 changes (2026-06-11):
 *   • Claude now reports a real per-item `confidence` (0–1) instead of the
 *     server hard-coding 0.95 — items under 0.85 get flagged for manual
 *     review in ReceiptReviewView (this feature was previously dead).
 *   • Rate-limit error message now describes the actual rolling 24 h window
 *     (it used to claim a UTC-midnight reset).
 *
 * REQUEST  (POST /functions/v1/parse-receipt)
 * -------------------------------------------
 * Headers:
 *   Authorization: Bearer <supabase_jwt>
 *   Content-Type: application/json
 *
 * Body (preferred — image):
 * {
 *   "imageBase64": "<base64-encoded JPEG>",
 *   "ocrText": "optional supplementary OCR text"
 * }
 *
 * Body (fallback — text only):
 * {
 *   "ocrText": "TESCO\n26/03/2026\nGreek Yogurt 500g  £1.50\n..."
 * }
 *
 * RESPONSE  200
 * -------------
 * {
 *   "receipt": { ... },
 *   "scansUsedToday": 3,
 *   "scansRemaining": 27
 * }
 *
 * ERRORS
 * ------
 * 401  missing or invalid JWT
 * 403  account unavailable (deletion pending or deleted)
 * 422  missing imageBase64 and ocrText
 * 429  rolling 24 h limit exceeded (30 successful scans or 60 attempts/user)
 * 502  Anthropic API error
 * 500  unexpected internal error
 */

import { createClient, type SupabaseClient } from "https://esm.sh/@supabase/supabase-js@2.117.2";
import { readRequestBody, parseReceiptJson, RequestValidationError, type ParsedReceipt, type RequestBody } from "./validation.ts";
import { json, preflight } from "../_shared/http.ts";

// ---------------------------------------------------------------------------
// Configuration
// ---------------------------------------------------------------------------

const ANTHROPIC_API_KEY = Deno.env.get("ANTHROPIC_API_KEY") ?? "";
const SUPABASE_URL      = Deno.env.get("SUPABASE_URL")      ?? "";
const SUPABASE_SERVICE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";

const DAILY_LIMIT   = 30;          // scans per user per rolling 24h
const MODEL         = "claude-sonnet-4-6";
const MAX_TOKENS    = 4096;
const ANTHROPIC_TIMEOUT_MS   = 75_000;   // under the client's 90 s request timeout

// ---------------------------------------------------------------------------
// Receipt parsing prompt
// ---------------------------------------------------------------------------

const RECEIPT_PARSING_PROMPT = `You are a receipt parser. Look at the receipt image (or OCR text if no image) and extract all purchased items with their prices.

CRITICAL RULES:
1. Return ONLY a valid JSON object — no markdown, no code fences, no explanation.
2. Include EVERY line item that has an associated price. Do not skip any products.
3. For item names: use the FULL name as printed (e.g. "Tesco 2% Fat Greek Style Yogurt 500g").
4. For normalizedName: the generic product a shopper would recognise in any store, in lowercase, so the same item compares across shops. Remove the store name, own-brand ranges (Finest, Taste the Difference, Extra Special, Specially Selected, Essential), manufacturer brands when an everyday generic name exists, marketing words (perfectly ripe, ripe & ready, fresh, loose, large, premium, British), weights, sizes, pack counts and prices. Keep words that change what the product is: semi skimmed vs whole, breast vs thighs, red vs green, smoked vs unsmoked, organic, free range, flavours. Examples:
   "Tesco Perfectly Ripe Mango" → "mango"
   "Sainsbury's Taste the Difference Mango" → "mango"
   "Mango Chutney 340g" → "mango chutney"
   "Tesco British Semi Skimmed Milk 2.272L" → "semi skimmed milk"
   "Hovis Soft White Bread 800g" → "white bread"
   "Free Range Eggs 12pk" → "free range eggs"
5. For quantity: look for multipliers like "3 x", "x2", "QTY 3". Default to 1 if none shown.
6. unitPrice = totalPrice / quantity (calculate it).
7. Ignore loyalty points, VAT codes (A/B/D), EAN barcodes, cashier names, and store headers.
8. Use null for fields genuinely absent — never 0 for missing totals.
9. confidence: your honest certainty (0.0–1.0) that BOTH the item name and its price are read correctly. Use 1.0 only for perfectly legible lines. Use values below 0.85 for lines that are blurry, crumpled, cut off at the edge, faded, or where the name/price pairing is ambiguous — those get flagged for the user to double-check.

Output this exact JSON structure:
{
  "storeName": "string",
  "date": "YYYY-MM-DD or null",
  "paymentMethod": "string or null",
  "subtotal": number or null,
  "tax": number or null,
  "total": number or null,
  "items": [
    {
      "name": "Full name as printed on receipt",
      "normalizedName": "generic product, lowercase, no store/brand/size/marketing words",
      "quantity": integer,
      "unitPrice": decimal,
      "totalPrice": decimal,
      "confidence": decimal between 0.0 and 1.0
    }
  ]
}`;

// ---------------------------------------------------------------------------
// Main handler
// ---------------------------------------------------------------------------

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return preflight();

  if (req.method !== "POST") {
    return jsonError(405, "Method not allowed");
  }

  try {
    // ── 1. Validate JWT and extract user ─────────────────────────────────
    const authHeader = req.headers.get("Authorization");
    if (!authHeader?.startsWith("Bearer ")) {
      return jsonError(401, "Missing or malformed Authorization header");
    }
    const jwt = authHeader.slice(7);

    // Use the service-role client so we can write to clearlist_api_usage.
    const supabase = createClient(SUPABASE_URL, SUPABASE_SERVICE_KEY, {
      auth: { persistSession: false },
    });

    // Verify the JWT and get the user.
    const { data: userData, error: userError } = await supabase.auth.getUser(jwt);
    if (userError || !userData.user) {
      return jsonError(401, "Invalid or expired JWT");
    }
    const userId = userData.user.id;

    // ── 2. Parse request body ─────────────────────────────────────────────
    let body: RequestBody;
    try {
      body = await readRequestBody(req);
    } catch (error) {
      if (error instanceof RequestValidationError) return jsonError(error.status, error.message);
      return jsonError(400, "Could not read receipt request");
    }
    const hasImage = Boolean(body.imageBase64);

    if (!ANTHROPIC_API_KEY) {
      return jsonError(500, "ANTHROPIC_API_KEY is not configured on the server");
    }

    // ── 3. Rate limiting (atomic: parallel requests can't all pass) ───────
    const { data: quota, error: quotaError } = await supabase.rpc("reserve_receipt_scan_attempt", {
      p_user: userId,
      p_limit: DAILY_LIMIT,
    });
    if (quotaError || !quota) {
      console.error("Rate-limit reservation failed:", quotaError);
      return jsonError(500, "Could not check rate limit");
    }
    if (!quota.allowed) {
      if (quota.reason === "account_unavailable") {
        return jsonError(403, "Account unavailable");
      }
      if (quota.reason === "attempts") {
        return jsonError(429, "Receipt scan attempt limit reached. Please try again after the rolling 24-hour window.");
      }
      return jsonError(429, `Daily limit of ${DAILY_LIMIT} receipt scans reached. The limit is a rolling 24-hour window — try again in a few hours.`);
    }
    const reservationId: string = quota.reservation_id;
    const usedToday: number = quota.used;

    // ── 4. Call Anthropic API ─────────────────────────────────────────────
    const startMs = Date.now();
    let anthropicRes: Response;
    try {
      anthropicRes = hasImage
        ? await callAnthropicImage(body.imageBase64!, body.ocrText)
        : await callAnthropicText(body.ocrText!);
    } catch (fetchErr) {
      console.error("Anthropic request failed:", fetchErr);
      await recordOutcome(supabase, reservationId, 0, 0, Date.now() - startMs, false, "NETWORK");
      return jsonError(504, "Receipt parsing timed out. Please try again.");
    }
    const latencyMs = Date.now() - startMs;

    if (!anthropicRes.ok) {
      // Do not log provider bodies; they can contain receipt content.
      console.error(`Anthropic API error ${anthropicRes.status}`);
      await anthropicRes.body?.cancel();
      await recordOutcome(supabase, reservationId, 0, 0, latencyMs, false, `HTTP_${anthropicRes.status}`);
      return jsonError(502, "Receipt parsing temporarily unavailable");
    }

    // ── 5. Validate the provider envelope and receipt before returning 200 ──
    let receipt: ParsedReceipt;
    let inputTokens = 0;
    let outputTokens = 0;
    try {
      const anthropicJson = await anthropicRes.json();
      if (!anthropicJson || !Array.isArray(anthropicJson.content) || anthropicJson.stop_reason === "max_tokens") {
        throw new Error("Invalid or truncated provider response");
      }
      const rawText = anthropicJson.content.find((part: { type?: string }) => part?.type === "text")?.text;
      const usageCount = (value: unknown): number => typeof value === "number" && Number.isSafeInteger(value) && value >= 0 && value <= 2_147_483_647 ? value : 0;
      inputTokens = usageCount(anthropicJson.usage?.input_tokens);
      outputTokens = usageCount(anthropicJson.usage?.output_tokens);
      receipt = parseReceiptJson(rawText);
    } catch {
      console.error("Receipt provider returned an invalid response");
      await recordOutcome(supabase, reservationId, inputTokens, outputTokens, latencyMs, false, "JSON_PARSE_ERROR");
      return jsonError(502, "Receipt parsing returned an unexpected format. Please try a clearer photo.");
    }

    // ── 6. Record successful usage ────────────────────────────────────────
    await recordOutcome(supabase, reservationId, inputTokens, outputTokens, latencyMs, true, null);

    const newUsedToday = usedToday;
    const scansRemaining = Math.max(0, DAILY_LIMIT - newUsedToday);

    return json({ receipt, scansUsedToday: newUsedToday, scansRemaining });
  } catch (err) {
    console.error("Unhandled error:", err);
    return jsonError(500, "Internal server error");
  }
});

// ---------------------------------------------------------------------------
// Anthropic API calls
// ---------------------------------------------------------------------------

/** Sends the receipt image to Claude Vision (preferred — best accuracy). */
async function callAnthropicImage(imageBase64: string, ocrText?: string): Promise<Response> {
  const contentParts: unknown[] = [
    {
      type: "image",
      source: {
        type:       "base64",
        media_type: "image/jpeg",
        data:       imageBase64,
      },
    },
  ];

  if (ocrText && ocrText.trim().length > 0) {
    contentParts.push({
      type: "text",
      text: `Supplementary Apple Vision OCR text (use for any unclear regions):\n\n${ocrText}`,
    });
  }

  return fetch("https://api.anthropic.com/v1/messages", {
    method: "POST",
    signal: AbortSignal.timeout(ANTHROPIC_TIMEOUT_MS),
    headers: {
      "x-api-key":         ANTHROPIC_API_KEY,
      "anthropic-version": "2023-06-01",
      "content-type":      "application/json",
    },
    body: JSON.stringify({
      model: MODEL,
      max_tokens: MAX_TOKENS,
      system: RECEIPT_PARSING_PROMPT,
      messages: [{ role: "user", content: contentParts }],
    }),
  });
}

/** Text-only fallback — used when no image is provided. */
async function callAnthropicText(ocrText: string): Promise<Response> {
  return fetch("https://api.anthropic.com/v1/messages", {
    method: "POST",
    signal: AbortSignal.timeout(ANTHROPIC_TIMEOUT_MS),
    headers: {
      "x-api-key":         ANTHROPIC_API_KEY,
      "anthropic-version": "2023-06-01",
      "content-type":      "application/json",
    },
    body: JSON.stringify({
      model: MODEL,
      max_tokens: MAX_TOKENS,
      system: RECEIPT_PARSING_PROMPT,
      messages: [
        {
          role:    "user",
          content: `Parse this receipt. OCR text lines extracted by Apple Vision:\n\n${ocrText}`,
        },
      ],
    }),
  });
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

/** Finalizes the reserved attempt. Failures release the successful-scan slot
 *  but still count toward the separate attempt ceiling. */
async function recordOutcome(
  supabase: SupabaseClient,
  reservationId: string,
  inputTokens: number,
  outputTokens: number,
  latencyMs: number,
  success: boolean,
  errorCode: string | null
): Promise<void> {
  const { error } = await supabase.from("clearlist_api_usage").update({
    model:         MODEL,
    input_tokens:  inputTokens,
    output_tokens: outputTokens,
    latency_ms:    latencyMs,
    success,
    error_code:    errorCode,
  }).eq("id", reservationId);
  if (error) {
    // Non-fatal — log but don't surface to the user
    console.error("Failed to log API usage:", error);
  }
}

function jsonError(status: number, message: string): Response {
  return json({ error: message }, status);
}
