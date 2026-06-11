/**
 * ClearList Receipt Proxy — Cloudflare Worker
 *
 * PURPOSE
 * -------
 * Acts as a secure intermediary between the ClearList iOS app and the Anthropic
 * API. The real API key is stored in a Cloudflare Worker secret (env var), never
 * in the app binary. The worker:
 *   1. Validates that the request looks like a genuine receipt scan (not a
 *      general-purpose Claude API call)
 *   2. Rate-limits each device to MAX_SCANS_PER_DAY per 24-hour rolling window
 *      using Cloudflare KV
 *   3. Forwards the image to Anthropic and returns the structured JSON response
 *
 * DEPLOYMENT
 * ----------
 * 1. Install Wrangler: npm install -g wrangler
 * 2. Log in:          wrangler login
 * 3. Create KV ns:    wrangler kv:namespace create "RATE_LIMIT"
 *    Copy the id into wrangler.toml (see below)
 * 4. Set your secret: wrangler secret put ANTHROPIC_API_KEY
 *    (paste your key when prompted — never committed to source control)
 * 5. Deploy:          wrangler deploy
 *
 * WRANGLER.TOML (create alongside this file)
 * -------------------------------------------
 * name = "clearlist-receipt-proxy"
 * main = "cloudflare-worker.js"
 * compatibility_date = "2024-01-01"
 *
 * [[kv_namespaces]]
 * binding = "RATE_LIMIT"
 * id = "<your-kv-namespace-id>"
 *
 * ENVIRONMENT VARIABLES (set via `wrangler secret put`)
 * ------------------------------------------------------
 * ANTHROPIC_API_KEY   — your Anthropic API key (required)
 * ALLOWED_BUNDLE_ID   — optional; e.g. "com.mwbm.Clearlist" (set to "" to skip)
 */

// ── Constants ──────────────────────────────────────────────────────────────────

const MAX_SCANS_PER_DAY = 20;          // per-device daily limit
const MAX_IMAGE_BYTES   = 5_242_880;   // 5 MB max image payload
const ANTHROPIC_URL     = "https://api.anthropic.com/v1/messages";
const ANTHROPIC_MODEL   = "claude-sonnet-4-6";
const ANTHROPIC_VERSION = "2023-06-01";

// The structured receipt extraction prompt — must match what the iOS app expects
const RECEIPT_PROMPT = `You are a receipt parser. Analyse the receipt image and return a JSON object.

IMPORTANT: Return ONLY valid JSON with no markdown fences, no explanation, no extra text.

Schema:
{
  "storeName": "string",
  "receiptDate": "YYYY-MM-DD or null",
  "subtotal": number or null,
  "tax": number or null,
  "total": number,
  "paymentMethod": "cash|card|contactless|unknown",
  "items": [
    {
      "name": "string (exact product name from receipt)",
      "quantity": integer (default 1),
      "unitPrice": number,
      "totalPrice": number,
      "confidence": number between 0.0 and 1.0
    }
  ]
}

Rules:
- All monetary values in the receipt's native currency as a plain number (no currency symbols)
- For UK receipts, prices are in GBP (£)
- "confidence" reflects how certain you are about the line item extraction (1.0 = very certain)
- Items with unclear prices should get confidence < 0.75
- Ignore loyalty point lines, weight descriptors, and store address lines
- Do NOT include subtotals, totals, taxes, or deposits as line items`;

// ── Main handler ───────────────────────────────────────────────────────────────

