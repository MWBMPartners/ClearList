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
 * 422  missing imageBase64 and ocrText
 * 429  daily rate limit exceeded (30 scans/user/day, rolling 24 h)
 * 502  Anthropic API error
 * 500  unexpected internal error
 */

import { serve } from "https://deno.land/std@0.168.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

// ---------------------------------------------------------------------------
// Configuration
// ---------------------------------------------------------------------------

const ANTHROPIC_API_KEY = Deno.env.get("ANTHROPIC_API_KEY") ?? "";
const SUPABASE_URL      = Deno.env.get("SUPABASE_URL")      ?? "";
const SUPABASE_SERVICE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";

const DAILY_LIMIT   = 30;          // scans per user per rolling 24h
const MODEL         = "claude-sonnet-4-6";
const MAX_TOKENS    = 4096;

// ---------------------------------------------------------------------------
// Types
// ---------------------------------------------------------------------------

interface RequestBody {
  imageBase64?: string;
  ocrText?: string;
}

interface ReceiptItem {
  name: string;
  normalizedName: string;
  quantity: number;
  unitPrice: number;
  totalPrice: number;
  confidence: number;
}

interface ParsedReceipt {
  storeName: string;
  date: string | null;
  paymentMethod: string | null;
  subtotal: number | null;
  tax: number | null;
  total: number | null;
  items: ReceiptItem[];
}

// ---------------------------------------------------------------------------
// Receipt parsing prompt
// ---------------------------------------------------------------------------

