import assert from "node:assert/strict";
import test from "node:test";
import { balancesFixture, id, owner, pending, viewer } from "./balances-fixture.mjs";

// The fx function's per-account limit (clearlist_reserve_fx_call,
// 20261107170000, design §3.2, §4.2) and its shared, user-free cache keys.
// Each test is one rolled-back transaction, so now() is the same for the rows
// it writes and for the reservation that reads them.

const f = await balancesFixture();
test.after(() => f.db.close());

const reserve = async (uid = owner) => (await f.service("SELECT clearlist_reserve_fx_call($1) AS r", [uid]))[0].r;
const allowed = { allowed: true, reason: null, retry_after: null };
const limited = retry => ({ allowed: false, reason: "rate_limited", retry_after: retry });
/** [count] fx rows for [uid], [ago] before now. */
const past = (count, ago, uid = owner, endpoint = "fx") => f.admin(`INSERT INTO clearlist_api_usage(user_id, endpoint, success, called_at)
  SELECT $1, $2, true, now() - $3::interval FROM generate_series(1, $4)`, [uid, endpoint, ago, count]);
const rows = async (uid = owner) => (await f.admin("SELECT count(*)::int AS n FROM clearlist_api_usage WHERE user_id=$1 AND endpoint='fx'", [uid]))[0].n;

test("ten a minute, sixty an hour, three hundred a day, with retry_after", async () => {
  // A minute: ten, then the eleventh waits for the oldest to age out (all ten share this transaction's now()).
  await f.tx(async () => {
    for (let i = 0; i < 10; i++) assert.deepEqual(await reserve(), allowed, String(i));
    assert.equal(await rows(), 10);
    assert.deepEqual(await reserve(), limited(60));
    // A refusal records nothing; others' rows and other endpoints don't count.
    assert.equal(await rows(), 10);
    assert.deepEqual(await reserve(viewer), allowed);
  });
  await f.tx(async () => {
    await past(9, "30 seconds");
    await past(50, "5 seconds", owner, "weather");
    await past(50, "5 seconds", owner, "link-preview");
    assert.deepEqual(await reserve(), allowed);
    assert.deepEqual(await reserve(), limited(30));
  });
  // Spread out, the oldest row in the full window decides: ten calls 55, 50, … 10 seconds ago free a place in 5 seconds.
  await f.tx(async () => {
    for (let i = 0; i < 10; i++) await past(1, `${55 - 5 * i} seconds`);
    assert.deepEqual(await reserve(), limited(5));
  });
  await f.tx(async () => {
    for (let i = 0; i < 60; i++) await past(1, `${59 - i} minutes 50 seconds`);
    assert.deepEqual(await reserve(), limited(10));
  });
  // An hour: sixty, outside the last minute; the next frees when the oldest of them is an hour old.
  await f.tx(async () => {
    await past(30, "50 minutes");
    await past(30, "20 minutes");
    assert.deepEqual(await reserve(), limited(600));
    await f.admin("DELETE FROM clearlist_api_usage WHERE ctid IN (SELECT ctid FROM clearlist_api_usage WHERE user_id=$1 AND endpoint='fx' LIMIT 1)", [owner]);
    assert.deepEqual(await reserve(), allowed);
    assert.deepEqual(await reserve(), limited(600));
  });
  // A day: three hundred, spread outside the last hour; rows older than 24 hours don't count.
  await f.tx(async () => {
    await past(100, "20 hours");
    await past(200, "2 hours");
    await past(500, "25 hours");
    assert.deepEqual(await reserve(), limited(4 * 3600));
    await f.admin("DELETE FROM clearlist_api_usage WHERE user_id=$1 AND endpoint='fx' AND called_at < now() - interval '19 hours'", [owner]);
    assert.deepEqual(await reserve(), allowed);
  });
  // Two full windows: the one that frees last decides.
  await f.tx(async () => {
    await past(50, "59 minutes 50 seconds");
    await past(10, "10 seconds");
    assert.deepEqual(await reserve(), limited(50));
  });
  // The fx rows aren't scans: the receipt-scan allowance doesn't count them.
  await f.tx(async () => {
    const before = (await f.as(owner, "SELECT clearlist_scan_balance() AS b"))[0].b;
    for (let i = 0; i < 5; i++) await reserve();
    assert.deepEqual((await f.as(owner, "SELECT clearlist_scan_balance() AS b"))[0].b, before);
  });
});

