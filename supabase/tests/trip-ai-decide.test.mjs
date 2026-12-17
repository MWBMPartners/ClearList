import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { checkAccept, checkEdit, edited, hardConflict, material } from "../functions/trip-ai/decide.ts";
import { routeKey } from "../functions/trip-ai/schedule.ts";
import { activity, anthropicStub, applePlace, appleStub, claudeMessage, consoleOf, edgeFixture, stubbedGenerator } from "./trip-ai-harness.mjs";
import { ACTORS, editor, other, owner, p1, p2, R, S1, S2, stranger, T1, tripAdmin, XR, XS } from "./trip-ai-fixture.mjs";

// Accept and edit at the Edge (supabase/functions/trip-ai/decide.ts and handler.ts; the AI trips plan's batch B5b;
// contract android/docs/API_CONTRACT.md §3.30): every draft checked against the trip as it is now (the hard rules,
// and the travel from the plan or draft before it and to the one after, with Apple's routes) before SQL commits it
// under the trip lock, through the real handler, store and SQL on the AI trip fixture's PGlite database. Olive owns
// trip R: stops S1 Rome (1-4 March 2027) and S2 Florence (4-7 March), both Europe/Rome (UTC+1 in March), S1's
// sub-stop T1 Trastevere (2-3 March); Ada is an admin, Eddie an editor, Vera a viewer, Pat an admin being deleted;
// Remy was removed; Sam is on nothing; Xavi owns trip XR. Apple is a stubbed fetch; nothing reaches a network.
// PGlite is one connection: these prove the order of checks and commits, not races (F1's staging scripts do).

/** Places in Rome, and Apple's walking minutes between them unless a test says otherwise. */
const SPOT = { colosseum: [41.8902, 12.4922], borghese: [41.9142, 12.4922], pantheon: [41.8986, 12.4769], trevi: [41.9009, 12.4833],
  rome: [41.9028, 12.4964] };
const NAME = { colosseum: "Colosseum", borghese: "Galleria Borghese", pantheon: "Pantheon", trevi: "Trevi Fountain", rome: "Rome" };
const spotOf = p => Object.keys(SPOT).find(k => Math.abs(SPOT[k][0] - p.lat) < 1e-4 && Math.abs(SPOT[k][1] - p.lng) < 1e-4) ?? "?";
/** An Apple stub whose ETAs are [minutes][mode]["from>to"] (else [minutes][mode].all, else 10; null: no route). */
const apple = (minutes = {}) => appleStub({ eta: (mode, from, to) => {
  const m = minutes[mode] ?? {};
  const v = m[`${spotOf(from)}>${spotOf(to)}`] !== undefined ? m[`${spotOf(from)}>${spotOf(to)}`] : m.all !== undefined ? m.all : 10;
  return v === null ? null : v * 60;
} });
/** The legs asked of Apple, as "mode:from>to" by spot name. */
const legs = stub => stub.on("/v1/etas").flatMap(c => {
  const [olat, olng] = c.params.origin.split(",").map(Number);
  return c.params.destinations.split("|").map(d => {
    const [lat, lng] = d.split(",").map(Number);
    return `${{ Walking: "walk", Automobile: "drive", Transit: "transit" }[c.params.transportType]}:${spotOf({ lat: olat, lng: olng })}>${spotOf({ lat, lng })}`;
  });
});

const D = "2027-03-02";
/** Draft columns at [spot] from [start] to [end] (UTC "HH:MM") on [day]. */
const draftAt = (spot, start, end, day = D) => ({ name: NAME[spot], day_date: day, start_at: `${day}T${start}:00Z`, end_at: `${day}T${end}:00Z`,
  place_name: NAME[spot], place_lat: SPOT[spot][0], place_lng: SPOT[spot][1], place_tz: "Europe/Rome", place_maps_id: `I${spot}` });
const item = (sid, revision = 1) => ({ suggestionId: sid, revision });
const times = (start, end, day = D) => ({ dayDate: day, startAt: `${day}T${start}:00Z`, endAt: `${day}T${end}:00Z` });

const STATUS = { forbidden: 403, account_unavailable: 403, conflict: 409, trip_changed: 409, checks_required: 422, snapshot_required: 422,
  snapshot_not_allowed: 422, invalid_request: 422 };
function refused(r, code, extra) {
  assert.equal(r.status, STATUS[code], JSON.stringify(r.body));
  assert.equal(r.body.code, code, JSON.stringify(r.body));
  if (extra) for (const [k, v] of Object.entries(extra)) assert.deepEqual(r.body[k], v, k);
  return r.body;
}
const ok = r => { assert.equal(r.status, 200, JSON.stringify(r.body)); return r.body; };
const conflicts = (r, pairs) => refused(r, "conflict", { conflicts: pairs.map(([suggestionId, reason]) => ({ suggestionId, reason })) });

/** The handler on the fixture with [stub] as Apple, Colosseum (p1) on Rome's 2 March from 09:00 to 10:00 UTC unless [plan] is false. */
async function decideFixture(stub = apple(), { plan = true, consent = true, ...options } = {}) {
  const h = await edgeFixture({ apple: stub, ...options });
  // The deciders' "Always allow": a decision asks Apple about the trip's places only while the decider's own consent
  // holds (F1 review L2; deciding without it is tested in trip-ai-security.test.mjs).
  if (consent) {
    await h.db.query(`INSERT INTO trip_ai_consents(trip_id, user_id, mode, policy_version) VALUES ($1, $2, 'shared', 1), ($1, $3, 'shared', 1),
      ($4, $5, 'local', 1)`, [R, owner, tripAdmin, LT, editor]);
  }
  if (plan) await setPlan(h, p1, "09:00", "10:00", "colosseum");
  h.accept = (uid, items, extra = {}) => h.send(uid, { op: "accept", tripId: R, items, ...extra });
  h.edit = (uid, sid, revision, changes, extra = {}) => h.send(uid, { op: "edit", tripId: R, suggestionId: sid, revision, changes, ...extra });
  h.plans = async () => (await h.db.query("SELECT id, list_id, name, day_date, start_at, end_at, place_name, user_id, added_by FROM list_items ORDER BY id")).rows;
  h.draft = async sid => (await h.db.query(`SELECT status, revision, validation, travel_minutes, travel_mode, transport, route_source, route_checked_at,
    day_date, start_at, end_at, list_id, accepted_item_id FROM trip_ai_suggestions WHERE id=$1`, [sid])).rows[0];
  return h;
}
/** Sets plan [id] on [day] from [start] to [end] UTC (end null: none) at [spot] (null: no place). */
async function setPlan(h, id, start, end, spot, { day = D, booked = false } = {}) {
  await h.db.query(`UPDATE list_items SET day_date=$2, start_at=$3, end_at=$4, place_name=$5, place_lat=$6, place_lng=$7, place_tz=$8, booking_ref=$9
    WHERE id=$1`, [id, day, `${day}T${start}:00Z`, end ? `${day}T${end}:00Z` : null, spot ? NAME[spot] : null, spot ? SPOT[spot][0] : null,
    spot ? SPOT[spot][1] : null, spot ? "Europe/Rome" : null, booked ? "ABC123" : null]);
}

