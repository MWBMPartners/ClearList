import "./ref-abort-timeout.mjs";
import assert from "node:assert/strict";
import test from "node:test";
import { createFxHandler, slot } from "../functions/fx/handler.ts";
import { parseLatest } from "../functions/fx/frankfurter.ts";
import { allowed, hang, makeStore, post, reply } from "./apple-fixtures.mjs";

// The real handler with a recording store and a stubbed fetch: no network, no Frankfurter.
const URL_LATEST = "https://api.frankfurter.dev/v1/latest";
const NOON = Date.UTC(2026, 10, 12, 17, 0, 0); // Thursday 12 November 2026, 17:00 UTC (slot of the 12th)
const RAW = { AUD: 1.6246, BRL: 6.2241, CAD: 1.6, CHF: 0.93, GBP: 0.8364, JPY: 176.5, MXN: 21.1, NZD: 1.9, USD: 1.16, ZAR: 18.5219 };
const upstream = (date = "2026-11-12", rates = RAW) => ({ amount: 1.0, base: "EUR", date, rates });

function harness({ options = {} } = {}) {
  const { state, store } = makeStore();
  const h = { state, calls: [], clock: NOON, upstream: () => reply(200, upstream()), reservations: [] };
  state.now = () => h.clock;
  h.fetch = async (url, init) => {
    h.calls.push({ url: String(url), init });
    return h.upstream(init);
  };
  const fxStore = {
    user: store.user, cacheGet: store.cacheGet, cachePut: store.cachePut,
    async reserve(id) {
      h.reservations.push(id);
      const q = typeof state.reserve === "function" ? state.reserve(id) : state.reserve;
      if (q instanceof Error) throw q;
      return q;
    },
  };
  const base = { upstreamTimeoutMs: 5000, now: () => h.clock };
  h.handler = createFxHandler(fxStore, h.fetch, { ...base, ...options });
  /** Another isolate (no L1) on the same table. */
  h.fresh = () => createFxHandler(fxStore, h.fetch, base);
  h.send = (body = {}, opts) => h.handler(post(body, opts));
  return h;
}

const at = (y, m, d, hh = 0, mm = 0) => Date.UTC(y, m - 1, d, hh, mm);

test("the first request fetches and caches; the slot's later requests don't fetch", async () => {
  const h = harness();
  const res = await h.send();
  assert.equal(res.status, 200);
  assert.equal(h.calls.length, 1);
  const body = await res.json();
  assert.deepEqual(Object.keys(body), ["source", "base", "date", "rates", "fetchedAt", "stale", "expiresIn"]);
  assert.equal(body.source, "ECB");
  assert.equal(body.base, "EUR");
  assert.equal(body.date, "2026-11-12");
  assert.equal(body.fetchedAt, "2026-11-12T17:00:00Z");
  assert.equal(body.stale, false);
  assert.equal(res.headers.get("Cache-Control"), "no-store");
  h.clock += 3 * 3600_000;
  for (const handler of [h.handler, h.fresh()]) {
    const again = await handler(post({}));
    assert.equal(again.status, 200);
    assert.deepEqual((await again.json()).rates, body.rates);
  }
  assert.equal(h.calls.length, 1);
  assert.equal(h.state.reservations.length, 0);
  assert.deepEqual(h.reservations, ["user-1", "user-1", "user-1"]);
});

test("a new slot at 16:00 UTC fetches again; before it the old slot still serves", async () => {
  const h = harness();
  h.clock = at(2026, 11, 12, 16, 5);
  await h.send();
  h.clock = at(2026, 11, 13, 15, 59, 59);
  assert.equal((await (await h.send()).json()).stale, false);
  assert.equal(h.calls.length, 1);
  h.upstream = () => reply(200, upstream("2026-11-13"));
  h.clock = at(2026, 11, 13, 16, 0);
  const body = await (await h.fresh().call(null, post({}))).json();
  assert.equal(h.calls.length, 2);
  assert.equal(body.date, "2026-11-13");
  assert.equal(slot(at(2026, 11, 13, 15, 59)), slot(at(2026, 11, 12, 16, 0)));
  assert.equal(slot(at(2026, 11, 13, 16, 0)), slot(at(2026, 11, 12, 16, 0)) + 1);
});

