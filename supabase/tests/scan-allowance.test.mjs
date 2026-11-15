import assert from "node:assert/strict";
import test from "node:test";
import { alice, scanFixture, bob, nextMonthUTC, pending } from "./scan-fixture.mjs";
import { receiptText, reply } from "./receipt-replies.mjs";
import { bill, billReply, line } from "./bill-fixtures.mjs";
import { createReceiptHandler, supabaseReceiptStore } from "../functions/parse-receipt/handler.ts";

// Receipt-scan allowance (20261016120000) against the recovered live schema
// and every pending migration. PGlite runs one connection, so "concurrent"
// calls below are queued: they prove the persisted per-user semantics (the
// last scan is taken once), not real multi-connection lock timing, which
// needs staging.

const monthStart = "date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'";

function scans(f) {
  const reserve = uid => f.call("clearlist_reserve_receipt_scan", { p_user: uid });
  const finish = (q, uid, success, code = success ? null : "TEST_FAILURE") =>
    f.call("clearlist_finish_receipt_scan", { p_reservation: q.reservation_id, p_user: uid, p_success: success, p_error_code: code });
  return { reserve, finish };
}

test("4 AI scans per month, then scan_limit", async () => {
  const f = await scanFixture();
  const { reserve, finish } = scans(f);
  try {
    const resetsAt = nextMonthUTC();
    for (let i = 0; i < 4; i++) {
      const q = await reserve(alice);
      assert.deepEqual({ ...q, reservation_id: typeof q.reservation_id }, {
        allowed: true, reason: null, reservation_id: "string", free_remaining: 3 - i, free_per_month: 4,
        used: i + 1, resets_at: resetsAt,
      });
      assert.equal(await finish(q, alice, true), true);
    }
    assert.deepEqual(await reserve(alice), {
      allowed: false, reason: "scan_limit", reservation_id: null, free_remaining: 0, free_per_month: 4, used: 4, resets_at: resetsAt,
    });
    assert.deepEqual(await f.balance(alice), { freeScansRemaining: 0, freeScansPerMonth: 4, resetsAt });
    // Each account has its own allowance.
    assert.deepEqual(await f.balance(bob), { freeScansRemaining: 4, freeScansPerMonth: 4, resetsAt });
  } finally { await f.db.close(); }
});

test("a failed scan gives its slot back exactly once", async () => {
  const f = await scanFixture();
  const { reserve, finish } = scans(f);
  try {
    const q = await reserve(alice);
    assert.equal(q.free_remaining, 3);
    // Another account's outcome cannot touch the reservation.
    assert.equal(await finish(q, bob, false), false);
    assert.equal(await finish(q, alice, false, "REFUSAL"), true);
    assert.equal(await finish(q, alice, false), false);
    assert.equal(await finish(q, alice, true), false);
    assert.equal((await f.balance(alice)).freeScansRemaining, 4);
    const row = (await f.db.query("SELECT success, error_code FROM clearlist_api_usage WHERE id=$1", [q.reservation_id])).rows[0];
    assert.deepEqual(row, { success: false, error_code: "REFUSAL" });
    await assert.rejects(f.call("clearlist_finish_receipt_scan", { p_reservation: q.reservation_id, p_user: alice, p_success: null }), /Invalid scan outcome/);
  } finally { await f.db.close(); }
});

test("two simultaneous reservations cannot both take the last scan", async () => {
  const f = await scanFixture();
  const { reserve } = scans(f);
  try {
    await f.seedScans(alice, 3);
    const results = await Promise.all([reserve(alice), reserve(alice), reserve(alice)]);
    assert.equal(results.filter(q => q.allowed).length, 1);
    assert.deepEqual(results.filter(q => !q.allowed).map(q => q.reason), ["scan_limit", "scan_limit"]);
  } finally { await f.db.close(); }
});

