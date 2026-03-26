/**
 * parse-receipt — Supabase Edge Function
 * =======================================
 * Accepts a base64-encoded receipt image + a Supabase user JWT, validates the
 * user, enforces a per-user daily rate limit, then calls the Anthropic API and
 * returns structured receipt data.
 *
 * The Anthropic API key is stored as a Deno environment variable (set via
 * `supabase secrets set ANTHROPIC_API_KEY=sk-ant-...`). It NEVER touches the
 * client app binary.
 *
 * REQUEST  (POST /functions/v1/parse-receipt)
 * -------------------------------------------
 * Headers:
 *   Authorization: Bearer <supabase_jwt>     ← required, from supabase.auth.session()
 *   Content-Type: application/json
 *
 * Body:
 * {
 *   "imageBase64": "<jpeg base64>",
 *   "mimeType":    "image/jpeg"              ← optional, defaults to image/jpeg
 * }
 *
 * RESPONSE  200
 * -------------
 * {
 *   "receipt": {
 *     "storeName":     "Tesco",
 *     "date":          "2026-03-26",
 *     "paymentMethod": "Visa",
 *     "subtotal":      18.40,
 *     "tax":           null,
 *     "total":         18.40,
 *     "items": [
 *       {
 *         "name":           "Tesco 2% Fat Greek Style Yogurt 500g",
 *         "normalizedName": "greek yogurt",
 *         "quantity":       1,
 *         "unitPrice":      1.50,
 *         "totalPrice":     1.50,
 *         "confidence":     0.97
 *       }
 *     ]
 *   },
 *   "scansUsedToday": 3,
 *   "scansRemaining": 27
 * }
 *
 * ERRORS
 * ------
 * 401  missing or invalid JWT
 * 413  image too large (> 5 MB base64)
 * 422  missing imageBase64 field
 * 429  daily rate limit exceeded (30 scans/user/day)
 * 502  Anthropic API error (forwarded status + message)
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

const DAILY_LIMIT   = 30;          // scans per user per 24h
const MAX_IMAGE_B64 = 5_000_000;   // ~5 MB base64 — Anthropic limit is ~5 MB decoded
const MODEL         = "claude-sonnet-4-6";
const MAX_TOKENS    = 4096;

// ---------------------------------------------------------------------------
// Types
// ---------------------------------------------------------------------------

interface RequestBody {
  imageBase64: string;
  mimeType?: string;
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

    if (!body.imageBase64 || typeof body.imageBase64 !== "string") {
      return jsonError(422, "Missing required field: imageBase64");
    }
    if (body.imageBase64.length > MAX_IMAGE_B64) {
      return jsonError(413, `Image too large (max ${MAX_IMAGE_B64 / 1_000_000} MB base64)`);
    }

    const mimeType = body.mimeType ?? "image/jpeg";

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
      return jsonError(429, `Daily limit of ${DAILY_LIMIT} receipt scans reached. Resets in ${hoursUntilMidnight()} hours.`);
    }

    // ── 4. Call Anthropic API ─────────────────────────────────────────────
    if (!ANTHROPIC_API_KEY) {
      return jsonError(500, "ANTHROPIC_API_KEY is not configured on the server");
    }

    const startMs = Date.now();
    const anthropicRes = await callAnthropicVision(body.imageBase64, mimeType);
    const latencyMs = Date.now() - startMs;

    if (!anthropicRes.ok) {
      const errBody = await anthropicRes.text();
      // Log the failed attempt (success = false)
      await logUsage(supabase, userId, MODEL, 0, 0, latencyMs, false, `HTTP_${anthropicRes.status}`);
      return jsonError(502, `Anthropic API error ${anthropicRes.status}: ${errBody}`);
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
      await logUsage(supabase, userId, MODEL, inputTokens, outputTokens, latencyMs, false, "JSON_PARSE_ERROR");
      return jsonError(500, `Could not parse Claude's response: ${parseErr}`);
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
// Anthropic API call
// ---------------------------------------------------------------------------

async function callAnthropicVision(base64: string, mimeType: string): Promise<Response> {
  const prompt = `You are a receipt parser. Analyse this receipt image carefully and extract its contents as JSON.

CRITICAL RULES:
1. Return ONLY a valid JSON object — no markdown, no code fences, no explanation.
2. Distinguish item names from prices. On UK receipts prices appear in the RIGHT column.
3. Include EVERY line item that has a price.
4. For item names: keep the FULL name exactly as printed.
5. For normalizedName: strip weights, sizes, pack counts, and brand names to get the core ingredient (e.g. "greek yogurt").
6. If a quantity prefix exists like "3 x" or "QTY 3", capture it in the quantity field.
7. unitPrice = totalPrice / quantity.
8. Ignore loyalty points, VAT-code letters (A/B/D), EAN barcodes, cashier names, store headers.
9. Use null for fields that are genuinely absent — never 0 for missing totals.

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
      "name": "Full name as printed",
      "normalizedName": "core ingredient, no weight/size/brand",
      "quantity": integer,
      "unitPrice": decimal,
      "totalPrice": decimal
    }
  ]
}`;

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
      messages: [
        {
          role: "user",
          content: [
            {
              type: "image",
              source: {
                type:       "base64",
                media_type: mimeType,
                data:       base64,
              },
            },
            {
              type: "text",
              text: prompt,
            },
          ],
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

    return {
      name:           String(item.name           ?? ""),
      normalizedName: String(item.normalizedName ?? item.name ?? "").toLowerCase().trim(),
      quantity,
      unitPrice,
      totalPrice,
      confidence: 0.97,   // Claude vision is highly reliable
    };
  });

  // If total is missing but items are present, sum item totals
  const total = dict.total != null
    ? Number(dict.total)
    : items.length > 0
      ? items.reduce((s, i) => s + i.totalPrice, 0)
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

function hoursUntilMidnight(): number {
  const now = new Date();
  const midnight = new Date(now);
  midnight.setUTCHours(24, 0, 0, 0);
  return Math.ceil((midnight.getTime() - now.getTime()) / (1000 * 60 * 60));
}
