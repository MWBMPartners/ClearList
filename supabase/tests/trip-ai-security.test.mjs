import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { resetMapsToken } from "../functions/places/maps.ts";
import { readCandidates, TRIP_AI_SYSTEM } from "../functions/trip-ai/anthropic.ts";
import { tripAIMaps } from "../functions/trip-ai/apple.ts";
import { applePlanner, modesFor } from "../functions/trip-ai/planner.ts";
import { localDay, routePairs, schedule } from "../functions/trip-ai/schedule.ts";
import { makeStore, testKey, testKeys } from "./apple-fixtures.mjs";
import { activity, anthropicStub, applePlace, appleStub, claudeMessage, edgeFixture, fakeGenerator, stubbedGenerator } from "./trip-ai-harness.mjs";
import { editor, L, other, owner, P, p1, PS, R, S1, S2, stranger, tripAdmin, viewer, XR, XS } from "./trip-ai-fixture.mjs";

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

// ---------- L3: reasons never reveal the requester's sensitive needs ----------

/** Reasons that would tell every member, viewers included, about someone's accessibility, children or diet. */
const REVEALING = [
  "Step-free paths, so it works with your mobility needs and the children.", // the reviewer's probe
  "Wheelchair accessible throughout.", "Great for kids, with a playground.", "A toddler-friendly café with high chairs for babies.",
  "Pram friendly paths along the river.", "Plenty of vegetarian and vegan dishes.", "Gluten-free menu for coeliacs.",
  "Halal and kosher options nearby.", "Quiet, suits your dietary needs.", "Ideal for families with small children.",
];

test("L3: the instructions ask for reasons about the place, never about the traveller's needs or preferences", () => {
  assert.ok(!/suits these preferences/.test(TRIP_AI_SYSTEM), "reasons are no longer justified by the preferences");
  assert.ok(TRIP_AI_SYSTEM.includes("\"reason\" describes the place itself"), "reasons describe the place");
  assert.ok(TRIP_AI_SYSTEM.includes("never mention the traveller, their needs or preferences"), "and never the traveller");
  assert.ok(TRIP_AI_SYSTEM.includes("never mention ids, accounts, people or permissions"));
});

test("L3: a reason that mentions accessibility, children or diet is blanked; the activity and a plain reason are kept", () => {
  const reply = { activities: REVEALING.map((reason, i) => activity(0, { name: `Place ${i}`, query: `Place ${i} Rome`, reason }))
    .concat([activity(0, { name: "Galleria Borghese", reason: "Bernini's sculptures in a villa garden." })]) };
  const kept = readCandidates(JSON.stringify(reply), [S1]);
  assert.equal(kept.length, REVEALING.length + 1, "no activity is dropped for its reason");
  assert.deepEqual(kept.slice(0, -1).map(c => c.reason), REVEALING.map(() => ""));
  assert.equal(kept.at(-1).reason, "Bernini's sculptures in a villa garden.");
});

test("L3: through a generation with every need set, the draft every member sees carries no reason that reveals them", async () => {
  const reply = { activities: [activity(0, { reason: REVEALING[0] }), activity(0, { name: "Pantheon", query: "Pantheon Rome", reason: "A Roman temple with an open dome." })] };
  const stub = anthropicStub(claudeMessage(reply));
  const h = await edgeFixture({ generator: stubbedGenerator(stub) });
  const run = await session(h);
  ok(await h.send(owner, { op: "generate", tripId: R, runId: run, preferences: { ...PREFS, needs: { children: true, stepFree: true, meals: true } } }), 202);
  await h.settle();
  // The model was told the needs (to choose), and told never to write about them.
  assert.deepEqual(JSON.parse(stub.calls[0].body.messages[0].content[1].text).preferences.needs, { children: true, stepFree: true, meals: true });
  const seen = (await h.state(viewer)).data.suggestions.map(d => [d.name, d.reason]).sort();
  assert.deepEqual(seen, [["Galleria Borghese", ""], ["Pantheon", "A Roman temple with an open dome."]]);
});

// ---------- L8: an admin's draft name follows the model text's rules ----------