test("the allowance is per UTC calendar month, whatever the session time zone", async () => {
  const f = await scanFixture();
  const { reserve } = scans(f);
  try {
    await f.db.exec("SET TimeZone = 'Pacific/Kiritimati'"); // UTC+14: local month starts 14 h earlier
    await f.seedScans(alice, 4, { at: `${monthStart} + interval '1 second'` });
    const limited = await reserve(alice);
    assert.equal(limited.reason, "scan_limit");
    assert.equal(limited.resets_at, nextMonthUTC());
    // Last month's scans (one second before 00:00 UTC on the 1st) no longer count.
    await f.db.exec(`UPDATE clearlist_api_usage SET called_at = ${monthStart} - interval '1 second' WHERE user_id = '${alice}'`);
    const fresh = await reserve(alice);
    assert.equal(fresh.allowed, true);
    assert.equal(fresh.free_remaining, 3);
    assert.equal(fresh.used, 1);
    assert.equal((await f.balance(alice)).resetsAt, nextMonthUTC());
  } finally { await f.db.close(); }
});

test("20 failed or in-flight attempts in 24 hours stop further paid calls; older ones do not", async () => {
  const f = await scanFixture();
  const { reserve, finish } = scans(f);
  try {
    for (let i = 0; i < 20; i++) await finish(await reserve(alice), alice, false);
    const blocked = await reserve(alice);
    assert.equal(blocked.allowed, false);
    assert.equal(blocked.reason, "attempts");
    assert.equal(blocked.free_remaining, 4); // every failure gave its slot back
    await f.db.query("UPDATE clearlist_api_usage SET called_at = now() - interval '25 hours' WHERE user_id=$1", [alice]);
    assert.equal((await reserve(alice)).allowed, true);
    // In-flight reservations count too, so parallel requests can't exceed it.
    await f.seedScans(bob, 16, { success: false, code: "FAILED" });
    for (let i = 0; i < 4; i++) assert.equal((await reserve(bob)).allowed, true);
    assert.equal((await reserve(bob)).reason, "attempts");
  } finally { await f.db.close(); }
});

test("a reservation abandoned for 15 minutes no longer counts against the month", async () => {
  const f = await scanFixture();
  const { reserve } = scans(f);
  try {
    const abandoned = await reserve(alice);
    await f.seedScans(alice, 3);
    assert.equal((await f.balance(alice)).freeScansRemaining, 0);
    await f.db.query("UPDATE clearlist_api_usage SET called_at = now() - interval '16 minutes' WHERE id = $1", [abandoned.reservation_id]);
    assert.equal((await f.balance(alice)).freeScansRemaining, 1);
    const next = await reserve(alice);
    assert.equal(next.allowed, true);
    assert.equal(next.free_remaining, 0);
  } finally { await f.db.close(); }
});

test("clients cannot call service RPCs; the balance RPC is the caller's own; deletion-pending accounts are refused", async () => {
  const f = await scanFixture();
  const { reserve } = scans(f);
  try {
    await f.seedScans(alice, 1);
    for (const [uid, role] of [[null, "anon"], [alice, "authenticated"]]) {
      await f.asUser(uid, role);
      await assert.rejects(f.db.query("SELECT clearlist_reserve_receipt_scan($1)", [alice]), /permission denied/);
      await assert.rejects(f.db.query("SELECT clearlist_scan_usage($1)", [alice]), /permission denied/);
    }
    await f.admin();
    const may = async (role, fn) => (await f.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, fn])).rows[0].ok;
    for (const [fn, allowed] of [
      ["public.clearlist_reserve_receipt_scan(uuid)", ["service_role"]],
      ["public.clearlist_finish_receipt_scan(uuid,uuid,boolean,text,text,integer,integer,integer)", ["service_role"]],
      ["public.clearlist_scan_balance()", ["authenticated"]],
      ["public.clearlist_scan_usage(uuid)", []],
    ]) {
      for (const role of ["anon", "authenticated", "service_role"]) assert.equal(await may(role, fn), allowed.includes(role), `${role} ${fn}`);
    }
    // No argument names another user: each caller sees only their own balance.
    assert.equal((await f.balance(alice)).freeScansRemaining, 3);
    assert.equal((await f.balance(bob)).freeScansRemaining, 4);
    await f.asUser(null, "authenticated");
    await assert.rejects(f.db.query("SELECT clearlist_scan_balance()"), /NOT_AUTHENTICATED/);
    await f.admin();
    assert.deepEqual(await reserve(pending), { allowed: false, reason: "account_unavailable" });
    await assert.rejects(f.balance(pending), /Account unavailable/);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage WHERE user_id=$1", [pending])).rows[0].n, 0);
    await assert.rejects(f.call("clearlist_reserve_receipt_scan", { p_user: null }), /Invalid scan reservation/);
  } finally { await f.db.close(); }
});

