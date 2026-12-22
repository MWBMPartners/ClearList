// When the provider turns the ACCOUNT away (no credit left, a wrong or revoked key), that is an outage and not the fault of
// the capture or the question in hand: nothing is given up, nothing is asked again meanwhile, the operator's monitor says so,
// and work carries on by itself once an operator has put it right. PGlite and made-up replies; no request reaches a provider.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { anthropicAdapter, anthropicClient, failureForStatus, readProviderError } from "../functions/_shared/ai/anthropic.ts";
import { ask } from "../functions/_shared/ai/gateway.ts";
import { ledgerOver } from "../functions/_shared/ai/ledger.ts";
import { accountFault } from "../functions/_shared/ai/provider.ts";
import { queueFixture } from "./inbox-fixture.mjs";
import { captured, owner, recordedSimulator, workerFixture } from "./inbox-worker-harness.mjs";

const errorBody = (type, message) => JSON.stringify({ type: "error", error: { type, message } });
// The sentence Anthropic sends today, and others a provider might: none is matched whole.
const NO_CREDIT = [
  [400, "invalid_request_error", "Your credit balance is too low to access the Anthropic API. Please go to Plans & Billing to upgrade or purchase credits."],
  [400, "invalid_request_error", "This organization has an outstanding balance."],
  [400, "invalid_request_error", "Billing is disabled for this workspace"],
  [402, "billing_error", "payment required"],
  [400, "billing_error", ""],
  [403, "billing_error", "whatever it says"],
];
const WRONG_KEY = [[401, "authentication_error", "invalid x-api-key"], [403, "permission_error", "Your API key does not have permission"], [401, null, ""], [400, "authentication_error", ""]];
const OWN_FAULT = [
  [400, "invalid_request_error", "messages.0.content.1.image.source.base64: could not process image"],
  [400, "invalid_request_error", "max_tokens: 99999 > 8192"], [413, "request_too_large", "Request exceeds the maximum size"], [404, "not_found_error", "model: x"], [400, null, ""],
];

test("the provider's error type and status tell an account's fault from a bad request", () => {
  const of = ([status, type, message]) => failureForStatus(status, null, type === null && message === "" ? null : readProviderError(errorBody(type, message)));
  for (const c of NO_CREDIT) assert.deepEqual(of(c), { ok: false, error: c[0] === 403 ? "unauthorized" : "account", retryable: false, retryAfterS: null }, c.join(" "));
  for (const c of WRONG_KEY) assert.equal(of(c).error, "unauthorized", c.join(" "));
  for (const c of [...NO_CREDIT, ...WRONG_KEY]) assert.equal(accountFault(of(c).error), true, c.join(" "));
  for (const c of OWN_FAULT) assert.deepEqual(of(c), { ok: false, error: "bad_request", retryable: false, retryAfterS: null }, c.join(" "));
  // The provider's own troubles stay what they were, whatever their words.
  assert.equal(failureForStatus(529, null, readProviderError(errorBody("overloaded_error", "credit"))).error, "unavailable");
  assert.equal(failureForStatus(429, "7", readProviderError(errorBody("rate_limit_error", "quota"))).retryAfterS, 7);
  // Only the type and one yes-or-no leave an error body: it can echo what was sent.
  assert.deepEqual(readProviderError(errorBody("invalid_request_error", "the text was: Ada Example, 07700 900318")), { type: "invalid_request_error", billing: false });
  for (const junk of ["", "<html>", "[]", '{"error":"x"}', '{"error":{"type":7}}', errorBody("Not A Code!", "")]) assert.deepEqual(readProviderError(junk), { type: null, billing: false });
});

/** A provider that answers every request with one HTTP error, through the real client. */
const refusing = (status, type, message, seen) => async () => { seen.count++; return new Response(errorBody(type, message), { status }); };
const breaker = async (db) => (await db.query("SELECT breaker_open, breaker_reason FROM clearlist_inbox_ops")).rows[0];
const alerts = async (db) => (await db.query("SELECT clearlist_inbox_ops_alerts(now()) AS a")).rows[0].a;