test("L8: an edited name with a link, an e-mail address, a phone number or markup is refused; bidi and zero-width characters are removed", async () => {
  const h = await edgeFixture();
  const [d] = await h.seedDrafts({});
  const rename = name => h.send(tripAdmin, { op: "edit", tripId: R, suggestionId: d, revision: 1, changes: { name } });
  for (const name of ["Book at https://evil.example/pay \u202egnp.exe", "Pay at evil-pay.com", "Mail bob@mail.example", "Call +39 06 1234 5678",
    "<b>Pantheon</b>", "[Pantheon](https://evil.example)", "\u200b\u202e"]) {
    const r = await rename(name);
    assert.deepEqual([r.status, r.body.code], [422, "invalid_request"], JSON.stringify(name));
  }
  assert.equal((await h.state(viewer)).data.suggestions.find(s => s.id === d).name, "Pantheon", "nothing changed");
  // The reviewer's spoof without its link: the override is removed, so nobody sees reversed text.
  ok(await rename("Pantheon \u202egnp.exe\u200b"));
  assert.equal((await h.state(viewer)).data.suggestions.find(s => s.id === d).name, "Pantheon gnp.exe");
});

test("L8: SQL refuses a draft name with bidi or zero-width characters, from an edit or a publication", async () => {
  const h = await edgeFixture();
  const [d] = await h.seedDrafts({});
  const hash = (await h.serviceCall("clearlist_trip_ai_prepare", { p_actor: owner, p_trip: R, p_local: null })).hash;
  for (const name of ["Pantheon \u202egnp.exe", "Pan\u200btheon", "Pan\u2066theon", "\ufeffPantheon"]) {
    await assert.rejects(h.serviceCall("clearlist_trip_ai_edit", { p_actor: owner, p_trip: R, p_suggestion: d, p_revision: 1,
      p_changes: JSON.stringify({ name }), p_checks: null, p_snapshot_hash: hash, p_local: null }), e => e.code === "22023" && e.hint === "invalid_request", JSON.stringify(name));
    await assert.rejects(h.seedDrafts({ name }), e => e.code === "23514", JSON.stringify(name));
  }
});

// ---------- L1: local trips are each account's own, whatever the id ----------

/** [uid]'s state of [trip] without the id and the clock: what tells one trip from another. */
const stateOf = async (h, uid, trip) => {
  const r = await h.state(uid, trip);
  assert.equal(r.ok, true, `${trip}: ${JSON.stringify(r)}`);
  const { tripId, serverTime, ...rest } = r.data;
  assert.equal(tripId, trip);
  return rest;
};

test("L1: any id Sam isn't on answers exactly as an id that doesn't exist: his own empty local trip, so ids can't be probed", async () => {
  const h = await edgeFixture();
  const U = randomUUID(), D = randomUUID();
  await h.db.query("INSERT INTO grocery_lists(id,user_id,name) VALUES ($1,$2,'Xavi private list')", [U, other]);
  await h.db.query("INSERT INTO grocery_lists(id,user_id,name,layout,deleted_at) VALUES ($1,$2,'Old trip','itinerary',now())", [D, owner]);
  const nowhere = await stateOf(h, stranger, randomUUID());
  assert.deepEqual(nowhere, { mode: "local", available: true, policyVersion: 1, isOwner: true, canManage: true, ownerId: stranger, adminIds: [],
    memberCount: 1, consent: { always: false, grantedAt: null }, run: null, suggestions: [] });
  // Olive's unshared trip and its stop, her shared trip and its stop, her shared grocery list, Xavi's plain list and his
  // trip, a deleted trip: all the same.
  for (const id of [P, PS, R, S1, L, U, XR, XS, D]) assert.deepEqual(await stateOf(h, stranger, id), nowhere, id);
  // So is consenting: a session of his own, as on an id that doesn't exist.
  for (const id of [P, R, randomUUID()]) {
    const st = ok(await h.send(stranger, { op: "consent", tripId: id, mode: "once" }));
    assert.deepEqual([st.mode, st.ownerId, st.run.mine, st.run.status, st.suggestions], ["local", stranger, true, "questions", []], id);
  }
  // A member still sees the trip as it is, and is told a stop isn't a trip.
  assert.equal((await stateOf(h, editor, R)).mode, "shared");
  assert.deepEqual([(await h.state(editor, S1)).code, (await h.state(editor, S1)).hint], ["22023", "invalid_request"]);
});

