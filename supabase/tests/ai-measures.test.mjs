// The daily AI report (20261230100000_ai_measures; docs/clearlist-v2/OPERATIONS.md, "AI measures"): speed, success, cost and
// corrections, over made-up rows and the real device RPCs, and what the gateway records. No request here reaches a provider.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { anthropicAdapter, anthropicClient } from "../functions/_shared/ai/anthropic.ts";
import { ask } from "../functions/_shared/ai/gateway.ts";
import { ledgerOver } from "../functions/_shared/ai/ledger.ts";
import { inboxDeviceFixture, other, owner, queueFixture } from "./inbox-fixture.mjs";

const HAIKU = "claude-haiku-5-5", SONNET = "claude-sonnet-5-6";
const report = async (f, days = 30) => (await f.service("SELECT * FROM clearlist_ai_report($1)", [days]));
const only = (rows, feature) => { const r = rows.filter(x => x.feature === feature); assert.equal(r.length, 1, `${feature}: ${JSON.stringify(rows)}`); return r[0]; };
const pick = (row, ...keys) => Object.fromEntries(keys.map(k => [k, typeof row[k] === "bigint" ? Number(row[k]) : row[k]]));

/** A task of `uid` with its calls ({model, cost, ms, mode, state}), as the ledger leaves it. */
async function task(f, uid, { feature = "inbox", unit = randomUUID(), state = "settled", reason = null, calls = [{}] } = {}) {
  const [t] = await f.service(`INSERT INTO clearlist_ai_tasks(user_id, feature, unit_ref, tier, lane, state, release_reason, period_month, ceiling_micro_usd, ended_at)
    VALUES ($1, $2, $3, 'free', 'instant', $4, $5, date_trunc('month', now())::date, 100000, CASE WHEN $4 <> 'reserved' THEN now() END) RETURNING id`, [uid, feature, unit, state, reason]);
  for (const { model = HAIKU, cost = 100, ms = 1000, mode = "standard", done = true } of calls) {
    await f.service(`INSERT INTO clearlist_ai_spend(user_id, task_id, feature, model, mode, state, max_cost_micro_usd, cost_micro_usd, tokens_in, tokens_out, at, ended_at)
      VALUES ($1, $2, $3, $4, $5, $6, 5000, $7, 10, 2, now() - make_interval(secs => $8), CASE WHEN $6 = 'done' THEN now() END)`,
      [uid, t.id, feature, model, mode, done ? "done" : "pending", done ? cost : 0, ms / 1000]);
  }
  return t.id;
}
const measure = (f, event, { outcome = null, ms = null, second = false, proposals = 0, model = HAIKU } = {}) =>
  f.service("SELECT clearlist_ai_measure('assistant.command', $1, $2, $3, $4, $5, $6)", [model, event, outcome, ms, second, proposals]);