test("inactive accounts are refused", () => f.tx(async () => {
  // An account being deleted, or one that's gone: refused without a row or a lock.
  for (const uid of [pending, id(5999)]) {
    assert.deepEqual(await reserve(uid), { allowed: false, reason: "account_unavailable", retry_after: null }, uid);
    assert.equal(await rows(uid), 0, uid);
  }
  await assert.rejects(reserve(null), f.refusal("22023", "Invalid fx reservation"));
  // Each allowed call is one 'fx' row of the account, marked successful.
  assert.deepEqual(await reserve(viewer), allowed);
  assert.deepEqual(await f.admin("SELECT endpoint, success, error_code, model FROM clearlist_api_usage WHERE user_id=$1", [viewer]),
    [{ endpoint: "fx", success: true, error_code: null, model: null }]);
}));

test("only the service role may reserve", () => f.tx(async () => {
  for (const uid of [owner, null]) {
    await assert.rejects(f.as(uid, "SELECT clearlist_reserve_fx_call($1)", [owner]), f.refusal("42501", /permission denied for function/), String(uid));
  }
  const may = async role => (await f.admin("SELECT has_function_privilege($1, 'public.clearlist_reserve_fx_call(uuid)', 'EXECUTE') AS ok", [role]))[0].ok;
  assert.deepEqual({ anon: await may("anon"), authenticated: await may("authenticated"), service_role: await may("service_role") },
    { anon: false, authenticated: false, service_role: true });
  // The account's own rows stay readable by it (api_usage: owner read), so a user sees their fx calls, nobody else's.
  await reserve();
  assert.equal((await f.as(owner, "SELECT endpoint FROM clearlist_api_usage WHERE endpoint='fx'")).length, 1);
  assert.equal((await f.as(viewer, "SELECT endpoint FROM clearlist_api_usage WHERE endpoint='fx'")).length, 0);
}));

test("the shared cache keeps the fx keys for up to 30 days, with no user in them", () => f.tx(async () => {
  // fx caches the latest rates for 30 days (the cache's longest TTL) and its breaker; both keys pass the key CHECK.
  const latest = { date: "2026-11-12", rates: { EUR: "1", GBP: "0.83595" }, fetchedAt: 1763049780000 };
  await f.service("SELECT clearlist_apple_cache_put($1)", [JSON.stringify([{ key: "fx:v1:latest", value: latest, ttl: 30 * 86400 },
    { key: "fx:v1:pause", value: { until: 1763050680000 }, ttl: 900 }])]);
  const hits = (await f.service("SELECT clearlist_apple_cache_get($1) AS r", [["fx:v1:latest", "fx:v1:pause"]]))[0].r;
  assert.deepEqual(hits["fx:v1:latest"].value, latest);
  assert.ok(hits["fx:v1:latest"].ttl >= 30 * 86400 - 1 && hits["fx:v1:latest"].ttl <= 30 * 86400 + 600, String(hits["fx:v1:latest"].ttl));
  assert.ok(hits["fx:v1:pause"].ttl >= 899 && hits["fx:v1:pause"].ttl <= 900 + 600, String(hits["fx:v1:pause"].ttl));
  // A longer TTL is held to 30 days.
  await f.service("SELECT clearlist_apple_cache_put($1)", [JSON.stringify([{ key: "fx:v1:latest", value: latest, ttl: 90 * 86400 }])]);
  assert.ok((await f.service("SELECT clearlist_apple_cache_get($1) AS r", [["fx:v1:latest"]]))[0].r["fx:v1:latest"].ttl <= 30 * 86400 + 600);
  // Rows hold the key, the value and an expiry: no user column.
  assert.deepEqual((await f.admin("SELECT attname FROM pg_attribute WHERE attrelid='public.clearlist_apple_cache'::regclass AND attnum > 0 AND NOT attisdropped ORDER BY attnum"))
    .map(r => r.attname), ["key", "value", "expires_at"]);
  // Clients never reach it.
  await assert.rejects(f.as(owner, "SELECT clearlist_apple_cache_get($1)", [["fx:v1:latest"]]), f.refusal("42501", /permission denied for function/));
  assert.deepEqual(await f.as(owner, "SELECT key FROM clearlist_apple_cache").catch(e => e.code), "42501");
}));