const RECEIPT_PARSING_PROMPT = `You are a receipt parser. Look at the receipt image (or OCR text if no image) and extract all purchased items with their prices.

CRITICAL RULES:
1. Return ONLY a valid JSON object — no markdown, no code fences, no explanation.
2. Include EVERY line item that has an associated price. Do not skip any products.
3. For item names: use the FULL name as printed (e.g. "Tesco 2% Fat Greek Style Yogurt 500g").
4. For normalizedName: strip weights, sizes, pack counts, and brand names to get the core item (e.g. "greek yogurt").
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
      "normalizedName": "core item, no weight/size/brand",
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

serve(async (req: Request) => {
  // ── CORS pre-flight (for web app in future) ────────────────────────────
  if (req.method === "OPTIONS") {
    return new Response(null, {
      headers: {
        "Access-Control-Allow-Origin":  "*",
        "Access-Control-Allow-Methods": "POST, OPTIONS",
        "Access-Control-Allow-Headers": "Authorization, Content-Type",
      },
    });
  }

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
      body = await req.json() as RequestBody;
    } catch {
      return jsonError(400, "Invalid JSON body");
    }

    const hasImage = typeof body.imageBase64 === "string" && body.imageBase64.trim().length > 0;
    const hasText  = typeof body.ocrText     === "string" && body.ocrText.trim().length > 0;
    if (!hasImage && !hasText) {
      return jsonError(422, "Missing required field: imageBase64 or ocrText");
    }

    // ── 3. Rate limiting ──────────────────────────────────────────────────
    const windowStart = new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString();
    const { count, error: countError } = await supabase
      .from("clearlist_api_usage")
      .select("id", { count: "exact", head: true })
      .eq("user_id", userId)
      .eq("endpoint", "parse-receipt")
      .eq("success", true)
      .gte("called_at", windowStart);

    if (countError) {
      console.error("Rate-limit query failed:", countError);
      return jsonError(500, "Could not check rate limit");
    }

    const usedToday = count ?? 0;
    if (usedToday >= DAILY_LIMIT) {
      return jsonError(429, `Daily limit of ${DAILY_LIMIT} receipt scans reached. The limit is a rolling 24-hour window — try again in a few hours.`);
    }

    // ── 4. Call Anthropic API ─────────────────────────────────────────────
    if (!ANTHROPIC_API_KEY) {
      return jsonError(500, "ANTHROPIC_API_KEY is not configured on the server");
    }

    const startMs = Date.now();
    const anthropicRes = hasImage
      ? await callAnthropicImage(body.imageBase64!, body.ocrText)
      : await callAnthropicText(body.ocrText!);
    const latencyMs = Date.now() - startMs;

    if (!anthropicRes.ok) {
      const errBody = await anthropicRes.text();
      console.error(`Anthropic API error ${anthropicRes.status}: ${errBody}`);
      // Log the failed attempt (success = false)
      await logUsage(supabase, userId, MODEL, 0, 0, latencyMs, false, `HTTP_${anthropicRes.status}`);
      return jsonError(502, "Receipt parsing temporarily unavailable");
    }

    const anthropicJson = await anthropicRes.json();
    const rawText: string = anthropicJson?.content?.[0]?.text ?? "";
    const inputTokens: number  = anthropicJson?.usage?.input_tokens  ?? 0;
    const outputTokens: number = anthropicJson?.usage?.output_tokens ?? 0;

    // ── 5. Parse Claude's JSON response ───────────────────────────────────
    let receipt: ParsedReceipt;
    try {
      receipt = parseReceiptJson(rawText);
    } catch (parseErr) {
      console.error("JSON parse error:", parseErr);
      await logUsage(supabase, userId, MODEL, inputTokens, outputTokens, latencyMs, false, "JSON_PARSE_ERROR");
      return jsonError(500, "Receipt parsing returned an unexpected format");
    }

    // ── 6. Log successful usage ───────────────────────────────────────────
    await logUsage(supabase, userId, MODEL, inputTokens, outputTokens, latencyMs, true, null);

    const newUsedToday = usedToday + 1;
    const scansRemaining = Math.max(0, DAILY_LIMIT - newUsedToday);

    return new Response(
      JSON.stringify({
        receipt,
        scansUsedToday: newUsedToday,
        scansRemaining,
      }),
      {
        status: 200,
        headers: {
          "Content-Type": "application/json",
          "Access-Control-Allow-Origin": "*",
        },
      }
    );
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
// Parse Claude's raw text output into ParsedReceipt
// ---------------------------------------------------------------------------

function parseReceiptJson(raw: string): ParsedReceipt {
  // Strip any accidental markdown fences
  const cleaned = raw
    .trim()
    .replace(/^```json\s*/i, "")
    .replace(/^```\s*/,       "")
    .replace(/\s*```$/,       "")
    .trim();

  const dict = JSON.parse(cleaned);

  const items: ReceiptItem[] = (dict.items ?? []).map((item: Record<string, unknown>) => {
    const totalPrice = Number(item.totalPrice ?? 0);
    const quantity   = Math.max(Number(item.quantity ?? 1), 1);
    const unitPrice  = Number(item.unitPrice  ?? totalPrice / quantity);

    // Real model-reported confidence, clamped to [0, 1]; conservative
    // fallback when the model omits it.
    const rawConfidence = Number(item.confidence);
    const confidence = Number.isFinite(rawConfidence)
      ? Math.min(Math.max(rawConfidence, 0), 1)
      : 0.9;

    return {
      name:           String(item.name           ?? ""),
      normalizedName: String(item.normalizedName ?? item.name ?? "").toLowerCase().trim(),
      quantity,
      unitPrice,
      totalPrice,
      confidence,
    };
  });

  // If total is missing but items are present, sum item totals
  const total = dict.total != null
    ? Number(dict.total)
    : items.length > 0
      ? items.reduce((s: number, i: ReceiptItem) => s + i.totalPrice, 0)
      : null;

  return {
    storeName:     String(dict.storeName     ?? "Unknown Store"),
    date:          dict.date          != null ? String(dict.date)          : null,
    paymentMethod: dict.paymentMethod != null ? String(dict.paymentMethod) : null,
    subtotal:      dict.subtotal      != null ? Number(dict.subtotal)      : null,
    tax:           dict.tax           != null ? Number(dict.tax)           : null,
    total,
    items,
  };
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

async function logUsage(
  supabase: ReturnType<typeof createClient>,
  userId: string,
  model: string,
  inputTokens: number,
  outputTokens: number,
  latencyMs: number,
  success: boolean,
  errorCode: string | null
): Promise<void> {
  const { error } = await supabase.from("clearlist_api_usage").insert({
    user_id:       userId,
    endpoint:      "parse-receipt",
    model,
    input_tokens:  inputTokens,
    output_tokens: outputTokens,
    latency_ms:    latencyMs,
    success,
    error_code:    errorCode,
  });
  if (error) {
    // Non-fatal — log but don't surface to the user
    console.error("Failed to log API usage:", error);
  }
}

function jsonError(status: number, message: string): Response {
  return new Response(
    JSON.stringify({ error: message }),
    {
      status,
      headers: {
        "Content-Type": "application/json",
        "Access-Control-Allow-Origin": "*",
      },
    }
  );
}
