/**
 * ClearList Receipt Proxy — Cloudflare Worker
 *
 * PURPOSE
 * -------
 * Acts as a secure intermediary between the ClearList iOS app and the Anthropic
 * API. The real API key is stored in a Cloudflare Worker secret (env var), never
 * in the app binary. The worker:
 *   1. Authenticates the caller via a shared secret (PROXY_AUTH_SECRET)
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
 * 4. Set your secrets:
 *      wrangler secret put ANTHROPIC_API_KEY
 *      wrangler secret put PROXY_AUTH_SECRET
 *    (paste your keys when prompted — never committed to source control)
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
 * ANTHROPIC_API_KEY    — your Anthropic API key (required)
 * PROXY_AUTH_SECRET    — shared secret the iOS app sends in X-Proxy-Secret header (required)
 * ALLOWED_ORIGINS      — optional comma-separated allowed origins (default: block all browser requests)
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
    const url = new URL(request.url);

    // CORS preflight — only allow configured origins (no wildcard)
    if (request.method === "OPTIONS") {
      return corsResponse(env, request, null, 204);
    }

    // Only accept POST /scan-receipt
    if (request.method !== "POST" || url.pathname !== "/scan-receipt") {
      return new Response("Not found", { status: 404 });
    }

    try {
      // 1. Authenticate — require shared secret in header
      const proxySecret = request.headers.get("x-proxy-secret");
      if (!env.PROXY_AUTH_SECRET || !proxySecret) {
        return errorResponse(env, request, 401, "Missing authentication");
      }
      if (!timingSafeEqual(proxySecret, env.PROXY_AUTH_SECRET)) {
        return errorResponse(env, request, 403, "Invalid authentication");
      }

      // 2. Parse and validate the request body
      let body;
      try {
        body = await request.json();
      } catch {
        return errorResponse(env, request, 400, "Invalid JSON body");
      }

      const { imageBase64, mimeType, deviceToken } = body;

      if (!imageBase64 || typeof imageBase64 !== "string") {
        return errorResponse(env, request, 400, "Missing or invalid imageBase64");
      }
      if (!deviceToken || typeof deviceToken !== "string" || deviceToken.length < 8) {
        return errorResponse(env, request, 400, "Missing or invalid deviceToken");
      }

      // 3. Validate image size (base64 inflates ~33%, so ×0.75 gives raw bytes)
      const estimatedBytes = (imageBase64.length * 3) / 4;
      if (estimatedBytes > MAX_IMAGE_BYTES) {
        return errorResponse(env, request, 413, "Image too large — max 5 MB");
      }

      // 4. Validate MIME type
      const allowedTypes = ["image/jpeg", "image/png", "image/webp", "image/gif"];
      const safeMime = allowedTypes.includes(mimeType) ? mimeType : "image/jpeg";

      // 5. Rate limiting — per-device rolling 24-hour window using KV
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
        return errorResponse(env, request, 429, `Daily scan limit reached (${MAX_SCANS_PER_DAY}/day). Resets at ${resetAt}.`);
      }

      // Record this scan
      scanLog.push(now);
      // Store with 25-hour TTL so stale entries auto-expire
      ctx.waitUntil(
        env.RATE_LIMIT.put(rateLimitKey, JSON.stringify(scanLog), { expirationTtl: 90000 })
      );

      // 6. Forward to Anthropic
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
        return errorResponse(env, request, 502, "Receipt AI unavailable — please try again");
      }

      const anthropicData = await anthropicResponse.json();

      // 7. Extract the text content and validate it's JSON
      const textContent = anthropicData?.content?.find(c => c.type === "text")?.text ?? "";
      const cleaned = textContent.replace(/^```(?:json)?\s*/i, "").replace(/\s*```$/i, "").trim();

      let parsedReceipt;
      try {
        parsedReceipt = JSON.parse(cleaned);
      } catch {
        console.error("Failed to parse Anthropic response as JSON:", cleaned.slice(0, 200));
        return errorResponse(env, request, 502, "Receipt AI returned an unexpected response format");
      }

      // 8. Return the structured receipt data to the iOS app
      return corsResponse(env, request, { receipt: parsedReceipt, scansUsed: scanLog.length, scansRemaining: MAX_SCANS_PER_DAY - scanLog.length }, 200);

    } catch (err) {
      console.error("Unhandled error:", err);
      return errorResponse(env, request, 500, "Internal error");
    }
  }
};

// ── Helpers ───────────────────────────────────────────────────────────────────

/**
 * Returns the allowed CORS origin for this request, or null if not allowed.
 * Native iOS apps don't send an Origin header, so they always pass through.
 * Browser requests are blocked unless ALLOWED_ORIGINS is configured.
 */
function getAllowedOrigin(env, request) {
  const origin = request.headers.get("origin");
  // Native apps don't send Origin — allow these through
  if (!origin) return null;
  // If ALLOWED_ORIGINS is configured, check against the list
  const allowed = (env.ALLOWED_ORIGINS || "").split(",").map(s => s.trim()).filter(Boolean);
  if (allowed.length > 0 && allowed.includes(origin)) return origin;
  // Block all other browser origins
  return null;
}

function corsResponse(env, request, body, status = 200) {
  const origin = getAllowedOrigin(env, request);
  const headers = {
    "Content-Type": "application/json",
  };
  // Only add CORS headers if the origin is explicitly allowed
  if (origin) {
    headers["Access-Control-Allow-Origin"] = origin;
    headers["Access-Control-Allow-Methods"] = "POST, OPTIONS";
    headers["Access-Control-Allow-Headers"] = "Content-Type, X-Proxy-Secret";
    headers["Vary"] = "Origin";
  }
  return new Response(body ? JSON.stringify(body) : null, { status, headers });
}

function errorResponse(env, request, status, message) {
  return corsResponse(env, request, { error: message }, status);
}

/**
 * Constant-time string comparison to prevent timing attacks on the shared secret.
 */
function timingSafeEqual(a, b) {
  if (typeof a !== "string" || typeof b !== "string") return false;
  const encoder = new TextEncoder();
  const aBuf = encoder.encode(a);
  const bBuf = encoder.encode(b);
  if (aBuf.length !== bBuf.length) return false;
  let result = 0;
  for (let i = 0; i < aBuf.length; i++) {
    result |= aBuf[i] ^ bBuf[i];
  }
  return result === 0;
}
