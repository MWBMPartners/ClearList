import assert from "node:assert/strict";
import test from "node:test";
import { createReceiptHandler } from "../functions/parse-receipt/handler.ts";
import { RECEIPT_SCHEMA } from "../functions/parse-receipt/anthropic.ts";

// The actual Edge handler with a recording store and stubbed fetch: no real
// credentials, database, or paid requests.
const allowed = { allowed: true, reason: null, reservation_id: "reservation", source: "free", free_remaining: 29,
  free_per_month: 30, credits: 0, used: 1, resets_at: "2026-11-01T00:00:00Z" };
const receiptText = JSON.stringify({ storeName: "Shop", date: null, paymentMethod: null, subtotal: null, tax: null, total: null,
  items: [{ name: "Milk", normalizedName: "milk", quantity: 1, unitPrice: 1.75, totalPrice: 1.75, confidence: 1 }] });

function harness() {
  const h = { reservations: 0, outcomes: [], requests: [], quota: allowed, providerBody: null, provider: null, failFinish: false, failReserve: false };
  const store = {
    async user(jwt) { return jwt === "test" ? { id: "test-user" } : null; },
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
  const fetcher = async (url, init) => {
    h.requests.push({ url, init, body: JSON.parse(init.body) });
    return h.provider ? h.provider() : Response.json(h.providerBody);
  };
  h.handler = createReceiptHandler(store, { anthropicKey: "test-only" }, fetcher);
  h.request = (body, token = "test") => new Request("https://example.test", {
    method: "POST", headers: { Authorization: `Bearer ${token}` }, body: JSON.stringify(body),
  });
  return h;
}

test("Edge wiring rejects invalid input before reservation and invalid provider output before success", async () => {
  const h = harness();
  assert.equal((await h.handler(h.request(null))).status, 400);
  assert.equal((await h.handler(h.request({ imageBase64: "garbage" }))).status, 422);
  assert.equal((await h.handler(h.request({ ocrText: "Milk" }, "expired"))).status, 401);
  assert.equal((await h.handler(new Request("https://example.test", { method: "POST", body: "{}" }))).status, 401);
  assert.equal((await h.handler(new Request("https://example.test", { method: "GET" }))).status, 405);
  assert.equal((await h.handler(new Request("https://example.test", { method: "OPTIONS" }))).status, 204);
  const unconfigured = createReceiptHandler({ user: async () => ({ id: "test-user" }), reserve: () => assert.fail("reserved"), finish: () => assert.fail("finished") },
    { anthropicKey: "" }, () => assert.fail("paid call"));
  assert.equal((await unconfigured(h.request({ ocrText: "Milk" }))).status, 500);
  assert.equal(h.reservations, 0);
  assert.equal(h.requests.length, 0);

  // Denials happen before any paid call, in the contract's shapes.
  h.quota = { allowed: false, reason: "attempts" };
  const limited = await h.handler(h.request({ ocrText: "Milk" }));
  assert.equal(limited.status, 429);
  assert.equal(limited.headers.get("Cache-Control"), "no-store");
  h.quota = { allowed: false, reason: "account_unavailable" };
  const unavailable = await h.handler(h.request({ ocrText: "Milk" }));
  assert.equal(unavailable.status, 403);
  assert.deepEqual(await unavailable.json(), { error: "Account unavailable" });
  h.quota = { ...allowed, allowed: false, reason: "scan_limit", reservation_id: null, source: null, free_remaining: 0, used: 30 };
  const exhausted = await h.handler(h.request({ ocrText: "Milk" }));
  assert.equal(exhausted.status, 402);
  assert.deepEqual(await exhausted.json(), { error: "You've used your 30 free AI scans this month.", code: "scan_limit",
    freeScansRemaining: 0, scanCredits: 0, freeScansPerMonth: 30, resetsAt: "2026-11-01T00:00:00Z" });
  h.failReserve = true;
  assert.equal((await h.handler(h.request({ ocrText: "Milk" }))).status, 500);
  h.failReserve = false;
  assert.equal(h.requests.length, 0);
  assert.equal(h.outcomes.length, 0);

  h.quota = allowed;
  for (const invalid of [null, { stop_reason: "end_turn", content: {} }, { stop_reason: "end_turn", content: [{ type: "text", text: '{"items":[]}' }] },
    { content: [{ type: "text", text: receiptText }] }, { stop_reason: "pause_turn", content: [{ type: "text", text: receiptText }] }]) {
    h.providerBody = invalid;
    assert.equal((await h.handler(h.request({ ocrText: "Milk" }))).status, 502);
    assert.equal(h.outcomes.at(-1).success, false);
  }
  assert.deepEqual(h.outcomes.map(o => o.errorCode), ["UNEXPECTED_STOP", "JSON_PARSE_ERROR", "JSON_PARSE_ERROR", "UNEXPECTED_STOP", "UNEXPECTED_STOP"]);
  h.providerBody = { stop_reason: "max_tokens", content: [{ type: "text", text: "{" }], usage: { input_tokens: 10, output_tokens: 8000 } };
  assert.equal((await h.handler(h.request({ ocrText: "Milk" }))).status, 502);
  assert.deepEqual([h.outcomes.at(-1).errorCode, h.outcomes.at(-1).outputTokens], ["MAX_TOKENS", 8000]);
  // A refusal is a 200 from the API: branch on stop_reason before content.
  h.providerBody = { stop_reason: "refusal", stop_details: { category: "cyber" }, content: [] };
  const refused = await h.handler(h.request({ ocrText: "Milk" }));
  assert.equal(refused.status, 422);
  assert.deepEqual(await refused.json(), { error: "Couldn't read this receipt." });
  assert.deepEqual([h.outcomes.at(-1).success, h.outcomes.at(-1).errorCode], [false, "REFUSAL"]);
  h.provider = () => { throw new Error("mock timeout"); };
  assert.equal((await h.handler(h.request({ ocrText: "Milk" }))).status, 504);
  assert.equal(h.outcomes.at(-1).errorCode, "NETWORK");
  h.provider = () => new Response("provider failure", { status: 503 });
  assert.equal((await h.handler(h.request({ ocrText: "Milk" }))).status, 502);
  assert.equal(h.outcomes.at(-1).errorCode, "HTTP_503");
  // An unexpected crash after the reservation still gives it back.
  h.provider = () => ({ ok: false, status: 500, body: { cancel: async () => { throw new Error("stream broke"); } } });
  assert.equal((await h.handler(h.request({ ocrText: "Milk" }))).status, 500);
  assert.equal(h.outcomes.at(-1).errorCode, "INTERNAL");

  h.provider = null;
  h.providerBody = { stop_reason: "end_turn", model: "claude-sonnet-5-5", usage: { input_tokens: 900, output_tokens: 120 },
    content: [{ type: "thinking", thinking: "", signature: "x" }, { type: "text", text: JSON.stringify({ items: [{ name: "Milk", totalPrice: 1.75 }] }) }] };
  const good = await h.handler(h.request({ ocrText: "Milk 1.75" }));
  assert.equal(good.status, 200);
  const body = await good.json();
  assert.equal(body.receipt.items[0].quantity, 1);
  assert.deepEqual({ ...body, receipt: null }, { receipt: null, scansUsedToday: 1, scansRemaining: 29, freeScansRemaining: 29,
    freeScansPerMonth: 30, scanCredits: 0, resetsAt: "2026-11-01T00:00:00Z" });
  assert.deepEqual({ ...h.outcomes.at(-1), latencyMs: 0 }, { success: true, errorCode: null, model: "claude-sonnet-5-5", inputTokens: 900, outputTokens: 120, latencyMs: 0 });
  // A store outage while recording success does not lose the parsed receipt.
  h.failFinish = true;
  assert.equal((await h.handler(h.request({ ocrText: "Milk 1.75" }))).status, 200);
});

test("Anthropic request: Sonnet 5.5, adaptive thinking at low effort, structured output, server-side fallback", async () => {
  const h = harness();
  h.providerBody = { stop_reason: "end_turn", content: [{ type: "text", text: receiptText }] };
  assert.equal((await h.handler(h.request({ imageBase64: "/9j/AA==", ocrText: "Milk 1.75" }))).status, 200);
  assert.equal((await h.handler(h.request({ ocrText: "Milk 1.75" }))).status, 200);
  for (const { url, init, body } of h.requests) {
    assert.equal(url, "https://api.anthropic.com/v1/messages");
    assert.equal(init.method, "POST");
    assert.ok(init.signal instanceof AbortSignal);
    assert.deepEqual(init.headers, {
      "x-api-key": "test-only", "anthropic-version": "2023-06-01",
      "anthropic-beta": "server-side-fallback-2026-07-01", "content-type": "application/json",
    });
    assert.equal(body.model, "claude-sonnet-5-5");
    assert.equal(body.max_tokens, 8000);
    assert.deepEqual(body.output_config, { effort: "low", format: { type: "json_schema", schema: RECEIPT_SCHEMA } });
    assert.equal(body.fallbacks, "default");
    // Never disabled thinking or a sampling override (both 400 on Sonnet 5.5).
    for (const key of ["thinking", "temperature", "top_p", "top_k", "tool_choice", "tools"]) assert.equal(key in body, false, key);
    assert.match(body.system, /^You are a receipt parser/);
    assert.deepEqual(Object.keys(body).sort(), ["fallbacks", "max_tokens", "messages", "model", "output_config", "system"]);
  }
  const [image, text] = h.requests.map(r => r.body.messages);
  assert.deepEqual(image[0].content[0], { type: "image", source: { type: "base64", media_type: "image/jpeg", data: "/9j/AA==" } });
  assert.match(image[0].content[1].text, /Milk 1\.75$/);
  assert.match(text[0].content, /^Parse this receipt\. OCR text lines extracted by Apple Vision:\n\nMilk 1\.75$/);
  // Structured outputs: every object closed, no unsupported numeric/length constraints.
  const walk = node => {
    if (!node || typeof node !== "object") return;
    if (node.type === "object") {
      assert.equal(node.additionalProperties, false);
      assert.deepEqual([...node.required].sort(), Object.keys(node.properties).sort());
    }
    for (const key of ["minimum", "maximum", "multipleOf", "minLength", "maxLength", "minItems", "maxItems"]) assert.equal(key in node, false, key);
    Object.values(node).forEach(walk);
  };
  walk(RECEIPT_SCHEMA);
});