test("weekends and holidays: the ECB's date stays the previous working day", async () => {
  const h = harness();
  h.upstream = () => reply(200, upstream("2026-11-13")); // Friday
  h.clock = at(2026, 11, 13, 17, 0);
  await h.send();
  // Saturday's and Sunday's slots fetch once each; Frankfurter still answers Friday's date.
  for (const [d, calls] of [[14, 2], [15, 3]]) {
    h.clock = at(2026, 11, d, 17, 0);
    const body = await (await h.send()).json();
    assert.equal(body.date, "2026-11-13");
    assert.equal(body.stale, false);
    assert.equal(body.fetchedAt, `2026-11-${d}T17:00:00Z`);
    assert.equal(h.calls.length, calls);
  }
});

test("a fetch before 16:00 UTC belongs to the previous slot and is refreshed at 16:00", async () => {
  const h = harness();
  h.clock = at(2026, 11, 12, 9, 0);
  await h.send();
  h.clock = at(2026, 11, 12, 15, 59);
  await h.send();
  assert.equal(h.calls.length, 1);
  h.clock = at(2026, 11, 12, 16, 0);
  await h.send();
  assert.equal(h.calls.length, 2);
});

test("upstream failure serves the last rates as stale and pauses for 15 minutes", async () => {
  const h = harness();
  await h.send();
  h.clock = at(2026, 11, 13, 16, 30);
  h.upstream = () => reply(503, "down");
  const res = await h.send();
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.stale, true);
  assert.equal(body.date, "2026-11-12");
  assert.equal(body.expiresIn, 900);
  assert.equal(h.calls.length, 2);
  // Paused: no further fetches from any isolate, expiresIn counts down (clamped to 60-900).
  h.clock += 600_000;
  assert.equal((await (await h.fresh().call(null, post({}))).json()).expiresIn, 300);
  h.clock += 290_000;
  assert.equal((await (await h.send()).json()).expiresIn, 60);
  assert.equal(h.calls.length, 2);
  // After the pause, a recovered upstream is fetched again and the reply is fresh.
  h.clock += 20_000;
  h.upstream = () => reply(200, upstream("2026-11-13"));
  const back = await (await h.send()).json();
  assert.equal(back.stale, false);
  assert.equal(back.date, "2026-11-13");
  assert.equal(h.calls.length, 3);
});

test("a reply with fewer than ten valid rates is a failure: the last good rates are kept and served as stale (review S3)", async () => {
  const h = harness();
  await h.send();
  const good = h.state.cache.get("fx:v1:latest").rates;
  // The next slot's reply has ten entries, none of them usable (the probe's reply): no {"EUR":"1"} served as fresh.
  h.clock = at(2026, 11, 13, 17, 0);
  const junk = Object.fromEntries("AAA BBB CCC DDD EEE FFF GGG HHH III JJJ".split(" ").map(c => [c, "x"]));
  h.upstream = () => reply(200, upstream("2026-11-13", junk));
  const res = await h.send();
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.deepEqual([body.stale, body.date, body.rates, body.expiresIn], [true, "2026-11-12", good, 900]);
  assert.deepEqual(h.state.cache.get("fx:v1:latest").rates, good);
  assert.ok(h.state.cache.has("fx:v1:pause"));
  // Paused: no second call within the pause, however many ask.
  await h.send();
  assert.equal(h.calls.length, 2);
  // With nothing cached, the same reply is a 503.
  const empty = harness();
  empty.upstream = () => reply(200, upstream("2026-11-12", Object.fromEntries(Object.entries(RAW).map(([c, v]) => [c, String(v)]))));
  const down = await empty.send();
  assert.deepEqual([down.status, (await down.json()).code], [503, "fx_unavailable"]);
  assert.equal(empty.state.cache.has("fx:v1:latest"), false);
});

