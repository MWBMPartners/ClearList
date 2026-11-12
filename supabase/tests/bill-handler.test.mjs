import assert from "node:assert/strict";
import test from "node:test";
import { createReceiptHandler } from "../functions/parse-receipt/handler.ts";
import { BILL_SCHEMA } from "../functions/parse-receipt/bill.ts";
import { reply } from "./receipt-replies.mjs";
import { GROCERY_IMAGE_REQUEST, GROCERY_OCR_REQUEST, GROCERY_REPLY, BILL_IMAGE_REQUEST, BILL_OCR_REQUEST, BILL_REPLY,
  BILL_FAILURES } from "./receipt-snapshots.mjs";
import { billReply, dishoom, bill, line } from "./bill-fixtures.mjs";

// parse-receipt through the real handler with a recording store and a stubbed Anthropic: no network.
const allowed = { allowed: true, reason: null, reservation_id: "reservation", free_remaining: 3,
  free_per_month: 4, used: 1, resets_at: "2026-11-01T00:00:00Z" };

function harness() {
  const h = { reservations: 0, outcomes: [], requests: [], quota: allowed, providerBody: null, provider: null };
  const store = {
    async user(jwt) { return jwt === "test" ? { id: "test-user" } : null; },
    async reserve() { h.reservations++; return h.quota; },
    async finish(reservationID, userID, outcome) { h.outcomes.push(outcome); },
  };
  h.handler = createReceiptHandler(store, { anthropicKey: "test-only" }, async (url, init) => {
    h.requests.push({ url, init, body: JSON.parse(init.body) });
    return h.provider ? h.provider() : Response.json(h.providerBody);
  });
  h.request = body => new Request("https://example.test", { method: "POST", headers: { Authorization: "Bearer test" }, body: JSON.stringify(body) });
  return h;
}
const img = "/9j/AA==";

test("grocery requests and replies are byte-for-byte unchanged without a mode", async () => {
  const h = harness();
  h.providerBody = reply();
  const res = await h.handler(h.request({ imageBase64: img, ocrText: "Milk 1.75" }));
  assert.equal(await res.text(), GROCERY_REPLY);
  await h.handler(h.request({ ocrText: "Milk 1.75" }));
  assert.equal(h.requests[0].init.body, GROCERY_IMAGE_REQUEST);
  assert.equal(h.requests[1].init.body, GROCERY_OCR_REQUEST);
  // currencyHint without a mode is ignored, not an error, and doesn't change the request.
  await h.handler(h.request({ ocrText: "Milk 1.75", currencyHint: "EUR" }));
  assert.equal(h.requests[2].init.body, GROCERY_OCR_REQUEST);
  assert.equal(h.outcomes.every(o => o.success), true);
});

test("bill requests, replies and failures are byte-for-byte unchanged", async () => {
  const h = harness();
  h.providerBody = billReply(dishoom);
  const res = await h.handler(h.request({ mode: "bill", imageBase64: img, ocrText: "Peroni 16.50", currencyHint: "GBP" }));
  assert.equal(await res.text(), BILL_REPLY);
  await h.handler(h.request({ mode: "bill", ocrText: "Peroni 16.50" }));
  assert.equal(h.requests[0].init.body, BILL_IMAGE_REQUEST);
  assert.equal(h.requests[1].init.body, BILL_OCR_REQUEST);
  const text = obj => ({ content: [{ type: "text", text: typeof obj === "string" ? obj : JSON.stringify(obj) }], stop_reason: "end_turn" });
  const providers = [
    () => { throw new Error("mock timeout"); },
    () => new Response("overloaded", { status: 529 }),
    () => Response.json({ stop_reason: "end_turn", content: {} }),
    () => Response.json(text("not json at all")),
    () => Response.json(text(bill({ lines: Array.from({ length: 301 }, () => line("A", 1)) }))),
    () => Response.json({ stop_reason: "refusal", content: [] }),
    () => Response.json({ stop_reason: "max_tokens", content: [{ type: "text", text: "{" }] }),
    () => Response.json({ stop_reason: "pause_turn", content: [{ type: "text", text: "{}" }] }),
    () => Response.json(text(bill({ lines: [line("", 3)] }))),
    () => Response.json(text(bill())),
    () => Response.json(text(bill({ lines: [line("Yacht", 20_000_000)] }))),
    () => ({ ok: false, status: 500, body: { cancel: async () => { throw new Error("stream broke"); } } }),
  ];
  assert.equal(providers.length, BILL_FAILURES.length);
  const failures = [];
  for (const provider of providers) {
    h.provider = provider;
    const failed = await h.handler(h.request({ mode: "bill", ocrText: "Beer 4.50" }));
    failures.push([h.outcomes.at(-1).errorCode, failed.status, await failed.text()]);
  }
  assert.deepEqual(failures, BILL_FAILURES);
});