test("L1: what Sam does under another account's trip id stays his: it never reaches that trip, even once he joins it", async () => {
  const g = fakeGenerator();
  const h = await edgeFixture({ generator: g });
  // Sam allows AI planning "always" on Olive's unshared trip P, as if it were his own device trip.
  ok(await h.send(stranger, { op: "consent", tripId: P, mode: "always" }));
  // Olive's own view of P knows nothing of it.
  const olive = await stateOf(h, owner, P);
  assert.deepEqual([olive.ownerId, olive.consent.always, olive.run], [owner, false, null]);
  // Olive shares P with Sam and makes him an admin: his consent was for his own local P, not for her shared trip.
  await h.db.query("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'owner','Olive'),($1,$3,'editor','Sam')", [P, owner, stranger]);
  assert.equal((await h.call(owner, "clearlist_set_trip_admin", { p_trip: P, p_member: stranger, p_enabled: true })).ok, true);
  const sams = await stateOf(h, stranger, P);
  assert.deepEqual([sams.mode, sams.ownerId, sams.consent.always, sams.run], ["shared", owner, false, null]);
  // A shared session of his needs its own consent: an "always" session's consent row must be the shared trip's.
  const rows = (await h.db.query("SELECT mode, revoked_at IS NULL AS live FROM trip_ai_consents WHERE trip_id=$1 AND user_id=$2", [P, stranger])).rows;
  assert.deepEqual(rows, [{ mode: "local", live: true }]);
  const [run] = await h.seedRuns({ trip_id: P, user_id: stranger, consent: "always", status: "generating", attempts: 1, mode: "shared" });
  assert.deepEqual(await h.serviceCall("clearlist_trip_ai_checkpoint", { p_run: run, p_stage: "model" }), { ok: false, code: "consent_revoked" });
});

// ---------- L2: decisions ask Apple about a trip's places only with live consent ----------

/** Olive's hotel plan on Rome's 2 March, 09:00-10:00 local, and a draft at the Pantheon after it, 11:30-12:30 local. */
async function hotelAndDraft(h) {
  await h.db.query(`UPDATE list_items SET day_date='2027-03-02', start_at='2027-03-02T08:00:00Z', end_at='2027-03-02T09:00:00Z',
    place_name='Hotel Artemide', place_lat=41.90111, place_lng=12.49333, place_tz='Europe/Rome' WHERE id=$1`, [p1]);
  const [d] = await h.seedDrafts({ day_date: "2027-03-02", start_at: "2027-03-02T10:30:00Z", end_at: "2027-03-02T11:30:00Z",
    place_name: "Pantheon", place_lat: 41.8986, place_lng: 12.4768, place_tz: "Europe/Rome" });
  return d;
}
const accept = (h, uid, d, extra = {}) => h.send(uid, { op: "accept", tripId: R, items: [{ suggestionId: d, revision: 1 }], ...extra });

test("L2: an admin who never consented accepts without Apple: the travel is unverified (checks_required), and nothing of the trip is sent", async () => {
  const apple = appleStub({ eta: () => 600 });
  const h = await edgeFixture({ apple });
  const d = await hotelAndDraft(h);
  // Ada has no session and no "Always allow" on R: the reviewer's probe sent Olive's hotel to Apple here.
  const r = await accept(h, tripAdmin, d);
  assert.deepEqual([r.status, r.body.code, r.body.suggestionIds], [422, "checks_required", [d]]);
  assert.equal(apple.calls.length, 0, "no Apple call");
  // Acknowledged, it is accepted, still without asking Apple.
  const done = ok(await accept(h, tripAdmin, d, { acknowledgeChecks: true }));
  assert.ok(done.acceptedItemIds[d]);
  assert.equal(apple.calls.length, 0);
  // A material edit without consent stores unverified checks, again without Apple.
  const [e] = await h.seedDrafts({ day_date: "2027-03-02", start_at: "2027-03-02T13:00:00Z", end_at: "2027-03-02T14:00:00Z",
    place_name: "Pantheon", place_lat: 41.8986, place_lng: 12.4768, place_tz: "Europe/Rome", name: "Ara Pacis" });
  const edit = changes => h.send(tripAdmin, { op: "edit", tripId: R, suggestionId: e, revision: 1, changes, acknowledgeChecks: true });
  ok(await edit({ dayDate: "2027-03-02", startAt: "2027-03-02T13:30:00Z", endAt: "2027-03-02T14:30:00Z" }));
  const row = (await h.db.query("SELECT validation, travel_minutes, route_source FROM trip_ai_suggestions WHERE id=$1", [e])).rows[0];
  assert.deepEqual(row, { validation: "needs_checking", travel_minutes: null, route_source: null });
  assert.equal(apple.calls.length, 0);
});

