import assert from "node:assert/strict";
import test from "node:test";
import { alice, bob, carol, id, pending, sharedList } from "./scan-fixture.mjs";
import { baseDb, patch, pendingPatches } from "./schema-fixture.mjs";

// The Apple services' store (20261107140000, with 20261107140100's budget and
// cache changes) against the recovered live schema and every pending migration:
// clearlist_reserve_apple_call, the per-account limits of the places and weather
// functions in Apple calls, the global daily budget per Apple product, and
// clearlist_apple_cache with its two RPCs, the service-only cache those
// functions share. PGlite runs one connection, so "simultaneous" calls below are
// queued: they prove the persisted semantics, not real multi-connection lock
// timing, which needs staging.

const dave = id(5);   // on nobody's list
/** Per account: a minute, an hour, a day. */
const LIMITS = { places: [30, 240, 1000], eta: [20, 120, 600], weather: [20, 120, 600], "weather-history": [12, 36, 60] };
const BUDGET = "20261107140100";

async function fixture() {
  const f = await sharedList();
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ('${dave}','dave@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) VALUES ('${dave}','Dave','dave@example.test');`);
  const reserve = (uid, service, cost) => f.call("clearlist_reserve_apple_call",
    cost === undefined ? { p_user: uid, p_service: service } : { p_user: uid, p_service: service, p_cost: cost });
  /** Today's (UTC) calls of [product] by every account, or null without a row. */
  const spent = async product => (await f.db.query(
    "SELECT calls FROM clearlist_apple_budget WHERE product=$1 AND day=(now() AT TIME ZONE 'UTC')::date", [product])).rows[0]?.calls ?? null;
  const setSpent = (product, calls, day = "(now() AT TIME ZONE 'UTC')::date") => f.db.query(`INSERT INTO clearlist_apple_budget(product,day,calls)
    VALUES ($1, ${day}, $2) ON CONFLICT (product, day) DO UPDATE SET calls = EXCLUDED.calls`, [product, calls]);
  /** Earlier calls: [n] [endpoint] rows [ago] (an interval) before now. */
  const seed = (uid, endpoint, n, ago) => f.db.query(`INSERT INTO clearlist_api_usage(user_id,endpoint,success,called_at)
    SELECT $1,$2,true,now() - $3::interval FROM generate_series(1,$4)`, [uid, endpoint, ago, n]);
  const usage = async (uid, endpoint) => (await f.db.query(
    "SELECT count(*)::int AS n FROM clearlist_api_usage WHERE user_id=$1 AND endpoint=$2", [uid, endpoint])).rows[0].n;
  const get = keys => f.call("clearlist_apple_cache_get", { p_keys: keys });
  const put = entries => f.call("clearlist_apple_cache_put", { p_entries: entries });
  /** Stored rows: key -> [value, seconds until expiry, rounded up]. */
  const rows = async () => Object.fromEntries((await f.db.query(
    "SELECT key, value, ceil(extract(epoch FROM expires_at - now()))::int AS s FROM clearlist_apple_cache ORDER BY key")).rows
    .map(r => [r.key, [r.value, r.s]]));
  /** A put as service_role and the rows' expiries, read in its transaction (one now()): key -> [value, the TTL the
   *  put applied]. Each expiry must be exactly now() + that TTL rounded up to a whole 10 minutes of the UTC epoch
   *  (checked here), so the TTL is recovered from the entries. Only the keys of [entries] are returned. */
  const putAndRead = entries => f.db.transaction(async tx => {
    await tx.query("SET LOCAL ROLE service_role");
    await tx.query("SELECT public.clearlist_apple_cache_put($1)", [entries]);
    const r = (await tx.query(`SELECT key, value, extract(epoch FROM expires_at)::float8 AS e, extract(epoch FROM now())::float8 AS n
      FROM public.clearlist_apple_cache ORDER BY key`)).rows;
    const clamp = t => Math.min(Math.max(typeof t === "number" ? t : 0, 60), 2592000);
    // The first entry of a repeated key wins.
    const ttlOf = Object.fromEntries(entries.slice().reverse().map(e => [e.key, clamp(e.ttl)]));
    return Object.fromEntries(r.filter(row => Object.hasOwn(ttlOf, row.key)).map(row => {
      const ttl = ttlOf[row.key];
      assert.equal(row.e % 600, 0, `${row.key}: expiry on a 10-minute boundary`);
      assert.equal(row.e, Math.ceil((row.n + ttl) / 600) * 600, `${row.key}: now + ${ttl} s, rounded up`);
      return [row.key, [row.value, ttl]];
    }));
  });
  /** A read's values only (each hit's ttl checked to be its row's remaining seconds, rounded up). */
  const values = async keys => {
    const got = await get(keys);
    const left = Object.fromEntries((await f.db.query(
      "SELECT key, ceil(extract(epoch FROM expires_at - now()))::int AS s FROM clearlist_apple_cache")).rows.map(r => [r.key, r.s]));
    for (const [k, hit] of Object.entries(got)) {
      assert.deepEqual(Object.keys(hit).sort(), ["ttl", "value"], k);
      assert.ok(Number.isInteger(hit.ttl) && hit.ttl >= 1 && Math.abs(hit.ttl - left[k]) <= 1, `${k}: ttl ${hit.ttl}, row ${left[k]}`);
    }
    return Object.fromEntries(Object.entries(got).map(([k, hit]) => [k, hit.value]));
  };
  return { ...f, reserve, spent, setSpent, seed, usage, get, values, put, rows, putAndRead };
}

const allowed = { allowed: true, reason: null, retry_after: null };
/** A refusal whose retry_after is [seconds] less the few the test itself took. */
function rateLimited(reply, seconds, message) {
  assert.equal(reply.allowed, false, message);
  assert.equal(reply.reason, "rate_limited", message);
  assert.ok(reply.retry_after <= seconds && reply.retry_after > seconds - 30, `${message}: retry_after ${reply.retry_after}, expected about ${seconds}`);
}
const fails22023 = (promise, pattern) => assert.rejects(promise, e => e.code === "22023" && pattern.test(e.message));

test("places 240 an hour and 1000 a day; eta and weather 120 and 600; weather-history 36 and 60", async () => {
  const f = await fixture();
  try {
    for (const [service, [, hour, day]] of Object.entries(LIMITS)) {
      // The last call of the hour is allowed and the next one waits until the
      // window's oldest is an hour old. A refusal calls nobody, so it isn't counted.
      await f.seed(alice, service, hour - 1, "30 minutes");
      assert.deepEqual(await f.reserve(alice, service), allowed, `${service}: call ${hour}`);
      rateLimited(await f.reserve(alice, service), 1800, `${service}: call ${hour + 1}`);
      assert.equal(await f.usage(alice, service), hour);
      await f.db.query("UPDATE clearlist_api_usage SET called_at = now() - interval '61 minutes' WHERE user_id=$1 AND endpoint=$2", [alice, service]);
      assert.deepEqual(await f.reserve(alice, service), allowed, `${service}: an hour later`);

      // The day: day - 1 earlier today, none this hour; the next waits until the
      // oldest is 24 hours old.
      await f.seed(bob, service, day - 1, "2 hours");
      assert.deepEqual(await f.reserve(bob, service), allowed, `${service}: call ${day} of the day`);
      rateLimited(await f.reserve(bob, service), 22 * 3600, `${service}: call ${day + 1} of the day`);
      assert.equal(await f.usage(bob, service), day);
      // Older than 24 hours no longer counts.
      await f.seed(carol, service, 5000, "25 hours");
      assert.deepEqual(await f.reserve(carol, service), allowed, `${service}: yesterday's calls`);

      // Both windows full: the one that frees later decides.
      await f.seed(dave, service, day - hour, "23 hours 55 minutes");
      await f.seed(dave, service, hour, "10 minutes");
      rateLimited(await f.reserve(dave, service), 3000, `${service}: hour later than day`);
      await f.db.query("DELETE FROM clearlist_api_usage WHERE user_id = ANY($1)", [[alice, bob, carol, dave]]);
      await f.seed(dave, service, day - hour, "23 hours");
      await f.seed(dave, service, hour, "55 minutes");
      rateLimited(await f.reserve(dave, service), 3600, `${service}: day later than hour`);
      await f.db.query("DELETE FROM clearlist_api_usage");
    }
  } finally { await f.db.close(); }
});

test("a minute's burst is capped per account: places 30, eta and weather 20, weather-history 12", async () => {
  const f = await fixture();
  try {
    for (const [service, [minute]] of Object.entries(LIMITS)) {
      await f.seed(alice, service, minute - 1, "20 seconds");
      assert.deepEqual(await f.reserve(alice, service), allowed, `${service}: call ${minute} of the minute`);
      rateLimited(await f.reserve(alice, service), 40, `${service}: call ${minute + 1}`);
      assert.equal(await f.usage(alice, service), minute);
      // Calls a minute old no longer count toward it.
      await f.db.query("UPDATE clearlist_api_usage SET called_at = now() - interval '61 seconds' WHERE user_id=$1 AND endpoint=$2", [alice, service]);
      assert.deepEqual(await f.reserve(alice, service), allowed, `${service}: a minute later`);
      // Per account: carol's full minute isn't bob's.
      await f.seed(carol, service, minute, "5 seconds");
      assert.deepEqual(await f.reserve(bob, service), allowed, `${service}: another account`);
      rateLimited(await f.reserve(carol, service), 55, `${service}: carol's full minute`);
      await f.db.query("DELETE FROM clearlist_api_usage");
    }
  } finally { await f.db.close(); }
});

test("a reservation costs its Apple calls; a cache hit costs the account one and Apple nothing", async () => {
  const f = await fixture();
  try {
    // 12 history windows: 12 rows for the account, 12 calls of WeatherKit's budget.
    assert.deepEqual(await f.reserve(alice, "weather-history", 12), allowed);
    assert.equal(await f.usage(alice, "weather-history"), 12);
    assert.equal(await f.spent("weatherkit"), 12);
    // Its minute is full: even one more waits a minute.
    rateLimited(await f.reserve(alice, "weather-history", 1), 60, "after 12");
    // A cache hit (cost 0) counts once against the account and spends no budget; the default cost is one call.
    assert.deepEqual(await f.reserve(alice, "weather", 0), allowed);
    assert.equal(await f.usage(alice, "weather"), 1);
    assert.equal(await f.spent("weatherkit"), 12);
    assert.deepEqual(await f.reserve(alice, "weather"), allowed);
    assert.equal(await f.usage(alice, "weather"), 2);
    assert.equal(await f.spent("weatherkit"), 13);
    assert.deepEqual(await f.reserve(alice, "places", 0), allowed);
    assert.equal(await f.spent("maps"), null, "a hit creates no budget row");
    assert.deepEqual(await f.reserve(alice, "eta", 1), allowed);
    assert.equal(await f.spent("maps"), 1);

    // A cost the window can't hold waits until enough of it has aged out. 10 rows 50 s ago, then 1 at 10 s and
    // 1 now: 12 of 12, so 2 more need the 2 oldest gone (about 10 s).
    await f.seed(bob, "weather-history", 10, "50 seconds");
    await f.seed(bob, "weather-history", 1, "10 seconds");
    assert.deepEqual(await f.reserve(bob, "weather-history", 1), allowed, "11 + 1 fits");
    rateLimited(await f.reserve(bob, "weather-history", 2), 10, "12 + 2: the 2 oldest must age out");
    // 10 at 50 s and 2 at 5 s: 11 more need 11 gone, the last of them 5 s old (about 55 s).
    await f.db.query("DELETE FROM clearlist_api_usage WHERE user_id=$1 AND called_at > now() - interval '30 seconds'", [bob]);
    await f.seed(bob, "weather-history", 2, "5 seconds");
    rateLimited(await f.reserve(bob, "weather-history", 11), 55, "12 + 11");
    // The day's limit counts calls too: 50 earlier today, so 10 more fit and 11 don't.
    await f.seed(carol, "weather-history", 50, "3 hours");
    rateLimited(await f.reserve(carol, "weather-history", 11), 21 * 3600, "50 + 11 > 60");
    assert.deepEqual(await f.reserve(carol, "weather-history", 10), allowed, "50 + 10");
    assert.equal(await f.usage(carol, "weather-history"), 60);

    // Costs outside 0-12 are refused, recording nothing.
    const before = (await f.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage")).rows[0].n;
    for (const cost of [-1, 13, 1000, null]) await fails22023(f.reserve(dave, "weather-history", cost), /Invalid Apple service reservation/);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage")).rows[0].n, before);
  } finally { await f.db.close(); }
});

test("a global daily budget per Apple product refuses Apple calls for every account, never cache hits", async () => {
  const f = await fixture();
  try {
    const midnight = (await f.db.query(
      "SELECT ceil(extract(epoch FROM (((now() AT TIME ZONE 'UTC')::date + 1)::timestamp AT TIME ZONE 'UTC') - now()))::int AS s")).rows[0].s;
    const exhausted = (reply, message) => {
      assert.equal(reply.allowed, false, message);
      assert.equal(reply.reason, "budget_exhausted", message);
      assert.ok(reply.retry_after <= midnight && reply.retry_after > midnight - 30, `${message}: until UTC midnight (${reply.retry_after})`);
    };
    // Maps (places and eta): 20,000 a UTC day, 80% of Apple's 25,000.
    await f.setSpent("maps", 19999);
    assert.deepEqual(await f.reserve(alice, "places"), allowed, "the 20,000th call");
    assert.equal(await f.spent("maps"), 20000);
    exhausted(await f.reserve(bob, "eta"), "bob's eta");
    exhausted(await f.reserve(alice, "places", 1), "alice's places");
    // A refusal records nothing; a cache hit is still allowed and spends nothing.
    assert.equal(await f.usage(bob, "eta"), 0);
    assert.deepEqual(await f.reserve(bob, "places", 0), allowed);
    assert.equal(await f.spent("maps"), 20000);
    // WeatherKit (weather and its history): 12,900 a UTC day (80% of 500,000 a month over 31 days), apart from Maps.
    assert.deepEqual(await f.reserve(carol, "weather"), allowed);
    await f.setSpent("weatherkit", 12888);
    assert.deepEqual(await f.reserve(carol, "weather-history", 12), allowed, "exactly 12,900");
    exhausted(await f.reserve(dave, "weather"), "dave's forecast");
    await f.setSpent("weatherkit", 12890);
    exhausted(await f.reserve(dave, "weather-history", 11), "11 more don't fit");
    assert.deepEqual(await f.reserve(dave, "weather-history", 10), allowed, "10 do");
    assert.equal(await f.spent("weatherkit"), 12900);
    // An inactive account or a full per-account limit is refused first, without touching the budget.
    await f.setSpent("maps", 0);
    await f.seed(alice, "places", 30, "10 seconds");
    rateLimited(await f.reserve(alice, "places"), 50, "the account's minute first");
    assert.deepEqual(await f.reserve(pending, "places"), { allowed: false, reason: "account_unavailable", retry_after: null });
    assert.equal(await f.spent("maps"), 0);
    // Yesterday's calls don't count, and rows older than 60 days are pruned by the next Apple call.
    await f.setSpent("maps", 20000, "(now() AT TIME ZONE 'UTC')::date - 1");
    await f.setSpent("maps", 5, "(now() AT TIME ZONE 'UTC')::date - 60");
    await f.setSpent("weatherkit", 7, "(now() AT TIME ZONE 'UTC')::date - 61");
    assert.deepEqual(await f.reserve(bob, "places"), allowed);
    assert.deepEqual((await f.db.query(`SELECT product, (now() AT TIME ZONE 'UTC')::date - day AS age, calls FROM clearlist_apple_budget
      ORDER BY product, day`)).rows, [
      { product: "maps", age: 60, calls: 5 }, { product: "maps", age: 1, calls: 20000 }, { product: "maps", age: 0, calls: 1 },
      { product: "weatherkit", age: 0, calls: 12900 },
    ]);
    // The table holds products, days and counts only: no user.
    assert.deepEqual((await f.db.query(`SELECT column_name FROM information_schema.columns
      WHERE table_schema='public' AND table_name='clearlist_apple_budget' ORDER BY ordinal_position`)).rows.map(r => r.column_name),
    ["product", "day", "calls"]);
    // Smoke only (PGlite queues them): calls sent together still stop at the budget.
    await f.setSpent("maps", 19998);
    const replies = await Promise.all([alice, bob, carol, dave].map(u => f.reserve(u, "eta")));
    assert.equal(replies.filter(r => r.allowed).length, 2);
    assert.equal(await f.spent("maps"), 20000);
  } finally { await f.db.close(); }
});

test("limits are per account and per service", async () => {
  const f = await fixture();
  try {
    await f.seed(alice, "places", 240, "1 minute");
    rateLimited(await f.reserve(alice, "places"), 3540, "alice's places");
    assert.deepEqual(await f.reserve(bob, "places"), allowed, "bob's places");
    // Alice's other services, and every other endpoint, are counted apart.
    assert.deepEqual(await f.reserve(alice, "eta"), allowed);
    assert.deepEqual(await f.reserve(alice, "weather"), allowed);
    await f.seed(bob, "weather", 120, "1 minute");
    rateLimited(await f.reserve(bob, "weather"), 3540, "bob's weather");
    assert.deepEqual(await f.reserve(bob, "eta"), allowed);
    await f.seed(carol, "link-preview", 300, "1 minute");
    await f.seed(carol, "parse-receipt", 100, "1 minute");
    for (const service of Object.keys(LIMITS)) assert.deepEqual(await f.reserve(carol, service), allowed, `carol's ${service}`);
    // ...and Apple calls don't use up link previews.
    await f.seed(dave, "places", 1000, "1 minute");
    await f.seed(dave, "weather", 600, "1 minute");
    assert.deepEqual(await f.call("clearlist_reserve_link_preview", { p_user: dave }), allowed);
    // A reservation records who, which service and when: nothing about the query or place.
    const recorded = (await f.db.query(`SELECT endpoint, success, model, input_tokens, output_tokens, latency_ms, error_code
      FROM clearlist_api_usage WHERE user_id=$1 AND called_at > now() - interval '5 seconds' ORDER BY endpoint`, [alice])).rows;
    assert.deepEqual(recorded.map(r => r.endpoint), ["eta", "weather"]);
    for (const { endpoint, ...rest } of recorded) {
      assert.deepEqual(rest, { success: true, model: null, input_tokens: null, output_tokens: null, latency_ms: null, error_code: null }, endpoint);
    }
  } finally { await f.db.close(); }
});

// Smoke test only: PGlite serialises connections, so this passes even without the advisory lock. Whether the lock
// stops two real connections is checked by hand on staging (BACKEND_REVIEW.md, 7 November: places and weather).
test("queued simultaneous calls still stop at the hourly limit (smoke; not a lock test)", async () => {
  const f = await fixture();
  try {
    await f.seed(alice, "weather", 118, "1 minute");
    const replies = await Promise.all([1, 2, 3, 4].map(() => f.reserve(alice, "weather")));
    assert.equal(replies.filter(r => r.allowed).length, 2);
    assert.deepEqual(replies.filter(r => !r.allowed).map(r => r.reason), ["rate_limited", "rate_limited"]);
    assert.equal(await f.usage(alice, "weather"), 120);
  } finally { await f.db.close(); }
});

test("an unknown service is refused", async () => {
  const f = await fixture();
  try {
    // Only the three Apple services: this can't spend another endpoint's rows.
    for (const service of [null, "", "PLACES", "places ", "link-preview", "parse-receipt", "maps", "weatherkit", "weather:v1", "history"]) {
      await fails22023(f.reserve(alice, service), /Invalid Apple service reservation/);
    }
    await fails22023(f.reserve(null, "places"), /Invalid Apple service reservation/);
    await fails22023(f.reserve(alice, "places", -1), /Invalid Apple service reservation/);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage")).rows[0].n, 0);
  } finally { await f.db.close(); }
});

test("an inactive account gives account_unavailable", async () => {
  const f = await fixture();
  try {
    const unavailable = { allowed: false, reason: "account_unavailable", retry_after: null };
    for (const service of Object.keys(LIMITS)) {
      assert.deepEqual(await f.reserve(pending, service), unavailable, `being deleted: ${service}`);
      assert.deepEqual(await f.reserve(id(99), service), unavailable, `unknown: ${service}`);
    }
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [dave]);
    assert.deepEqual(await f.reserve(dave, "weather"), unavailable, "deleted");
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage")).rows[0].n, 0);
  } finally { await f.db.close(); }
});

test("authenticated can't execute the reservation or the cache functions, or read the cache table", async () => {
  const f = await fixture();
  try {
    await f.put([{ key: "weather:v1:forecast:41.39,2.17:Europe/Madrid", value: { days: [] }, ttl: 10800 }]);
    await f.reserve(alice, "places");
    const calls = [
      ["SELECT clearlist_reserve_apple_call($1,'places')", [alice]],
      ["SELECT clearlist_reserve_apple_call($1,'weather')", [bob]],
      ["SELECT clearlist_reserve_apple_call($1,'weather-history',0)", [bob]],
      ["SELECT clearlist_apple_cache_get($1)", [["weather:v1:forecast:41.39,2.17:Europe/Madrid"]]],
      ["SELECT clearlist_apple_cache_put($1)", [[{ key: "weather:v1:forecast:41.39,2.17:Europe/Madrid", value: { forged: true }, ttl: 2592000 }]]],
    ];
    const table = [
      "SELECT * FROM clearlist_apple_cache",
      "INSERT INTO clearlist_apple_cache(key,value,expires_at) VALUES ('places:v1:quota','{}',now() + interval '1 day')",
      "UPDATE clearlist_apple_cache SET value='{\"forged\":true}'",
      "DELETE FROM clearlist_apple_cache",
      "TRUNCATE clearlist_apple_cache",
      "SELECT * FROM clearlist_apple_budget",
      "INSERT INTO clearlist_apple_budget(product,day,calls) VALUES ('maps',current_date,0)",
      "UPDATE clearlist_apple_budget SET calls=0",
      "DELETE FROM clearlist_apple_budget",
    ];
    for (const [uid, role] of [[null, "anon"], [alice, "authenticated"], [pending, "authenticated"]]) {
      await f.asUser(uid, role);
      for (const [sql, params] of calls) await assert.rejects(f.db.query(sql, params), /permission denied/, `${role} ${uid}: ${sql}`);
      for (const sql of table) await assert.rejects(f.db.query(sql), /permission denied/, `${role} ${uid}: ${sql}`);
    }
    await f.admin();
    const stored = await f.rows();
    assert.deepEqual(Object.keys(stored), ["weather:v1:forecast:41.39,2.17:Europe/Madrid"]);
    const [[value, left]] = Object.values(stored);
    assert.deepEqual(value, { days: [] });
    assert.ok(left >= 10800 && left <= 10800 + 600, `${left}`);
    assert.equal(await f.usage(alice, "places"), 1);

    // Only service_role holds EXECUTE (none through PUBLIC); each is SECURITY
    // DEFINER with an empty search_path. The trigger function has no client EXECUTE.
    for (const [fn, args] of [["clearlist_reserve_apple_call(uuid,text,integer)", "p_user uuid, p_service text, p_cost integer"],
      ["clearlist_apple_cache_get(text[])", "p_keys text[]"], ["clearlist_apple_cache_put(jsonb)", "p_entries jsonb"]]) {
      const may = async role => (await f.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, `public.${fn}`])).rows[0].ok;
      assert.deepEqual([await may("anon"), await may("authenticated"), await may("service_role")], [false, false, true], fn);
      const row = (await f.db.query(`SELECT p.prosecdef, p.proconfig, pg_get_function_identity_arguments(p.oid) AS args,
          EXISTS (SELECT 1 FROM aclexplode(p.proacl) a WHERE a.grantee = 0) AS public_execute
        FROM pg_proc p WHERE p.oid = $1::regprocedure`, [`public.${fn}`])).rows[0];
      assert.deepEqual(row, { prosecdef: true, proconfig: ['search_path=""'], args, public_execute: false }, fn);
    }
    const trigger = async role => (await f.db.query("SELECT has_function_privilege($1, 'public.grocery_lists_event_consistency()', 'EXECUTE') AS ok", [role])).rows[0].ok;
    assert.deepEqual([await trigger("anon"), await trigger("authenticated")], [false, false]);

    // The old two-argument reservation is gone (a two-argument call reaches the new one, cost 1).
    assert.equal((await f.db.query("SELECT to_regprocedure('public.clearlist_reserve_apple_call(uuid,text)') AS p")).rows[0].p, null);
    // The budget table: RLS on, and no privilege for any client or service_role (only the reservation writes it).
    assert.equal((await f.db.query("SELECT relrowsecurity FROM pg_class WHERE oid = 'public.clearlist_apple_budget'::regclass")).rows[0].relrowsecurity, true);
    for (const role of ["anon", "authenticated", "service_role"]) {
      for (const priv of ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER"]) {
        assert.equal((await f.db.query("SELECT has_table_privilege($1, 'public.clearlist_apple_budget', $2) AS ok", [role, priv])).rows[0].ok, false, `${role} ${priv}`);
      }
    }
    // The table: RLS on, no client privilege of any kind, service_role reads and writes.
    assert.equal((await f.db.query("SELECT relrowsecurity FROM pg_class WHERE oid = 'public.clearlist_apple_cache'::regclass")).rows[0].relrowsecurity, true);
    const privileges = ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER"];
    for (const role of ["anon", "authenticated"]) {
      for (const priv of privileges) {
        assert.equal((await f.db.query("SELECT has_table_privilege($1, 'public.clearlist_apple_cache', $2) AS ok", [role, priv])).rows[0].ok, false, `${role} ${priv}`);
      }
    }
    for (const priv of ["SELECT", "INSERT", "UPDATE", "DELETE"]) {
      assert.equal((await f.db.query("SELECT has_table_privilege('service_role', 'public.clearlist_apple_cache', $1) AS ok", [priv])).rows[0].ok, true, priv);
    }
    // It holds no user: a key, Apple's public answer and an expiry.
    assert.deepEqual((await f.db.query(`SELECT column_name, data_type FROM information_schema.columns
      WHERE table_schema='public' AND table_name='clearlist_apple_cache' ORDER BY ordinal_position`)).rows,
    [{ column_name: "key", data_type: "text" }, { column_name: "value", data_type: "jsonb" }, { column_name: "expires_at", data_type: "timestamp with time zone" }]);
  } finally { await f.db.close(); }
});