// ── parse-receipt, end to end: actual handler + store adapter + SQL ─────────

test("parse-receipt: every failure gives the scan back, and the 402 contract once the month is used", async () => {
  const f = await scanFixture();
  let provider = () => Response.json(reply());
  let paidCalls = 0;
  const handler = createReceiptHandler(supabaseReceiptStore(f.client), { anthropicKey: "test-only" }, async () => { paidCalls++; return provider(); });
  const scan = (token = "alice-session") => handler(new Request("https://example.test/parse-receipt", {
    method: "POST", headers: { Authorization: `Bearer ${token}` }, body: JSON.stringify({ ocrText: "Milk 1.75" }),
  }));
  const lastUsage = async uid => (await f.db.query("SELECT success, error_code, model, input_tokens, output_tokens FROM clearlist_api_usage WHERE user_id=$1 ORDER BY called_at DESC, id LIMIT 1", [uid])).rows[0];
  const resetsAt = nextMonthUTC();
  try {
    await f.seedScans(alice, 2);
    // Each failure is given back: the last two scans stay available.
    for (const [response, status, code] of [
      [() => Response.json(reply({ stop_reason: "refusal", stop_details: { category: "general_harms" }, content: [] })), 422, "REFUSAL"],
      [() => Response.json(reply({ stop_reason: "max_tokens" })), 502, "MAX_TOKENS"],
      [() => Response.json(reply({ content: [{ type: "text", text: '{"items":[]}' }] })), 502, "JSON_PARSE_ERROR"],
      [() => new Response("overloaded", { status: 529 }), 502, "HTTP_529"],
      [() => { throw new Error("mock timeout"); }, 504, "NETWORK"],
    ]) {
      provider = response;
      const failed = await scan();
      assert.equal(failed.status, status, code);
      if (code === "REFUSAL") assert.deepEqual(await failed.json(), { error: "Couldn't read this receipt." });
      assert.equal((await f.balance(alice)).freeScansRemaining, 2, code);
      const usage = await lastUsage(alice);
      assert.deepEqual([usage.success, usage.error_code], [false, code]);
    }

    provider = () => Response.json(reply());
    const ok = await scan();
    assert.equal(ok.status, 200);
    const body = await ok.json();
    assert.equal(body.receipt.items[0].name, "Milk");
    assert.deepEqual({ ...body, receipt: undefined }, {
      receipt: undefined, scansUsedToday: 3, scansRemaining: 1, freeScansRemaining: 1, freeScansPerMonth: 4, resetsAt,
    });
    assert.deepEqual(await lastUsage(alice), { success: true, error_code: null, model: "claude-sonnet-5-5", input_tokens: 1200, output_tokens: 300 });

    // A fallback model that served the reply is the one logged.
    provider = () => Response.json(reply({ model: "claude-sonnet-5", content: [{ type: "fallback", from: { model: "claude-sonnet-5-5" }, to: { model: "claude-sonnet-5" } }, { type: "text", text: receiptText }] }));
    const last = await scan();
    assert.equal(last.status, 200);
    assert.equal((await last.json()).freeScansRemaining, 0);
    assert.equal((await lastUsage(alice)).model, "claude-sonnet-5");

    const before = paidCalls;
    const limited = await scan();
    assert.equal(limited.status, 402);
    assert.equal(limited.headers.get("Cache-Control"), "no-store");
    assert.deepEqual(await limited.json(), {
      error: "You've used your 4 free AI scans this month.", code: "scan_limit", freeScansRemaining: 0, freeScansPerMonth: 4, resetsAt,
    });
    assert.equal(paidCalls, before);

    const callsBefore = paidCalls;
    assert.equal((await scan("pending-session")).status, 403);
    assert.equal((await scan("nobody")).status, 401);
    provider = () => Response.json(reply({ stop_reason: "refusal", content: [] }));
    for (let i = 0; i < 20; i++) await scan("bob-session");
    assert.equal((await scan("bob-session")).status, 429);
    assert.equal(paidCalls, callsBefore + 20);
  } finally { await f.db.close(); }
});