test("the last rates are kept 30 days, then they are gone", async () => {
  const h = harness();
  await h.send();
  const row = h.state.puts.find(p => p.key === "fx:v1:latest");
  assert.equal(row.ttl, 30 * 86400);
  h.upstream = () => reply(500, "x");
  h.clock = NOON + 29 * 86400_000;
  assert.equal((await (await h.send()).json()).stale, true);
  // Past 30 days (the table row would be gone; the handler also refuses a row that lingers).
  h.clock = NOON + 30 * 86400_000 + 1000;
  h.state.expiry.clear();
  h.state.cache.delete("fx:v1:pause");
  const res = await h.fresh().call(null, post({}));
  assert.equal(res.status, 503);
  assert.equal((await res.json()).code, "fx_unavailable");
});

test("upstream 429 pauses for its Retry-After within 60 to 900 seconds", async () => {
  for (const [header, expected] of [["30", 60], ["300", 300], ["86400", 900], [undefined, 900], ["soon", 900]]) {
    const h = harness();
    h.upstream = () => reply(429, "slow", header === undefined ? {} : { "Retry-After": header });
    const res = await h.send();
    assert.equal(res.status, 503, String(header));
    assert.equal((await res.json()).retryAfter, expected, String(header));
    assert.equal(res.headers.get("Retry-After"), String(expected));
    assert.equal(h.state.puts.find(p => p.key === "fx:v1:pause").ttl, expected);
  }
});

test("no rates and no upstream answers 503 with retryAfter, paused afterwards", async () => {
  const h = harness();
  h.upstream = () => reply(502, "bad gateway");
  let res = await h.send();
  assert.equal(res.status, 503);
  let body = await res.json();
  assert.equal(body.code, "fx_unavailable");
  assert.equal(body.retryAfter, 900);
  assert.equal(res.headers.get("Retry-After"), "900");
  h.clock += 120_000;
  res = await h.send();
  assert.equal(res.status, 503);
  assert.equal((await res.json()).retryAfter, 780);
  assert.equal(h.calls.length, 1);
});

test("timeouts, network errors, bad JSON and huge bodies are failures", async () => {
  const hangs = harness({ options: { upstreamTimeoutMs: 20 } });
  hangs.upstream = (init) => hang(null, init);
  assert.equal((await hangs.send()).status, 503);
  const cases = {
    network: () => { throw new TypeError("fetch failed"); },
    redirect: () => { throw new TypeError("redirect"); },
    html: () => reply(200, "<html>captive portal</html>"),
    empty: () => reply(200, ""),
    huge: () => reply(200, JSON.stringify({ ...upstream(), pad: "x".repeat(70 * 1024) })),
    hugeStream: () => new Response(new ReadableStream({
      pull(c) { c.enqueue(new Uint8Array(16 * 1024)); }, // never ends
    }), { status: 200 }),
  };
  for (const [name, fn] of Object.entries(cases)) {
    const h = harness();
    h.upstream = fn;
    const res = await h.send();
    assert.equal(res.status, 503, name);
    assert.equal(h.state.cache.has("fx:v1:latest"), false, name);
    assert.equal(h.state.cache.has("fx:v1:pause"), true, name);
  }
});