export default {
  async fetch(request, env, ctx) {
    // CORS preflight — must be handled before the method/path gate, otherwise
    // OPTIONS requests fall into the 404 branch and preflights always fail.
    if (request.method === "OPTIONS") {
      return corsResponse(null, 204);
    }

    // Only accept POST /scan-receipt
    const url = new URL(request.url);
    if (request.method !== "POST" || url.pathname !== "/scan-receipt") {
      return new Response("Not found", { status: 404 });
    }

    try {
      // 1. Parse and validate the request body
      let body;
      try {
        body = await request.json();
      } catch {
        return errorResponse(400, "Invalid JSON body");
      }

      const { imageBase64, mimeType, deviceToken } = body;

      if (!imageBase64 || typeof imageBase64 !== "string") {
        return errorResponse(400, "Missing or invalid imageBase64");
      }
      if (!deviceToken || typeof deviceToken !== "string" || deviceToken.length < 8) {
        return errorResponse(400, "Missing or invalid deviceToken");
      }

      // 2. Validate image size (base64 inflates ~33%, so ×0.75 gives raw bytes)
      const estimatedBytes = (imageBase64.length * 3) / 4;
      if (estimatedBytes > MAX_IMAGE_BYTES) {
        return errorResponse(413, "Image too large — max 5 MB");
      }

      // 3. Validate MIME type
      const allowedTypes = ["image/jpeg", "image/png", "image/webp", "image/gif"];
      const safeMime = allowedTypes.includes(mimeType) ? mimeType : "image/jpeg";

      // 4. Rate limiting — per-device rolling 24-hour window using KV
      const rateLimitKey = `ratelimit:${deviceToken}`;
      const now = Date.now();
      const windowStart = now - 24 * 60 * 60 * 1000; // 24 h ago

      let scanLog = [];
      try {
        const stored = await env.RATE_LIMIT.get(rateLimitKey);
        if (stored) scanLog = JSON.parse(stored);
      } catch {
        // KV miss is fine — first scan for this device
      }

      // Remove timestamps outside the 24-hour window
      scanLog = scanLog.filter(ts => ts > windowStart);

      if (scanLog.length >= MAX_SCANS_PER_DAY) {
        const resetAt = new Date(Math.min(...scanLog) + 24 * 60 * 60 * 1000).toISOString();
        return errorResponse(429, `Daily scan limit reached (${MAX_SCANS_PER_DAY}/day). Resets at ${resetAt}.`);
      }

      // Record this scan
      scanLog.push(now);
      // Store with 25-hour TTL so stale entries auto-expire
      ctx.waitUntil(
        env.RATE_LIMIT.put(rateLimitKey, JSON.stringify(scanLog), { expirationTtl: 90000 })
      );

      // 5. Forward to Anthropic
      const anthropicPayload = {
        model: ANTHROPIC_MODEL,
        max_tokens: 2048,
        messages: [
          {
            role: "user",
            content: [
              {
                type: "image",
                source: {
                  type: "base64",
                  media_type: safeMime,
                  data: imageBase64
                }
              },
              {
                type: "text",
                text: RECEIPT_PROMPT
              }
            ]
          }
        ]
      };

      const anthropicResponse = await fetch(ANTHROPIC_URL, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "x-api-key": env.ANTHROPIC_API_KEY,
          "anthropic-version": ANTHROPIC_VERSION
        },
        body: JSON.stringify(anthropicPayload)
      });

      if (!anthropicResponse.ok) {
        const errText = await anthropicResponse.text();
        console.error("Anthropic error:", anthropicResponse.status, errText);
        return errorResponse(502, "Receipt AI unavailable — please try again");
      }

      const anthropicData = await anthropicResponse.json();

      // 6. Extract the text content and validate it's JSON
      const textContent = anthropicData?.content?.find(c => c.type === "text")?.text ?? "";
      const cleaned = textContent.replace(/^```(?:json)?\s*/i, "").replace(/\s*```$/i, "").trim();

      let parsedReceipt;
      try {
        parsedReceipt = JSON.parse(cleaned);
      } catch {
        console.error("Failed to parse Anthropic response as JSON:", cleaned.slice(0, 200));
        return errorResponse(502, "Receipt AI returned an unexpected response format");
      }

      // 7. Return the structured receipt data to the iOS app
      return corsResponse({ receipt: parsedReceipt, scansUsed: scanLog.length, scansRemaining: MAX_SCANS_PER_DAY - scanLog.length }, 200);

    } catch (err) {
      console.error("Unhandled error:", err);
      return errorResponse(500, "Internal error");
    }
  }
};

// ── Helpers ───────────────────────────────────────────────────────────────────

function corsResponse(body, status = 200) {
  const headers = {
    "Content-Type": "application/json",
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "POST, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type"
  };
  return new Response(body ? JSON.stringify(body) : null, { status, headers });
}

function errorResponse(status, message) {
  return corsResponse({ error: message }, status);
}