test("bill scans and grocery scans share the month's four", async () => {
  const f = await scanFixture();
  let provider = () => Response.json(reply());
  const handler = createReceiptHandler(supabaseReceiptStore(f.client), { anthropicKey: "test-only" }, async () => provider());
  const scan = body => handler(new Request("https://example.test/parse-receipt", {
    method: "POST", headers: { Authorization: "Bearer alice-session" }, body: JSON.stringify(body),
  }));
  const groceryScan = () => scan({ ocrText: "Milk 1.75" });
  const billScan = () => scan({ mode: "bill", ocrText: "Peroni 5.50" });
  const billBody = Response.json(billReply(bill({ currency: "GBP", lines: [line("Peroni", 5.5)] })));
  const usage = async () => (await f.db.query("SELECT endpoint, success, error_code FROM clearlist_api_usage WHERE user_id=$1 ORDER BY called_at, id", [alice])).rows;
  try {
    assert.equal((await groceryScan()).status, 200);
    provider = () => billBody.clone();
    const first = await billScan();
    assert.equal(first.status, 200);
    assert.equal((await first.json()).freeScansRemaining, 2);
    provider = () => Response.json(reply());
    assert.equal((await groceryScan()).status, 200);
    provider = () => billBody.clone();
    const fourth = await billScan();
    assert.deepEqual([fourth.status, (await fourth.json()).freeScansRemaining], [200, 0]);

    // A fifth, of either kind, is the same 402.
    const limited = await billScan();
    assert.equal(limited.status, 402);
    assert.deepEqual(await limited.json(), { error: "You've used your 4 free AI scans this month.", code: "scan_limit",
      freeScansRemaining: 0, freeScansPerMonth: 4, resetsAt: nextMonthUTC() });
    assert.equal((await groceryScan()).status, 402);
    assert.deepEqual((await usage()).map(u => u.endpoint), Array(4).fill("parse-receipt"));
  } finally { await f.db.close(); }
});

test("bill scans: every failure gives the scan back", async () => {
  const f = await scanFixture();
  let provider;
  const handler = createReceiptHandler(supabaseReceiptStore(f.client), { anthropicKey: "test-only" }, async () => provider());
  const billScan = () => handler(new Request("https://example.test/parse-receipt", {
    method: "POST", headers: { Authorization: "Bearer alice-session" }, body: JSON.stringify({ mode: "bill", ocrText: "Peroni 5.50" }),
  }));
  const text = obj => Response.json(billReply(obj));
  try {
    await f.seedScans(alice, 2);
    for (const [response, status, code] of [
      [() => { throw new Error("mock timeout"); }, 504, "NETWORK"],
      [() => new Response("overloaded", { status: 529 }), 502, "HTTP_529"],
      [() => text("not json"), 502, "JSON_PARSE_ERROR"],
      [() => Response.json({ stop_reason: "refusal", content: [] }), 422, "REFUSAL"],
      [() => Response.json({ stop_reason: "max_tokens", content: [{ type: "text", text: "{" }] }), 502, "MAX_TOKENS"],
      [() => text(bill({ lines: [] })), 422, "NO_LINES"],
      [() => text(bill({ lines: [line("Yacht", 20_000_000)] })), 422, "TOO_LARGE"],
    ]) {
      provider = response;
      assert.equal((await billScan()).status, status, code);
      assert.equal((await f.balance(alice)).freeScansRemaining, 2, code);
      const row = (await f.db.query("SELECT success, error_code FROM clearlist_api_usage WHERE user_id=$1 ORDER BY called_at DESC, id LIMIT 1", [alice])).rows[0];
      assert.deepEqual([row.success, row.error_code], [false, code]);
    }
    provider = () => text(bill({ currency: "GBP", lines: [line("Peroni", 5.5)] }));
    assert.equal((await billScan()).status, 200);
    assert.equal((await f.balance(alice)).freeScansRemaining, 1);
  } finally { await f.db.close(); }
});

