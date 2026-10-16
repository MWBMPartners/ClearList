import assert from "node:assert/strict";
import test from "node:test";
import { alice, billingFixture, bob, nextMonthUTC, pending } from "./billing-fixture.mjs";
import { createReceiptHandler, supabaseReceiptStore } from "../functions/parse-receipt/handler.ts";

// Receipt-scan billing (20261016120000) against the recovered live schema and
// every pending migration. PGlite runs one connection, so "concurrent" calls
// below are queued: they prove the persisted per-user semantics (one credit is
// spent once), not real multi-connection lock timing, which needs staging.

const scans10 = "com.mwbm.Clearlist.scans10", scans50 = "com.mwbm.Clearlist.scans50";
const monthStart = "date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'";

function billing(f) {
  const reserve = uid => f.call("clearlist_reserve_receipt_scan", { p_user: uid });
  const finish = (q, uid, success, code = success ? null : "TEST_FAILURE") =>
    f.call("clearlist_finish_receipt_scan", { p_reservation: q.reservation_id, p_user: uid, p_success: success, p_error_code: code });
  const grant = (uid, tx, product = scans10, env = "Production") =>
    f.call("clearlist_grant_scan_credits", { p_user: uid, p_transaction_id: tx, p_product_id: product, p_environment: env });
  return { reserve, finish, grant };
}

test("30 free AI scans per month, then one purchased credit per scan, then scan_limit", async () => {
  const f = await billingFixture();
  const { reserve, finish, grant } = billing(f);
  try {
    const resetsAt = nextMonthUTC();
    for (let i = 0; i < 30; i++) {
      const q = await reserve(alice);
      assert.deepEqual({ ...q, reservation_id: typeof q.reservation_id }, {
        allowed: true, reason: null, reservation_id: "string", source: "free",
        free_remaining: 29 - i, free_per_month: 30, credits: 0, used: i + 1, resets_at: resetsAt,
      });
      assert.deepEqual(await finish(q, alice, true), { finalized: true, refunded: null });
    }
    assert.deepEqual(await reserve(alice), {
      allowed: false, reason: "scan_limit", reservation_id: null, source: null,
      free_remaining: 0, free_per_month: 30, credits: 0, used: 30, resets_at: resetsAt,
    });
    assert.deepEqual(await grant(alice, "1000000001"), { ok: true, credits_added: 10, balance: 10, already_redeemed: false });
    const paid = await reserve(alice);
    assert.equal(paid.source, "credit");
    assert.equal(paid.credits, 9);
    assert.equal(paid.free_remaining, 0);
    assert.equal(paid.used, 31);
    await finish(paid, alice, true);
    assert.deepEqual(await f.balance(alice), { freeScansRemaining: 0, freeScansPerMonth: 30, scanCredits: 9, resetsAt });
    // Free first, then credits: Bob's untouched allowance is his own.
    assert.deepEqual(await f.balance(bob), { freeScansRemaining: 30, freeScansPerMonth: 30, scanCredits: 0, resetsAt });
    for (let i = 8; i >= 0; i--) {
      const q = await reserve(alice);
      assert.equal(q.credits, i);
      await finish(q, alice, true);
    }
    assert.equal((await reserve(alice)).reason, "scan_limit");
    assert.equal(await f.credits(alice), 0);
    assert.deepEqual((await f.db.query("SELECT scan_source, count(*)::int AS n FROM clearlist_api_usage WHERE user_id=$1 GROUP BY 1 ORDER BY 1", [alice])).rows,
      [{ scan_source: "credit", n: 10 }, { scan_source: "free", n: 30 }]);
  } finally { await f.db.close(); }
});