// ---------- accept ----------

test("accepting a subset checks travel against the plans and the drafts accepted with it, never the ones left out, and writes ordinary plans", async () => {
  const stub = apple();
  const h = await decideFixture(stub);
  try {
    const [a, b, c] = await h.seedDrafts(draftAt("borghese", "10:30", "11:30"), draftAt("pantheon", "12:00", "13:00"), draftAt("trevi", "13:30", "14:30"));
    const before = await h.plans();
    const body = ok(await h.accept(tripAdmin, [item(a), item(c)]));
    assert.deepEqual(Object.keys(body.acceptedItemIds).sort(), [a, c].sort());
    // Colosseum to the Borghese (a's way in), then the Borghese to Trevi (c's, a now being a plan): never the Pantheon.
    assert.deepEqual(legs(stub).sort(), ["walk:borghese>trevi", "walk:colosseum>borghese"]);
    const after = await h.plans();
    assert.equal(after.length, before.length + 2);
    assert.deepEqual(after.filter(p => !before.some(q => q.id === p.id)).map(p => [p.name, p.user_id, p.added_by]).sort(),
      [["Galleria Borghese", tripAdmin, "Ada"], ["Trevi Fountain", tripAdmin, "Ada"]]);
    assert.deepEqual(after.filter(p => before.some(q => q.id === p.id)), before, "no other plan moved or changed");
    assert.equal(body.suggestions.find(s => s.id === b).status, "suggested");
    // The reservations were trip-ai's, one per Apple call.
    assert.deepEqual((await h.db.query("SELECT endpoint, count(*)::int AS n FROM clearlist_api_usage WHERE endpoint IN ('trip-ai','places','eta') GROUP BY 1")).rows,
      [{ endpoint: "trip-ai", n: stub.calls.length }]);
  } finally { await h.db.close(); }
});

test("discarding a middle draft recomputes its neighbours: the leg now runs from the first to the last, and too long a leg is a travel conflict", async () => {
  const stub = apple({ walk: { "borghese>trevi": 130 } });
  const h = await decideFixture(stub, { plan: false });
  try {
    const [a, b, c] = await h.seedDrafts(draftAt("borghese", "10:00", "11:00"), draftAt("pantheon", "11:30", "12:30"), draftAt("trevi", "13:00", "14:00"));
    assert.equal((await h.call(tripAdmin, "clearlist_trip_ai_discard", { p_items: JSON.stringify([item(b)]) })).ok, true);
    // a then c: two hours apart, 130 minutes' walk and the 15-minute buffer between them.
    conflicts(await h.accept(owner, [item(a), item(c)]), [[c, "travel"]]);
    assert.deepEqual(legs(stub), ["walk:borghese>trevi"]);
    assert.equal((await h.draft(a)).status, "suggested", "nothing changed");
    // a alone is fine; c afterwards meets a as a plan, and still can't be reached in time.
    ok(await h.accept(owner, [item(a)]));
    conflicts(await h.accept(owner, [item(c)]), [[c, "travel"]]);
    assert.deepEqual(legs(stub), ["walk:borghese>trevi"], "the route is remembered, not asked again");
    assert.equal((await h.draft(c)).status, "suggested");
  } finally { await h.db.close(); }
});

test("accept: overlaps, a gone stop, a day outside the stop, old revisions, decided drafts and no time to travel are 409 conflicts in the request's order, before any Apple call", async () => {
  const stub = apple();
  const h = await decideFixture(stub);
  try {
    const [overlap, gone, outside, old, decided, tight, parked, fine] = await h.seedDrafts(
      draftAt("borghese", "09:30", "10:30"), { ...draftAt("pantheon", "12:00", "13:00"), list_id: XS }, { day_date: "2027-03-06" },
      { ...draftAt("trevi", "15:00", "16:00"), revision: 2 }, { status: "discarded", decided_by: owner, decided_at: new Date().toISOString() },
      // Five minutes after the Colosseum: not even the 15-minute buffer.
      draftAt("borghese", "10:05", "11:00"),
      // Driving 25 minutes after it: the buffer, a 5-minute drive and 10 minutes' parking can't fit, whatever Apple says.
      { ...draftAt("pantheon", "10:25", "11:00"), travel_mode: "drive", transport: "car" }, { name: "An idea" });
    const before = [await h.plans(), (await h.db.query("SELECT id, status, revision FROM trip_ai_suggestions ORDER BY id")).rows];
    conflicts(await h.accept(owner, [overlap, gone, outside, old, decided, tight, parked, fine].map(s => item(s))),
      [[overlap, "overlap"], [gone, "stop_gone"], [outside, "outside_stop"], [old, "revision_changed"], [decided, "not_suggested"], [tight, "travel"],
        [parked, "travel"]]);
    assert.equal(stub.calls.length, 0);
    assert.deepEqual([await h.plans(), (await h.db.query("SELECT id, status, revision FROM trip_ai_suggestions ORDER BY id")).rows], before);
    // Drafts of one request are checked against each other: the second of two at the same time overlaps the first.
    const [x, y] = await h.seedDrafts(draftAt("trevi", "15:00", "16:00", "2027-03-03"), draftAt("pantheon", "15:30", "16:30", "2027-03-03"));
    conflicts(await h.accept(owner, [item(x), item(y)]), [[y, "overlap"]]);
    // A booked plan keeps 45 minutes: 30 after a booked tour is a travel conflict, without asking Apple.
    await setPlan(h, p2, "08:00", "09:00", "trevi", { day: "2027-03-03", booked: true });
    const [z] = await h.seedDrafts(draftAt("pantheon", "09:30", "10:30", "2027-03-03"));
    conflicts(await h.accept(owner, [item(z)]), [[z, "travel"]]);
    assert.equal(stub.calls.length, 0);
  } finally { await h.db.close(); }
});

