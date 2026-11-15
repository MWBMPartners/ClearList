import assert from "node:assert/strict";
import test from "node:test";
import { createFxHandler } from "../functions/fx/handler.ts";
import { makeStore, post, reply } from "./apple-fixtures.mjs";

// BE-T08: the "fx:v1:latest" row is shared by every account, so a malformed one must be a cache miss, not a reply.
const NOON = Date.UTC(2026, 10, 12, 17, 0, 0);
const RAW = { AUD: 1.6246, BRL: 6.2241, CAD: 1.6, CHF: 0.93, GBP: 0.8364, JPY: 176.5, MXN: 21.1, NZD: 1.9, USD: 1.16, ZAR: 18.5219 };
const row = (fields = {}) => ({ source: "ECB", base: "EUR", date: "2026-11-12", rates: { EUR: "1", USD: "1.16" }, fetchedAt: NOON - 3600_000, ...fields });

function harness(cached, upstream = () => reply(200, { amount: 1.0, base: "EUR", date: "2026-11-12", rates: RAW })) {
  const { state, store } = makeStore();
  state.now = () => NOON;
  if (cached !== undefined) state.cache.set("fx:v1:latest", cached);
  const calls = [];
  const fetcher = async url => { calls.push(String(url)); return upstream(); };
  const handler = createFxHandler({ user: store.user, cacheGet: store.cacheGet, cachePut: store.cachePut, reserve: async () => state.reserve },
    fetcher, { upstreamTimeoutMs: 5000, now: () => NOON });
  return { state, calls, send: () => handler(post({})) };
}

const malformed = {
  "rates is an array": row({ rates: [1, 2] }),
  "rates is null": row({ rates: null }),
  "rates is a string": row({ rates: "EUR 1" }),
  "rates is missing": (({ rates, ...rest }) => rest)(row()),
  "fetchedAt is NaN": row({ fetchedAt: NaN }),
  "fetchedAt is Infinity": row({ fetchedAt: Infinity }),
  "fetchedAt is null (a NaN stored as JSON)": row({ fetchedAt: null }),
  "fetchedAt is a string": row({ fetchedAt: String(NOON) }),
  "fetchedAt is missing": (({ fetchedAt, ...rest }) => rest)(row()),
  "date is missing": (({ date, ...rest }) => rest)(row()),
  "date is a number": row({ date: 20261112 }),
  "the row is a string": "latest",
  "the row is an array": [row()],
  "the row is a number": 7,
};

for (const [name, cached] of Object.entries(malformed)) {
  test(`fx: a cached latest row where ${name} is a miss and is refetched`, async () => {
    const h = harness(cached);
    const res = await h.send();
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.stale, false);
    assert.equal(h.calls.length, 1);
    assert.equal(body.fetchedAt, "2026-11-12T17:00:00Z");
    assert.equal(body.rates.USD, "1.16");
    assert.deepEqual(h.state.puts.map(p => p.key), ["fx:v1:latest"]);
    assert.equal(h.state.cache.get("fx:v1:latest").fetchedAt, NOON);
  });
}

test("fx: a malformed cached row is never served as stale rates when the refetch fails", async () => {
  for (const cached of [malformed["rates is an array"], malformed["fetchedAt is NaN"], malformed["date is missing"]]) {
    const h = harness(cached, () => reply(503, "down"));
    const res = await h.send();
    assert.equal(res.status, 503);
    assert.equal((await res.json()).code, "fx_unavailable");
    assert.equal(h.calls.length, 1);
  }
});

test("fx: a well-formed row from the current slot is served without a fetch, and from an old slot is refetched", async () => {
  const fresh = harness(row());
  const body = await (await fresh.send()).json();
  assert.equal(fresh.calls.length, 0);
  assert.equal(body.fetchedAt, "2026-11-12T16:00:00Z");
  assert.deepEqual(body.rates, { EUR: "1", USD: "1.16" });
  const old = harness(row({ fetchedAt: NOON - 24 * 3600_000 }));
  assert.equal((await (await old.send()).json()).stale, false);
  assert.equal(old.calls.length, 1);
});

test("fx: a row past the 30-day retention is a miss even when the table still holds it", async () => {
  const h = harness(row({ fetchedAt: NOON - 30 * 86400_000 }), () => reply(500, "x"));
  assert.equal((await h.send()).status, 503);
  const kept = harness(row({ fetchedAt: NOON - 30 * 86400_000 + 1000 }), () => reply(500, "x"));
  const body = await (await kept.send()).json();
  assert.equal(body.stale, true);
});