test("a failed scan gives back its free slot or credit exactly once", async () => {
  const f = await billingFixture();
  const { reserve, finish, grant } = billing(f);
  try {
    const free = await reserve(alice);
    assert.equal(free.free_remaining, 29);
    assert.deepEqual(await finish(free, alice, false, "REFUSAL"), { finalized: true, refunded: "free" });
    assert.deepEqual(await finish(free, alice, false), { finalized: false, refunded: null });
    assert.deepEqual(await finish(free, alice, true), { finalized: false, refunded: null });
    assert.equal((await f.balance(alice)).freeScansRemaining, 30);
    assert.equal((await reserve(alice)).free_remaining, 29);

    await f.seedScans(bob, 30);
    await grant(bob, "1000000002");
    const paid = await reserve(bob);
    assert.equal(paid.source, "credit");
    assert.equal(await f.credits(bob), 9);
    // Another account's outcome cannot touch the reservation.
    assert.deepEqual(await finish(paid, alice, false), { finalized: false, refunded: null });
    assert.equal(await f.credits(bob), 9);
    assert.deepEqual(await finish(paid, bob, false, "HTTP_529"), { finalized: true, refunded: "credit" });
    assert.deepEqual(await finish(paid, bob, false), { finalized: false, refunded: null });
    assert.equal(await f.credits(bob), 10);
    const row = (await f.db.query("SELECT success, error_code, scan_source FROM clearlist_api_usage WHERE id=$1", [paid.reservation_id])).rows[0];
    assert.deepEqual(row, { success: false, error_code: "HTTP_529", scan_source: "credit" });
    await assert.rejects(f.call("clearlist_finish_receipt_scan", { p_reservation: null, p_user: bob, p_success: false }));
  } finally { await f.db.close(); }
});

test("two simultaneous reservations cannot both spend the last credit; balances never go negative", async () => {
  const f = await billingFixture();
  const { reserve, grant } = billing(f);
  try {
    await f.seedScans(alice, 30);
    await grant(alice, "1000000003");
    await f.db.query("UPDATE clearlist_scan_credits SET balance = 1 WHERE user_id=$1", [alice]);
    const results = await Promise.all([reserve(alice), reserve(alice), reserve(alice)]);
    assert.equal(results.filter(q => q.allowed).length, 1);
    assert.equal(results.find(q => q.allowed).source, "credit");
    assert.deepEqual(results.filter(q => !q.allowed).map(q => q.reason), ["scan_limit", "scan_limit"]);
    assert.equal(await f.credits(alice), 0);
    await assert.rejects(f.db.query("UPDATE clearlist_scan_credits SET balance = -1 WHERE user_id=$1", [alice]), /check constraint/);
  } finally { await f.db.close(); }
});

test("the allowance is per UTC calendar month, whatever the session time zone", async () => {
  const f = await billingFixture();
  const { reserve } = billing(f);
  try {
    await f.db.exec("SET TimeZone = 'Pacific/Kiritimati'"); // UTC+14: local month starts 14 h earlier
    await f.seedScans(alice, 30, { at: `${monthStart} + interval '1 second'` });
    const limited = await reserve(alice);
    assert.equal(limited.reason, "scan_limit");
    assert.equal(limited.resets_at, nextMonthUTC());
    // Last month's scans (one second before 00:00 UTC on the 1st) no longer count.
    await f.db.exec(`UPDATE clearlist_api_usage SET called_at = ${monthStart} - interval '1 second' WHERE user_id = '${alice}'`);
    const fresh = await reserve(alice);
    assert.equal(fresh.source, "free");
    assert.equal(fresh.free_remaining, 29);
    assert.equal(fresh.used, 1);
    assert.equal((await f.balance(alice)).resetsAt, nextMonthUTC());
  } finally { await f.db.close(); }
});

test("20 failed or in-flight attempts in 24 hours stop further paid calls; older ones do not", async () => {
  const f = await billingFixture();
  const { reserve, finish } = billing(f);
  try {
    for (let i = 0; i < 20; i++) await finish(await reserve(alice), alice, false);
    const blocked = await reserve(alice);
    assert.equal(blocked.allowed, false);
    assert.equal(blocked.reason, "attempts");
    assert.equal(blocked.free_remaining, 30); // every failure gave its slot back
    await f.db.query("UPDATE clearlist_api_usage SET called_at = now() - interval '25 hours' WHERE user_id=$1", [alice]);
    assert.equal((await reserve(alice)).allowed, true);
    // In-flight reservations count too, so parallel requests can't exceed it.
    for (let i = 0; i < 19; i++) assert.equal((await reserve(bob)).allowed, true);
    assert.equal((await reserve(bob)).allowed, true);
    assert.equal((await reserve(bob)).reason, "attempts");
  } finally { await f.db.close(); }
});