/** The worker's world with a provider that refuses every request with one HTTP error while `world.refuse` holds. */
async function refusedWorker([status, type, message], seen) {
  const world = { refuse: true };
  const w = await workerFixture({ simulator: (body) => { seen.count++; return world.refuse ? { status, error: { type, message } } : recordedSimulator(body); } });
  return Object.assign(w, { world, pass: () => captured(() => w.run()) });
}

for (const [name, [status, type, message]] of [["no credit", NO_CREDIT[0]], ["a wrong key", WRONG_KEY[0]]]) {
  test(`the inbox with ${name}: the capture waits, uses no attempt, and is read once the operator has put it right`, async () => {
    const seen = { count: 0 };
    const w = await refusedWorker([status, type, message], seen);
    try {
      const first = await w.submitFixture(owner, "hotel"), second = await w.submitFixture(owner, "receipt");
      await w.pass();
      const jobs = async () => (await w.db.query("SELECT state, attempts, last_error, run_after > now() AS later FROM inbox_jobs ORDER BY created_at")).rows;
      for (const j of await jobs()) assert.deepEqual(j, { state: "pending", attempts: 0, last_error: j.last_error, later: true }, "kept, and no attempt used");
      assert.ok((await jobs()).every((j) => ["provider_account", "breaker_open"].includes(j.last_error)));
      for (const e of [first, second]) assert.equal((await w.importRow(e.import_id)).status, "queued", "never failed, never dropped");
      for (const e of [first, second]) assert.equal((await w.importRow(e.import_id)).last_error, "ai_paused", "and the phone is told why it waits");
      // Captures of one pass are read side by side, so each may have asked once before the stop was seen; never more.
      const asked = seen.count;
      assert.ok(asked >= 1 && asked <= 2, `${asked} calls`);
      assert.deepEqual(await breaker(w.db), { breaker_open: true, breaker_reason: "provider_account" });
      const alert = (await alerts(w.db)).alerts.find((a) => a.code === "breaker_open");
      assert.equal(alert?.value, "provider_account", "the operator's monitor names it");
      assert.equal((await w.db.query("SELECT count(*)::int AS n FROM clearlist_ai_spend WHERE cost_micro_usd > 0")).rows[0].n, 0, "nothing is charged");

      // While it lasts, later passes ask nothing.
      await w.db.query("UPDATE inbox_jobs SET run_after = now() - interval '1 second'");
      await w.pass();
      assert.equal(seen.count, asked, "a later pass sends nothing");
      assert.ok((await jobs()).every((j) => j.state === "pending" && j.attempts === 0));

      // The operator tops up (or fixes the key) and starts AI again: both are read, with no step by the person.
      w.world.refuse = false;
      await w.db.query("SELECT inbox_set_breaker(false, 'operator', NULL)");
      await w.db.query("UPDATE inbox_jobs SET run_after = now() - interval '1 second'");
      await w.pass();
      for (const e of [first, second]) assert.equal((await w.importRow(e.import_id)).status, "needs_review");
      // A wait for another reason no longer says AI is paused.
      const third = await w.submitText(owner, "Dentist check-up on 4 March at 9:30, Mill Lane practice");
      await w.db.query("UPDATE inbox_imports SET status = 'processing', last_error = 'ai_paused' WHERE id = $1", [third.import_id]);
      const leased = (await w.db.query("UPDATE inbox_jobs SET state = 'leased', lease_token = gen_random_uuid(), leased_until = now() + interval '1 minute', attempts = 1 WHERE import_id = $1 RETURNING id, lease_token", [third.import_id])).rows[0];
      await w.db.query("SELECT inbox_defer_job($1, $2, 'storage_unavailable', 60)", [leased.id, leased.lease_token]);
      assert.deepEqual([(await w.importRow(third.import_id)).status, (await w.importRow(third.import_id)).last_error], ["queued", null]);
    } finally { await w.db.close(); }
  });
}