test("speed, success, reasons, cost and second readings, for Ask and the inbox", async () => {
  const f = await inboxDeviceFixture();
  try {
    assert.deepEqual(await report(f), []);
    // Twenty questions of 100 to 2,000 ms: four fail, and one of the answers asked a second model.
    const failed = ["timeout", "timeout", "invalid_output", "abstain"];
    for (let i = 1; i <= 20; i++) await measure(f, "request", { outcome: failed[i - 1] ?? "answer", ms: i * 100, second: i === 20 });
    for (let i = 1; i <= 20; i++) await task(f, owner, { feature: "assistant", calls: [{ cost: i * 10 }] });
    // Inbox: one charged after two models, one failed, one given back, one still open, one batch.
    await task(f, owner, { calls: [{ cost: 100, ms: 2000 }, { model: SONNET, cost: 900, ms: 3000 }] });
    const bad = await f.seedImport(owner, { status: "failed", last_error: "unreadable" });
    await task(f, owner, { unit: bad.id, state: "released", reason: "failed", calls: [{ cost: 200, ms: 1000 }] });
    await task(f, other, { state: "released", reason: "not_charged", calls: [{ cost: 300, ms: 4000 }] });
    await task(f, other, { state: "reserved", calls: [{ done: false }] });
    await task(f, other, { calls: [{ mode: "batch", cost: 50, ms: 3_600_000 }] });
    // A task no model was called for isn't counted.
    await task(f, other, { state: "released", reason: "not_charged", calls: [] });

    const rows = await report(f);
    const a = only(rows, "assistant");
    assert.deepEqual(pick(a, "purpose", "model", "requests", "succeeded", "open", "p50_ms", "p95_ms", "second_readings", "cost_micro_usd", "p50_cost_micro_usd", "p95_cost_micro_usd", "cost_per_success_micro_usd", "tokens_in", "tokens_out"),
      { purpose: "assistant.command", model: HAIKU, requests: 20, succeeded: 16, open: 0, p50_ms: 1050, p95_ms: 1905, second_readings: 1,
        cost_micro_usd: 2100, p50_cost_micro_usd: 105, p95_cost_micro_usd: 190, cost_per_success_micro_usd: 131, tokens_in: 200, tokens_out: 40 });
    assert.equal(Number(a.success_share), 0.8);
    assert.deepEqual(a.failures, { timeout: 2, invalid_output: 1, abstain: 1 });
    const i = only(rows, "inbox");
    assert.deepEqual(pick(i, "purpose", "model", "requests", "succeeded", "open", "second_readings", "cost_micro_usd", "p50_ms", "suggested", "corrected"),
      { purpose: "inbox", model: HAIKU, requests: 5, succeeded: 2, open: 1, second_readings: 1, cost_micro_usd: 1000 + 200 + 300 + 5000 + 50, p50_ms: 4000, suggested: 0, corrected: 0 });
    assert.equal(Number(i.success_share), 0.5);
    assert.deepEqual(i.failures, { unreadable: 1, not_charged: 1 });
  } finally { await f.db.close(); }
});

test("corrections: edited, undone, dismissed and filed elsewhere, each item counted once", async () => {
  const f = await inboxDeviceFixture();
  try {
    const read = async (over = {}) => {
      const p = await f.seedProposal(owner, over);
      await task(f, owner, { unit: p.imp.id });
      return p.action;
    };
    const done = r => assert.ok(r.ok, JSON.stringify(r));
    // Filed as suggested.
    done(await f.decide(owner, (await read()).id, "confirm", 1));
    // Changed, then filed, then undone: one corrected item.
    const changed = await read(), device = randomUUID();
    done(await f.decide(owner, changed.id, "correct", 1, { ...changed.payload, url: "https://example.test/other" }));
    done(await f.claim(owner, changed.id, device));
    done(await f.ack(owner, changed.id, device));
    done(await f.undo(owner, changed.id, (await f.actionRow(changed.id)).version));
    done(await f.decide(owner, (await read()).id, "dismiss", 1));
    // A trip was suggested: one went there, one didn't.
    const trip = randomUUID(), match = { v: 1, candidates: [{ kind: "shared_trip", id: trip, matched: true }] };
    for (const target of [trip, randomUUID()]) {
      const a = await read({ action: { kind: "trip.add_plans", state: "approved", match, payload: { new_ids: { plans: [randomUUID()] }, plans: [{ kind: "flight", title: "To Rome" }] } } });
      await f.service("INSERT INTO inbox_destinations(action_id, import_id, owner_id, calendar, kind, target_id, device) VALUES ($1, $2, $3, false, 'trip', $4, $5)",
        [a.id, a.import_id, owner, target, device]);
    }
    assert.deepEqual(pick(only(await report(f), "inbox"), "suggested", "accepted", "corrected", "edited", "undone", "dismissed", "elsewhere"),
      { suggested: 5, accepted: 3, corrected: 3, edited: 1, undone: 1, dismissed: 1, elsewhere: 1 });

    // Ask's proposals: what was suggested, approved, edited and undone.
    await measure(f, "request", { outcome: "action_proposals", ms: 10, proposals: 3 });
    for (const event of ["approved", "approved", "edited", "undone"]) await measure(f, event);
    assert.deepEqual(pick(only(await report(f), "assistant"), "requests", "suggested", "accepted", "edited", "undone", "dismissed", "corrected"),
      { requests: 1, suggested: 3, accepted: 2, edited: 1, undone: 1, dismissed: null, corrected: null });
  } finally { await f.db.close(); }
});