test("a reservation abandoned for 15 minutes is released: free slot and credit come back", async () => {
  const f = await billingFixture();
  const { reserve, finish, grant } = billing(f);
  try {
    const abandonedFree = await reserve(alice);
    await f.seedScans(alice, 29);
    await grant(alice, "1000000004");
    const abandonedCredit = await reserve(alice);
    assert.equal(abandonedCredit.source, "credit");
    assert.deepEqual(await f.balance(alice), { freeScansRemaining: 0, freeScansPerMonth: 30, scanCredits: 9, resetsAt: nextMonthUTC() });
    await f.db.query("UPDATE clearlist_api_usage SET called_at = now() - interval '16 minutes' WHERE id = ANY($1)", [[abandonedFree.reservation_id, abandonedCredit.reservation_id]]);
    // The balance shows what the next reservation will see.
    assert.deepEqual(await f.balance(alice), { freeScansRemaining: 1, freeScansPerMonth: 30, scanCredits: 10, resetsAt: nextMonthUTC() });
    const next = await reserve(alice);
    assert.equal(next.source, "free");
    assert.equal(next.credits, 10);
    assert.equal(await f.credits(alice), 10);
    assert.deepEqual((await f.db.query("SELECT DISTINCT success, error_code FROM clearlist_api_usage WHERE id = ANY($1)", [[abandonedFree.reservation_id, abandonedCredit.reservation_id]])).rows,
      [{ success: false, error_code: "STALE" }]);
    // A late outcome for a released reservation refunds nothing twice.
    assert.deepEqual(await finish(abandonedCredit, alice, false), { finalized: false, refunded: null });
    assert.equal(await f.credits(alice), 10);
  } finally { await f.db.close(); }
});

test("grants: once per transaction, credits from the catalog, other accounts and unknown products refused", async () => {
  const f = await billingFixture();
  const { reserve, grant } = billing(f);
  try {
    assert.deepEqual(await grant(alice, "2000000001"), { ok: true, credits_added: 10, balance: 10, already_redeemed: false });
    assert.deepEqual(await grant(alice, "2000000001"), { ok: true, credits_added: 0, balance: 10, already_redeemed: true });
    assert.deepEqual(await grant(bob, "2000000001"), { ok: false, error: "other_account" });
    assert.deepEqual(await grant(alice, "2000000002", "com.mwbm.Clearlist.scans999"), { ok: false, error: "unknown_product" });
    assert.deepEqual(await grant(alice, "2000000002", null), { ok: false, error: "unknown_product" });
    // The table, not the function, decides what a product is worth.
    await f.db.query("UPDATE clearlist_scan_products SET credits = 55 WHERE product_id = $1", [scans50]);
    assert.deepEqual(await grant(alice, "2000000003", scans50, "Sandbox"), { ok: true, credits_added: 55, balance: 65, already_redeemed: false });
    // A product withdrawn from sale still honors an already-paid purchase.
    await f.db.query("UPDATE clearlist_scan_products SET active = false WHERE product_id = $1", [scans10]);
    assert.equal((await grant(alice, "2000000004")).credits_added, 10);
    const same = await Promise.all([grant(bob, "2000000005"), grant(bob, "2000000005")]);
    assert.deepEqual(same.map(r => r.credits_added).sort(), [0, 10]);
    assert.equal(await f.credits(bob), 10);
    assert.deepEqual((await f.db.query("SELECT transaction_id, user_id, product_id, credits, environment FROM clearlist_scan_redemptions ORDER BY 1")).rows, [
      { transaction_id: "2000000001", user_id: alice, product_id: scans10, credits: 10, environment: "Production" },
      { transaction_id: "2000000003", user_id: alice, product_id: scans50, credits: 55, environment: "Sandbox" },
      { transaction_id: "2000000004", user_id: alice, product_id: scans10, credits: 10, environment: "Production" },
      { transaction_id: "2000000005", user_id: bob, product_id: scans10, credits: 10, environment: "Production" },
    ]);
    for (const [uid, tx, env] of [[alice, "12ab", "Production"], [alice, "1".repeat(33), "Production"], [alice, "2000000006", "Xcode"], [null, "2000000006", "Production"]]) {
      await assert.rejects(grant(uid, tx, scans10, env), /Invalid scan credit grant/);
    }
    // Deletion-pending accounts can neither gain nor spend.
    assert.deepEqual(await grant(pending, "2000000007"), { ok: false, error: "account_unavailable" });
    assert.deepEqual(await reserve(pending), { allowed: false, reason: "account_unavailable" });
    await assert.rejects(f.balance(pending), /Account unavailable/);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage WHERE user_id=$1", [pending])).rows[0].n, 0);
  } finally { await f.db.close(); }
});

