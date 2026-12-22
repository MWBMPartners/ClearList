/** Claude request/response shape for receipt parsing (raw HTTP, no SDK). */
import { MODEL_CATALOG, SMALL_MODEL } from "../_shared/inbox/cost.ts";
import type { GroceryBody } from "./validation.ts";

export const ANTHROPIC_URL = "https://api.anthropic.com/v1/messages";
export const COUNT_TOKENS_URL = "https://api.anthropic.com/v1/messages/count_tokens";
/** Haiku, while it is tested (the owner, 22 December 2026). STRONG_MODEL is the one word to change for Sonnet. */
export const MODEL: string = SMALL_MODEL;
// Thinking counts toward max_tokens even when its text is not returned; a
// 300-item receipt fits with room to spare at low effort.
export const MAX_TOKENS = 8_000;
export const ANTHROPIC_TIMEOUT_MS = 75_000; // under the client's 90 s request timeout
// Server-side fallback (`fallbacks: "default"`, Claude API only): a declined
// request is re-run on Anthropic's recommended fallback model in the same call.
// Only a model that has one accepts it: Haiku's refusals have none, and the scan is given back.
export const FALLBACK_BETA = "server-side-fallback-2026-07-01";
export const hasFallback = (model: string): boolean => MODEL_CATALOG[model]?.serverFallback != null;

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

// Structured outputs (`output_config.format`): the reply is guaranteed to be
// JSON of this shape, so a malformed reply cannot waste a paid attempt. Numeric
// and length bounds are not expressible here; validation.ts still enforces them.
export const nullable = (type: Record<string, unknown>) => ({ anyOf: [type, { type: "null" }] });
export const RECEIPT_SCHEMA = {
  type: "object",
  properties: {
    storeName: { type: "string" },
    date: nullable({ type: "string", format: "date" }),
    paymentMethod: nullable({ type: "string" }),
    subtotal: nullable({ type: "number" }),
    tax: nullable({ type: "number" }),
    total: nullable({ type: "number" }),
    items: {
      type: "array",
      items: {
        type: "object",
        properties: {
          name: { type: "string" },
          normalizedName: { type: "string" },
          quantity: { type: "integer" },
          unitPrice: { type: "number" },
          totalPrice: { type: "number" },
          confidence: { type: "number" },
        },
        required: ["name", "normalizedName", "quantity", "unitPrice", "totalPrice", "confidence"],
        additionalProperties: false,
      },
    },
  },
  required: ["storeName", "date", "paymentMethod", "subtotal", "tax", "total", "items"],
  additionalProperties: false,
};

/** The OCR supplement's heading when the device redacted the photo (docs/gdpr/IMAGE_REDACTION.md): what the black boxes
 *  and their labels are. The system prompts stay as they are. */
export const REDACTED_SUPPLEMENT = "Black boxes in the photo hide personal details. A label in a box, such as ⟦REF_1⟧ " +
  "(or •••• 1234 for a card), stands for the value it hides. The photo's on-device OCR text follows, with the same " +
  "labels in the same places: use it for any unclear or hidden region. Where a hidden value belongs in your answer, " +
  "copy its label exactly, brackets included. Never invent one.";

/** The photo (with any OCR text as a supplement) or the OCR text alone: grocery and bill content. A redacted photo's
 *  supplement says what its boxes are. */
export function photoOrOcr(body: { imageBase64?: string; ocrText?: string; redaction?: unknown }, supplement: string, intro: string): unknown {
  return body.imageBase64
    ? [
      { type: "image", source: { type: "base64", media_type: "image/jpeg", data: body.imageBase64 } },
      ...(body.ocrText ? [{ type: "text", text: `${body.redaction ? REDACTED_SUPPLEMENT : supplement}\n\n${body.ocrText}` }] : []),
    ]
    : `${intro}\n\n${body.ocrText}`;
}

/**
 * The Messages body every mode sends. Claude Sonnet 5.6: adaptive thinking (no
 * `thinking` field) at low effort, the recommended setting for extraction. Never
 * `thinking: {type: "disabled"}` or a non-default `temperature` (both 400 on this model).
 */
export const claudePayload = (system: string, schema: unknown, content: unknown) => ({
  model: MODEL,
  max_tokens: MAX_TOKENS,
  ...(hasFallback(MODEL) ? { fallbacks: "default" } : {}),
  output_config: { effort: "low", format: { type: "json_schema", schema } },
  system,
  messages: [{ role: "user", content }],
});

export const claudeRequest = (apiKey: string, payload: ReturnType<typeof claudePayload>): RequestInit => ({
  method: "POST",
  signal: AbortSignal.timeout(ANTHROPIC_TIMEOUT_MS),
  headers: {
    "x-api-key": apiKey,
    "anthropic-version": "2023-06-01",
    ...(hasFallback(MODEL) ? { "anthropic-beta": FALLBACK_BETA } : {}),
    "content-type": "application/json",
  },
  body: JSON.stringify(payload),
});

export const receiptRequest = (body: GroceryBody, apiKey: string): RequestInit => claudeRequest(apiKey, claudePayload(
  RECEIPT_PARSING_PROMPT, RECEIPT_SCHEMA,
  photoOrOcr(body, "Supplementary Apple Vision OCR text (use for any unclear regions):", "Parse this receipt. OCR text lines extracted by Apple Vision:")));

export interface ProviderReply {
  stopReason: string | null;
  text: string | null;
  /** The model that produced the reply (a fallback model when one served it). */
  model: string;
  inputTokens: number;
  outputTokens: number;
}

const count = (value: unknown): number =>
  typeof value === "number" && Number.isSafeInteger(value) && value >= 0 && value <= 2_147_483_647 ? value : 0;

/** Reads the Messages API envelope by block type; never logs its contents. */
export function readReply(message: unknown): ProviderReply {
  const m = (message !== null && typeof message === "object" ? message : {}) as Record<string, unknown>;
  const usage = (m.usage !== null && typeof m.usage === "object" ? m.usage : {}) as Record<string, unknown>;
  const blocks = Array.isArray(m.content) ? m.content : null;
  // A response can start with thinking (adaptive) or fallback blocks.
  const texts = blocks?.filter((block): block is { type: "text"; text: string } =>
    block !== null && typeof block === "object" && block.type === "text" && typeof block.text === "string");
  return {
    stopReason: typeof m.stop_reason === "string" ? m.stop_reason : null,
    text: texts && texts.length ? texts.map(block => block.text).join("") : null,
    model: typeof m.model === "string" && /^[\w.:@-]{1,100}$/.test(m.model) ? m.model : MODEL,
    inputTokens: count(usage.input_tokens),
    outputTokens: count(usage.output_tokens),
  };
}