test("receipts and trips come from the use rows: no cost, and trip drafts give the corrections", async () => {
  const f = await inboxDeviceFixture();
  try {
    const use = (endpoint, success, error, ms, model = HAIKU) => f.service(`INSERT INTO clearlist_api_usage(user_id, endpoint, model, input_tokens, output_tokens, latency_ms, success, error_code)
      VALUES ($1, $2, $3, 100, 20, $4, $5, $6)`, [owner, endpoint, model, ms, success, error]);
    await use("parse-receipt", true, null, 1000);
    await use("parse-receipt", true, null, 3000);
    await use("parse-receipt", false, "REFUSAL", 2000);
    await use("parse-receipt", true, "PENDING", null, null);
    await use("link-preview", true, null, 1);
    await use("trip-ai-generation", false, "provider_truncated", 90_000);
    const [run] = await f.service(`INSERT INTO trip_ai_runs(trip_id, user_id, mode, consent, policy_version, consent_expires_at, status, model)
      VALUES (gen_random_uuid(), $1, 'local', 'once', 1, now(), 'ready', $2) RETURNING id, trip_id`, [owner, HAIKU]);
    for (const [status, revision] of [["suggested", 1], ["suggested", 2], ["discarded", 1], ["superseded", 1]]) {
      await f.service(`INSERT INTO trip_ai_suggestions(trip_id, run_id, mode, owner_user_id, list_id, name, reason, category, zone, travel_mode, transport, status, revision)
        VALUES ($1, $2, 'local', $3, gen_random_uuid(), 'Walk', '', 'nature', 'Europe/London', 'walk', 'walk', $4, $5)`, [run.trip_id, run.id, owner, status, revision]);
    }
    const rows = await report(f);
    const r = only(rows.filter(x => x.model === HAIKU), "receipts"), open = only(rows.filter(x => x.model === "none"), "receipts"), t = only(rows, "trips");
    assert.deepEqual(pick(r, "requests", "succeeded", "p50_ms", "cost_micro_usd", "suggested", "tokens_in"), { requests: 3, succeeded: 2, p50_ms: 2000, cost_micro_usd: null, suggested: null, tokens_in: 300 });
    assert.deepEqual(r.failures, { refusal: 1 });
    assert.deepEqual(pick(open, "requests", "open", "success_share"), { requests: 1, open: 1, success_share: null });
    assert.deepEqual(pick(t, "requests", "succeeded", "p50_ms", "cost_micro_usd", "suggested", "accepted", "corrected", "edited", "dismissed"),
      { requests: 1, succeeded: 0, p50_ms: 90_000, cost_micro_usd: null, suggested: 3, accepted: 0, corrected: 2, edited: 1, dismissed: 1 });
    assert.deepEqual(t.failures, { provider_truncated: 1 });
  } finally { await f.db.close(); }
});

test("only the service role reads or writes the figures; they hold no person, and an account's deletion leaves none behind", async () => {
  const f = await inboxDeviceFixture();
  try {
    await measure(f, "request", { outcome: "answer", ms: 5 });
    await task(f, owner);
    for (const uid of [owner, null]) {
      for (const sql of ["SELECT * FROM clearlist_ai_report(30)", "SELECT * FROM clearlist_ai_measures", "SELECT clearlist_ai_measure('assistant.command', 'x', 'undone')",
        "INSERT INTO clearlist_ai_measures(purpose, model, event) VALUES ('assistant.command', 'x', 'undone')"]) {
        assert.equal((await f.as(uid, sql).then(() => null, e => e.code)), "42501", sql);
      }
    }
    const columns = (await f.db.query("SELECT column_name FROM information_schema.columns WHERE table_name = 'clearlist_ai_measures' ORDER BY ordinal_position")).rows.map(r => r.column_name);
    assert.deepEqual(columns, ["id", "day", "purpose", "model", "event", "outcome", "ms", "second_reading", "proposals"]);
    for (const days of [0, 401, null]) await assert.rejects(report(f, days), e => e.code === "22023");
    assert.ok(!JSON.stringify(await report(f), (_, v) => typeof v === "bigint" ? Number(v) : v).includes(owner));
    await f.db.query("DELETE FROM auth.users WHERE id = $1", [owner]);
    assert.deepEqual((await report(f)).map(r => r.feature), ["assistant"]);
  } finally { await f.db.close(); }
});

