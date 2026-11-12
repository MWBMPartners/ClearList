/** Claude request for bill mode (docs/plans/designs/M7-bills.md §3.3). The grocery request in anthropic.ts is untouched. */
import type { RequestBody } from "./validation.ts";
import { ANTHROPIC_TIMEOUT_MS, FALLBACK_BETA, MAX_TOKENS, MODEL, nullable } from "./anthropic.ts";

export const BILL_PARSING_PROMPT = `You are a restaurant and bar bill parser. Look at the bill image (or OCR text if no image) and extract what was ordered, so a group can split it.

CRITICAL RULES:
1. Return ONLY a valid JSON object — no markdown, no code fences, no explanation.
2. lines: every ordered item that has a price, in printed order. name is the item as printed, without its quantity or price (e.g. "Peroni", "House Black Dal"). quantity is the printed count ("3 x Peroni", "Peroni x3", "3 Peroni"), default 1, always a whole number. totalPrice is the line's printed amount (for "3 x Peroni 16.50" it is 16.50). unitPrice is the price of one if printed or obvious, otherwise null.
3. A discount, promotion or void printed directly under a line is subtracted from that line's totalPrice. A discount on the whole bill goes in discount, as a positive number.
4. Never list service charge, tips, taxes, deposits, cover charges, subtotals, totals, payments, change or card details as lines.
5. serviceCharge: a service charge added to the bill (including "optional" or "discretionary" service), else null.
6. tip: a tip or gratuity printed or handwritten on the bill, else null.
7. tax: sales tax or VAT. taxIncluded is true when the tax is already inside the line prices (UK VAT: "VAT included"), false when it is added on top (US sales tax).
8. total: the final amount to pay as printed, else null. subtotal likewise.
9. currency: the ISO 4217 code of the bill's currency (GBP, EUR, USD, JPY…) from its symbols, address or language; null if you can't tell.
10. merchant: the restaurant or shop's name as printed, without its address; null if absent. date: YYYY-MM-DD or null.
11. Amounts are numbers in the bill's currency as printed (16.50, not 1650). Use null for anything absent — never 0 for a missing value.`;

// Closed objects, every key required, no numeric/length bounds (structured outputs
// don't support them; bill-validation.ts enforces them).
export const BILL_SCHEMA = {
  type: "object",
  properties: {
    merchant: nullable({ type: "string" }),
    date: nullable({ type: "string", format: "date" }),
    currency: nullable({ type: "string" }),
    lines: {
      type: "array",
      items: {
        type: "object",
        properties: {
          name: { type: "string" },
          quantity: { type: "integer" },
          unitPrice: nullable({ type: "number" }),
          totalPrice: { type: "number" },
        },
        required: ["name", "quantity", "unitPrice", "totalPrice"],
        additionalProperties: false,
      },
    },
    subtotal: nullable({ type: "number" }),
    serviceCharge: nullable({ type: "number" }),
    tip: nullable({ type: "number" }),
    tax: nullable({ type: "number" }),
    taxIncluded: { type: "boolean" },
    discount: nullable({ type: "number" }),
    total: nullable({ type: "number" }),
  },
  required: ["merchant", "date", "currency", "lines", "subtotal", "serviceCharge", "tip", "tax", "taxIncluded", "discount", "total"],
  additionalProperties: false,
};

/** Same headers, model, max_tokens, fallbacks and effort as the grocery request. */
export function billRequest(body: RequestBody, apiKey: string): RequestInit {
  const content: unknown = body.imageBase64
    ? [
      { type: "image", source: { type: "base64", media_type: "image/jpeg", data: body.imageBase64 } },
      ...(body.ocrText
        ? [{ type: "text", text: `Supplementary on-device OCR text (use for any unclear regions):\n\n${body.ocrText}` }]
        : []),
    ]
    : `Parse this bill. On-device OCR text lines:\n\n${body.ocrText}`;
  return {
    method: "POST",
    signal: AbortSignal.timeout(ANTHROPIC_TIMEOUT_MS),
    headers: {
      "x-api-key": apiKey,
      "anthropic-version": "2023-06-01",
      "anthropic-beta": FALLBACK_BETA,
      "content-type": "application/json",
    },
    body: JSON.stringify({
      model: MODEL,
      max_tokens: MAX_TOKENS,
      fallbacks: "default",
      output_config: { effort: "low", format: { type: "json_schema", schema: BILL_SCHEMA } },
      system: BILL_PARSING_PROMPT,
      messages: [{ role: "user", content }],
    }),
  };
}