test("L2: with a live session or an unrevoked \"Always allow\", the same accept asks Apple and needs no acknowledgement", async () => {
  for (const mode of ["once", "always"]) {
    resetMapsToken();
    const apple = appleStub({ eta: () => 600 });
    const h = await edgeFixture({ apple });
    const d = await hotelAndDraft(h);
    ok(await h.send(tripAdmin, { op: "consent", tripId: R, mode }));
    ok(await accept(h, tripAdmin, d));
    assert.ok(apple.on("/v1/etas").length >= 1, mode);
    // Revoked: the next decision asks Apple nothing.
    const [e] = await h.seedDrafts({ day_date: "2027-03-02", start_at: "2027-03-02T13:00:00Z", end_at: "2027-03-02T14:00:00Z",
      place_name: "Ara Pacis", place_lat: 41.9063, place_lng: 12.4754, place_tz: "Europe/Rome", name: "Ara Pacis" });
    assert.equal((await h.call(tripAdmin, "clearlist_trip_ai_revoke_consent", { p_trip: R })).ok, true);
    const calls = apple.calls.length;
    const r = await accept(h, tripAdmin, e);
    assert.deepEqual([r.status, r.body.code], [422, "checks_required"], mode);
    assert.equal(apple.calls.length, calls, `${mode}: nothing asked after revoking`);
  }
});

test("L2: on a local trip, an accept after revoking consent sends the upload's places to nobody", async () => {
  const apple = appleStub({ eta: () => 600 });
  const h = await edgeFixture({ apple });
  const LT = randomUUID(), LS = randomUUID();
  const local = { nodes: [{ id: LT, parentId: null, name: "Home", zone: null, startDate: null, endDate: null, place: null },
    { id: LS, parentId: LT, name: "Bath", zone: "Europe/London", startDate: "2027-05-01", endDate: "2027-05-03",
      place: { name: "Bath", address: null, lat: 51.38, lng: -2.36, tz: "Europe/London" } }].sort((a, b) => a.id < b.id ? -1 : 1),
    plans: [{ id: randomUUID(), listId: LS, name: "Spa", dayDate: "2027-05-01", startAt: "2027-05-01T09:00:00Z", endAt: "2027-05-01T10:00:00Z",
      durationMinutes: null, place: { name: "Thermae Bath Spa", address: null, lat: 51.3806, lng: -2.3617, tz: "Europe/London" }, travelMode: "walk", booked: false }] };
  const [d] = await h.seedDrafts({ trip_id: LT, mode: "local", owner_user_id: stranger, list_id: LS, zone: "Europe/London", day_date: "2027-05-01",
    start_at: "2027-05-01T11:00:00Z", end_at: "2027-05-01T12:00:00Z", place_name: "Roman Baths", place_lat: 51.381, place_lng: -2.3597, place_tz: "Europe/London" });
  ok(await h.send(stranger, { op: "consent", tripId: LT, mode: "always" }));
  assert.deepEqual((await h.call(stranger, "clearlist_trip_ai_revoke_consent", { p_trip: LT })).data, { revoked: true });
  const r = await h.send(stranger, { op: "accept", tripId: LT, items: [{ suggestionId: d, revision: 1 }], localSnapshot: local });
  assert.deepEqual([r.status, r.body.code], [422, "checks_required"]);
  assert.equal(apple.calls.length, 0);
});

// ---------- L6, L7: decisions under the trip lock ----------

/** Replaces internal function [fn] (its whole CREATE OR REPLACE statement) for the rest of this fixture: a hook that
 *  stands in for another connection's write landing at that moment (PGlite has one connection, so the race is staged). */