test("clients cannot read billing tables or call service RPCs; the balance RPC is the caller's own", async () => {
  const f = await billingFixture();
  const { grant } = billing(f);
  try {
    await grant(alice, "3000000001", scans50);
    for (const [uid, role] of [[null, "anon"], [alice, "authenticated"]]) {
      await f.asUser(uid, role);
      for (const table of ["clearlist_scan_products", "clearlist_scan_credits", "clearlist_scan_redemptions"]) {
        await assert.rejects(f.db.query(`SELECT * FROM ${table}`), /permission denied/, `${role} ${table}`);
        await assert.rejects(f.db.query(`DELETE FROM ${table}`), /permission denied/, `${role} ${table}`);
      }
      await assert.rejects(f.db.query("SELECT clearlist_grant_scan_credits($1, '3000000002', $2, 'Production')", [alice, scans50]), /permission denied/);
      await assert.rejects(f.db.query("SELECT clearlist_reserve_receipt_scan($1)", [alice]), /permission denied/);
      await assert.rejects(f.db.query("SELECT clearlist_scan_usage($1)", [alice]), /permission denied/);
    }
    await f.admin();
    const may = async (role, fn) => (await f.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, fn])).rows[0].ok;
    for (const [fn, allowed] of [
      ["public.clearlist_reserve_receipt_scan(uuid)", ["service_role"]],
      ["public.clearlist_finish_receipt_scan(uuid,uuid,boolean,text,text,integer,integer,integer)", ["service_role"]],
      ["public.clearlist_grant_scan_credits(uuid,text,text,text)", ["service_role"]],
      ["public.clearlist_scan_balance()", ["authenticated"]],
      ["public.clearlist_scan_usage(uuid)", []],
    ]) {
      for (const role of ["anon", "authenticated", "service_role"]) assert.equal(await may(role, fn), allowed.includes(role), `${role} ${fn}`);
    }
    // No argument names another user: each caller sees only their own balance.
    assert.equal((await f.balance(alice)).scanCredits, 50);
    assert.equal((await f.balance(bob)).scanCredits, 0);
    await f.asUser(null, "authenticated");
    await assert.rejects(f.db.query("SELECT clearlist_scan_balance()"), /NOT_AUTHENTICATED/);
    await f.admin();
  } finally { await f.db.close(); }
});

test("deleting an account removes its credits and leaves its transactions unredeemable", async () => {
  const f = await billingFixture();
  const { grant } = billing(f);
  try {
    await grant(alice, "4000000001");
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [alice]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_scan_credits")).rows[0].n, 0);
    assert.deepEqual((await f.db.query("SELECT user_id FROM clearlist_scan_redemptions")).rows, [{ user_id: null }]);
    assert.deepEqual(await grant(bob, "4000000001"), { ok: false, error: "other_account" });
  } finally { await f.db.close(); }
});

// ── parse-receipt, end to end: actual handler + store adapter + SQL ─────────

const goodReceipt = { storeName: "Shop", date: "2026-10-16", paymentMethod: null, subtotal: null, tax: null, total: 1.75,
  items: [{ name: "Milk", normalizedName: "milk", quantity: 1, unitPrice: 1.75, totalPrice: 1.75, confidence: 0.99 }] };