test("replies that aren't ECB-shaped are refused", () => {
  const now = NOON;
  assert.ok(parseLatest(upstream(), now));
  const bad = [
    null, [], "x", { ...upstream(), base: "USD" }, { ...upstream(), base: undefined },
    upstream("2026-02-30"), upstream("1998-12-31"), upstream("2026-11-14"), upstream("12 Nov"), upstream(20261112),
    upstream("2026-11-12", {}), upstream("2026-11-12", { USD: 1.1 }), upstream("2026-11-12", [1, 2]),
    { ...upstream(), rates: "x" },
    upstream("2026-11-12", Object.fromEntries(Object.entries(RAW).slice(0, 9))), // fewer than ten entries
  ];
  for (const b of bad) assert.equal(parseLatest(b, now), null, JSON.stringify(b));
  // Entries that fail are dropped, and at least ten valid rates must be left (EUR not counted; review S3): ten entries
  // that are all malformed, or rates sent as strings (the probe's reply), are a failure, not {"EUR":"1"}.
  const more = { ...RAW, NOK: 11.6, PLN: 4.3, SEK: 11.2 };
  const dropped = parseLatest(upstream("2026-11-12", { ...more, USD: -1, GBP: "0.8", JPY: 1e9 }), now);
  assert.deepEqual(Object.keys(dropped.rates).sort(), ["AUD", "BRL", "CAD", "CHF", "EUR", "MXN", "NOK", "NZD", "PLN", "SEK", "ZAR"]);
  assert.equal(parseLatest(upstream("2026-11-12", { ...more, USD: -1, GBP: "0.8", JPY: 1e9, NOK: "x" }), now), null);
  assert.equal(parseLatest(upstream("2026-11-12", Object.fromEntries(Object.keys(RAW).map(c => [c, "x"]))), now), null);
  assert.equal(parseLatest(upstream("2026-11-12", Object.fromEntries(Object.entries(RAW).map(([c, v]) => [c, String(v)]))), now), null);
  assert.equal(parseLatest(upstream("2026-11-12", { ...Object.fromEntries(Object.entries(RAW).slice(0, 9)), EUR: 1, eur: 2, XYZ: 5e-7 }), now), null);
  // Tomorrow's date is allowed (clock skew), the first ECB day too.
  assert.ok(parseLatest(upstream("2026-11-13"), now));
  assert.ok(parseLatest(upstream("1999-01-04"), now));
});

test("rates become decimal strings of at most six places and EUR is 1", () => {
  const rates = { ...RAW, USD: 1.16, AUD: 1.62460001, JPY: 176.5, ZAR: 18.5219, BGN: 1.95583, NOK: 11.0, DKK: 7.4601234567, XYZ: 5e-7, "eur": 3, EUR: 7, TOOLONG: 2, HUGE: 1e9,
    IDR: 999999999.9999999, VND: 999999999.999999, TRY: 0.0000014 };
  const parsed = parseLatest(upstream("2026-11-12", rates), NOON);
  assert.equal(parsed.rates.EUR, "1");
  assert.equal(parsed.rates.USD, "1.16");
  assert.equal(parsed.rates.AUD, "1.6246");
  assert.equal(parsed.rates.JPY, "176.5");
  assert.equal(parsed.rates.NOK, "11");
  assert.equal(parsed.rates.DKK, "7.460123");
  assert.equal(parsed.rates.BGN, "1.95583");
  for (const dropped of ["XYZ", "eur", "TOOLONG", "HUGE"]) assert.ok(!(dropped in parsed.rates), dropped);
  // Just under 10^9 never rounds up to a tenth digit the apps would drop (review N8): it's written as the largest rate.
  assert.equal(parsed.rates.IDR, "999999999.999999");
  assert.equal(parsed.rates.VND, "999999999.999999");
  assert.equal(parsed.rates.TRY, "0.000001");
  // Every rate fits the apps' pattern (design §2.5).
  for (const v of Object.values(parsed.rates)) assert.match(v, /^[0-9]{1,9}(\.[0-9]{1,6})?$/);
});

test("expiresIn counts to the next slot, clamped to 300 to 86400", async () => {
  const cases = [
    [at(2026, 11, 12, 17, 0), 23 * 3600], [at(2026, 11, 12, 16, 0), 86400], [at(2026, 11, 12, 9, 0), 7 * 3600],
    [at(2026, 11, 12, 15, 59, 0), 300], [at(2026, 11, 12, 15, 58, 0), 300],
  ];
  for (const [t, expected] of cases) {
    const h = harness();
    h.clock = t;
    const body = await (await h.send()).json();
    assert.equal(body.expiresIn, expected, new Date(t).toISOString());
  }
  const h = harness();
  h.clock = at(2026, 11, 12, 17, 0);
  await h.send();
  h.clock = at(2026, 11, 13, 12, 0);
  assert.equal((await (await h.send()).json()).expiresIn, 4 * 3600);
});

