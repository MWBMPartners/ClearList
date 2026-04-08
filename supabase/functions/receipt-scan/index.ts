/**
 * receipt-scan — Supabase Edge Function
 *
 * Proxies receipt image scanning to the Anthropic API.
 * The Anthropic API key is stored in Supabase secrets (ANTHROPIC_API_KEY)
 * and never exposed to the iOS client.
 *
 * Rate limiting:
 *   - Authenticated users: 20 scans per 24 h (tracked against user_id)
 *   - Anonymous requests: 20 scans per 24 h (tracked against X-Device-Token header)
 *
 * Request:
 *   POST /functions/v1/receipt-scan
 *   Headers:
 *     Authorization: Bearer <supabase-anon-or-user-jwt>   (optional for anon)
 *     X-Device-Token: <per-install UUID>                  (always required)
 *     Content-Type: application/json
 *   Body: { "imageBase64": "<base64>", "mimeType": "image/jpeg" | "image/png" }
 *
 * Response 200: { ... structured receipt JSON from Claude ... }
 * Response 429: { "error": "RATE_LIMIT_EXCEEDED" }
 * Response 400: { "error": "INVALID_REQUEST" }
 * Response 500: { "error": "UPSTREAM_ERROR" }
 *
 * Deploy:
 *   supabase functions deploy receipt-scan
 *   supabase secrets set ANTHROPIC_API_KEY=sk-ant-...
 */

import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const ANTHROPIC_API_KEY = Deno.env.get("ANTHROPIC_API_KEY")!;
const SUPABASE_URL      = Deno.env.get("SUPABASE_URL")!;
const SUPABASE_SERVICE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;

// Limits
const DAILY_SCAN_LIMIT = 20;
const MAX_IMAGE_BYTES  = 5 * 1024 * 1024; // 5 MB base64-decoded

// Claude model to use
const CLAUDE_MODEL = "claude-sonnet-4-6";

// The structured receipt extraction prompt
const SYSTEM_PROMPT = `You are a receipt data extraction engine. Given a receipt image, extract ALL items and return ONLY valid JSON — no markdown, no explanation, no wrapping text.

Return this exact structure:
{
  "storeName": "string",
  "receiptDate": "YYYY-MM-DD or null",
  "total": number or null,
  "subtotal": number or null,
  "tax": number or null,
  "paymentMethod": "string or null",
  "items": [
    {
      "name": "string (clean product name)",
      "quantity": number,
      "unit": "each|kg|lb|g|oz|L|ml|pack|bunch|dozen",
      "unitPrice": number or null,
      "totalPrice": number or null,
      "category": "produce|meatSeafood|dairy|bakery|cannedPantry|frozen|beverages|snacks|spicesCondiments|household|cleaning|healthPharmacy|other",
      "confidence": number between 0 and 1,
      "brand": "string or null"
    }
  ]
}

Rules:
- confidence: 1.0 = clearly readable, 0.5 = partially obscured, 0.0 = guessed
- Clean item names: remove SKU codes, abbreviations, excessive CAPS
- If a price is missing, set it to null (do not guess)
- Extract ALL line items including discounts (negative price) and fees`;

