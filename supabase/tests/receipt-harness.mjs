// The parse-receipt test harness: the real handler with a recording store and a stubbed Anthropic. Not a test file itself.
import assert from "node:assert/strict";
import { createReceiptHandler } from "../functions/parse-receipt/handler.ts";

/** A reservation the store grants; [overrides] replace its fields. */
export const allowedQuota = (overrides = {}) => ({ allowed: true, reason: null, reservation_id: "reservation", free_remaining: 3,
  free_per_month: 4, used: 1, resets_at: "2026-11-01T00:00:00Z", ...overrides });

/** A finished structured-output Messages reply carrying [payload] (an object or raw text); [overrides] replace its top-level fields. */
export const claudeMessage = (payload, overrides = {}) => ({
  id: "msg_test", type: "message", role: "assistant", model: "claude-sonnet-5-5", stop_reason: "end_turn",
  content: [{ type: "thinking", thinking: "", signature: "sig" }, { type: "text", text: typeof payload === "string" ? payload : JSON.stringify(payload) }],
  usage: { input_tokens: 1200, output_tokens: 300 }, ...overrides,
});

/**
 * The handler under test with a recording store. Set h.providerBody (a JSON reply) or h.provider (a function returning a
 * Response, or throwing) for the Claude call, h.counter for count_tokens, h.quota for the reservation, h.failReserve and
 * h.failFinish for store outages. Records h.reservations, h.outcomes, h.requests and h.counts. [knownNames] are the
 * caller's names as Auth gives them; [config] adds to the handler's config (a redaction plan limiter).
 */
export function receiptHarness({ quota = allowedQuota(), provider = null, counter = () => Response.json({ input_tokens: 9000 }), knownNames, config = {} } = {}) {
  const h = { reservations: 0, outcomes: [], requests: [], counts: [], quota, providerBody: null, provider, counter, failFinish: false, failReserve: false };
  const store = {
    async user(jwt) { return jwt === "test" ? { id: "test-user", ...(knownNames ? { knownNames } : {}) } : null; },
    async reserve(userID) {
      assert.equal(userID, "test-user");
      h.reservations++;
      if (h.failReserve) throw new Error("database unavailable");
      return h.quota;
    },
    async finish(reservationID, userID, outcome) {
      assert.equal(reservationID, "reservation");
      assert.equal(userID, "test-user");
      h.outcomes.push(outcome);
      if (h.failFinish) throw new Error("database unavailable");
    },
  };
  h.handler = createReceiptHandler(store, { anthropicKey: "test-only", ...config }, async (url, init) => {
    const call = { url, init, body: JSON.parse(init.body) };
    if (url.endsWith("/count_tokens")) { h.counts.push(call); return h.counter(); }
    h.requests.push(call);
    return h.provider ? h.provider() : Response.json(h.providerBody);
  });
  h.request = (body, token = "test") => new Request("https://example.test", {
    method: "POST", headers: { Authorization: `Bearer ${token}` }, body: JSON.stringify(body),
  });
  return h;
}
