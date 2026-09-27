import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { stripTypeScriptTypes } from "node:module";
import test from "node:test";
import * as validation from "../functions/parse-receipt/validation.ts";
import * as http from "../functions/_shared/http.ts";

// Execute the actual Edge handler without its network imports or Deno server.
// Dependency bindings are mocked; handler logic, its production validator and
// shared HTTP helpers are unchanged. No real credentials, database, or paid
// requests are used.
const source = await readFile(new URL("../functions/parse-receipt/index.ts", import.meta.url), "utf8");
const executable = stripTypeScriptTypes(source.replace(/^import .*;$/gm, ""));

test("Edge wiring rejects invalid input before reservation and invalid provider output before success", async () => {
  let handler;
  let reservations = 0;
  let paidCalls = 0;
  const outcomes = [];
  let allowed = true;
  let reason = "attempts";
  let providerBody;
  const client = {
    auth: { getUser: async () => ({ data: { user: { id: "test-user" } }, error: null }) },
    rpc: async (name) => {
      assert.equal(name, "reserve_receipt_scan_attempt");
      reservations++;
      return { data: { allowed, used: 1, reservation_id: "reservation", reason }, error: null };
    },
    from: (name) => {
      assert.equal(name, "clearlist_api_usage");
      return { update: (data) => ({ eq: async (key, id) => {
        assert.equal(key, "id"); assert.equal(id, "reservation");
        outcomes.push(data); return { error: null };
      } }) };
    },
  };
  const originalFetch = globalThis.fetch;
  globalThis.__clearlistReceiptHarness = {
    ...validation, ...http, createClient: () => client,
    Deno: { env: { get: () => "test-only" }, serve: fn => { handler = fn; } },
  };
  try {
    const bindings = "const {readRequestBody,parseReceiptJson,RequestValidationError,json,preflight,Deno,createClient} = globalThis.__clearlistReceiptHarness;\n";
    await import(`data:text/javascript;base64,${Buffer.from(bindings + executable).toString("base64")}`);
    globalThis.fetch = async () => { paidCalls++; return new Response(JSON.stringify(providerBody)); };
    const request = body => new Request("https://example.test", {
      method: "POST", headers: { Authorization: "Bearer test" }, body: JSON.stringify(body),
    });
    assert.equal((await handler(request(null))).status, 400);
    assert.equal((await handler(request({ imageBase64: "garbage" }))).status, 422);
    assert.equal(reservations, 0);
    assert.equal(paidCalls, 0);
    assert.equal((await handler(new Request("https://example.test", { method: "OPTIONS" }))).status, 204);
    allowed = false;
    const limited = await handler(request({ ocrText: "Milk" }));
    assert.equal(limited.status, 429);
    assert.equal(limited.headers.get("Cache-Control"), "no-store");
    reason = "account_unavailable";
    const unavailable = await handler(request({ ocrText: "Milk" }));
    assert.equal(unavailable.status, 403);
    assert.deepEqual(await unavailable.json(), { error: "Account unavailable" });
    assert.equal(paidCalls, 0);
    allowed = true;
    for (const invalid of [null, { content: {} }, { content: [{ type: "text", text: '{"items":[]}' }] },
      { stop_reason: "max_tokens", content: [{ type: "text", text: "{}" }] }]) {
      providerBody = invalid;
      assert.equal((await handler(request({ ocrText: "Milk" }))).status, 502);
      assert.equal(outcomes.at(-1).success, false);
      assert.equal(outcomes.at(-1).error_code, "JSON_PARSE_ERROR");
    }
    globalThis.fetch = async () => { throw new Error("mock timeout"); };
    assert.equal((await handler(request({ ocrText: "Milk" }))).status, 504);
    assert.equal(outcomes.at(-1).success, false);
    assert.equal(outcomes.at(-1).error_code, "NETWORK");
    globalThis.fetch = async () => new Response("provider failure", { status: 503 });
    assert.equal((await handler(request({ ocrText: "Milk" }))).status, 502);
    assert.equal(outcomes.at(-1).success, false);
    assert.equal(outcomes.at(-1).error_code, "HTTP_503");
    globalThis.fetch = async () => new Response(JSON.stringify(providerBody));
    providerBody = { content: [{ type: "text", text: JSON.stringify({ items: [{ name: "Milk", totalPrice: 1.75 }] }) }] };
    const good = await handler(request({ ocrText: "Milk 1.75" }));
    assert.equal(good.status, 200);
    assert.equal((await good.json()).receipt.items[0].quantity, 1);
    assert.equal(outcomes.at(-1).success, true);
  } finally {
    globalThis.fetch = originalFetch;
    delete globalThis.__clearlistReceiptHarness;
  }
});