test("the gateway records the outcome and its own clock's time; a record that fails changes no answer and no charge", async () => {
  const f = await queueFixture();
  try {
    await f.setOps({ global_daily_cap_pence: 1000, global_monthly_cap_pence: 1000 });
    await f.enable("purpose:assistant");
    await f.must("clearlist_ai_set_consent", { p_user: owner, p_feature: "assistant", p_version: 1 });
    await f.service("UPDATE clearlist_ai_feature_limits SET monthly_tasks = 100, task_ceiling_pence = 4, monthly_spend_cap_pence = 400, daily_cap_pence = 1000, max_concurrent = 5, tasks_per_minute = 50, calls_per_task = 3");
    let at = 1_000_000;
    const answer = { kind: "answer", text: "Two things.", fields: [], proposals: [], missing: [], contradictions: [] };
    const run = async (ledger, respond = () => Response.json({ id: "m", type: "message", role: "assistant", model: HAIKU, stop_reason: "end_turn",
      content: [{ type: "text", text: JSON.stringify(answer) }], usage: { input_tokens: 1000, output_tokens: 100 } })) => {
      const fetch = async () => { at += 1234; return respond(); };
      return ask({ schemaVersion: 1, requestId: randomUUID(), commandId: randomUUID(), purpose: "assistant.command", command: "What is left?", context: [], evidence: [],
        day: "2026-12-22", timeZone: "Europe/London", locale: "en-GB" }, { userId: owner },
        { ledger, providers: { anthropic: anthropicAdapter(p => anthropicClient({ apiKey: "sk-ant-test", fetch }, p)) }, lookUp: async () => [], now: () => at, sleep: async () => {} });
    };
    const measures = async () => (await f.db.query("SELECT event, outcome, ms, model, second_reading FROM clearlist_ai_measures ORDER BY id")).rows;
    const money = async () => (await f.db.query("SELECT t.state, t.cost_micro_usd::int AS cost, (SELECT count(*)::int FROM clearlist_ai_spend s WHERE s.task_id = t.id) AS calls FROM clearlist_ai_tasks t ORDER BY t.reserved_at")).rows;

    const good = await run(ledgerOver(f.must));
    assert.equal(good.ok, true, JSON.stringify(good));
    assert.deepEqual(await measures(), [{ event: "request", outcome: "answer", ms: 1234, model: HAIKU, second_reading: false }]);
    // The provider's own code, not just "unavailable".
    assert.equal((await run(ledgerOver(f.must), () => new Response("{}", { status: 401 }))).error, "unavailable");
    assert.equal((await measures())[1].outcome, "unauthorized");
    // A refused key now stops every AI call until an operator starts them again (ai-account-outage.test.mjs): started here.
    await f.must("inbox_set_breaker", { p_open: false, p_actor: "test", p_reason: null });

    for (const measure of [async () => { throw new Error("no such function"); }, () => { throw new Error("at once"); }]) {
      const got = await run({ ...ledgerOver(f.must), measure });
      assert.deepEqual([got.ok, got.result.text], [true, "Two things."]);
    }
    assert.equal((await measures()).length, 2);
    const all = await money();
    for (const t of [all[2], all[3]]) assert.deepEqual(t, all[0], "charged as a recorded one is");
  } finally { await f.db.close(); }
});