Deno.serve(async (req: Request) => {
  // ── CORS preflight ──────────────────────────────────────────────────────
  if (req.method === "OPTIONS") {
    return new Response(null, {
      headers: {
        "Access-Control-Allow-Origin":  "*",
        "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type, x-device-token",
        "Access-Control-Allow-Methods": "POST, OPTIONS",
      },
    });
  }

  if (req.method !== "POST") {
    return jsonError("METHOD_NOT_ALLOWED", 405);
  }

  // ── Parse request ───────────────────────────────────────────────────────
  let body: { imageBase64: string; mimeType: string };
  try {
    body = await req.json();
  } catch {
    return jsonError("INVALID_REQUEST", 400);
  }

  const { imageBase64, mimeType } = body;

  if (!imageBase64 || !mimeType) {
    return jsonError("INVALID_REQUEST: imageBase64 and mimeType are required", 400);
  }

  const allowedMimeTypes = ["image/jpeg", "image/png", "image/webp", "image/gif"];
  if (!allowedMimeTypes.includes(mimeType)) {
    return jsonError("INVALID_REQUEST: unsupported mimeType", 400);
  }

  // Rough size check (base64 is ~4/3 of binary size)
  if (imageBase64.length > MAX_IMAGE_BYTES * 1.4) {
    return jsonError("INVALID_REQUEST: image too large (max 5 MB)", 400);
  }

  // ── Identify caller ─────────────────────────────────────────────────────
  const deviceToken = req.headers.get("x-device-token") ?? null;
  let userId: string | null = null;

  const authHeader = req.headers.get("authorization");
  if (authHeader?.startsWith("Bearer ")) {
    const jwt = authHeader.slice(7);
    const supabase = createClient(SUPABASE_URL, SUPABASE_SERVICE_KEY);
    const { data: { user }, error } = await supabase.auth.getUser(jwt);
    if (!error && user) {
      userId = user.id;
    }
  }

  if (!userId && !deviceToken) {
    return jsonError("UNAUTHORIZED: provide a JWT or X-Device-Token", 401);
  }

  // ── Rate limit check ────────────────────────────────────────────────────
  const supabaseAdmin = createClient(SUPABASE_URL, SUPABASE_SERVICE_KEY);

  const { data: isAllowed, error: rlError } = await supabaseAdmin.rpc(
    "check_scan_rate_limit",
    {
      p_user_id:      userId,
      p_device_token: deviceToken,
      p_daily_limit:  DAILY_SCAN_LIMIT,
    }
  );

  if (rlError) {
    console.error("Rate limit check error:", rlError);
    return jsonError("INTERNAL_ERROR", 500);
  }

  if (!isAllowed) {
    // Log the rejected attempt
    await supabaseAdmin.from("receipt_scan_log").insert({
      user_id:      userId,
      device_token: deviceToken,
      scan_method:  "claude",
      success:      false,
      error_code:   "RATE_LIMIT_EXCEEDED",
    });
    return jsonError("RATE_LIMIT_EXCEEDED", 429);
  }

  // ── Call Anthropic API ──────────────────────────────────────────────────
  let claudeResult: unknown;
  let scanSuccess = false;

  try {
    const anthropicResponse = await fetch("https://api.anthropic.com/v1/messages", {
      method: "POST",
      headers: {
        "Content-Type":      "application/json",
        "anthropic-version": "2023-06-01",
        "x-api-key":         ANTHROPIC_API_KEY,
      },
      body: JSON.stringify({
        model: CLAUDE_MODEL,
        max_tokens: 4096,
        system: SYSTEM_PROMPT,
        messages: [
          {
            role: "user",
            content: [
              {
                type: "image",
                source: {
                  type:       "base64",
                  media_type: mimeType,
                  data:       imageBase64,
                },
              },
              {
                type: "text",
                text: "Extract all items from this receipt and return the JSON.",
              },
            ],
          },
        ],
      }),
    });

    if (!anthropicResponse.ok) {
      const errText = await anthropicResponse.text();
      console.error("Anthropic error:", anthropicResponse.status, errText);
      await logScan(supabaseAdmin, userId, deviceToken, false, "ANTHROPIC_ERROR");
      return jsonError("UPSTREAM_ERROR", 502);
    }

    const anthropicData = await anthropicResponse.json() as {
      content: Array<{ type: string; text: string }>;
    };

    const rawText = anthropicData.content?.[0]?.text ?? "";

    // Strip markdown code fences if present, then parse JSON
    let jsonStr = rawText;
    const fenceMatch = rawText.match(/```(?:json)?\s*([\s\S]*?)```/);
    if (fenceMatch) {
      jsonStr = fenceMatch[1].trim();
    } else {
      const braceMatch = rawText.match(/\{[\s\S]*\}/);
      if (braceMatch) {
        jsonStr = braceMatch[0];
      }
    }

    claudeResult = JSON.parse(jsonStr);
    scanSuccess = true;

  } catch (err) {
    console.error("Scan processing error:", err);
    await logScan(supabaseAdmin, userId, deviceToken, false, "PARSE_ERROR");
    return jsonError("UPSTREAM_ERROR", 500);
  }

  // ── Log success ─────────────────────────────────────────────────────────
  await logScan(supabaseAdmin, userId, deviceToken, true, null);

  return new Response(JSON.stringify(claudeResult), {
    headers: {
      "Content-Type":                "application/json",
      "Access-Control-Allow-Origin": "*",
    },
  });
});

// ── Helpers ─────────────────────────────────────────────────────────────────

function jsonError(message: string, status: number): Response {
  return new Response(JSON.stringify({ error: message }), {
    status,
    headers: {
      "Content-Type":                "application/json",
      "Access-Control-Allow-Origin": "*",
    },
  });
}

async function logScan(
  supabase: ReturnType<typeof createClient>,
  userId: string | null,
  deviceToken: string | null,
  success: boolean,
  errorCode: string | null
): Promise<void> {
  await supabase.from("receipt_scan_log").insert({
    user_id:      userId,
    device_token: deviceToken,
    scan_method:  "claude",
    success,
    error_code:   errorCode,
  });
}
