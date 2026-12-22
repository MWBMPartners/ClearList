// Receipts and trip plans call the provider themselves. When it turns the ACCOUNT away (no credit, a wrong key) their
// answers stay what they were, and the operator is told the same way as for the inbox and Ask: the shared breaker opens
// with reason provider_account, which the monitor shows. Made-up replies; no request reaches a provider.
import assert from "node:assert/strict";
import test from "node:test";
import { accountRefused, reportAccountRefused } from "../functions/_shared/ai/account.ts";
import { createReceiptHandler } from "../functions/parse-receipt/handler.ts";
import { queueFixture } from "./inbox-fixture.mjs";
import { allowedQuota } from "./receipt-harness.mjs";
import { anthropicStub, consoleOf, edgeFixture, stubbedGenerator } from "./trip-ai-harness.mjs";
import { owner, R, S1, T1 } from "./trip-ai-fixture.mjs";

const refusal = (status, type, message) => () => Response.json({ type: "error", error: { type, message } }, { status });
const NO_CREDIT = refusal(400, "invalid_request_error", "Your credit balance is too low to access the Anthropic API.");
const WRONG_KEY = refusal(401, "authentication_error", "invalid x-api-key");
const BAD_PICTURE = refusal(400, "invalid_request_error", "image.source.base64: could not process image");
const DOWN = refusal(503, "api_error", "Internal server error");
// [name, reply, whether the operator is told]
const CASES = [["no credit", NO_CREDIT, true], ["a wrong key", WRONG_KEY, true], ["a request of its own fault", BAD_PICTURE, false], ["the provider's own trouble", DOWN, false]];

test("an HTTP refusal is the account's by its status and error type, and an unreadable one is not", async () => {
  for (const [name, reply, told] of CASES) assert.equal(await accountRefused(reply()), told, name);
  assert.equal(await accountRefused(new Response("<html>", { status: 400 })), false);
  assert.equal(await accountRefused(new Response("", { status: 402 })), true);
  assert.equal(await accountRefused({ status: 500 }), false, "a reply with no body to read");
});

test("a receipt answers as before, and the operator is told only when the account is refused", async () => {
  for (const [name, reply, told] of CASES) {
    const seen = { told: 0, outcomes: [] };
    const store = {
      user: async () => ({ id: "test-user" }), reserve: async () => allowedQuota(),
      finish: async (_r, _u, outcome) => { seen.outcomes.push(outcome); }, accountRefused: async () => { seen.told++; },
    };
    const handler = createReceiptHandler(store, { anthropicKey: "test-only" }, async (url) => url.endsWith("/count_tokens") ? Response.json({ input_tokens: 9000 }) : reply());
    let res;
    await consoleOf(async () => { res = await handler(new Request("https://example.test", { method: "POST", headers: { Authorization: "Bearer test" }, body: JSON.stringify({ ocrText: "Milk" }) })); });
    const status = reply().status;
    assert.deepEqual([res.status, await res.json()], [502, { error: "Receipt parsing temporarily unavailable" }], name);
    assert.deepEqual([seen.outcomes.length, seen.outcomes[0].success, seen.outcomes[0].errorCode], [1, false, `HTTP_${status}`], `${name}: the scan is given back`);
    assert.equal(seen.told, told ? 1 : 0, name);
  }
});

test("a trip plan ends as before, and the operator is told only when the account is refused", async () => {
  for (const [name, reply, told] of CASES) {
    const seen = { told: 0 };
    const stub = anthropicStub(reply);
    const h = await edgeFixture({ generator: stubbedGenerator(stub, { accountRefused: async () => { seen.told++; } }) });
    try {
      let row;
      await consoleOf(async () => {
        const send = async (body, status = 200) => { const r = await h.send(owner, body); assert.equal(r.status, status, JSON.stringify(r.body)); return r.body; };
        const run = (await send({ op: "consent", tripId: R, mode: "once" })).run.id;
        await send({ op: "questions", tripId: R, runId: run, scope: { listIds: [S1, T1], days: ["2027-03-02"] } });
        await send({ op: "generate", tripId: R, runId: run, preferences: { interests: ["food"], transport: ["walk"], pace: "balanced", budget: "medium", startHour: 9, endHour: 18,
          maxWalkMinutes: 60, avoid: [], needs: { children: false, stepFree: false, meals: true } } }, 202);
        await h.settle();
        row = (await h.db.query("SELECT status, error_code FROM trip_ai_runs WHERE id=$1", [run])).rows[0];
      });
      assert.deepEqual(row, { status: "failed", error_code: "provider_unavailable" }, name);
      assert.equal(seen.told, told ? 1 : 0, `${name}: told once, after the last try`);
    } finally { await h.db.close(); }
  }
});

test("telling the operator opens the shared breaker with the reason the monitor shows, and never throws", async () => {
  const f = await queueFixture();
  try {
    await reportAccountRefused(async (fn, args) => { await f.must(fn, args); return { error: null }; }, "parse-receipt");
    assert.deepEqual((await f.db.query("SELECT breaker_open, breaker_reason FROM clearlist_inbox_ops")).rows[0], { breaker_open: true, breaker_reason: "provider_account" });
    const alert = (await f.db.query("SELECT clearlist_inbox_ops_alerts(now()) AS a")).rows[0].a.alerts.find((a) => a.code === "breaker_open");
    assert.equal(alert?.value, "provider_account");
    assert.equal((await f.db.query("SELECT actor FROM clearlist_inbox_ops_log WHERE action = 'breaker.opened'")).rows[0].actor, "parse-receipt");
    await consoleOf(async () => {
      await reportAccountRefused(async () => { throw new Error("database unavailable"); }, "trip-ai");
      await reportAccountRefused(async () => ({ error: { message: "no such function" } }), "trip-ai");
    });
  } finally { await f.db.close(); }
});