test("a request the provider calls bad is tried again well apart, and given up only when the attempts run out", async () => {
  const seen = { count: 0 };
  const w = await refusedWorker(OWN_FAULT[0], seen);
  try {
    const e = await w.submitFixture(owner, "hotel");
    await w.pass();
    const job = async () => (await w.db.query("SELECT state, attempts, max_attempts, last_error, extract(epoch FROM run_after - now())::int AS wait FROM inbox_jobs")).rows[0];
    let j = await job();
    assert.deepEqual([j.state, j.attempts, j.last_error], ["pending", 1, "model_bad_request"]);
    assert.ok(j.wait >= 890, `well apart: ${j.wait}s`);
    assert.deepEqual(await breaker(w.db), { breaker_open: false, breaker_reason: null }, "one capture's fault stops nobody else");
    assert.equal((await w.importRow(e.import_id)).status, "queued");
    for (let i = 1; i < j.max_attempts; i++) {
      await w.db.query("UPDATE inbox_jobs SET run_after = now() - interval '1 second'");
      await w.pass();
    }
    j = await job();
    assert.deepEqual([j.state, seen.count], ["dead", j.max_attempts], "bounded: one call an attempt");
    assert.equal((await w.importRow(e.import_id)).status, "failed");
  } finally { await w.db.close(); }
});

test("Ask with no credit or a wrong key: an honest 'unavailable', nothing charged, and no further call until an operator acts", async () => {
  for (const [status, type, message] of [NO_CREDIT[0], WRONG_KEY[0]]) {
    const f = await queueFixture();
    try {
      await f.setOps({ global_daily_cap_pence: 1000, global_monthly_cap_pence: 1000 });
      await f.enable("purpose:assistant");
      await f.must("clearlist_ai_set_consent", { p_user: owner, p_feature: "assistant", p_version: 1 });
      await f.service("UPDATE clearlist_ai_feature_limits SET monthly_tasks = 100, task_ceiling_pence = 4, monthly_spend_cap_pence = 400, daily_cap_pence = 1000, max_concurrent = 5, tasks_per_minute = 50, calls_per_task = 3");
      const seen = { count: 0 };
      const question = () => ask({ schemaVersion: 1, requestId: randomUUID(), commandId: randomUUID(), purpose: "assistant.command", command: "What is left?", context: [], evidence: [],
        day: "2026-12-22", timeZone: "Europe/London", locale: "en-GB" }, { userId: owner },
        { ledger: ledgerOver(f.must), providers: { anthropic: anthropicAdapter((p) => anthropicClient({ apiKey: "sk-ant-test", fetch: refusing(status, type, message, seen) }, p)) }, lookUp: async () => [], now: () => 1_000_000, sleep: async () => {} });
      const first = await question();
      assert.deepEqual([first.ok, first.error, seen.count], [false, "unavailable", 1], JSON.stringify(first) + "one call, not the three a purpose may make");
      assert.deepEqual(await breaker(f.db), { breaker_open: true, breaker_reason: "provider_account" });
      const again = await question();
      assert.deepEqual([again.ok, again.error, seen.count], [false, "paused", 1], "the next question is told AI is paused, and nothing is sent");
      const money = (await f.db.query("SELECT count(*) FILTER (WHERE state = 'settled')::int AS settled, coalesce(sum(cost_micro_usd), 0)::int AS cost FROM clearlist_ai_tasks")).rows[0];
      assert.deepEqual(money, { settled: 0, cost: 0 }, "no question is counted against the person's month");
    } finally { await f.db.close(); }
  }
});