test("apple calls don't change the scan balance", async () => {
  const f = await fixture();
  try {
    const before = await f.balance(alice);
    assert.equal(before.freeScansRemaining, 4);
    for (const service of Object.keys(LIMITS)) for (let i = 0; i < 5; i++) assert.deepEqual(await f.reserve(alice, service), allowed);
    await f.seed(alice, "weather", 500, "1 hour 30 minutes");
    assert.deepEqual(await f.balance(alice), before);
    const scan = await f.call("clearlist_reserve_receipt_scan", { p_user: alice });
    assert.equal(scan.allowed, true);
  } finally { await f.db.close(); }
});

test("cache entries expire, clamp their TTL, round their expiry up to 10 minutes and keep the first of a repeated key", async () => {
  const f = await fixture();
  try {
    const forecast = "weather:v1:forecast:51.51,-0.13:Europe/London";
    const ac = "places:v1:ac:" + "a".repeat(64);
    // Nothing yet: misses are absent.
    assert.deepEqual(await f.get([forecast, ac]), {});
    assert.deepEqual(await f.putAndRead([
      { key: forecast, value: { fetchedAt: 1, days: [{ d: "2026-11-20", hi: 12.5 }] }, ttl: 10800 },
      { key: ac, value: { results: [] }, ttl: 86400 },
      // Clamped to 60 s ... 30 days, then rounded up (putAndRead checks each expiry is exactly now + TTL rounded
      // up to a whole 10 minutes); fractions are kept, a missing TTL is 60 s.
      { key: "weather:v1:quota", value: { until: 1 }, ttl: 5 },
      { key: "places:v1:quota", value: { until: 2 }, ttl: 99999999 },
      { key: "weather:v1:attribution:en-GB", value: { serviceName: "Apple Weather" }, ttl: 604800.5 },
      { key: "places:v1:geo:" + "b".repeat(64), value: { results: [] } },
      { key: "places:v1:eta:" + "c".repeat(64), value: { etas: [] }, ttl: -3600 },
      // A repeated key keeps its first entry.
      { key: ac, value: { results: ["second"] }, ttl: 60 },
    ]), {
      [ac]: [{ results: [] }, 86400],
      ["places:v1:eta:" + "c".repeat(64)]: [{ etas: [] }, 60],
      ["places:v1:geo:" + "b".repeat(64)]: [{ results: [] }, 60],
      "places:v1:quota": [{ until: 2 }, 2592000],
      [forecast]: [{ fetchedAt: 1, days: [{ d: "2026-11-20", hi: 12.5 }] }, 10800],
      "weather:v1:attribution:en-GB": [{ serviceName: "Apple Weather" }, 604800.5],
      "weather:v1:quota": [{ until: 1 }, 60],
    });
    // A read gives each value with the seconds left on its row.
    assert.deepEqual(await f.values([forecast, ac, "weather:v1:quota", "weather:v1:day:51.51,-0.13:Europe/London:2025-11-20"]), {
      [forecast]: { fetchedAt: 1, days: [{ d: "2026-11-20", hi: 12.5 }] }, [ac]: { results: [] }, "weather:v1:quota": { until: 1 },
    });
    // A later put replaces the value and the expiry (a breaker re-armed by a new 429).
    assert.deepEqual(await f.putAndRead([{ key: "weather:v1:quota", value: { until: 3 }, ttl: 3600 }]), { "weather:v1:quota": [{ until: 3 }, 3600] });
    // Every stored expiry is on a 10-minute boundary, whatever second its row was written.
    assert.deepEqual((await f.db.query("SELECT DISTINCT (extract(epoch FROM expires_at)::bigint % 600)::int AS r FROM clearlist_apple_cache")).rows, [{ r: 0 }]);
    // Expired entries are misses, though still stored until pruned.
    await f.db.query("UPDATE clearlist_apple_cache SET expires_at = now() - interval '1 second' WHERE key=$1", [forecast]);
    assert.deepEqual(await f.get([forecast]), {});
    // A row about to expire reports a second left, never 0.
    await f.db.query("UPDATE clearlist_apple_cache SET expires_at = now() + interval '200 milliseconds' WHERE key=$1", [ac]);
    assert.deepEqual(await f.get([ac]), { [ac]: { value: { results: [] }, ttl: 1 } });
    assert.ok((await f.rows())[forecast]);

    // Bounded: at most 200 keys a read and 200 entries a put, and keys of the
    // functions' shape only (lowercase service, version, printable ASCII, 180 after them).
    await fails22023(f.get(Array.from({ length: 201 }, (_, i) => `places:v1:ac:${i}`)), /Invalid cache keys/);
    await fails22023(f.get(null), /Invalid cache keys/);
    assert.deepEqual(await f.get([]), {});
    await fails22023(f.put(Array.from({ length: 201 }, (_, i) => ({ key: `places:v1:ac:${i}`, value: null, ttl: 60 }))), /Invalid cache entries/);
    for (const entries of [null, { key: "places:v1:quota" }, JSON.stringify("places:v1:quota"), [{ value: 1, ttl: 60 }], [{ key: 7, value: 1 }], ["places:v1:quota"]]) {
      await fails22023(f.put(entries), /Invalid cache entries/);
    }
    await f.put(Array.from({ length: 200 }, (_, i) => ({ key: `places:v1:ac:${i}`, value: null, ttl: 60 })));
    for (const key of ["Places:v1:quota", "places:1:quota", "places:v1:", "places:v1:a b", "places:v1:" + "x".repeat(181), "places:v1:é",
      "weather-kit:v1:quota", ":v1:quota", "places:v1:quota\n"]) {
      await assert.rejects(f.put([{ key, value: null, ttl: 60 }]), /clearlist_apple_cache_key_format/, JSON.stringify(key));
    }
    await f.put([{ key: "places:v1:" + "x".repeat(180), value: null, ttl: 60 }]);
    // Values are at most 256 KiB as stored text.
    await assert.rejects(f.put([{ key: "weather:v1:forecast:0,0:UTC", value: { s: "x".repeat(262144) }, ttl: 60 }]), /clearlist_apple_cache_value_size/);
    // A failed put stores nothing at all.
    await assert.rejects(f.put([{ key: "weather:v1:forecast:1,1:UTC", value: {}, ttl: 60 }, { key: "BAD", value: null, ttl: 60 }]));
    assert.deepEqual(await f.get(["weather:v1:forecast:1,1:UTC"]), {});
  } finally { await f.db.close(); }
});