test("the account limit answers 429 and an inactive account 403", async () => {
  const h = harness();
  h.state.reserve = { allowed: false, reason: "rate_limited", retry_after: 42 };
  let res = await h.send();
  assert.equal(res.status, 429);
  assert.equal((await res.json()).retryAfter, 42);
  assert.equal(res.headers.get("Retry-After"), "42");
  h.state.reserve = { allowed: false, reason: "account_unavailable", retry_after: null };
  res = await h.send();
  assert.equal(res.status, 403);
  assert.equal((await res.json()).code, "account_unavailable");
  h.state.reserve = new Error("db down");
  assert.equal((await h.send()).status, 500);
  h.state.reserve = "garbage";
  assert.equal((await h.send()).status, 500);
  assert.equal(h.calls.length, 0);
  assert.equal(h.state.gets.length, 0);
  // A cache hit counts against the limit too.
  h.state.reserve = allowed;
  await h.send();
  const before = h.reservations.length;
  await h.send();
  assert.equal(h.reservations.length, before + 1);
});

test("401 without a JWT, 405 for GET, 400 and 413 bodies, and none of them cost a reservation", async () => {
  const h = harness();
  assert.equal((await h.send({}, { jwt: null })).status, 401);
  assert.equal((await h.send({}, { jwt: "nobody" })).status, 401);
  assert.equal((await h.handler(new Request("https://edge.test/fn", { method: "GET", headers: { Authorization: "Bearer test" } }))).status, 405);
  assert.equal((await h.send(null, { raw: "{" })).status, 400);
  assert.equal((await h.send([])).status, 400);
  const big = await h.send(null, { raw: JSON.stringify({ pad: "x".repeat(300) }) });
  assert.equal(big.status, 413);
  assert.equal((await big.json()).code, "body_too_large");
  assert.equal(h.reservations.length, 0);
  assert.equal(h.calls.length, 0);
  // Keys in the body are ignored.
  assert.equal((await h.send({ base: "USD", whatever: 1 })).status, 200);
});

test("cache rows carry no user id", async () => {
  const h = harness();
  await h.send();
  h.upstream = () => reply(500, "x");
  h.clock = at(2026, 11, 13, 17, 0);
  await h.send();
  assert.deepEqual(h.state.puts.map(p => p.key).sort(), ["fx:v1:latest", "fx:v1:pause"]);
  const dump = JSON.stringify(h.state.puts) + JSON.stringify(h.state.gets);
  assert.ok(!dump.includes("user-1"));
  assert.deepEqual(Object.keys(h.state.puts.find(p => p.key === "fx:v1:latest").value).sort(), ["date", "fetchedAt", "rates"]);
  assert.deepEqual(Object.keys(h.state.puts.find(p => p.key === "fx:v1:pause").value), ["until"]);
});

test("the upstream URL is exactly https://api.frankfurter.dev/v1/latest and redirects are refused", async () => {
  const h = harness();
  await h.send();
  assert.equal(h.calls.length, 1);
  assert.equal(h.calls[0].url, URL_LATEST);
  assert.equal(h.calls[0].init.redirect, "error");
  assert.equal(h.calls[0].init.headers.Accept, "application/json");
  assert.equal(h.calls[0].init.method, undefined);
  assert.ok(!("Authorization" in h.calls[0].init.headers));
  assert.ok(h.calls[0].init.signal instanceof AbortSignal);
});

test("cache read and write failures never fail a request that can be answered", async () => {
  const h = harness();
  h.state.getThrows = true;
  h.state.putThrows = true;
  const res = await h.send();
  assert.equal(res.status, 200);
  assert.equal((await res.json()).stale, false);
});