const hook = (h, sql) => h.db.exec(sql);

/** decision_snapshot, as the migration defines it, with [before] run first: what commits while a decision waits for the
 *  trip lock. */
const snapshotHook = before => `CREATE OR REPLACE FUNCTION public.clearlist_trip_ai_decision_snapshot(p_mode text, p_trip uuid, p_local jsonb)
RETURNS jsonb LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $f$
BEGIN
  ${before}
  IF p_mode = 'shared' THEN
    IF p_local IS NOT NULL THEN
      RAISE EXCEPTION 'clearlist_trip_ai: a shared trip is read from the server' USING ERRCODE = '22023', HINT = 'snapshot_not_allowed';
    END IF;
    RETURN public.clearlist_trip_ai_lock_trip(p_trip);
  END IF;
  IF p_local IS NULL OR jsonb_typeof(p_local) <> 'object' OR jsonb_typeof(p_local->'nodes') <> 'array'
     OR jsonb_typeof(p_local->'plans') <> 'array' THEN
    RAISE EXCEPTION 'clearlist_trip_ai: a local trip needs its snapshot' USING ERRCODE = '22023', HINT = 'snapshot_required';
  END IF;
  RETURN p_local;
END;
$f$;`;
const demoteAda = `UPDATE public.list_shares SET role = 'viewer' WHERE list_id = p_trip AND user_id = '${tripAdmin}';`;
const prepared = async h => (await h.serviceCall("clearlist_trip_ai_prepare", { p_actor: owner, p_trip: R, p_local: null })).hash;
const sqlAccept = async (h, actor, d) => h.serviceCall("clearlist_trip_ai_accept", { p_actor: actor, p_trip: R,
  p_items: JSON.stringify([{ suggestionId: d, revision: 1 }]), p_snapshot_hash: await prepared(h), p_local: null });
const sqlEdit = async (h, actor, d, changes) => h.serviceCall("clearlist_trip_ai_edit", { p_actor: actor, p_trip: R, p_suggestion: d, p_revision: 1,
  p_changes: JSON.stringify(changes), p_checks: null, p_snapshot_hash: await prepared(h), p_local: null });

test("L6: an admin demoted while their accept waits for the trip lock can't accept: rights are read again under the lock", async () => {
  const h = await edgeFixture();
  const [d] = await h.seedDrafts({});
  const plans = (await h.db.query("SELECT count(*)::int AS n FROM list_items")).rows[0].n;
  await hook(h, snapshotHook(demoteAda));
  await assert.rejects(sqlAccept(h, tripAdmin, d), e => e.code === "42501" && e.hint === "forbidden");
  assert.equal((await h.db.query("SELECT count(*)::int AS n FROM list_items")).rows[0].n, plans, "no plan written");
  assert.equal((await h.db.query("SELECT status FROM trip_ai_suggestions WHERE id=$1", [d])).rows[0].status, "suggested");
});

test("L6: a material edit and a name-only edit re-read the admin's rights under their locks too", async () => {
  // Material: the demotion lands while the edit waits for the trip lock.
  const h = await edgeFixture();
  const [d] = await h.seedDrafts({});
  await hook(h, snapshotHook(demoteAda));
  await assert.rejects(sqlEdit(h, tripAdmin, d, { travelMode: "transit" }), e => e.code === "42501" && e.hint === "forbidden");
  // Name only (no trip lock): the demotion lands before the draft is locked.
  const h2 = await edgeFixture();
  const [d2] = await h2.seedDrafts({});
  await hook(h2, `CREATE OR REPLACE FUNCTION public.clearlist_trip_ai_own_drafts(p_actor uuid, p_trip uuid, p_mode text, p_ids uuid[]) RETURNS void
    LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $f$
    BEGIN
      UPDATE public.list_shares SET role = 'viewer' WHERE list_id = p_trip AND user_id = '${tripAdmin}';
    END;
    $f$;`.replace("STABLE", "VOLATILE"));
  await assert.rejects(sqlEdit(h2, tripAdmin, d2, { name: "Ada's pick" }), e => e.code === "42501" && e.hint === "forbidden");
  assert.equal((await h2.db.query("SELECT name FROM trip_ai_suggestions WHERE id=$1", [d2])).rows[0].name, "Pantheon");
});