test("a put prunes expired rows", async () => {
  const f = await fixture();
  try {
    // 250 expired rows and one live one.
    await f.db.query(`INSERT INTO clearlist_apple_cache(key,value,expires_at)
      SELECT 'places:v1:ac:' || n, NULL, now() - make_interval(secs => n) FROM generate_series(1,250) n`);
    await f.db.query("INSERT INTO clearlist_apple_cache(key,value,expires_at) VALUES ('places:v1:geo:live','{}',now() + interval '1 hour')");
    const count = async () => (await f.db.query("SELECT count(*)::int AS n FROM clearlist_apple_cache")).rows[0].n;
    // Each put deletes up to 200 expired rows, the longest expired first.
    await f.put([{ key: "weather:v1:quota", value: { until: 1 }, ttl: 3600 }]);
    assert.equal(await count(), 50 + 2);
    assert.deepEqual((await f.db.query("SELECT max(substring(key FROM 14)::int) AS m FROM clearlist_apple_cache WHERE key LIKE 'places:v1:ac:%'")).rows[0].m, 50);
    await f.put([]);
    assert.deepEqual(Object.keys(await f.rows()), ["places:v1:geo:live", "weather:v1:quota"]);
  } finally { await f.db.close(); }
});

test("a null value is a negative entry", async () => {
  const f = await fixture();
  try {
    const day = "weather:v1:day:41.39,2.17:Europe/Madrid:2024-11-20";
    // An explicit null and a missing value both store a negative entry.
    await f.put([{ key: day, value: null, ttl: 2592000 }, { key: "places:v1:geo:" + "d".repeat(64), ttl: 86400 }]);
    const got = await f.values([day, "places:v1:geo:" + "d".repeat(64), "weather:v1:day:41.39,2.17:Europe/Madrid:2023-11-20"]);
    // Present with null (Apple has nothing) is not absent (never asked).
    assert.deepEqual(got, { [day]: null, ["places:v1:geo:" + "d".repeat(64)]: null });
    assert.deepEqual(Object.keys(got).sort(), [day, "places:v1:geo:" + "d".repeat(64)].sort());
    assert.deepEqual((await f.db.query("SELECT value IS NULL AS sql_null FROM clearlist_apple_cache WHERE key=$1", [day])).rows, [{ sql_null: true }]);
    // JSON values other than null are kept as given, falsy ones included.
    await f.put([{ key: "places:v1:ac:zero", value: 0, ttl: 60 }, { key: "places:v1:ac:false", value: false, ttl: 60 },
      { key: "places:v1:ac:empty", value: [], ttl: 60 }, { key: "places:v1:ac:text", value: "", ttl: 60 }]);
    assert.deepEqual(await f.values(["places:v1:ac:zero", "places:v1:ac:false", "places:v1:ac:empty", "places:v1:ac:text"]),
      { "places:v1:ac:zero": 0, "places:v1:ac:false": false, "places:v1:ac:empty": [], "places:v1:ac:text": "" });
  } finally { await f.db.close(); }
});