test("unverified travel is 422 checks_required naming the drafts unless acknowledged: no route, a neighbour without an end or a place, a draft without a place", async () => {
  const stub = apple({ walk: { "colosseum>borghese": null } });
  const h = await decideFixture(stub);
  try {
    const [a, idea] = await h.seedDrafts(draftAt("borghese", "10:30", "11:30"), { name: "An idea", place_name: "Somewhere", place_lat: 41.9, place_lng: 12.5 });
    const before = await h.plans();
    refused(await h.accept(owner, [item(idea), item(a)]), "checks_required", { suggestionIds: [a] });
    assert.deepEqual(await h.plans(), before);
    assert.deepEqual(legs(stub), ["walk:colosseum>borghese"]);
    // Acknowledged: accepted as it is, with no new Apple call (the answer is remembered).
    const body = ok(await h.accept(owner, [item(idea), item(a)], { acknowledgeChecks: true }));
    assert.deepEqual(Object.keys(body.acceptedItemIds).sort(), [a, idea].sort());
    assert.equal(stub.calls.length, 1);
    // An idea alone needs no check and no Apple.
    const [idea2] = await h.seedDrafts({ name: "Another idea" });
    ok(await h.accept(owner, [item(idea2)]));
    assert.equal(stub.calls.length, 1);
    // The plan before has no end and no duration (its hour is a guess), or no place; the draft has no place.
    await setPlan(h, p2, "09:00", null, "colosseum", { day: "2027-03-03" });
    const [guess] = await h.seedDrafts(draftAt("trevi", "10:30", "11:30", "2027-03-03"));
    refused(await h.accept(owner, [item(guess)]), "checks_required", { suggestionIds: [guess] });
    await setPlan(h, p2, "09:00", "10:00", null, { day: "2027-03-03" });
    refused(await h.accept(owner, [item(guess)]), "checks_required", { suggestionIds: [guess] });
    const [nowhere] = await h.seedDrafts({ ...draftAt("trevi", "15:00", "16:00", "2027-03-04"), place_name: null, place_lat: null, place_lng: null,
      place_tz: null, place_maps_id: null });
    refused(await h.accept(owner, [item(nowhere)]), "checks_required", { suggestionIds: [nowhere] });
    ok(await h.accept(owner, [item(guess), item(nowhere)], { acknowledgeChecks: true }));
  } finally { await h.db.close(); }
});

test("no Apple budget, an open breaker, no Maps secrets or Apple failing leave travel unverified, never failed: checks_required, then accepted when acknowledged", async () => {
  for (const setup of ["budget", "breaker", "unconfigured", "failing"]) {
    const stub = apple();
    if (setup === "failing") stub.etaCall = () => 500;
    const h = await decideFixture(stub, setup === "unconfigured" ? { configured: false } : {});
    try {
      if (setup === "budget") {
        await h.db.query(`INSERT INTO clearlist_api_usage(user_id, endpoint, success, called_at)
          SELECT $1, 'trip-ai', true, now() - interval '5 minutes' FROM generate_series(1, 120)`, [owner]);
      }
      if (setup === "breaker") {
        await h.db.query("INSERT INTO clearlist_apple_cache(key, value, expires_at) VALUES ('places:v1:quota', $1, now() + interval '5 minutes')",
          [JSON.stringify({ until: Date.now() + 300_000 })]);
      }
      const [a] = await h.seedDrafts(draftAt("borghese", "10:30", "11:30"));
      const lines = await consoleOf(async () => refused(await h.accept(owner, [item(a)]), "checks_required", { suggestionIds: [a] }));
      // A failed call is asked once a request (no retry within it), and logged without anything from the trip.
      assert.equal(stub.calls.length, setup === "failing" ? 1 : 0, setup);
      assert.deepEqual(lines, setup === "failing" ? ["Trip AI Apple call failed"] : [], setup);
      ok(await h.accept(owner, [item(a)], { acknowledgeChecks: true }));
      assert.equal(stub.calls.length, setup === "failing" ? 2 : 0, setup);
      assert.equal((await h.draft(a)).status, "accepted", setup);
    } finally { await h.db.close(); }
  }
});