test("after the provider turned the account away, one capture every twenty minutes is the probe, and its answer starts AI again", async () => {
  const seen = { count: 0 };
  const w = await refusedWorker(NO_CREDIT[0], seen);
  const due = () => w.db.query("UPDATE inbox_jobs SET run_after = now() - interval '1 second'");
  const later = () => w.db.query("UPDATE clearlist_inbox_ops SET breaker_changed_at = breaker_changed_at - interval '21 minutes', breaker_probe_at = breaker_probe_at - interval '21 minutes'");
  const log = async () => (await w.db.query("SELECT action, reason FROM clearlist_inbox_ops_log WHERE action LIKE 'breaker.%' ORDER BY id")).rows.map((r) => `${r.action}:${r.reason}`);
  try {
    const first = await w.submitFixture(owner, "hotel"), second = await w.submitFixture(owner, "receipt");
    await w.pass();
    const stopped = seen.count;
    assert.deepEqual(await breaker(w.db), { breaker_open: true, breaker_reason: "provider_account" });

    // Twenty minutes on, still no credit: one capture asks once, the other waits, and the stop stays.
    await later(); await due(); await w.pass();
    assert.equal(seen.count, stopped + 1, "one probe, one call, whatever waits");
    assert.deepEqual(await breaker(w.db), { breaker_open: true, breaker_reason: "provider_account" });
    await due(); await w.pass();
    assert.equal(seen.count, stopped + 1, "no second probe inside the interval");
    assert.ok((await w.db.query("SELECT attempts FROM inbox_jobs")).rows.every((j) => j.attempts === 0), "a probe uses no attempt");

    // The account is put right; nobody closes the breaker. The next probe is read and closes it; then the other is read.
    w.world.refuse = false;
    await later(); await due(); await w.pass();
    assert.deepEqual(await breaker(w.db), { breaker_open: false, breaker_reason: null }, "closed by the probe");
    const read = async () => (await Promise.all([first, second].map(async (e) => (await w.importRow(e.import_id)).status))).sort();
    assert.ok((await read()).includes("needs_review"), "the probe itself was read");
    await due(); await w.pass();
    assert.deepEqual(await read(), ["needs_review", "needs_review"]);
    assert.deepEqual((await log()).filter((l) => !l.startsWith("breaker.opened")), ["breaker.probe:provider_account", "breaker.probe:provider_account", "breaker.closed:probe_ok"]);
    assert.equal((await w.db.query("SELECT breaker_probe_task FROM clearlist_inbox_ops")).rows[0].breaker_probe_task, null);
  } finally { await w.db.close(); }
});

test("a stop an operator made is never probed, and only the probe's own task passes an open breaker", async () => {
  const seen = { count: 0 };
  const w = await refusedWorker(NO_CREDIT[0], seen);
  try {
    w.world.refuse = false;
    await w.submitFixture(owner, "hotel");
    await w.db.query("SELECT inbox_set_breaker(true, 'operator', 'maintenance')");
    await w.db.query("UPDATE clearlist_inbox_ops SET breaker_changed_at = now() - interval '3 hours'");
    await w.pass();
    assert.equal(seen.count, 0, "nothing is sent");
    assert.deepEqual(await breaker(w.db), { breaker_open: true, breaker_reason: "maintenance" });
    const one = async (sql) => Object.values((await w.db.query(sql)).rows[0])[0];
    assert.equal(await one("SELECT inbox_breaker_probe_claim()"), false);

    // The provider's stop: one claim, one task bound, and only it may begin a call.
    await w.db.query("SELECT inbox_set_breaker(false, 'operator', NULL)");
    await w.db.query("SELECT inbox_set_breaker(true, 'inbox-worker', 'provider_account')");
    assert.equal(await one("SELECT inbox_breaker_probe_claim()"), false, "not before twenty minutes");
    await w.db.query("UPDATE clearlist_inbox_ops SET breaker_changed_at = now() - interval '21 minutes'");
    assert.equal(await one("SELECT inbox_breaker_probe_claim()"), true);
    assert.equal(await one("SELECT inbox_breaker_probe_claim()"), false, "one claim across workers");
    const a = randomUUID(), b = randomUUID();
    assert.equal(await one(`SELECT inbox_breaker_probe_bind('${a}')`), true);
    assert.equal(await one(`SELECT inbox_breaker_probe_bind('${b}')`), false, "one probe at a time");
    assert.equal(await one(`SELECT inbox_breaker_probe_end('${b}', true)`), false, "another task's word closes nothing");
    assert.deepEqual(await breaker(w.db), { breaker_open: true, breaker_reason: "provider_account" });
    // An operator's stop made meanwhile outlasts a probe that succeeds.
    await w.db.query("SELECT inbox_set_breaker(true, 'operator', 'maintenance')");
    assert.equal(await one(`SELECT inbox_breaker_probe_end('${a}', true)`), false);
    assert.deepEqual(await breaker(w.db), { breaker_open: true, breaker_reason: "maintenance" });
  } finally { await w.db.close(); }
});