test("deleting a user removes their usage rows", async () => {
  const f = await fixture();
  try {
    for (const service of Object.keys(LIMITS)) { await f.reserve(dave, service); await f.reserve(alice, service); }
    await f.put([{ key: "weather:v1:forecast:41.39,2.17:Europe/Madrid", value: { days: [] }, ttl: 10800 }]);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [dave]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage WHERE user_id=$1", [dave])).rows[0].n, 0);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage WHERE user_id=$1", [alice])).rows[0].n, Object.keys(LIMITS).length);
    // The cache holds no user, so it has nothing to remove and keeps serving everyone.
    assert.deepEqual(Object.keys(await f.get(["weather:v1:forecast:41.39,2.17:Europe/Madrid"])), ["weather:v1:forecast:41.39,2.17:Europe/Madrid"]);
  } finally { await f.db.close(); }
});

/** Columns, checks, functions (with their security and grants), triggers, policies, table grants, indexes and publications. */
async function catalog(db) {
  return new Set((await db.query(`
    SELECT 'col:' || table_name || ':' || column_name || ':' || data_type AS k FROM information_schema.columns WHERE table_schema = 'public'
    UNION ALL SELECT 'con:' || conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint
      WHERE connamespace = 'public'::regnamespace AND conrelid <> 0
    UNION ALL SELECT 'fn:' || p.oid::regprocedure::text || ':' || p.prosecdef || ':' || COALESCE(p.proconfig::text, '') || ':' || COALESCE(p.proacl::text, '')
      FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace
    UNION ALL SELECT 'trg:' || tgrelid::regclass::text || ':' || pg_get_triggerdef(oid) FROM pg_trigger WHERE NOT tgisinternal
    UNION ALL SELECT 'pol:' || tablename || ':' || policyname || ':' || permissive || ':' || roles::text || ':' || cmd || ':'
      || COALESCE(qual, '') || ':' || COALESCE(with_check, '') FROM pg_policies WHERE schemaname = 'public'
    UNION ALL SELECT 'grant:' || table_name || ':' || grantee || ':' || privilege_type FROM information_schema.role_table_grants
      WHERE table_schema = 'public'
    UNION ALL SELECT 'idx:' || tablename || ':' || indexdef FROM pg_indexes WHERE schemaname = 'public'
    UNION ALL SELECT 'rls:' || relname || ':' || relrowsecurity || ':' || relforcerowsecurity FROM pg_class
      WHERE relnamespace = 'public'::regnamespace AND relkind = 'r'
    UNION ALL SELECT 'pub:' || pubname || ':' || tablename FROM pg_publication_tables`)).rows.map(r => r.k));
}
const bodies = async db => Object.fromEntries((await db.query(
  "SELECT p.oid::regprocedure::text AS fn, md5(p.prosrc) AS h FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace")).rows.map(r => [r.fn, r.h]));