test("a decision asks Apple at most twelve times", async () => {
  const stub = apple({ walk: { all: null } });
  const h = await decideFixture(stub, { plan: false });
  try {
    // Twenty-four drafts, each after a plan at its own place: twenty-four origins, one call each, but only twelve calls.
    const rows = [];
    for (let i = 0; i < 24; i++) {
      const day = ["2027-03-01", "2027-03-02", "2027-03-03"][i % 3];
      const hour = String(6 + Math.floor(i / 3) * 2).padStart(2, "0");
      rows.push({ ...draftAt("borghese", `${hour}:30`, `${hour}:59`, day), name: `Stop ${i}`, place_lat: 41.95 + i * 0.001 });
    }
    const ids = await h.seedDrafts(...rows);
    let n = 0;
    for (const r of rows) {
      await h.db.query(`INSERT INTO list_items(id, list_id, user_id, name, day_date, start_at, end_at, place_name, place_lat, place_lng, place_tz)
        VALUES ($1, $2, $3, $4, $5, $6, $7, 'Somewhere', $8, 12.4, 'Europe/Rome')`, [randomUUID(), S1, owner, `Plan ${n}`, r.day_date,
        r.start_at.replace(/:30:00Z$/, ":00:00Z"), r.start_at.replace(/:30:00Z$/, ":05:00Z"), 41.8 + (n++) * 0.001]);
    }
    refused(await h.accept(owner, ids.map(s => item(s))), "checks_required");
    assert.equal(stub.calls.length, 12);
    assert.equal((await h.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage WHERE endpoint='trip-ai'")).rows[0].n, 12);
  } finally { await h.db.close(); }
});

test("a trip change between the check and the commit is checked once more: then committed, a conflict, or 409 trip_changed after a second change", async () => {
  const h = await decideFixture(apple());
  try {
    const read = h.store.drafts.bind(h.store);
    let changes = 0;
    let change = async () => {};
    h.store.drafts = async (...args) => { const r = await read(...args); if (changes-- > 0) await change(); return r; };
    const renameUffizi = () => h.db.query("UPDATE list_items SET name = name || '!' WHERE id=$1", [p2]);
    // Once: checked again and committed.
    const [a, b, c] = await h.seedDrafts(draftAt("borghese", "10:30", "11:30"), draftAt("pantheon", "13:00", "14:00"), draftAt("trevi", "16:00", "17:00"));
    [changes, change] = [1, renameUffizi];
    ok(await h.accept(owner, [item(a)]));
    assert.equal((await h.draft(a)).status, "accepted");
    // Twice in a row: trip_changed, nothing written.
    const before = await h.plans();
    [changes, change] = [2, renameUffizi];
    refused(await h.accept(owner, [item(b)]), "trip_changed");
    assert.deepEqual([(await h.draft(b)).status, (await h.plans()).length], ["suggested", before.length + 0]);
    // A plan added meanwhile ten minutes after c: SQL sees no overlap but a changed trip, and the second check finds no time to travel.
    [changes, change] = [1, () => h.db.query(`INSERT INTO list_items(id, list_id, user_id, name, day_date, start_at, end_at, place_name, place_lat, place_lng, place_tz)
      VALUES ($1, $2, $3, 'Aperitivo', $4, $5, $6, 'Bar', 41.9, 12.48, 'Europe/Rome')`, [randomUUID(), S1, owner, D, `${D}T17:10:00Z`, `${D}T18:00:00Z`])];
    conflicts(await h.accept(owner, [item(c)]), [[c, "travel"]]);
    assert.equal((await h.draft(c)).status, "suggested");
    // The same for an edit: a change, then the check again.
    [changes, change] = [1, renameUffizi];
    ok(await h.edit(owner, c, 1, times("15:00", "16:00")));
    assert.equal((await h.draft(c)).revision, 2);
  } finally { await h.db.close(); }
});

test("retries are idempotent: the same accept answers the same item ids, writes nothing and asks Apple nothing; a second admin gets the accepted state", async () => {
  const stub = apple();
  const h = await decideFixture(stub);
  try {
    const [a, idea] = await h.seedDrafts(draftAt("borghese", "10:30", "11:30"), { name: "An idea" });
    const first = ok(await h.accept(owner, [item(a), item(idea)]));
    const [plans, calls] = [await h.plans(), stub.calls.length];
    const again = ok(await h.accept(owner, [item(a), item(idea)]));
    assert.deepEqual(again.acceptedItemIds, first.acceptedItemIds);
    const ada = ok(await h.accept(tripAdmin, [item(idea), item(a)]));
    assert.deepEqual(ada.acceptedItemIds, first.acceptedItemIds);
    assert.deepEqual([await h.plans(), stub.calls.length], [plans, calls]);
    // A retried name change is the same answer; a retried material edit meets the new revision.
    const [d] = await h.seedDrafts(draftAt("trevi", "13:00", "14:00"));
    ok(await h.edit(owner, d, 1, { name: "Trevi at night" }));
    ok(await h.edit(owner, d, 1, { name: "Trevi at night" }));
    assert.equal((await h.draft(d)).revision, 1);
    ok(await h.edit(owner, d, 1, times("13:30", "14:30")));
    conflicts(await h.edit(owner, d, 1, times("13:30", "14:30")), [[d, "revision_changed"]]);
  } finally { await h.db.close(); }
});

test("concurrent decisions: a draft another admin discarded, accepted or edited between the check and the commit answers conflict, and nothing is written", async () => {
  const h = await decideFixture(apple());
  try {
    const read = h.store.drafts.bind(h.store);
    let meanwhile = null;
    h.store.drafts = async (...args) => { const r = await read(...args); if (meanwhile) { const m = meanwhile; meanwhile = null; await m(); } return r; };
    const [a, b, c] = await h.seedDrafts(draftAt("borghese", "10:30", "11:30"), draftAt("pantheon", "13:00", "14:00"), draftAt("trevi", "16:00", "17:00"));
    const before = await h.plans();
    meanwhile = async () => assert.equal((await h.call(tripAdmin, "clearlist_trip_ai_discard", { p_items: JSON.stringify([item(a)]) })).ok, true);
    conflicts(await h.accept(owner, [item(a), item(b)]), [[a, "not_suggested"]]);
    assert.deepEqual([(await h.draft(b)).status, await h.plans()], ["suggested", before]);
    // Ada edits b's time meanwhile: Olive's accept and her own edit meet the new revision.
    meanwhile = () => h.store.edit(tripAdmin, R, b, 1, times("13:30", "14:30"), null, "0".repeat(64), null).catch(() => null)
      .then(async () => assert.equal((await h.draft(b)).revision, 1, "a stale hash changes nothing"))
      .then(() => h.send(tripAdmin, { op: "edit", tripId: R, suggestionId: b, revision: 1, changes: times("13:30", "14:30") }))
      .then(r => assert.equal(r.status, 200, JSON.stringify(r.body)));
    conflicts(await h.accept(owner, [item(b)]), [[b, "revision_changed"]]);
    assert.equal((await h.draft(b)).revision, 2);
    meanwhile = () => h.send(tripAdmin, { op: "accept", tripId: R, items: [item(c)] }).then(r => assert.equal(r.status, 200));
    conflicts(await h.edit(owner, c, 1, times("15:00", "16:00")), [[c, "not_suggested"]]);
    assert.equal((await h.plans()).length, before.length + 1, "only Ada's accept wrote a plan");
  } finally { await h.db.close(); }
});

// ---------- edit ----------

test("edit keeps or bumps the revision as the contract says and checks the new time, stop and mode, storing Apple's travel", async () => {
  const stub = apple({ drive: { "colosseum>borghese": 5 }, walk: { "rome>trevi": 12, "colosseum>pantheon": null } });
  const h = await decideFixture(stub);
  try {
    const [a] = await h.seedDrafts({ ...draftAt("borghese", "12:00", "13:00"), poll_open: true, validation: "needs_checking" });
    // A name: same revision, no Apple, no lock.
    let s = ok(await h.edit(owner, a, 1, { name: "Borghese gallery" }));
    assert.deepEqual([s.suggestions.find(x => x.id === a).name, (await h.draft(a)).revision, stub.calls.length], ["Borghese gallery", 1, 0]);
    // Into an overlap, or too close after the Colosseum for the walk: conflicts, nothing changed. A revision the admin
    // didn't see is that first, whatever the new time.
    conflicts(await h.edit(owner, a, 2, times("09:30", "10:30")), [[a, "revision_changed"]]);
    conflicts(await h.edit(owner, a, 1, times("09:30", "10:30")), [[a, "overlap"]]);
    conflicts(await h.edit(owner, a, 1, times("10:20", "11:20")), [[a, "travel"]]);
    assert.equal((await h.draft(a)).revision, 1);
    // Half an hour after it: a new revision, current, with Apple's walk in.
    s = ok(await h.edit(owner, a, 1, times("10:30", "11:30")));
    let d = await h.draft(a);
    assert.deepEqual([d.revision, d.validation, d.travel_minutes, d.route_source, d.travel_mode], [2, "current", 10, "apple", "walk"]);
    assert.ok(Math.abs(Date.parse(d.route_checked_at) - Date.now()) < 60_000);
    assert.equal(s.suggestions.find(x => x.id === a).pollOpen, false);
    // Driving instead: Apple's drive, parking added (15 + 5 + 10 fits the half hour), the transport a car.
    ok(await h.edit(owner, a, 2, { travelMode: "drive" }));
    d = await h.draft(a);
    assert.deepEqual([d.revision, d.travel_mode, d.transport, d.travel_minutes, d.validation], [3, "drive", "car", 5, "current"]);
    assert.ok(legs(stub).includes("drive:colosseum>borghese"));
    // Into an idea: a new revision that needs checking, no route, no Apple.
    const calls = stub.calls.length;
    ok(await h.edit(owner, a, 3, { dayDate: null, startAt: null, endAt: null }));
    d = await h.draft(a);
    assert.deepEqual([d.revision, d.validation, d.travel_minutes, d.route_source, d.start_at, stub.calls.length], [4, "needs_checking", null, null, null, calls]);
    // Alone on a day: the travel time comes from the stop's place.
    const [t] = await h.seedDrafts(draftAt("trevi", "10:00", "11:00", "2027-03-03"));
    ok(await h.edit(owner, t, 1, times("11:00", "12:00", "2027-03-03")));
    d = await h.draft(t);
    assert.deepEqual([d.revision, d.validation, d.travel_minutes, d.route_source], [2, "current", 12, "apple"]);
    // No route after the Colosseum: checks_required, then needs_checking with no route when acknowledged.
    const [p] = await h.seedDrafts(draftAt("pantheon", "14:00", "15:00"));
    refused(await h.edit(owner, p, 1, times("10:30", "11:30")), "checks_required", { suggestionIds: [p] });
    assert.equal((await h.draft(p)).revision, 1);
    ok(await h.edit(owner, p, 1, times("10:30", "11:30"), { acknowledgeChecks: true }));
    d = await h.draft(p);
    assert.deepEqual([d.revision, d.validation, d.travel_minutes, d.route_source, d.route_checked_at], [2, "needs_checking", null, null, null]);
    // Another stop: its days and zone; outside them is a conflict.
    conflicts(await h.edit(owner, p, 2, { listId: S2 }), [[p, "outside_stop"]]);
    // Trastevere (Rome's zone, 2-3 March): allowed; the walk from the Colosseum is still unknown.
    refused(await h.edit(owner, p, 2, { listId: T1 }), "checks_required", { suggestionIds: [p] });
    ok(await h.edit(owner, p, 2, { listId: T1 }, { acknowledgeChecks: true }));
    assert.deepEqual([(await h.draft(p)).list_id, (await h.draft(p)).revision], [T1, 3]);
  } finally { await h.db.close(); }
});

// ---------- local trips ----------

const LT = "6a1c2b3d-0000-4000-8000-00000000bb01", LS = "6a1c2b3d-0000-4000-8000-00000000bb02";
const BATH = { spa: [51.3811, -2.359], baths: [51.3812, -2.3597] };
const LOCAL = {
  nodes: [{ id: LT, parentId: null, name: "Home", zone: null, startDate: null, endDate: null, place: null },
    { id: LS, parentId: LT, name: "Bath", zone: "Europe/London", startDate: "2027-05-01", endDate: "2027-05-03",
      place: { name: "Bath", address: null, lat: 51.38, lng: -2.36, tz: "Europe/London" } }],
  plans: [{ id: "6a1c2b3d-0000-4000-8000-00000000bb03", listId: LS, name: "Spa", dayDate: "2027-05-01", startAt: "2027-05-01T10:00:00Z",
    endAt: "2027-05-01T11:00:00Z", durationMinutes: null, place: { name: "Thermae Bath Spa", address: null, lat: BATH.spa[0], lng: BATH.spa[1], tz: "Europe/London" },
    travelMode: "walk", booked: false }],
};

test("a local trip's accept and edit are checked against the posted snapshot, return item ids and write no plan", async () => {
  const stub = appleStub({ eta: () => 300 });
  const h = await decideFixture(stub, { plan: false });
  try {
    const local = (start, end, place = BATH.baths) => ({ trip_id: LT, mode: "local", owner_user_id: editor, list_id: LS, zone: "Europe/London",
      name: "Roman Baths", day_date: "2027-05-01", start_at: `2027-05-01T${start}:00Z`, end_at: `2027-05-01T${end}:00Z`,
      place_name: "Roman Baths", place_lat: place[0], place_lng: place[1], place_tz: "Europe/London" });
    const [clash, fine] = await h.seedDrafts(local("10:30", "11:30"), local("12:00", "13:00"));
    const send = (body, snapshot = LOCAL) => h.send(editor, { tripId: LT, ...body, ...(snapshot ? { localSnapshot: snapshot } : {}) });
    refused(await send({ op: "accept", items: [item(fine)] }, null), "snapshot_required");
    conflicts(await send({ op: "accept", items: [item(clash), item(fine)] }), [[clash, "overlap"]]);
    const before = await h.plans();
    const body = ok(await send({ op: "accept", items: [item(fine)] }));
    assert.match(body.acceptedItemIds[fine], /^[0-9a-f-]{36}$/);
    assert.equal(body.mode, "local");
    assert.deepEqual(await h.plans(), before, "the app inserts it");
    assert.ok(legs(stub).length === 1 && stub.on("/v1/etas")[0].params.origin === "51.3811,-2.359");
    // Without the Spa in the upload, the clash is no clash: the posted snapshot is the trip.
    ok(await send({ op: "edit", suggestionId: clash, revision: 1, changes: { name: "Baths" } }));
    conflicts(await send({ op: "edit", suggestionId: clash, revision: 1, changes: { dayDate: "2027-05-01", startAt: "2027-05-01T10:15:00Z", endAt: "2027-05-01T10:45:00Z" } }),
      [[clash, "overlap"]]);
    ok(await send({ op: "edit", suggestionId: clash, revision: 1, changes: { dayDate: "2027-05-01", startAt: "2027-05-01T10:15:00Z", endAt: "2027-05-01T10:45:00Z" } },
      { ...LOCAL, plans: [] }));
    assert.equal((await h.draft(clash)).revision, 2);
    // Someone else's local drafts under the same trip id are not theirs.
    refused(await h.send(stranger, { op: "accept", tripId: LT, items: [item(clash)], localSnapshot: LOCAL }), "forbidden");
  } finally { await h.db.close(); }
});

// ---------- authorisation ----------

test("edge decision matrix through the handler and SQL: editors, viewers, strangers and removed or deleting admins get 403 for accept and edit, even with forged ids", async () => {
  const stub = apple();
  const h = await decideFixture(stub);
  try {
    const [a] = await h.seedDrafts(draftAt("borghese", "10:30", "11:30"));
    const [theirs] = await h.seedDrafts({ trip_id: XR, list_id: XS, zone: "Europe/Madrid", name: "Prado" });
    const REFUSED = { editor: "forbidden", viewer: "forbidden", stranger: "forbidden", other: "forbidden", removed: "forbidden", deleting: "account_unavailable" };
    // Anyone not on R names their own local trip of that id (F1 review L1): with their own upload, R's draft isn't
    // theirs (forbidden, as for an id that doesn't exist); without one, their trip can't be checked at all.
    const OUTSIDERS = new Set(["stranger", "other", "removed"]);
    const theirsOfR = { nodes: [{ id: R, parentId: null, name: "Italy", zone: null, startDate: null, endDate: null, place: null }], plans: [] };
    for (const [name, uid] of ACTORS.filter(([n]) => REFUSED[n])) {
      const upload = OUTSIDERS.has(name) ? { localSnapshot: theirsOfR } : {};
      refused(await h.accept(uid, [item(a)], { acknowledgeChecks: true, ...upload }), REFUSED[name]);
      refused(await h.edit(uid, a, 1, times("10:45", "11:45"), { acknowledgeChecks: true, ...upload }), REFUSED[name]);
      refused(await h.edit(uid, a, 1, { name: "Mine now" }, upload), REFUSED[name]);
      if (OUTSIDERS.has(name)) refused(await h.accept(uid, [item(a)], { acknowledgeChecks: true }), "snapshot_required");
    }
    // An admin with another trip's draft, an unknown id, or a mix: forbidden for the whole call.
    for (const ids of [[theirs], [randomUUID()], [a, theirs]]) {
      refused(await h.accept(tripAdmin, ids.map(x => item(x)), { acknowledgeChecks: true }), "forbidden");
    }
    refused(await h.edit(tripAdmin, theirs, 1, { name: "Ours" }), "forbidden");
    refused(await h.edit(other, theirs, 1, { name: "Ours" }, { localSnapshot: theirsOfR }), "forbidden", undefined);
    assert.deepEqual([(await h.draft(a)).status, (await h.draft(a)).revision, stub.calls.length], ["suggested", 1, 0]);
    // A demoted admin loses it at once.
    await h.as(owner, "UPDATE list_shares SET role='viewer' WHERE list_id=$1 AND user_id=$2", [R, tripAdmin]);
    refused(await h.accept(tripAdmin, [item(a)]), "forbidden");
  } finally { await h.db.close(); }
});

// ---------- end to end ----------

test("end to end: consent, questions, generate and accept on a shared trip with stubbed Anthropic and Apple make ordinary plans and change no other plan", async () => {
  const stub = appleStub({ search: q => ({ "Galleria Borghese Rome": [applePlace("Galleria Borghese", ...SPOT.borghese, { id: "IBORGHESE" })],
    "Pantheon Rome": [applePlace("Pantheon", ...SPOT.pantheon, { id: "IPANTHEON" })] })[q] ?? [], eta: () => 600 });
  const model = anthropicStub(claudeMessage({ activities: [activity(0), activity(0, { name: "Pantheon", query: "Pantheon Rome" }),
    activity(0, { name: "Secret Garden", query: "Secret Garden Rome" })] }));
  const h = await decideFixture(stub, { generator: stubbedGenerator(model) });
  try {
    const prefs = { interests: ["culture"], transport: ["walk"], pace: "balanced", budget: "medium", startHour: 9, endHour: 18, maxWalkMinutes: 120,
      avoid: [], needs: { children: false, stepFree: false, meals: false } };
    const run = ok(await h.send(owner, { op: "consent", tripId: R, mode: "once" })).run.id;
    ok(await h.send(owner, { op: "questions", tripId: R, runId: run, scope: { listIds: [S1], days: [D] } }));
    assert.equal((await h.send(owner, { op: "generate", tripId: R, runId: run, preferences: prefs })).status, 202);
    await h.settle();
    const state = (await h.state(owner)).data;
    const drafts = state.suggestions.filter(s => s.status === "suggested");
    assert.deepEqual(drafts.map(s => [s.name, s.place?.mapsId ?? null, s.startAt !== null, s.validation]).sort(),
      [["Galleria Borghese", "IBORGHESE", true, "current"], ["Pantheon", "IPANTHEON", true, "current"], ["Secret Garden", null, false, "needs_checking"]]);
    const before = await h.plans();
    const body = ok(await h.send(tripAdmin, { op: "accept", tripId: R, items: drafts.map(s => item(s.id, s.revision)) }));
    const after = await h.plans();
    assert.equal(after.length, before.length + 3);
    assert.deepEqual(after.filter(p => before.some(q => q.id === p.id)), before);
    for (const s of drafts) {
      const plan = after.find(p => p.id === body.acceptedItemIds[s.id]);
      assert.deepEqual([plan.name, plan.list_id, plan.start_at?.toISOString().replace(".000Z", "Z") ?? null, plan.user_id],
        [s.name, S1, s.startAt, tripAdmin]);
    }
  } finally { await h.db.close(); }
});

// ---------- the checks alone ----------

test("the checks alone agree with SQL's hard rules and the contract's edit rules", () => {
  const snapshot = { nodes: [{ id: "r", parentId: null, name: "Italy", zone: null, startDate: null, endDate: null, place: null },
    { id: "s", parentId: "r", name: "Rome", zone: "Europe/Rome", startDate: "2027-03-01", endDate: "2027-03-04", place: null }],
  plans: [{ id: "p", listId: "s", name: "Hotel", dayDate: null, startAt: "2027-03-01T14:00:00Z", endAt: "2027-03-04T10:00:00Z", durationMinutes: null,
    place: null, travelMode: null, booked: false }] };
  const at = (start, end, day = D) => ({ listId: "s", dayDate: day, startAt: start && `${day}T${start}:00Z`, endAt: end && `${day}T${end}:00Z` });
  // A stay blocks nothing; ending at local midnight is inside the day, a minute later isn't; the stop's days only.
  assert.equal(hardConflict(snapshot, at("10:00", "11:00"), []), null);
  assert.equal(hardConflict(snapshot, at("22:00", "23:00"), []), null);
  assert.equal(hardConflict(snapshot, { ...at("22:00", null), endAt: "2027-03-02T23:01:00Z" }, []), "outside_stop");
  assert.equal(hardConflict(snapshot, at("23:30", "23:45"), []), "outside_stop", "00:30 local is the next day");
  assert.equal(hardConflict(snapshot, at(null, null, "2027-03-05"), []), "outside_stop");
  assert.equal(hardConflict(snapshot, { ...at("10:00", "11:00"), listId: "gone" }, []), "stop_gone");
  assert.equal(hardConflict(snapshot, at("10:00", "11:00"), [{ s: Date.parse(`${D}T11:00:00Z`), e: Date.parse(`${D}T12:00:00Z`) }]), null, "touching is fine");
  assert.equal(hardConflict(snapshot, at("10:00", "11:00"), [{ s: Date.parse(`${D}T10:59:00Z`), e: Date.parse(`${D}T12:00:00Z`) }]), "overlap");
  // Edits: the transport follows the mode; materiality by value.
  const d = { id: "d", revision: 1, status: "suggested", listId: "s", dayDate: D, startAt: `${D}T10:00:00Z`, endAt: `${D}T11:00:00Z`, place: null,
    travelMode: "walk", transport: "walk" };
  assert.deepEqual([edited(d, { travelMode: "drive" }).transport, edited({ ...d, transport: "taxi" }, { travelMode: "drive" }).transport,
    edited({ ...d, transport: "car" }, { travelMode: "transit" }).transport], ["car", "taxi", "transit"]);
  assert.equal(material(d, edited(d, { name: "x", dayDate: D, startAt: `${D}T10:00:00Z`, endAt: `${D}T11:00:00Z` })), false);
  assert.equal(material(d, edited(d, { listId: "s" })), false);
  assert.equal(material(d, edited(d, { travelMode: "transit" })), true);
  // A timed draft with no place and no neighbour: unverified; an idea: nothing to check.
  assert.deepEqual(checkAccept(snapshot, [{ draft: d, seen: 1 }], {}), { conflicts: [], unverified: ["d"], missing: [] });
  assert.deepEqual(checkAccept(snapshot, [{ draft: { ...d, startAt: null, endAt: null }, seen: 1 }], {}), { conflicts: [], unverified: [], missing: [] });
  // A known route that fits makes an edit current; the route is keyed as the scheduler keys it.
  const placed = { ...snapshot, plans: [...snapshot.plans, { id: "q", listId: "s", name: "Lunch", dayDate: D, startAt: `${D}T08:00:00Z`, endAt: `${D}T09:00:00Z`,
    durationMinutes: null, place: { name: "A", address: null, lat: 41.9, lng: 12.5, tz: null }, travelMode: null, booked: false }] };
  const there = { ...d, place: { name: "B", address: null, lat: 41.91, lng: 12.5, tz: null, mapsId: null } };
  const routes = { [routeKey("walk", { lat: 41.9, lng: 12.5 }, { lat: 41.91, lng: 12.5 })]: 20 };
  const e = checkEdit(placed, there, 1, times("09:40", "10:40"), routes, "2026-12-16T12:00:00Z");
  assert.deepEqual([e.material, e.conflicts, e.unverified, e.checks], [true, [], [], { validation: "current", travelMinutes: 20, routeSource: "apple",
    routeCheckedAt: "2026-12-16T12:00:00Z" }]);
  assert.deepEqual(checkEdit(placed, there, 1, times("09:30", "10:30"), routes, "x").conflicts, [{ suggestionId: "d", reason: "travel" }]);
  // Parking (a car) and pickup (a taxi) count: 25 minutes after lunch, a 5-minute drive needs 15 + 5 + 10.
  const A = { lat: 41.9, lng: 12.5 }, B = { lat: 41.91, lng: 12.5 };
  const both = { [routeKey("drive", A, B)]: 5, [routeKey("walk", A, B)]: 5, [routeKey("walk", B, A)]: 20 };
  const slot = (start, end) => ({ dayDate: D, startAt: `${D}T${start}:00Z`, endAt: `${D}T${end}:00Z` });
  for (const transport of ["car", "taxi"]) {
    assert.deepEqual(checkAccept(placed, [{ draft: { ...there, ...slot("09:25", "10:25"), travelMode: "drive", transport }, seen: 1 }], both).conflicts,
      [{ suggestionId: "d", reason: "travel" }], transport);
  }
  assert.deepEqual(checkAccept(placed, [{ draft: { ...there, ...slot("09:25", "10:25") }, seen: 1 }], both), { conflicts: [], unverified: [], missing: [] });
  // The leg out counts Apple's time too: dinner 30 minutes after the draft, a 20-minute walk away, plus its 15.
  const dinner = { ...placed, plans: [...placed.plans, { ...placed.plans[1], id: "r", name: "Dinner", startAt: `${D}T11:00:00Z`, endAt: `${D}T12:00:00Z` }] };
  assert.deepEqual(checkAccept(dinner, [{ draft: { ...there, ...slot("10:00", "10:30") }, seen: 1 }], both).conflicts, [{ suggestionId: "d", reason: "travel" }]);
  assert.deepEqual(checkAccept(dinner, [{ draft: { ...there, ...slot("09:40", "10:25") }, seen: 1 }], both).conflicts, []);
  // Asked for once: the legs Apple lacks come back as missing, then the answer decides.
  assert.deepEqual(checkAccept(dinner, [{ draft: { ...there, ...slot("09:40", "10:25") }, seen: 1 }], {}).missing, [{ mode: "walk", from: A, to: B }, { mode: "walk", from: B, to: A }]);
  // The travel time an edit stores is at most 600 minutes (the column's bound), even when Apple's leg in is longer.
  const far = { nodes: snapshot.nodes.map(n => n.id === "s" ? { ...n, place: { name: "Base", address: null, lat: A.lat, lng: A.lng, tz: null } } : n), plans: [] };
  const long = checkEdit(far, there, 1, times("20:00", "21:00"), { [routeKey("walk", A, B)]: 700 }, "x");
  assert.deepEqual([long.checks.travelMinutes, long.checks.validation], [600, "current"]);
});

test("the Edge's hard rules agree with SQL's clearlist_trip_ai_conflict on generated trips: zones, DST, midnight, stays, unknown ends, other stops and the batch", async () => {
  const h = await edgeFixture();
  try {
    const sql = async (snapshot, p, taken) => (await h.db.query(
      `SELECT public.clearlist_trip_ai_conflict($1::jsonb, $2::uuid, $3::date, $4::timestamptz, $5::timestamptz,
        ${taken.length ? `ARRAY[${taken.map(t => `tstzrange('${new Date(t.s).toISOString()}', '${new Date(t.e).toISOString()}')`).join(",")}]` : "'{}'"}::tstzrange[]) AS r`,
      [JSON.stringify(snapshot), p.listId, p.dayDate, p.startAt, p.endAt])).rows[0].r;
    let seed = 20261216;
    const rnd = () => { seed = (seed * 1103515245 + 12345) % 2147483648; return seed / 2147483648; };
    const pick = xs => xs[Math.floor(rnd() * xs.length)];
    const id = n => `5d000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
    const zones = ["Europe/Paris", "America/New_York", "Asia/Kolkata", "UTC", "Europe/Paris", "UTC", null, "Mars/Olympus"];
    const iso = ms => new Date(ms).toISOString().replace(".000Z", "Z");
    const reasons = {};
    for (let n = 0; n < 400; n++) {
      const first = pick(["2027-03-12", "2027-03-27", "2027-10-30", "2027-11-06"]);
      const days = [first, new Date(Date.parse(first) + 86_400_000).toISOString().slice(0, 10), new Date(Date.parse(first) + 2 * 86_400_000).toISOString().slice(0, 10)];
      const nodes = [0, 1].map(i => { const zone = pick(zones); return { id: id(i + 1), parentId: null, name: `s${i}`, zone,
        startDate: zone ? days[i] : null, endDate: zone ? days[i + 1] : null, place: null }; });
      const base = Date.parse(`${days[1]}T00:00:00Z`);
      const plans = Array.from({ length: Math.floor(rnd() * 6) }, (_, i) => {
        const s = base + Math.floor(rnd() * 96 - 24) * 30 * 60_000;
        const shape = pick(["end", "duration", "none", "zero", "stay", "nostart"]);
        return { id: id(100 + i), listId: pick(nodes).id, name: "p", dayDate: null, startAt: shape === "nostart" ? null : iso(s),
          endAt: shape === "end" ? iso(s + Math.floor(rnd() * 8 + 1) * 30 * 60_000) : shape === "zero" ? iso(s) : shape === "stay" ? iso(s + 13 * 3_600_000) : null,
          durationMinutes: shape === "duration" ? Math.floor(rnd() * 6 + 1) * 30 : null, place: null, travelMode: null, booked: false };
      });
      const snapshot = { nodes, plans };
      const taken = rnd() < 0.5 ? [] : [{ s: base + Math.floor(rnd() * 48) * 30 * 60_000, e: 0 }].map(t => ({ ...t, e: t.s + 60 * 60_000 }));
      const s = base + Math.floor(rnd() * 96 - 24) * 15 * 60_000;
      const timed = rnd() < 0.85;
      const p = { listId: rnd() < 0.1 ? id(99) : pick(nodes).id, dayDate: rnd() < 0.1 ? null : rnd() < 0.7 ? days[1] : pick(days),
        startAt: timed ? iso(s) : null, endAt: timed ? iso(s + Math.floor(rnd() * 8 + 1) * 15 * 60_000) : null };
      if (p.dayDate === null && timed) continue;
      const mine = hardConflict(snapshot, p, taken);
      assert.equal(mine, await sql(snapshot, p, taken), `${n}: ${JSON.stringify({ p, taken, plans, nodes: nodes.map(x => [x.zone, x.startDate, x.endDate]) })}`);
      reasons[mine] = (reasons[mine] ?? 0) + 1;
    }
    for (const r of ["null", "stop_gone", "outside_stop", "overlap"]) assert.ok(reasons[r] >= 5, `${r}: ${JSON.stringify(reasons)}`);
  } finally { await h.db.close(); }
});

test("clearlist_trip_ai_drafts: the drafts in the order asked, a gone stop's too; only the trip's managers, only their own drafts, sane arguments", async () => {
  const h = await edgeFixture();
  try {
    const [a, b] = await h.seedDrafts(draftAt("borghese", "10:30", "11:30"), { name: "Idea", list_id: XS });
    const [theirs] = await h.seedDrafts({ trip_id: XR, list_id: XS, zone: "Europe/Madrid", name: "Prado" });
    const call = async (actor, ids, trip = R) => {
      try { return { ok: true, data: await h.serviceCall("clearlist_trip_ai_drafts", { p_actor: actor, p_trip: trip, p_ids: `{${ids.join(",")}}` }) }; }
      catch (e) { return { ok: false, code: e.code, hint: e.hint }; }
    };
    const r = await call(tripAdmin, [b, a]);
    assert.deepEqual(r.data.map(d => d.id), [b, a]);
    assert.deepEqual(r.data[1], { id: a, revision: 1, status: "suggested", listId: S1, dayDate: D, startAt: `${D}T10:30:00Z`, endAt: `${D}T11:30:00Z`,
      place: { name: "Galleria Borghese", address: null, lat: 41.9142, lng: 12.4922, tz: "Europe/Rome", mapsId: "Iborghese" }, travelMode: "walk", transport: "walk" });
    assert.deepEqual([r.data[0].listId, r.data[0].place, r.data[0].startAt], [XS, null, null]);
    for (const [actor, ids, code, hint] of [[editor, [a], "42501", "forbidden"], [stranger, [a], "42501", "forbidden"], [tripAdmin, [theirs], "42501", "forbidden"],
      [tripAdmin, [a, randomUUID()], "42501", "forbidden"], [tripAdmin, [], "22023", "invalid_request"], [tripAdmin, [a, a], "22023", "invalid_request"],
      [tripAdmin, Array.from({ length: 25 }, () => randomUUID()), "22023", "invalid_request"]]) {
      const x = await call(actor, ids);
      assert.deepEqual([x.ok, x.code, x.hint], [false, code, hint], JSON.stringify(ids));
    }
    assert.deepEqual((await call(other, [theirs], XR)).data.map(d => d.id), [theirs]);
  } finally { await h.db.close(); }
});
