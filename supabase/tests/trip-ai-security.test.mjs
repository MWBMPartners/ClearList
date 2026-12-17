import assert from "node:assert/strict";
import test from "node:test";
import { resetMapsToken } from "../functions/places/maps.ts";
import { tripAIMaps } from "../functions/trip-ai/apple.ts";
import { applePlanner, modesFor } from "../functions/trip-ai/planner.ts";
import { localDay, routePairs, schedule } from "../functions/trip-ai/schedule.ts";
import { makeStore, testKey, testKeys } from "./apple-fixtures.mjs";
import { applePlace, appleStub, edgeFixture, fakeGenerator } from "./trip-ai-harness.mjs";
import { other, owner, R, S1, tripAdmin } from "./trip-ai-fixture.mjs";

// Regressions for the F1 security review of the AI trips backend (run notes f1-security-review.md; the reviewer's
// probes, ported): each test failed before its fix. Against the real handler, store and SQL (the AI trip fixture's
// PGlite database) unless a test says otherwise; nothing reaches a network.

const key = await testKey();
const CONFIG = { teamID: "TEAM123456", keyID: "MAPSKEY123", privateKey: key.pem };
const CLOCK = Date.UTC(2026, 11, 16, 12, 0, 0);
const id = (kind, n) => `${kind}0000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const SCOPE = { listIds: [S1], days: ["2027-03-02"] };
const PREFS = { interests: ["food", "culture"], transport: ["walk", "transit"], pace: "balanced", budget: "medium", startHour: 9, endHour: 18,
  maxWalkMinutes: 60, avoid: ["crowds"], needs: { children: false, stepFree: false, meals: false } };
/** [r]'s body, after checking its status. */
const ok = (r, status = 200) => { assert.equal(r.status, status, JSON.stringify(r.body)); return r.body; };
/** A planning session of [uid] on [trip] with its scope chosen: its run id. */
async function session(h, uid = owner, { trip = R, scope = SCOPE, local } = {}) {
  const run = ok(await h.send(uid, { op: "consent", tripId: trip, mode: "once" })).run.id;
  ok(await h.send(uid, { op: "questions", tripId: trip, runId: run, scope, ...(local ? { localSnapshot: local } : {}) }));
  return run;
}
/** [n] generation usage rows of [uid] today: kept, refunded or still running. */
const seedAttempts = (h, uid, n, { success = true, code = null, ago = "1 second" } = {}) => h.db.query(`INSERT INTO clearlist_api_usage(user_id,
  endpoint, success, error_code, called_at) SELECT $1, 'trip-ai-generation', $2, $3, now() - $4::interval FROM generate_series(1, $5)`, [uid, success, code, ago, n]);

// ---------- M2: the places stage is linear and bounded ----------

/** A maximum local upload: 500 timed plans, each at its own place, on one stop and one of the scope's seven days;
 *  sixteen candidates, each found at its own place; walking, transit and a taxi (three modes). */
function biggestUpload() {
  const trip = id("e", 1), stop = id("e", 2);
  const plans = Array.from({ length: 500 }, (_, i) => ({ id: id("f", i + 1), listId: stop, name: `Plan ${i}`, dayDate: "2027-05-01",
    startAt: "2027-05-01T08:00:00Z", endAt: "2027-05-01T08:30:00Z", durationMinutes: null,
    place: { name: `Spot ${i}`, address: null, lat: 51.3 + i / 10_000, lng: -2.3 - i / 10_000, tz: "Europe/London" }, travelMode: "walk", booked: false }));
  const snapshot = { nodes: [{ id: trip, parentId: null, name: "Home", zone: null, startDate: null, endDate: null, place: null },
    { id: stop, parentId: trip, name: "Bath", zone: "Europe/London", startDate: "2027-05-01", endDate: "2027-05-07",
      place: { name: "Bath", address: null, lat: 51.38, lng: -2.36, tz: "Europe/London" } }], plans };
  const days = ["2027-05-01", "2027-05-02", "2027-05-03", "2027-05-04", "2027-05-05", "2027-05-06", "2027-05-07"];
  const input = { runId: id("e", 9), actor: id("e", 8), tripId: trip, mode: "local", hash: "0".repeat(64), replaceIds: [], local: snapshot, snapshot,
    scope: { listIds: [stop], days },
    preferences: { interests: ["food"], transport: ["walk", "transit", "taxi"], pace: "busy", budget: "low", startHour: 6, endHour: 23,
      maxWalkMinutes: 240, avoid: [], needs: { children: false, stepFree: false, meals: false } } };
  const names = Array.from({ length: 16 }, (_, i) => `Sight ${String.fromCharCode(65 + i)}${String.fromCharCode(97 + i)}q`);
  const candidates = names.map(name => ({ listId: stop, name, query: `${name} Bath`, category: "food", durationMinutes: 60, reason: "" }));
  const places = names.map((name, i) => ({ name, address: null, lat: 51.37 + i / 1000, lng: -2.35, tz: "Europe/London", mapsId: `I${i}` }));
  return { input, candidates, places, stop };
}

/** The CPU time [fn] takes, in milliseconds, and its answer. The runtime's time zone data is loaded first, so the
 *  first zone lookup's one-off cost isn't counted. Before the fix the places stage alone took 17-39 s. */
async function cpu(fn) {
  localDay(CLOCK, "Europe/London");
  const start = process.cpuUsage();
  const value = await fn();
  const used = process.cpuUsage(start);
  return { ms: (used.user + used.system) / 1000, value };
}

test("M2: the places stage of a 500-plan upload pairs each candidate with a few plans of the scope's days and is linear", async () => {
  const { input, candidates, places, stop } = biggestUpload();
  const modes = modesFor(input.preferences.transport);
  const { ms, value: legs } = await cpu(async () => {
    const pairs = routePairs(input, { candidates, places });
    const legs = pairs.flatMap(p => modes.map(mode => ({ mode, from: p.from, to: p.to })));
    // No Maps secrets: nothing is asked, but every leg goes through the session's bookkeeping.
    const maps = tripAIMaps({ fetcher: () => { throw new Error("no network"); }, config: null, store: makeStore().store, cacheKey: testKeys, now: () => CLOCK });
    const session = maps.session(input.actor, 48, new AbortController().signal, 30_000);
    try { await session.routes(legs); } finally { session.close(); }
    return legs;
  });
  assert.ok(ms < 500, `places stage took ${Math.round(ms)} ms of CPU`);
  // At most 480 pairs (48 calls of 10 destinations); each candidate meets at most 6 of its stop's plans, there and back.
  const pairs = legs.length / modes.length;
  assert.ok(pairs <= 480, `${pairs} pairs`);
  const plan = new Set(input.snapshot.plans.map(p => `${p.place.lat.toFixed(4)},${p.place.lng.toFixed(4)}`));
  const withPlans = legs.filter(l => l.mode === "walk" && plan.has(`${l.from.lat.toFixed(4)},${l.from.lng.toFixed(4)}`));
  assert.ok(withPlans.length <= 16 * 6, `${withPlans.length} plan legs into candidates`);
  assert.ok(withPlans.length > 0, "the nearest plans are still paired");
  // Plans on another day are never paired: the same upload moved off the scope's days pairs no plan at all.
  const offDays = { ...input, scope: { listIds: [stop], days: ["2027-05-02"] } };
  const none = routePairs(offDays, { candidates, places }).filter(p => plan.has(`${p.from.lat.toFixed(4)},${p.from.lng.toFixed(4)}`));
  assert.deepEqual(none, []);
  // The schedule of the same upload stays within a small budget too.
  const timed = await cpu(() => schedule(input, { candidates, places, routes: {}, checkedAt: null }));
  assert.ok(timed.ms < 1000, `schedule took ${Math.round(timed.ms)} ms of CPU`);
  assert.equal(timed.value.length, 16);
});

test("M2: with Apple, a 500-plan upload asks no more legs than the run's 48 calls can carry and finishes within a small CPU budget", async () => {
  resetMapsToken();
  const { input, candidates } = biggestUpload();
  const found = new Map(candidates.map((c, i) => [c.query, [applePlace(c.name, 51.37 + i / 1000, -2.35, { id: `I${i}`, address: ["Bath", "UK"] })]]));
  const stub = appleStub({ search: q => found.get(q) ?? [], eta: () => 600 });
  const { state, store } = makeStore();
  state.now = () => CLOCK;
  const maps = tripAIMaps({ fetcher: stub.fetch, config: CONFIG, store, cacheKey: testKeys, now: () => CLOCK });
  const { ms, value } = await cpu(async () => {
    const { resolved, appleCalls } = await applePlanner(maps).resolve(input, candidates, new AbortController().signal);
    return { resolved, appleCalls, rows: schedule(input, resolved) };
  });
  // Supabase allows an invocation 2 s of CPU: the whole stage and the schedule stay well inside it.
  assert.ok(ms < 2000, `places and schedule took ${Math.round(ms)} ms of CPU`);
  assert.equal(value.appleCalls, 48);
  const etas = stub.on("/v1/etas");
  const destinations = etas.reduce((n, c) => n + c.params.destinations.split("|").length, 0);
  assert.ok(destinations <= (48 - 16) * 10, `${destinations} legs asked`);
  // Every leg asked was answered and kept, once.
  assert.equal(Object.keys(value.resolved.routes).length, destinations);
  assert.equal(value.rows.length, 16);
  assert.ok(value.rows.every(r => r.place !== null));
  // A leg Apple answered is never asked twice in the run.
  const asked = etas.flatMap(c => c.params.destinations.split("|").map(d => `${c.params.transportType}:${c.params.origin}>${d}`));
  assert.equal(new Set(asked).size, asked.length);
});

// ---------- M1: the global daily cap bounds paid model calls ----------

test("M1: refunded attempts count against everyone's daily cap: 199 kept and 5,000 refunded today leave no room", async () => {
  const h = await edgeFixture();
  await seedAttempts(h, other, 199);
  await seedAttempts(h, other, 5000, { success: false, code: "cancelled" });
  const run = await session(h, tripAdmin);
  const r = await h.send(tripAdmin, { op: "generate", tripId: R, runId: run, preferences: PREFS });
  assert.deepEqual([r.status, r.body.code], [503, "budget_exhausted"]);
  assert.ok(r.body.retryAfter > 0 && r.body.retryAfter <= 86_400);
  // Nothing was charged or asked of the model.
  assert.equal((await h.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage WHERE user_id=$1", [tripAdmin])).rows[0].n, 0);
});

test("M1: a generation cancelled during its paid model call is refunded to the requester but still spends the day's cap", async () => {
  const g = fakeGenerator();
  const h = await edgeFixture({ generator: g });
  await seedAttempts(h, other, 150);
  await seedAttempts(h, other, 48, { success: false, code: "consent_revoked" });
  // Olive cancels while the model call is in flight (the probe's way to get a paid call refunded).
  g.before = async input => { ok(await h.send(owner, { op: "cancel", tripId: R, runId: input.runId })); };
  const olive = await session(h);
  ok(await h.send(owner, { op: "generate", tripId: R, runId: olive, preferences: PREFS }), 202);
  await h.settle();
  g.before = null;
  assert.equal(g.inputs.length, 1, "the model stage ran");
  const mine = (await h.db.query("SELECT success, error_code FROM clearlist_api_usage WHERE user_id=$1", [owner])).rows;
  assert.deepEqual(mine, [{ success: false, error_code: "cancelled" }], "refunded: Olive's own allowance is untouched");
  // 199 attempts today: Ada's is the 200th...
  const ada = await session(h, tripAdmin);
  ok(await h.send(tripAdmin, { op: "generate", tripId: R, runId: ada, preferences: PREFS }), 202);
  await h.settle();
  // ...and then the day is spent for everyone, Olive included, however many of them were refunded.
  const again = await session(h);
  const r = await h.send(owner, { op: "generate", tripId: R, runId: again, preferences: PREFS });
  assert.deepEqual([r.status, r.body.code], [503, "budget_exhausted"]);
  assert.equal(g.inputs.length, 2);
});

test("M1: a generation that never settled (a dead reservation) counts as a failed attempt for its account and for everyone", async () => {
  const h = await edgeFixture();
  // Ten reservations whose generations died after their model calls: no longer charged to Olive's allowance...
  await seedAttempts(h, owner, 10, { code: "PENDING", ago: "20 minutes" });
  const run = await session(h);
  const r = await h.send(owner, { op: "generate", tripId: R, runId: run, preferences: PREFS });
  // ...but they are her ten failed attempts of the day.
  assert.deepEqual([r.status, r.body.code], [429, "rate_limited"]);
  assert.ok(r.body.retryAfter > 23 * 3600 - 60, String(r.body.retryAfter));
  // And everyone's: refunded attempts from others fill the day's 200 (topped up from today's count, so the test holds
  // just after midnight UTC too).
  const today = (await h.db.query(`SELECT count(*)::int AS n FROM clearlist_api_usage WHERE endpoint='trip-ai-generation'
    AND called_at >= date_trunc('day', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'`)).rows[0].n;
  await seedAttempts(h, other, 200 - today, { success: false, code: "interrupted" });
  const ada = await session(h, tripAdmin);
  const full = await h.send(tripAdmin, { op: "generate", tripId: R, runId: ada, preferences: PREFS });
  assert.deepEqual([full.status, full.body.code], [503, "budget_exhausted"]);
});