const reply = (overrides = {}) => ({
  id: "msg_test", type: "message", role: "assistant", model: "claude-sonnet-5-5", stop_reason: "end_turn",
  content: [{ type: "thinking", thinking: "", signature: "sig" }, { type: "text", text: JSON.stringify(goodReceipt) }],
  usage: { input_tokens: 1200, output_tokens: 300 }, ...overrides,
});

test("parse-receipt: 402 contract when nothing is left, credits after that, and every failure refunds", async () => {
  const f = await billingFixture();
  const { grant } = billing(f);
  let provider = () => Response.json(reply());
  let paidCalls = 0;
  const handler = createReceiptHandler(supabaseReceiptStore(f.client), { anthropicKey: "test-only" }, async () => { paidCalls++; return provider(); });
  const scan = (token = "alice-session") => handler(new Request("https://example.test/parse-receipt", {
    method: "POST", headers: { Authorization: `Bearer ${token}` }, body: JSON.stringify({ ocrText: "Milk 1.75" }),
  }));
  const lastUsage = async uid => (await f.db.query("SELECT success, error_code, model, input_tokens, output_tokens, scan_source FROM clearlist_api_usage WHERE user_id=$1 ORDER BY called_at DESC, id LIMIT 1", [uid])).rows[0];
  const resetsAt = nextMonthUTC();
  try {
    await f.seedScans(alice, 29);
    const last = await scan();
    assert.equal(last.status, 200);
    const body = await last.json();
    assert.equal(body.receipt.items[0].name, "Milk");
    assert.deepEqual({ ...body, receipt: undefined }, {
      receipt: undefined, scansUsedToday: 30, scansRemaining: 0, freeScansRemaining: 0, freeScansPerMonth: 30, scanCredits: 0, resetsAt,
    });
    assert.deepEqual(await lastUsage(alice), { success: true, error_code: null, model: "claude-sonnet-5-5", input_tokens: 1200, output_tokens: 300, scan_source: "free" });

    const before = paidCalls;
    const limited = await scan();
    assert.equal(limited.status, 402);
    assert.equal(limited.headers.get("Cache-Control"), "no-store");
    assert.deepEqual(await limited.json(), {
      error: "You've used your 30 free AI scans this month.", code: "scan_limit",
      freeScansRemaining: 0, scanCredits: 0, freeScansPerMonth: 30, resetsAt,
    });
    assert.equal(paidCalls, before);

    await grant(alice, "5000000001");
    // Each failure is refunded: the credit comes back every time.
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
      assert.equal(await f.credits(alice), 10, code);
      const usage = await lastUsage(alice);
      assert.deepEqual([usage.success, usage.error_code, usage.scan_source], [false, code, "credit"]);
    }
    // A fallback model that served the reply is the one logged.
    provider = () => Response.json(reply({ model: "claude-sonnet-5", content: [{ type: "fallback", from: { model: "claude-sonnet-5-5" }, to: { model: "claude-sonnet-5" } }, { type: "text", text: JSON.stringify(goodReceipt) }] }));
    const paid = await scan();
    assert.equal(paid.status, 200);
    const paidBody = await paid.json();
    assert.deepEqual([paidBody.scanCredits, paidBody.scansRemaining, paidBody.freeScansRemaining, paidBody.scansUsedToday], [9, 9, 0, 31]);
    assert.deepEqual(await f.balance(alice), { freeScansRemaining: 0, freeScansPerMonth: 30, scanCredits: 9, resetsAt });
    assert.equal((await lastUsage(alice)).model, "claude-sonnet-5");

    // A failed free scan frees its slot.
    provider = () => Response.json(reply({ stop_reason: "refusal", content: [] }));
    assert.equal((await scan("bob-session")).status, 422);
    assert.equal((await f.balance(bob)).freeScansRemaining, 30);
    const callsBefore = paidCalls;
    assert.equal((await scan("pending-session")).status, 403);
    assert.equal((await scan("nobody")).status, 401);
    for (let i = 0; i < 19; i++) await scan("bob-session");
    const attempts = await scan("bob-session");
    assert.equal(attempts.status, 429);
    assert.equal(paidCalls, callsBefore + 19);
  } finally { await f.db.close(); }
});