// BE-T10: charge and refund integrity rests on one WHERE clause: the reservation, its user, the endpoint and PENDING.
test("finish: another user's reservation, a non-parse-receipt row, a finished or a missing one changes nothing and returns false", async () => {
  const f = await scanFixture();
  const { reserve, finish } = scans(f);
  const row = reservationId => f.db.query("SELECT user_id, endpoint, success, error_code, model, input_tokens, output_tokens, latency_ms FROM clearlist_api_usage WHERE id=$1", [reservationId]).then(r => r.rows[0]);
  const outcome = (q, uid, success) => f.call("clearlist_finish_receipt_scan", {
    p_reservation: q.reservation_id, p_user: uid, p_success: success, p_error_code: "OTHER", p_model: "other-model", p_input_tokens: 7, p_output_tokens: 8, p_latency_ms: 9,
  });
  try {
    const mine = await reserve(alice);
    const pendingRow = { user_id: alice, endpoint: "parse-receipt", success: true, error_code: "PENDING", model: null, input_tokens: null, output_tokens: null, latency_ms: null };
    assert.deepEqual(await row(mine.reservation_id), pendingRow);
    // Another account's outcome, success or failure, leaves the reservation pending and charged.
    for (const success of [true, false]) assert.equal(await outcome(mine, bob, success), false);
    assert.deepEqual(await row(mine.reservation_id), pendingRow);
    assert.equal((await f.balance(alice)).freeScansRemaining, 3);
    // A pending row of another endpoint is not a scan's to finish, even for its own user.
    const [{ id: other }] = (await f.db.query("INSERT INTO clearlist_api_usage(user_id,endpoint,success,error_code) VALUES ($1,'link-preview',true,'PENDING') RETURNING id", [alice])).rows;
    assert.equal(await outcome({ reservation_id: other }, alice, false), false);
    assert.deepEqual(await row(other), { ...pendingRow, endpoint: "link-preview" });
    // A reservation that does not exist, or a row already finished (a failure released its slot), is not touched.
    assert.equal(await outcome({ reservation_id: "00000000-0000-4000-8000-0000000000ff" }, alice, true), false);
    const released = await reserve(bob);
    assert.equal(await finish(released, bob, false, "REFUSAL"), true);
    const after = await row(released.reservation_id);
    assert.deepEqual(after, { user_id: bob, endpoint: "parse-receipt", success: false, error_code: "REFUSAL", model: null, input_tokens: 0, output_tokens: 0, latency_ms: 0 });
    assert.equal(await outcome(released, bob, true), false);
    assert.deepEqual(await row(released.reservation_id), after);
    assert.equal((await f.balance(bob)).freeScansRemaining, 4);
    // The owner can still finish theirs, once, and the usage is what they sent.
    assert.equal(await outcome(mine, alice, true), true);
    assert.deepEqual(await row(mine.reservation_id), { ...pendingRow, error_code: null, model: "other-model", input_tokens: 7, output_tokens: 8, latency_ms: 9 });
    assert.equal(await outcome(mine, alice, false), false);
    assert.equal((await f.balance(alice)).freeScansRemaining, 3);
  } finally { await f.db.close(); }
});