test("L6: the trip lock takes the trip's deleted plans too, so restoring one waits for the decision", async () => {
  const h = await edgeFixture();
  await h.db.query("UPDATE list_items SET deleted_at = now() WHERE id=$1", [p1]);
  const live = (await h.db.query("SELECT id FROM list_items WHERE deleted_at IS NULL AND list_id IN (SELECT id FROM grocery_lists WHERE id=$1 OR root_list_id=$1) LIMIT 1", [R])).rows[0].id;
  // In one transaction: take the lock, then read each row's locker (xmax is the locking transaction while it holds it).
  await h.db.exec("BEGIN");
  try {
    await h.db.query("SELECT public.clearlist_trip_ai_lock_trip($1)", [R]);
    const xmax = async id => (await h.db.query("SELECT xmax::text AS x FROM list_items WHERE id=$1", [id])).rows[0].x;
    const mine = (await h.db.query("SELECT pg_current_xact_id()::text AS x")).rows[0].x;
    assert.equal(await xmax(live), mine, "a live plan is locked");
    assert.equal(await xmax(p1), mine, "a deleted plan is locked too");
  } finally { await h.db.exec("ROLLBACK"); }
});

test("L7: a material edit never writes back a name another admin changed while it waited", async () => {
  const h = await edgeFixture();
  const [d] = await h.seedDrafts({});
  // Olive renames the draft (a name-only edit takes no trip lock) while Ada's material edit waits for the trip lock.
  await hook(h, snapshotHook(`UPDATE public.trip_ai_suggestions SET name = 'Pantheon at dusk', updated_at = now() WHERE trip_id = p_trip;`));
  await sqlEdit(h, tripAdmin, d, { travelMode: "transit" });
  const row = (await h.db.query("SELECT name, travel_mode, revision FROM trip_ai_suggestions WHERE id=$1", [d])).rows[0];
  assert.deepEqual(row, { name: "Pantheon at dusk", travel_mode: "transit", revision: 2 });
});


// ---------- L5: retention ----------

test("L5: an \"Always allow\" lapses after 12 months unless given again, and the daily clean-up deletes it, on any trip id", async () => {
  const h = await edgeFixture();
  const Z = randomUUID(), N = randomUUID();
  await h.db.exec(`INSERT INTO grocery_lists(id,user_id,name,layout) VALUES ('${Z}','${owner}','Gone trip','itinerary');
    INSERT INTO trip_ai_consents(trip_id,user_id,mode,policy_version,granted_at) VALUES
      ('${Z}','${owner}','local',1, now() - interval '700 days'), ('${N}','${stranger}','local',1, now() - interval '700 days'),
      ('${R}','${owner}','shared',1, now() - interval '13 months'), ('${R}','${tripAdmin}','shared',1, now() - interval '11 months');`);
  await h.db.query("DELETE FROM grocery_lists WHERE id=$1", [Z]);
  // A lapsed consent no longer counts, before any clean-up: not in the state, not for a run.
  assert.equal((await h.state(owner)).data.consent.always, false);
  assert.equal((await h.state(tripAdmin)).data.consent.always, true);
  const [run] = await h.seedRuns({ consent: "always", status: "generating", attempts: 1 });
  assert.deepEqual(await h.serviceCall("clearlist_trip_ai_checkpoint", { p_run: run, p_stage: "model" }), { ok: false, code: "consent_revoked" });
  // The clean-up deletes the lapsed ones; the renewed one stays.
  const res = await h.serviceCall("clearlist_trip_ai_cleanup");
  assert.equal(res.consents, 3);
  assert.deepEqual((await h.db.query("SELECT trip_id, user_id FROM trip_ai_consents")).rows, [{ trip_id: R, user_id: tripAdmin }]);
  // Given again, it holds for another year.
  ok(await h.send(owner, { op: "consent", tripId: R, mode: "always" }));
  assert.equal((await h.state(owner)).data.consent.always, true);
});