test("the budget migration adds the budget table and two date CHECKs, replaces the reservation, and changes only the cache and event bodies", async () => {
  // The schema as it stood just before this file, then this file alone.
  const { db } = await baseDb({ skip: pendingPatches.filter(p => p.version >= BUDGET).map(p => p.version) });
  try {
    const before = await catalog(db), beforeBodies = await bodies(db);
    await db.exec(patch(BUDGET));
    const after = await catalog(db), afterBodies = await bodies(db);
    const definer = '{"search_path=\\"\\""}:{postgres=X/postgres,service_role=X/postgres}';
    assert.deepEqual([...before].filter(k => !after.has(k)), [`fn:clearlist_reserve_apple_call(uuid,text):true:${definer}`]);
    const privileges = ["DELETE", "INSERT", "REFERENCES", "SELECT", "TRIGGER", "TRUNCATE", "UPDATE"];
    assert.deepEqual([...after].filter(k => !before.has(k)).sort(), [
      "col:clearlist_apple_budget:calls:integer",
      "col:clearlist_apple_budget:day:date",
      "col:clearlist_apple_budget:product:text",
      "con:clearlist_apple_budget:clearlist_apple_budget_calls:CHECK ((calls >= 0))",
      "con:clearlist_apple_budget:clearlist_apple_budget_pkey:PRIMARY KEY (product, day)",
      "con:clearlist_apple_budget:clearlist_apple_budget_product:CHECK ((product = ANY (ARRAY['maps'::text, 'weatherkit'::text])))",
      "con:grocery_lists:grocery_lists_event_at_finite:CHECK (isfinite(event_at)) NOT VALID",
      "con:grocery_lists:grocery_lists_event_end_at_finite:CHECK (isfinite(event_end_at))",
      `fn:clearlist_reserve_apple_call(uuid,text,integer):true:${definer}`,
      // The owner's privileges only: no anon, authenticated or service_role grant.
      ...privileges.map(p => `grant:clearlist_apple_budget:postgres:${p}`),
      "idx:clearlist_apple_budget:CREATE UNIQUE INDEX clearlist_apple_budget_pkey ON public.clearlist_apple_budget USING btree (product, day)",
      "pol:clearlist_apple_budget:clearlist: active account:RESTRICTIVE:{authenticated}:ALL:( SELECT clearlist_account_active() AS clearlist_account_active):( SELECT clearlist_account_active() AS clearlist_account_active)",
      "rls:clearlist_apple_budget:true:false",
    ]);
    // Replaced in place (same signature, security, search_path and grants): the cache read and write and the
    // event trigger's function. No other body changed.
    assert.deepEqual(Object.keys(afterBodies).filter(fn => beforeBodies[fn] !== undefined && beforeBodies[fn] !== afterBodies[fn]).sort(),
      ["clearlist_apple_cache_get(text[])", "clearlist_apple_cache_put(jsonb)", "grocery_lists_event_consistency()"]);
  } finally { await db.close(); }
});
