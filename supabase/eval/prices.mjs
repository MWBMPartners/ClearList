// The versioned price table. Claude prices and their arithmetic come from the inbox's own catalogue (cost.ts), so there
// is one place to update them. Another provider's model has no price until someone reads and records it here: its cost
// is then reported as unknown, never guessed.

import { callCostMicroUsd, MODEL_CATALOG, PRICE_READ_ON, PRICE_SOURCE } from "../functions/_shared/inbox/cost.ts";

/** An invented price for the offline mocks, so the cost arithmetic is exercised. Nano-USD per token. */
const MOCK = { input: 100, output: 500 };

export const PRICE_TABLE = { version: `${PRICE_READ_ON}.1`, readOn: PRICE_READ_ON, source: PRICE_SOURCE, models: [...Object.keys(MODEL_CATALOG), "mock-model"] };

/** A record is one call, or `calls` when it took retries or a fallback: [{ model, usage, mode? }]. */
const callsOf = (record) => record.calls ?? [record];

function callCost({ model, usage, mode = "standard" }) {
  if (!usage) return null;
  if (model !== "mock-model") return callCostMicroUsd(model, mode, usage);
  return Math.ceil((usage.inputTokens * MOCK.input + usage.outputTokens * MOCK.output) * (mode === "batch" ? 0.5 : 1) / 1000);
}

/** Cost of a record in micro-USD (rounded up per call), or null when any call has no price or no recorded usage. */
export function costMicroUsd(record) {
  const costs = callsOf(record).map(callCost);
  return costs.some((c) => c === null) ? null : costs.reduce((a, b) => a + b, 0);
}

/** Billed tokens over all calls. Thinking tokens, where recorded, are part of the output tokens already. */
export function usageOf(record) {
  const total = { inputTokens: 0, outputTokens: 0, thinkingTokens: 0 };
  for (const { usage } of callsOf(record)) for (const k of Object.keys(total)) total[k] += usage?.[k] ?? 0;
  return total;
}