test("unknown or null modes are refused before any reservation", async () => {
  const h = harness();
  for (const mode of [null, "grocery", "Bill", "Booking", "bookings", "", 1, true, ["bill"]]) {
    const res = await h.handler(h.request({ mode, ocrText: "Milk" }));
    assert.equal(res.status, 422, JSON.stringify(mode));
    assert.deepEqual(await res.json(), { error: "Unsupported mode" });
  }
  assert.deepEqual([h.reservations, h.requests.length, h.outcomes.length], [0, 0, 0]);
});

test("bill mode: one reservation, the bill prompt and schema, the reply in minor units", async () => {
  const h = harness();
  h.providerBody = billReply(dishoom);
  const res = await h.handler(h.request({ mode: "bill", imageBase64: img, ocrText: "Peroni 16.50", currencyHint: "GBP" }));
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("Cache-Control"), "no-store");
  const body = await res.json();
  assert.deepEqual(Object.keys(body), ["bill", "freeScansRemaining", "freeScansPerMonth", "resetsAt"]);
  assert.deepEqual({ ...body, bill: null }, { bill: null, freeScansRemaining: 3, freeScansPerMonth: 4, resetsAt: "2026-11-01T00:00:00Z" });
  assert.deepEqual(body.bill.lines[0], { name: "Peroni", quantity: 3, unitPriceMinor: 550, totalMinor: 1650 });
  assert.deepEqual([body.bill.serviceMinor, body.bill.taxIncludedMinor, body.bill.totalMinor], [700, 933, 6300]);
  assert.equal("scansUsedToday" in body || "scansRemaining" in body || "receipt" in body, false);
  assert.equal(h.reservations, 1);
  assert.deepEqual(h.outcomes.map(o => [o.success, o.errorCode]), [[true, null]]);

  const [{ url, init, body: sent }] = h.requests;
  assert.equal(url, "https://api.anthropic.com/v1/messages");
  assert.deepEqual(init.headers, { "x-api-key": "test-only", "anthropic-version": "2023-06-01",
    "anthropic-beta": "server-side-fallback-2026-07-01", "content-type": "application/json" });
  assert.deepEqual(Object.keys(sent).sort(), ["fallbacks", "max_tokens", "messages", "model", "output_config", "system"]);
  assert.deepEqual([sent.model, sent.max_tokens, sent.fallbacks], ["claude-sonnet-5-5", 8000, "default"]);
  assert.deepEqual(sent.output_config, { effort: "low", format: { type: "json_schema", schema: BILL_SCHEMA } });
  assert.match(sent.system, /^You are a restaurant and bar bill parser\./);
  assert.match(sent.system, /11\. Amounts are numbers in the bill's currency as printed/);
  assert.deepEqual(sent.messages[0].content[0], { type: "image", source: { type: "base64", media_type: "image/jpeg", data: img } });
  assert.equal(sent.messages[0].content[1].text, "Supplementary on-device OCR text (use for any unclear regions):\n\nPeroni 16.50");
  // The hint never reaches the model: it's only a fallback in validation.

  await h.handler(h.request({ mode: "bill", ocrText: "Peroni 16.50" }));
  assert.equal(h.requests[1].body.messages[0].content, "Parse this bill. On-device OCR text lines:\n\nPeroni 16.50");
  await h.handler(h.request({ mode: "bill", imageBase64: img }));
  assert.equal(h.requests[2].body.messages[0].content.length, 1);
});