test("L5: demoting an admin, or removing their admin rights, deletes their consent: made admin again, they're asked again", async () => {
  const h = await edgeFixture();
  const always = async uid => (await h.db.query("SELECT count(*)::int AS n FROM trip_ai_consents WHERE trip_id=$1 AND user_id=$2", [R, uid])).rows[0].n;
  ok(await h.send(tripAdmin, { op: "consent", tripId: R, mode: "always" }));
  assert.equal(await always(tripAdmin), 1);
  // Olive downgrades Ada to viewer.
  await h.as(owner, "UPDATE list_shares SET role='viewer' WHERE list_id=$1 AND user_id=$2", [R, tripAdmin]);
  assert.equal(await always(tripAdmin), 0);
  // Made an admin again (which makes her an editor): no consent comes back.
  assert.equal((await h.call(owner, "clearlist_set_trip_admin", { p_trip: R, p_member: tripAdmin, p_enabled: true })).ok, true);
  assert.equal((await h.state(tripAdmin)).data.consent.always, false);
  // Consents again, then loses admin rights (staying an editor): the consent goes again.
  ok(await h.send(tripAdmin, { op: "consent", tripId: R, mode: "always" }));
  assert.equal((await h.call(owner, "clearlist_set_trip_admin", { p_trip: R, p_member: tripAdmin, p_enabled: false })).ok, true);
  assert.equal(await always(tripAdmin), 0);
  // The owner's own consent is untouched by any of it, and by a full-row write of her own membership.
  ok(await h.send(owner, { op: "consent", tripId: R, mode: "always" }));
  await h.db.query("UPDATE list_shares SET role = role WHERE list_id=$1", [R]);
  assert.equal(await always(owner), 1);
});

test("L5: shared drafts of a trip that isn't shared any more expire 30 days after their last change", async () => {
  const h = await edgeFixture();
  const old = new Date(Date.now() - 31 * 86_400_000).toISOString(), recent = new Date(Date.now() - 29 * 86_400_000).toISOString();
  const [stale, fresh, onShared] = await h.seedDrafts({ name: "Old undecided draft", created_at: old, updated_at: old },
    { name: "Recent draft", created_at: recent, updated_at: recent }, { trip_id: XR, list_id: XS, zone: "Europe/Madrid", created_at: old, updated_at: old });
  await h.db.query("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'editor','Eddie')", [XR, editor]);
  // Stop Sharing on R: nobody can see its shared drafts any more.
  await h.db.query("DELETE FROM list_shares WHERE list_id=$1", [R]);
  const res = await h.serviceCall("clearlist_trip_ai_cleanup");
  assert.equal(res.drafts, 1);
  const left = (await h.db.query("SELECT id FROM trip_ai_suggestions ORDER BY id")).rows.map(r => r.id);
  assert.deepEqual(left, [fresh, onShared].sort(), "a shared trip's undecided drafts stay");
  assert.ok(!left.includes(stale));
});

// ---------- I3: a published row's day is one of its own stop's days ----------

test("I3: publish refuses a row dated on a scope day that belongs only to another stop of the scope", async () => {
  const h = await edgeFixture();
  // Rome runs 1-4 March, Florence 4-7 March: a run scoped to both, for 2 and 5 March.
  const [run] = await h.seedRuns({ status: "generating", attempts: 1, scope: JSON.stringify({ listIds: [S1, S2].sort(), days: ["2027-03-02", "2027-03-05"] }) });
  const hash = (await h.serviceCall("clearlist_trip_ai_prepare", { p_actor: owner, p_trip: R, p_local: null })).hash;
  const row = dayDate => ({ listId: S1, name: "Galleria Borghese", category: "culture", zone: "Europe/Rome", reason: "Bernini's sculptures",
    travelMode: "walk", transport: "walk", validation: "needs_checking", dayDate, startAt: null, endAt: null });
  const publish = rows => h.serviceCall("clearlist_trip_ai_publish", { p_run: run, p_snapshot_hash: hash, p_rows: JSON.stringify(rows), p_usage: null });
  // 5 March is Florence's: an Idea of Rome's can't be dated on it.
  await assert.rejects(publish([row("2027-03-05")]), e => e.code === "22023" && e.hint === "invalid_rows");
  assert.equal((await h.db.query("SELECT count(*)::int AS n FROM trip_ai_suggestions")).rows[0].n, 0);
  // Rome's own day is fine.
  assert.equal((await publish([row("2027-03-02")])).ok, true);
});