test("bill mode: the currency hint applies only when the bill shows none; a bad hint is dropped", async () => {
  const h = harness();
  h.providerBody = billReply(bill({ lines: [line("Beer", 4.5)] }));
  const ask = async hint => (await (await h.handler(h.request({ mode: "bill", ocrText: "Beer 4.50", currencyHint: hint }))).json()).bill;
  assert.deepEqual([(await ask("EUR")).currency, (await ask("EUR")).currencyFromReceipt], ["EUR", false]);
  assert.equal((await ask("eur")).currency, "GBP");
  assert.equal((await ask(5)).currency, "GBP");
  assert.equal((await ask(undefined)).currency, "GBP");
  h.providerBody = billReply(bill({ currency: "USD", lines: [line("Beer", 4.5)] }));
  assert.deepEqual([(await ask("EUR")).currency, (await ask("EUR")).currencyFromReceipt], ["USD", true]);
});

test("bill mode: the denials before reservation are the grocery ones", async () => {
  const h = harness();
  assert.equal((await h.handler(h.request({ mode: "bill" }))).status, 422);
  assert.equal((await h.handler(h.request({ mode: "bill", imageBase64: "garbage" }))).status, 422);
  assert.equal(h.reservations, 0);
  h.quota = { allowed: false, reason: "scan_limit", reservation_id: null, free_remaining: 0, free_per_month: 4, used: 4, resets_at: "2026-11-01T00:00:00Z" };
  const res = await h.handler(h.request({ mode: "bill", ocrText: "x" }));
  assert.equal(res.status, 402);
  assert.equal((await res.json()).code, "scan_limit");
  assert.deepEqual([h.requests.length, h.outcomes.length], [0, 0]);
});

test("bill mode: every failure gives the scan back", async () => {
  const h = harness();
  const text = obj => ({ content: [{ type: "text", text: typeof obj === "string" ? obj : JSON.stringify(obj) }], stop_reason: "end_turn" });
  const cases = [
    ["NETWORK", 504, null, () => { throw new Error("mock timeout"); }],
    ["HTTP_529", 502, null, () => new Response("overloaded", { status: 529 })],
    ["JSON_PARSE_ERROR", 502, null, () => Response.json({ stop_reason: "end_turn", content: {} })],
    ["JSON_PARSE_ERROR", 502, null, () => Response.json(text("not json at all"))],
    // More than 300 lines left after cleaning: the bill couldn't hold them (bill_lines_guard), said as such.
    ["TOO_LARGE", 422, "This bill is too large to split.", () => Response.json(text(bill({ lines: Array.from({ length: 301 }, () => line("A", 1)) })))],
    ["REFUSAL", 422, "Couldn't read this bill.", () => Response.json({ stop_reason: "refusal", content: [] })],
    ["MAX_TOKENS", 502, "This bill is too long to read in one scan.", () => Response.json({ stop_reason: "max_tokens", content: [{ type: "text", text: "{" }] })],
    ["UNEXPECTED_STOP", 502, null, () => Response.json({ stop_reason: "pause_turn", content: [{ type: "text", text: "{}" }] })],
    ["NO_LINES", 422, "Couldn't find any items on this bill.", () => Response.json(text(bill({ lines: [line("", 3)] })))],
    ["NO_LINES", 422, "Couldn't find any items on this bill.", () => Response.json(text(bill()))],
    ["TOO_LARGE", 422, "This bill is too large to split.", () => Response.json(text(bill({ lines: [line("Yacht", 20_000_000)] })))],
    ["INTERNAL", 500, null, () => ({ ok: false, status: 500, body: { cancel: async () => { throw new Error("stream broke"); } } })],
  ];
  for (const [errorCode, status, message, provider] of cases) {
    h.provider = provider;
    const before = h.reservations;
    const res = await h.handler(h.request({ mode: "bill", ocrText: "Beer 4.50" }));
    assert.equal(res.status, status, errorCode);
    if (message) assert.deepEqual(await res.json(), { error: message });
    assert.equal(h.reservations, before + 1, errorCode);
    const outcome = h.outcomes.at(-1);
    assert.deepEqual([outcome.success, outcome.errorCode], [false, errorCode]);
  }
  // Exactly one outcome per reservation, all failures.
  assert.equal(h.outcomes.length, h.reservations);
  assert.equal(h.outcomes.every(o => o.success === false), true);
  h.provider = () => Response.json(billReply(dishoom));
  assert.equal((await h.handler(h.request({ mode: "bill", ocrText: "x" }))).status, 200);
});
