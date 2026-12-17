import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import test from "node:test";
import {
  ACTORS, ADMINS_ONLY, editor, id, INVALID, NOT_MEMBER, other, owner, P, p1, pending, PS, pT, R, removed, S1, S2, stranger, T1,
  tripAdmin, tripAiFixture, viewer, XR, XS,
} from "./trip-ai-fixture.mjs";
import { patch, sqlForPglite } from "./schema-fixture.mjs";

// AI trip snapshots, consent sessions, quotas and the run lifecycle
// (20261216150000_trip_ai, part 3; the AI trips plan's batch B2a; contract
// android/docs/API_CONTRACT.md §2.16). Olive owns trip R: Italy (dates, no
// place), stops S1 Rome and S2 Florence (Europe/Rome), S1's sub-stop T1
// Trastevere (a place without a zone). Ada is an admin, Eddie an editor, Vera a
// viewer, Pat an admin being deleted; Remy was removed; Sam is on nothing.

const VECTORS = JSON.parse(await readFile(new URL("../../ios/ClearlistTests/TripAISnapshotVectors.json", import.meta.url), "utf8"));
const SCOPE = { listIds: [S1], days: ["2027-03-02"] };
const PREFS = { interests: ["food", "culture"], transport: ["walk"], pace: "balanced", budget: "medium", startHour: 9, endHour: 18,
  maxWalkMinutes: 60, avoid: [], needs: { children: false, stepFree: false, meals: true } };
const USAGE = { model: "claude-sonnet-5-5", inputTokens: 1200, outputTokens: 800, latencyMs: 15000, appleCalls: 9 };
const ROW = { listId: S1, name: "Galleria Borghese", category: "culture", zone: "Europe/Rome", reason: "Bernini's sculptures",
  travelMode: "walk", transport: "walk", validation: "current", dayDate: "2027-03-02", startAt: "2027-03-02T09:00:00Z",
  endAt: "2027-03-02T11:00:00Z", place: { name: "Galleria Borghese", address: "Piazzale Scipione Borghese 5", lat: 41.9142, lng: 12.4922,
    tz: "Europe/Rome", mapsId: "I5E7A" }, travelMinutes: 14, routeSource: "apple", routeCheckedAt: "2026-12-16T10:00:00Z" };
const refused = (r, code, hint, message) => {
  assert.equal(r.ok, false, JSON.stringify(r));
  assert.equal(r.code, code, JSON.stringify(r));
  if (hint !== undefined) assert.equal(r.hint, hint, JSON.stringify(r));
  if (message instanceof RegExp) assert.match(r.message, message); else if (message !== undefined) assert.equal(r.message, message);
};
const near = (actual, expected, slack = 5) => assert.ok(Math.abs(actual - expected) <= slack, `${actual} ≈ ${expected}`);

async function runsFixture() {
  const f = await tripAiFixture();
  await f.db.exec("UPDATE clearlist_trip_ai_settings SET generation='on'");
  /** A service-role call: {ok, data} or {ok: false, code, hint, detail, message}. */
  const svc = async (fn, args) => {
    try { return { ok: true, data: await f.serviceCall(fn, args) }; } catch (e) {
      return { ok: false, code: e.code, hint: e.hint ?? null, detail: e.detail ? JSON.parse(e.detail) : null, message: e.message };
    }
  };
  const prepare = (actor, trip = R, local = null) => svc("clearlist_trip_ai_prepare", { p_actor: actor, p_trip: trip, p_local: local === null ? null : JSON.stringify(local) });
  const open = (actor, consent = "once", trip = R) => svc("clearlist_trip_ai_open_run", { p_actor: actor, p_trip: trip, p_consent: consent });
  const scope = (actor, run, sc = SCOPE, trip = R, local = null) => svc("clearlist_trip_ai_set_scope", { p_actor: actor, p_trip: trip, p_run: run,
    p_scope: JSON.stringify(sc), p_local: local === null ? null : JSON.stringify(local) });
  const hashOf = async (trip = R) => (await f.db.query("SELECT clearlist_trip_ai_hash(clearlist_trip_ai_snapshot($1)) AS h", [trip])).rows[0].h;
  const begin = async (actor, run, { trip = R, prefs = PREFS, replace = [], hash } = {}) => svc("clearlist_trip_ai_begin", { p_actor: actor,
    p_trip: trip, p_run: run, p_preferences: JSON.stringify(prefs), p_replace: `{${replace.join(",")}}`, p_snapshot_hash: hash ?? await hashOf(trip) });
  const checkpoint = (run, stage) => f.serviceCall("clearlist_trip_ai_checkpoint", { p_run: run, p_stage: stage });
  const publish = async (run, rows, { hash, usage = USAGE, trip = R } = {}) => svc("clearlist_trip_ai_publish", { p_run: run,
    p_snapshot_hash: hash ?? await hashOf(trip), p_rows: JSON.stringify(rows), p_usage: JSON.stringify(usage) });
  const fail = (run, code, usage = null) => svc("clearlist_trip_ai_fail", { p_run: run, p_code: code, p_usage: usage === null ? null : JSON.stringify(usage) });
  const cancel = (actor, run, trip = R) => svc("clearlist_trip_ai_cancel", { p_actor: actor, p_trip: trip, p_run: run });
  /** Consent and scope for [actor] on [trip]; the questionnaire run's id. */
  const session = async (actor = owner, { consent = "once", trip = R, sc = SCOPE, local = null } = {}) => {
    const o = await open(actor, consent, trip);
    assert.equal(o.ok, true, JSON.stringify(o));
    const rid = o.data.run.id;
    const s = await scope(actor, rid, sc, trip, local);
    assert.equal(s.ok, true, JSON.stringify(s));
    return rid;
  };
  /** A generating run of [actor] on R. */
  const generating = async (actor = owner, opts = {}) => {
    const rid = await session(actor, opts);
    const b = await begin(actor, rid, opts);
    assert.equal(b.data?.allowed, true, JSON.stringify(b));
    return rid;
  };
  const run = async rid => (await f.db.query("SELECT status, stage, error_code, attempts, usage_id, model, input_tokens, apple_calls FROM trip_ai_runs WHERE id=$1", [rid])).rows[0];
  const usage = async (where = "true", params = []) => (await f.db.query(`SELECT user_id, success, error_code, model, input_tokens, output_tokens, latency_ms
    FROM clearlist_api_usage WHERE endpoint='trip-ai-generation' AND ${where} ORDER BY called_at, id`, params)).rows;
  /** [n] generation usage rows for [uid], [ago] before now, as success (true), refunded (false) or PENDING ("pending"). */
  const seedUsage = (uid, n, ago, kind = true) => f.db.query(`INSERT INTO clearlist_api_usage(user_id, endpoint, success, error_code, called_at)
    SELECT $1, 'trip-ai-generation', $2, $3, now() - $4::interval FROM generate_series(1, $5)`,
    [uid, kind !== false, kind === "pending" ? "PENDING" : kind === false ? "provider_unavailable" : null, ago, n]);
  return { ...f, svc, prepare, open, scope, hashOf, begin, checkpoint, publish, fail, cancel, session, generating, run, usage, seedUsage };
}

/** Writes a vector case's lists and plans as the apps would have synced them. */
async function loadVector(f, c) {
  for (const l of c.lists) {
    const pl = l.place ?? {};
    await f.db.query(`INSERT INTO grocery_lists(id, user_id, name, layout, parent_list_id, sort_order_in_parent, is_archived, archive_reason,
        event_at, event_end_at, event_place, place_name, place_address, place_lat, place_lng, place_maps_id, place_tz, deleted_at)
      VALUES ($1, $2, $3, 'itinerary', $4, $5, $6, $7, $8, $9, $10, $10, $11, $12, $13, $14, $15, CASE WHEN $16 THEN now() END)`,
    [l.id, owner, l.name, l.parentId, l.parentId ? 0 : null, l.parentId !== null, l.parentId ? "In a trip" : null, l.eventAt, l.eventEndAt,
      pl.name ?? null, pl.address ?? null, pl.lat ?? null, pl.lng ?? null, pl.mapsId ?? null, pl.tz ?? null, l.deleted]);
  }
  for (const p of c.plans) {
    const pl = p.place ?? {};
    await f.db.query(`INSERT INTO list_items(id, list_id, user_id, name, day_date, start_at, end_at, duration_minutes, place_name, place_address,
        place_lat, place_lng, place_maps_id, place_tz, travel_mode_to_next, booking_ref, notes, cost_minor, currency, link, assignee_name,
        is_checked, crossed_out_at, deleted_at)
      VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13, $14, $15, $16, $17, $18, $19, $20, $21, $22,
        CASE WHEN $23 THEN now() END, CASE WHEN $24 THEN now() END)`,
    [p.id, p.listId, owner, p.name, p.dayDate, p.startAt, p.endAt, p.durationMinutes, pl.name ?? null, pl.address ?? null, pl.lat ?? null,
      pl.lng ?? null, pl.mapsId ?? null, pl.tz ?? null, p.travelMode, p.bookingRef, p.notes, p.costMinor, p.currency, p.link, p.assigneeName,
      p.checked, p.crossedOut, p.deleted]);
  }
}

test("the snapshot of each vector trip equals the expected JSON", async () => {
  const f = await runsFixture();
  try {
    assert.ok(VECTORS.cases.length >= 8 && VECTORS.cases.length <= 12, `${VECTORS.cases.length} cases`);
    for (const c of VECTORS.cases) {
      await loadVector(f, c);
      const snap = (await f.db.query("SELECT clearlist_trip_ai_snapshot($1) AS s", [c.trip])).rows[0].s;
      assert.deepEqual(snap, c.expected, c.name);
      // Nodes and plans come in id order, so identical trips hash identically.
      for (const kind of ["nodes", "plans"]) assert.deepEqual(snap[kind].map(x => x.id), snap[kind].map(x => x.id).sort(), `${c.name} ${kind}`);
    }
    // Every expected key set is the contract's, in every case.
    const nodeKeys = ["endDate", "id", "name", "parentId", "place", "startDate", "zone"];
    const planKeys = ["booked", "dayDate", "durationMinutes", "endAt", "id", "listId", "name", "place", "startAt", "travelMode"];
    for (const c of VECTORS.cases) {
      for (const n of c.expected.nodes) assert.deepEqual(Object.keys(n).sort(), nodeKeys, c.name);
      for (const p of c.expected.plans) assert.deepEqual(Object.keys(p).sort(), planKeys, c.name);
    }
  } finally { await f.db.close(); }
});

test("the snapshot never contains notes, booking references, costs, links, assignees, attribution, member names or other trips", async () => {
  const f = await runsFixture();
  try {
    await f.db.query(`UPDATE list_items SET notes='SECRET-NOTE', booking_ref='SECRET-REF', cost_minor=987654, currency='EUR',
      link='https://secret.example/booking', assignee_id=$2, start_at='2027-03-02T09:00:00Z', day_date='2027-03-02' WHERE id=$1`, [pT, editor]);
    await f.db.query("UPDATE list_items SET added_by='Olive Attribution' WHERE id=$1", [p1]);
    const snap = (await f.db.query("SELECT clearlist_trip_ai_snapshot($1) AS s", [R])).rows[0].s;
    const text = JSON.stringify(snap);
    for (const secret of ["SECRET-NOTE", "SECRET-REF", "987654", "secret.example", "Eddie", "Vera", "Ada", "Pat", "Olive", "@example.test",
      "Prado", "Spain", "Madrid", XR, XS, owner, editor, viewer, tripAdmin, pending]) {
      assert.ok(!text.includes(secret), secret);
    }
    assert.equal(snap.plans.find(p => p.id === pT).booked, true);
    assert.deepEqual(snap.nodes.map(n => n.id), [R, S1, S2, T1]);
    assert.deepEqual(snap.plans.map(p => p.listId).sort(), [R, S1, S2, T1].sort());
    const keys = o => Object.keys(o).sort().join(",");
    assert.deepEqual([...new Set(snap.nodes.map(keys))], ["endDate,id,name,parentId,place,startDate,zone"]);
    assert.deepEqual([...new Set(snap.plans.map(keys))], ["booked,dayDate,durationMinutes,endAt,id,listId,name,place,startAt,travelMode"]);
  } finally { await f.db.close(); }
});

test("zones inherit from parent and root; a node without one has null days and makes prepare report it incomplete", async () => {
  const f = await runsFixture();
  try {
    const nodes = async () => Object.fromEntries((await f.prepare(owner)).data.snapshot.nodes.map(n => [n.id, [n.zone, n.startDate, n.endDate]]));
    // Italy has dates but no place anywhere above it: no zone, no days. Trastevere's place has no zone: Rome's.
    assert.deepEqual(await nodes(), { [R]: [null, null, null], [S1]: ["Europe/Rome", "2027-03-01", "2027-03-04"],
      [S2]: ["Europe/Rome", "2027-03-04", "2027-03-07"], [T1]: ["Europe/Rome", "2027-03-02", "2027-03-03"] });
    assert.deepEqual((await f.prepare(owner)).data.incomplete, [R]);
    // Choosing the root: trip_incomplete, naming it.
    const rid = (await f.open(owner)).data.run.id;
    const r = await f.scope(owner, rid, { listIds: [R, S1], days: ["2027-03-02"] });
    refused(r, "22023", "trip_incomplete");
    assert.deepEqual(r.detail, { listIds: [R] });
    // Italy gets a place: its zone reaches Florence once Florence loses its own.
    await f.db.query("UPDATE grocery_lists SET event_place='Milan', place_name='Milan', place_lat=45.4642, place_lng=9.19, place_tz='Europe/Rome' WHERE id=$1", [R]);
    await f.db.query("UPDATE grocery_lists SET event_place=NULL, place_name=NULL, place_lat=NULL, place_lng=NULL, place_tz=NULL WHERE id=$1", [S2]);
    assert.deepEqual(await nodes(), { [R]: ["Europe/Rome", "2027-03-01", "2027-03-07"], [S1]: ["Europe/Rome", "2027-03-01", "2027-03-04"],
      [S2]: ["Europe/Rome", "2027-03-04", "2027-03-07"], [T1]: ["Europe/Rome", "2027-03-02", "2027-03-03"] });
    assert.deepEqual((await f.prepare(owner)).data.incomplete, []);
    // A stop without a start has no days even with a zone.
    await f.db.query("UPDATE grocery_lists SET event_at=NULL, event_end_at=NULL WHERE id=$1", [S2]);
    assert.deepEqual((await f.prepare(owner)).data.incomplete, [S2]);
  } finally { await f.db.close(); }
});

test("the hash changes with any plan time, place or stop date change and not with a note or cost change", async () => {
  const f = await runsFixture();
  try {
    let last = await f.hashOf();
    const expect = async (sql, params, changes) => {
      await f.db.query(sql, params);
      const now = await f.hashOf();
      assert.equal(now !== last, changes, sql);
      last = now;
    };
    for (const [sql, params, changes] of [
      ["UPDATE list_items SET notes='Bring cash' WHERE id=$1", [p1], false],
      ["UPDATE list_items SET cost_minor=2500, currency='EUR' WHERE id=$1", [p1], false],
      ["UPDATE list_items SET link='https://example.com/x', assignee_name='Sam' WHERE id=$1", [p1], false],
      ["UPDATE list_items SET emoji='🏛️', quantity=2 WHERE id=$1", [p1], false],
      ["UPDATE grocery_lists SET emoji='🇮🇹' WHERE id=$1", [R], false],
      ["UPDATE list_items SET start_at='2027-03-02T09:00:00Z', day_date='2027-03-02' WHERE id=$1", [p1], true],
      ["UPDATE list_items SET start_at='2027-03-02T09:30:00Z' WHERE id=$1", [p1], true],
      ["UPDATE list_items SET duration_minutes=90 WHERE id=$1", [p1], true],
      ["UPDATE list_items SET place_name='Colosseo', place_lat=41.8902, place_lng=12.4922 WHERE id=$1", [p1], true],
      ["UPDATE list_items SET booking_ref='XYZ' WHERE id=$1", [p1], true],
      ["UPDATE list_items SET booking_ref='ABC' WHERE id=$1", [p1], false],
      ["UPDATE list_items SET travel_mode_to_next='transit' WHERE id=$1", [p1], true],
      ["UPDATE grocery_lists SET event_at='2027-03-01T15:00:00Z' WHERE id=$1", [S1], false],
      ["UPDATE grocery_lists SET event_at='2027-02-28T15:00:00Z' WHERE id=$1", [S1], true],
      ["UPDATE grocery_lists SET name='Roma' WHERE id=$1", [S1], true],
      ["UPDATE list_items SET crossed_out_at=now() WHERE id=$1", [p1], true],
      ["UPDATE list_items SET deleted_at=now() WHERE id=$1", [pT], true],
    ]) await expect(sql, params, changes);
  } finally { await f.db.close(); }
});

test("prepare matrix: managers get the snapshot; members get forbidden; anyone not on the trip, as for an unshared or unknown trip, their own local trip; a stop id is invalid", async () => {
  const f = await runsFixture();
  try {
    // Not on R: their own local trip of that id, which needs their upload and never reads R (F1 review L1).
    const expected = { editor: ["42501", "forbidden", ADMINS_ONLY], viewer: ["42501", "forbidden", ADMINS_ONLY],
      stranger: ["22023", "snapshot_required"], other: ["22023", "snapshot_required"], removed: ["22023", "snapshot_required"],
      deleting: ["42501", "account_unavailable", NOT_MEMBER] };
    for (const [name, uid] of ACTORS.filter(([n]) => n !== "anon")) {
      const r = await f.prepare(uid);
      if (expected[name]) { refused(r, ...expected[name]); continue; }
      assert.equal(r.data.mode, "shared", name);
      assert.equal(r.data.hash, await f.hashOf(), name);
      assert.deepEqual(r.data.snapshot, (await f.db.query("SELECT clearlist_trip_ai_snapshot($1) AS s", [R])).rows[0].s);
    }
    // A shared trip never takes an upload; a local one needs it.
    const local = { nodes: [{ id: P, parentId: null, name: "Lisbon", startDate: "2027-06-10", endDate: "2027-06-12", zone: "Europe/Lisbon", place: null }], plans: [] };
    refused(await f.prepare(owner, R, local), "22023", "snapshot_not_allowed");
    for (const [uid, trip] of [[owner, P], [stranger, P], [editor, randomUUID()], [stranger, R], [removed, R], [other, PS]]) {
      refused(await f.prepare(uid, trip), "22023", "snapshot_required");
      const r = (await f.prepare(uid, trip, local)).data;
      assert.deepEqual([r.mode, r.snapshot, r.incomplete], ["local", local, []]);
      assert.equal(r.hash, (await f.db.query("SELECT clearlist_trip_ai_hash($1::jsonb) AS h", [JSON.stringify(local)])).rows[0].h);
    }
    // Stops and lists that aren't trips.
    for (const list of [S1, T1, PS]) refused(await f.prepare(owner, list), "22023", "invalid_request");
    // Clients can't call it.
    const r = await f.call(owner, "clearlist_trip_ai_prepare", { p_actor: owner, p_trip: R, p_local: null });
    refused(r, "42501", undefined, /permission denied for function clearlist_trip_ai_prepare/);
  } finally { await f.db.close(); }
});

test("once sessions expire after 30 minutes; always consent persists per user and trip and survives a later once session; revoke ends both", async () => {
  const f = await runsFixture();
  try {
    const once = (await f.open(owner)).data.run;
    assert.deepEqual([once.status, once.mine, once.scope], ["questions", true, null]);
    near(Date.parse(once.consentExpiresAt) - Date.now(), 30 * 60000, 5000);
    // Half an hour later the questionnaire has expired: no scope, no generation.
    await f.db.query("UPDATE trip_ai_runs SET consent_expires_at = now() - interval '1 second' WHERE id=$1", [once.id]);
    assert.equal((await f.state(owner)).data.run.status, "expired");
    refused(await f.scope(owner, once.id), "42501", "consent_required");
    // Always: stored for Olive on R only.
    const always = (await f.open(owner, "always")).data;
    assert.equal(always.consent.always, true);
    assert.equal((await f.state(tripAdmin)).data.consent.always, false);
    assert.equal((await f.state(owner, P)).data.consent.always, false);
    // Her earlier questionnaire on R expired when the new session started.
    assert.equal((await f.run(once.id)).status, "expired");
    // A later once session leaves "Always allow" in place.
    const again = (await f.open(owner, "once")).data;
    assert.deepEqual([again.consent.always, again.run.status], [true, "questions"]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM trip_ai_consents WHERE revoked_at IS NULL")).rows[0].n, 1);
    // Revoking ends both: the consent, and the open session.
    assert.deepEqual((await f.call(owner, "clearlist_trip_ai_revoke_consent", { p_trip: R })).data, { revoked: true });
    const after = (await f.state(owner)).data;
    assert.deepEqual([after.consent.always, after.run.status, after.run.error], [false, "cancelled", "consent_revoked"]);
    refused(await f.scope(owner, again.run.id), "42501", "consent_required");
    // A new policy version invalidates earlier consent.
    await f.open(owner, "always");
    await f.db.exec("UPDATE clearlist_trip_ai_settings SET policy_version = 2");
    assert.equal((await f.state(owner)).data.consent.always, false);
    const old = (await f.db.query("SELECT id FROM trip_ai_runs WHERE user_id=$1 AND status='questions'", [owner])).rows[0].id;
    refused(await f.scope(owner, old), "42501", "consent_required");
    // The consent op needs the owner or an admin, generation on, and a known mode.
    refused(await f.open(editor), "42501", "forbidden");
    refused(await f.open(owner, "forever"), "22023", "invalid_request");
    await f.db.exec("UPDATE clearlist_trip_ai_settings SET generation='off'");
    refused(await f.open(owner), "P0001", "generation_unavailable");
  } finally { await f.db.close(); }
});

test("the 21st consent session in an hour is rate limited", async () => {
  const f = await runsFixture();
  try {
    for (let i = 0; i < 20; i++) assert.equal((await f.open(owner, "once", i % 2 ? R : P)).ok, true, `session ${i + 1}`);
    const r = await f.open(owner);
    refused(r, "P0001", "rate_limited");
    near(r.detail.retryAfter, 3600, 5);
    // Per account: Ada isn't limited by Olive's sessions.
    assert.equal((await f.open(tripAdmin)).ok, true);
    // When the oldest is an hour old, there's room again.
    await f.db.query("UPDATE trip_ai_runs SET created_at = now() - interval '61 minutes' WHERE id = (SELECT id FROM trip_ai_runs WHERE user_id=$1 ORDER BY created_at LIMIT 1)", [owner]);
    assert.equal((await f.open(owner)).ok, true);
  } finally { await f.db.close(); }
});

test("begin: per-user day and month, per-trip day, failed-attempt and global caps answer rate_limited or budget_exhausted with retry_after", async () => {
  const f = await runsFixture();
  try {
    const rid = await f.session(owner);
    const attempt = async () => (await f.begin(owner, rid)).data;
    const reset = () => f.db.exec("DELETE FROM clearlist_api_usage WHERE endpoint='trip-ai-generation'; UPDATE trip_ai_runs SET usage_id = NULL WHERE user_id <> '" + owner + "'");
    // Five in a rolling day: the oldest of them frees a slot when it is a day old.
    await f.seedUsage(owner, 4, "1 hour");
    await f.seedUsage(owner, 1, "23 hours");
    let r = await attempt();
    assert.deepEqual([r.allowed, r.reason], [false, "rate_limited"]);
    near(r.retry_after, 3600);
    // Refunded attempts and dead reservations (PENDING for over 15 minutes) don't count.
    await reset();
    await f.seedUsage(owner, 4, "1 hour");
    await f.seedUsage(owner, 3, "2 hours", false);
    await f.seedUsage(owner, 2, "20 minutes", "pending");
    r = await attempt();
    assert.equal(r.allowed, true, JSON.stringify(r));
    await f.fail(rid, "provider_unavailable");
    // Ten refunded attempts in a day.
    await reset();
    await f.seedUsage(owner, 10, "3 hours", false);
    const rid2 = await f.session(owner);
    r = (await f.begin(owner, rid2)).data;
    assert.deepEqual([r.allowed, r.reason], [false, "rate_limited"]);
    near(r.retry_after, 21 * 3600);
    // The UTC month: twenty. (Rows at the month's first second; on a month's first day they're also the day's.)
    await reset();
    const intoMonth = (await f.db.query("SELECT extract(epoch FROM now() - (date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'))::int AS s")).rows[0].s;
    await f.db.query(`INSERT INTO clearlist_api_usage(user_id, endpoint, success, called_at)
      SELECT $1, 'trip-ai-generation', true, (date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC') + interval '1 second' FROM generate_series(1, 20)`, [owner]);
    r = (await f.begin(owner, rid2)).data;
    assert.deepEqual([r.allowed, r.reason], [false, "rate_limited"]);
    if (intoMonth > 25 * 3600) {
      const toNextMonth = (await f.db.query("SELECT extract(epoch FROM (date_trunc('month', now() AT TIME ZONE 'UTC') + interval '1 month') AT TIME ZONE 'UTC' - now())::int AS s")).rows[0].s;
      near(r.retry_after, toNextMonth);
    }
    // Eight on one trip in a rolling day, whoever asked.
    await reset();
    for (let i = 0; i < 8; i++) {
      const u = (await f.db.query("INSERT INTO clearlist_api_usage(user_id, endpoint, success, called_at) VALUES ($1, 'trip-ai-generation', true, now() - interval '2 hours') RETURNING id", [tripAdmin])).rows[0].id;
      await f.seedRuns({ user_id: tripAdmin, status: "ready", usage_id: u, attempts: 1 });
    }
    r = (await f.begin(owner, rid2)).data;
    assert.deepEqual([r.allowed, r.reason], [false, "rate_limited"]);
    near(r.retry_after, 22 * 3600);
    // Another trip isn't limited by R's.
    const local = { nodes: [{ id: P, parentId: null, name: "Lisbon", startDate: "2027-06-10", endDate: "2027-06-12", zone: "Europe/Lisbon", place: null }], plans: [] };
    const onP = await f.session(owner, { trip: P, sc: { listIds: [P], days: ["2027-06-11"] }, local });
    const hashP = (await f.prepare(owner, P, local)).data.hash;
    assert.equal((await f.begin(owner, onP, { trip: P, hash: hashP })).data.allowed, true);
    await f.fail(onP, "provider_unavailable");
    // Everyone's: 200 a UTC day, then budget_exhausted until midnight UTC.
    await reset();
    await f.seedUsage(stranger, 200, "0 seconds");
    r = (await f.begin(owner, rid2)).data;
    assert.deepEqual([r.allowed, r.reason], [false, "budget_exhausted"]);
    const toMidnight = (await f.db.query("SELECT extract(epoch FROM (date_trunc('day', now() AT TIME ZONE 'UTC') + interval '1 day') AT TIME ZONE 'UTC' - now())::int AS s")).rows[0].s;
    near(r.retry_after, toMidnight);
    // A refusal charges nothing.
    assert.equal((await f.usage("user_id=$1", [owner])).length, 0);
  } finally { await f.db.close(); }
});

test("one live run per trip; a second admin gets run_active; a stale heartbeat frees the trip", async () => {
  const f = await runsFixture();
  try {
    // Ada answers the questionnaire; meanwhile Olive starts generating.
    const adas = await f.session(tripAdmin);
    const olives = await f.generating(owner);
    const r = (await f.begin(tripAdmin, adas)).data;
    // Nor can anyone start a new session while it runs.
    refused(await f.open(tripAdmin), "P0001", "run_active");
    assert.deepEqual([r.allowed, r.reason], [false, "run_active"]);
    // Ada sees Olive's live run, not hers, in the state.
    const st = (await f.state(tripAdmin)).data;
    assert.deepEqual([st.run.id, st.run.mine, st.run.status], [olives, false, "generating"]);
    // Olive's heartbeat stops: the trip is free, her run failed as interrupted and refunded.
    await f.db.query("UPDATE trip_ai_runs SET updated_at = now() - interval '241 seconds' WHERE id=$1", [olives]);
    assert.equal((await f.begin(tripAdmin, adas)).data.allowed, true);
    assert.deepEqual([(await f.run(olives)).status, (await f.run(olives)).error_code], ["failed", "interrupted"]);
    assert.deepEqual((await f.usage("user_id=$1", [owner])).map(u => [u.success, u.error_code]), [[false, "interrupted"]]);
    // Local trips: one per account, so two accounts with the same id don't block each other.
    const LT = randomUUID();
    const snap = { nodes: [{ id: LT, parentId: null, name: "Home", startDate: "2027-05-01", endDate: "2027-05-02", zone: "Europe/London", place: null }], plans: [] };
    for (const uid of [editor, stranger]) {
      const rid = await f.session(uid, { trip: LT, sc: { listIds: [LT], days: ["2027-05-01"] }, local: snap });
      const hash = (await f.prepare(uid, LT, snap)).data.hash;
      assert.equal((await f.begin(uid, rid, { trip: LT, hash })).data.allowed, true, uid);
    }
  } finally { await f.db.close(); }
});

test("a failed run refunds; retrying the same run charges once; a third attempt is refused", async () => {
  const f = await runsFixture();
  try {
    const rid = await f.generating(owner);
    assert.deepEqual((await f.usage()).map(u => [u.success, u.error_code]), [[true, "PENDING"]]);
    assert.deepEqual(await f.fail(rid, "provider_unavailable", { model: "claude-sonnet-5-5", inputTokens: 500 }), { ok: true, data: true });
    assert.deepEqual((await f.usage()).map(u => [u.success, u.error_code, u.model, u.input_tokens]), [[false, "provider_unavailable", "claude-sonnet-5-5", 500]]);
    // Failing again changes nothing.
    assert.deepEqual(await f.fail(rid, "provider_timeout"), { ok: true, data: false });
    // A retry of the same run: a second attempt, one new charge; asking again while it runs charges nothing.
    assert.equal((await f.begin(owner, rid)).data.allowed, true);
    const again = (await f.begin(owner, rid)).data;
    assert.deepEqual([again.allowed, again.reason, again.run.status], [false, "running", "generating"]);
    assert.equal((await f.run(rid)).attempts, 2);
    assert.deepEqual((await f.usage()).map(u => [u.success, u.error_code]), [[false, "provider_unavailable"], [true, "PENDING"]]);
    await f.fail(rid, "provider_refused");
    const third = (await f.begin(owner, rid)).data;
    assert.deepEqual([third.allowed, third.reason], [false, "consent_required"]);
    assert.equal((await f.usage()).length, 2);
    // A publication keeps its charge, with the usage and no content.
    const rid2 = await f.generating(owner);
    assert.equal((await f.publish(rid2, [ROW])).data.ok, true);
    const last = (await f.usage()).at(-1);
    assert.deepEqual(last, { user_id: owner, success: true, error_code: null, model: "claude-sonnet-5-5", input_tokens: 1200, output_tokens: 800, latency_ms: 15000 });
    assert.deepEqual([(await f.run(rid2)).status, (await f.run(rid2)).apple_calls], ["ready", 9]);
    const done = (await f.begin(owner, rid2)).data;
    assert.deepEqual([done.allowed, done.reason], [false, "ready"]);
    // Unknown codes and usage keys are refused.
    refused(await f.fail(rid2, "made_up"), "22023", "invalid_request");
    const rid3 = await f.generating(owner);
    refused(await f.fail(rid3, "deadline", { prompt: "the trip" }), "22023", "invalid_request");
    assert.equal((await f.run(rid3)).status, "generating");
  } finally { await f.db.close(); }
});

test("checkpoint stops the run when consent is revoked, admin is removed, the requester leaves or is being deleted, or the run is cancelled", async () => {
  const f = await runsFixture();
  try {
    const stopped = async (rid, code) => {
      assert.deepEqual(await f.checkpoint(rid, "places"), { ok: false, code });
      const r = await f.run(rid);
      assert.notEqual(r.status, "generating");
      assert.deepEqual((await f.db.query("SELECT success FROM clearlist_api_usage WHERE id=$1", [r.usage_id])).rows[0], { success: false });
    };
    // Going on: the stage and heartbeat are written.
    const ok = await f.generating(owner);
    await f.db.query("UPDATE trip_ai_runs SET updated_at = now() - interval '100 seconds' WHERE id=$1", [ok]);
    assert.deepEqual(await f.checkpoint(ok, "model"), { ok: true, code: null });
    assert.equal((await f.run(ok)).stage, "model");
    assert.equal((await f.state(tripAdmin)).data.run.stage, "model");
    refused(await f.svc("clearlist_trip_ai_checkpoint", { p_run: ok, p_stage: "review" }), "22023", "invalid_request");
    // Cancelled by another admin.
    assert.equal((await f.cancel(tripAdmin, ok)).ok, true);
    await stopped(ok, "cancelled");
    // Consent revoked.
    const rev = await f.generating(owner);
    await f.call(owner, "clearlist_trip_ai_revoke_consent", { p_trip: R });
    await stopped(rev, "consent_revoked");
    // Admin rights removed while generating.
    const ada = await f.generating(tripAdmin);
    await f.call(owner, "clearlist_set_trip_admin", { p_trip: R, p_member: tripAdmin, p_enabled: false });
    await stopped(ada, "forbidden");
    assert.deepEqual([(await f.run(ada)).status, (await f.run(ada)).error_code], ["failed", "forbidden"]);
    // The requester leaves.
    await f.call(owner, "clearlist_set_trip_admin", { p_trip: R, p_member: editor, p_enabled: true });
    const eddie = await f.generating(editor);
    await f.as(editor, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, editor]);
    await stopped(eddie, "forbidden");
    // The requester's account deletion starts.
    await f.call(owner, "clearlist_set_trip_admin", { p_trip: R, p_member: viewer, p_enabled: true });
    const vera = await f.generating(viewer);
    await f.db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,'apple_revoked')", ["e".repeat(64), viewer]);
    await stopped(vera, "forbidden");
    // "Always allow" withdrawn elsewhere (its row revoked) stops an always session.
    const always = await f.generating(owner, { consent: "always" });
    await f.db.query("UPDATE trip_ai_consents SET revoked_at = now() WHERE user_id=$1", [owner]);
    await stopped(always, "consent_revoked");
    // An unknown run.
    assert.deepEqual(await f.checkpoint(randomUUID(), "model"), { ok: false, code: "run_not_found" });
  } finally { await f.db.close(); }
});

test("publish refuses rows outside the scope, in other trips, with bad times, unknown keys or too many rows, and publishes nothing then", async () => {
  const f = await runsFixture();
  try {
    const rid = await f.generating(owner);
    const bad = [
      [{ ...ROW, listId: S2 }, "a stop outside the scope"],
      [{ ...ROW, listId: XS }, "another trip's stop"],
      [{ ...ROW, dayDate: "2027-03-03", startAt: "2027-03-03T09:00:00Z", endAt: "2027-03-03T10:00:00Z" }, "a day outside the scope"],
      [{ ...ROW, startAt: "2027-03-02T09:00:00.000Z" }, "milliseconds"],
      [{ ...ROW, startAt: "2027-03-02T23:30:00Z", endAt: "2027-03-03T01:00:00Z" }, "a start on another local day (00:30 in Rome)"],
      [{ ...ROW, dayDate: "2027-02-30" }, "a day that doesn't exist"],
      [{ ...ROW, endAt: "2027-03-02T18:00:00Z" }, "over 8 hours"],
      [{ ...ROW, endAt: null }, "a start without an end"],
      [{ ...ROW, dayDate: "March 2" }, "a day in another format"],
      [{ ...ROW, zone: "America/New_York" }, "not the stop's zone"],
      [{ ...ROW, zone: "Mars/Olympus" }, "an unknown zone"],
      [{ ...ROW, category: "sports" }, "an unknown category"],
      [{ ...ROW, name: "" }, "an empty name"],
      [{ ...ROW, owner_user_id: stranger }, "an unknown key"],
      [{ ...ROW, place: { ...ROW.place, url: "https://evil.example" } }, "an unknown place key"],
      [{ ...ROW, travelMinutes: 12.5 }, "fractional minutes"],
      [(({ reason, ...rest }) => rest)(ROW), "a missing key"],
    ];
    for (const [row, label] of bad) {
      refused(await f.publish(rid, [{ ...ROW, name: "Fine" }, row]), "22023", "invalid_rows", undefined);
      assert.equal((await f.run(rid)).status, "generating", label);
    }
    refused(await f.publish(rid, Array.from({ length: 17 }, (x, i) => ({ ...ROW, name: `Draft ${i}` }))), "22023", "invalid_rows");
    refused(await f.publish(rid, { rows: [ROW] }), "22023", "invalid_rows");
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM trip_ai_suggestions")).rows[0].n, 0);
    // At most 120 suggested drafts on a trip.
    await f.db.query(`INSERT INTO trip_ai_suggestions(trip_id, mode, list_id, name, reason, category, zone, travel_mode, transport)
      SELECT $1, 'shared', $2, 'Old ' || g, '', 'food', 'Europe/Rome', 'walk', 'walk' FROM generate_series(1, 115) g`, [R, S1]);
    refused(await f.publish(rid, Array.from({ length: 6 }, (x, i) => ({ ...ROW, name: `New ${i}` }))), "23514", "too_many");
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM trip_ai_suggestions")).rows[0].n, 115);
    // Five fit, an Idea included, and the run is ready.
    const ideas = { ...ROW, name: "Ideas only", dayDate: null, startAt: null, endAt: null, place: null, travelMinutes: null, routeSource: null,
      routeCheckedAt: null, validation: "needs_checking" };
    const ok = (await f.publish(rid, [...Array.from({ length: 4 }, (x, i) => ({ ...ROW, name: `New ${i}` })), ideas])).data;
    assert.equal(ok.ok, true);
    assert.equal(ok.suggestionIds.length, 5);
    const st = (await f.state(viewer)).data;
    const published = st.suggestions.filter(s => ok.suggestionIds.includes(s.id));
    assert.equal(published.length, 5);
    const one = published.find(s => s.name === "New 0");
    assert.deepEqual({ ...one, id: null, createdAt: null }, { id: null, revision: 1, listId: S1, name: "New 0", category: "culture",
      dayDate: "2027-03-02", startAt: "2027-03-02T09:00:00Z", endAt: "2027-03-02T11:00:00Z", zone: "Europe/Rome", place: ROW.place,
      reason: "Bernini's sculptures", travelMinutes: 14, travelMode: "walk", transport: "walk", routeSource: "apple",
      routeCheckedAt: "2026-12-16T10:00:00Z", validation: "current", status: "suggested", pollOpen: false, pollRevisedAt: null,
      interested: 0, notInterested: 0, myVote: null, acceptedItemId: null, decidedBy: null, decidedAt: null, createdAt: null });
    assert.equal(published.find(s => s.name === "Ideas only").dayDate, null);
    // A finished run publishes nothing more.
    assert.deepEqual((await f.publish(rid, [ROW])).data, { ok: false, code: "interrupted" });
  } finally { await f.db.close(); }
});

test("publish after a plan change answers trip_changed and leaves the previous drafts as they were", async () => {
  const f = await runsFixture();
  try {
    const [earlier] = await f.seedDrafts({ poll_open: true });
    const h0 = await f.hashOf();
    const rid = await f.generating(owner, { hash: h0 });
    await f.db.query("UPDATE list_items SET start_at='2027-03-02T10:00:00Z', day_date='2027-03-02' WHERE id=$1", [p1]);
    assert.deepEqual((await f.publish(rid, [ROW], { hash: h0 })).data, { ok: false, code: "trip_changed" });
    // Nothing published, the earlier draft as it was, the run still generating (the Edge function reschedules once).
    assert.deepEqual((await f.db.query("SELECT id, status, poll_open FROM trip_ai_suggestions")).rows, [{ id: earlier, status: "suggested", poll_open: true }]);
    assert.deepEqual([(await f.run(rid)).status, (await f.run(rid)).stage], ["generating", "publish"]);
    // Prepared again, it publishes.
    const h1 = (await f.prepare(owner)).data.hash;
    assert.notEqual(h1, h0);
    assert.equal((await f.publish(rid, [ROW], { hash: h1 })).data.ok, true);
    // A local trip has no server snapshot to compare.
    const LT = randomUUID();
    const snap = { nodes: [{ id: LT, parentId: null, name: "Home", startDate: "2027-05-01", endDate: "2027-05-02", zone: "Europe/London", place: null }], plans: [] };
    const lr = await f.session(editor, { trip: LT, sc: { listIds: [LT], days: ["2027-05-01"] }, local: snap });
    assert.equal((await f.begin(editor, lr, { trip: LT, hash: "a".repeat(64) })).data.allowed, true);
    const local = await f.publish(lr, [{ ...ROW, listId: LT, zone: "Europe/London", dayDate: "2027-05-01", startAt: "2027-05-01T09:00:00Z",
      endAt: "2027-05-01T10:00:00Z", place: null }], { hash: "b".repeat(64), trip: LT });
    assert.equal(local.data.ok, true);
    const mine = (await f.state(editor, LT)).data.suggestions;
    assert.deepEqual(mine.map(s => [s.listId, s.status]), [[LT, "suggested"]]);
    assert.equal((await f.state(stranger, LT)).data.suggestions.length, 0);
  } finally { await f.db.close(); }
});

test("regeneration supersedes only the requested suggested drafts of this trip, in the same transaction", async () => {
  const f = await runsFixture();
  try {
    const [mine, keep, accepted] = await f.seedDrafts({ poll_open: true }, {}, { status: "accepted", accepted_item_id: randomUUID(), decided_at: new Date().toISOString() });
    const [onXR] = await f.seedDrafts({ trip_id: XR, list_id: XS, zone: "Europe/Madrid" });
    const [local] = await f.seedDrafts({ mode: "local", owner_user_id: owner });
    const replace = [mine, accepted, onXR, local, randomUUID()];
    const rid = await f.generating(owner, { replace });
    const status = async () => Object.fromEntries((await f.db.query("SELECT id, status, poll_open FROM trip_ai_suggestions WHERE id = ANY($1)",
      [[mine, keep, accepted, onXR, local]])).rows.map(r => [r.id, [r.status, r.poll_open]]));
    const before = await status();
    // A failed publication supersedes nothing.
    refused(await f.publish(rid, [{ ...ROW, listId: XS }]), "22023", "invalid_rows");
    assert.deepEqual(await status(), before);
    assert.equal((await f.publish(rid, [ROW])).data.ok, true);
    assert.deepEqual(await status(), { [mine]: ["superseded", false], [keep]: ["suggested", false], [accepted]: ["accepted", false],
      [onXR]: ["suggested", false], [local]: ["suggested", false] });
    // Superseded drafts leave the state.
    assert.ok(!(await f.state(owner)).data.suggestions.some(s => s.id === mine));
  } finally { await f.db.close(); }
});

test("cancel by any owner or admin; members and strangers can't", async () => {
  const f = await runsFixture();
  try {
    // Anyone not on R names their own local trip of that id, which has no such run (F1 review L1).
    const expected = { editor: ["42501", "forbidden", ADMINS_ONLY], viewer: ["42501", "forbidden", ADMINS_ONLY],
      stranger: ["22023", "run_not_found"], other: ["22023", "run_not_found"], removed: ["22023", "run_not_found"],
      deleting: ["42501", "account_unavailable", NOT_MEMBER] };
    const rid = await f.generating(tripAdmin);
    for (const [name, uid] of ACTORS.filter(([n]) => expected[n])) refused(await f.cancel(uid, rid), ...expected[name]);
    assert.equal((await f.run(rid)).status, "generating");
    // Olive cancels Ada's generation: refunded.
    const st = (await f.cancel(owner, rid)).data;
    assert.deepEqual([st.run, (await f.run(rid)).status, (await f.run(rid)).error_code], [null, "cancelled", "cancelled"]);
    assert.deepEqual((await f.usage()).map(u => [u.success, u.error_code]), [[false, "cancelled"]]);
    // Again: nothing to do. A questionnaire can be cancelled too.
    assert.equal((await f.cancel(tripAdmin, rid)).ok, true);
    const q = (await f.open(owner)).data.run.id;
    await f.cancel(tripAdmin, q);
    assert.equal((await f.run(q)).status, "cancelled");
    // A run of another trip, or another account's local run, is not found; nor is an unknown id.
    const [xr] = await f.seedRuns({ trip_id: XR, user_id: other });
    refused(await f.cancel(owner, xr), "22023", "run_not_found");
    refused(await f.cancel(other, rid, XR), "22023", "run_not_found");
    const LT = randomUUID();
    const [sams] = await f.seedRuns({ trip_id: LT, user_id: stranger, mode: "local" });
    refused(await f.cancel(editor, sams, LT), "22023", "run_not_found");
    assert.equal((await f.cancel(stranger, sams, LT)).ok, true);
    refused(await f.cancel(owner, randomUUID()), "22023", "run_not_found");
  } finally { await f.db.close(); }
});

test("the questionnaire scope: 1-10 stops of the trip and 1-7 of their days; stops without days are trip_incomplete", async () => {
  const f = await runsFixture();
  try {
    const rid = (await f.open(owner)).data.run.id;
    for (const [sc, reason] of [
      [{ listIds: [], days: ["2027-03-02"] }, "shape"], [{ listIds: [S1], days: [] }, "shape"],
      [{ listIds: Array.from({ length: 11 }, () => randomUUID()), days: ["2027-03-02"] }, "shape"],
      [{ listIds: [S1], days: ["2027-03-01", "2027-03-02", "2027-03-03", "2027-03-04", "2027-03-05", "2027-03-06", "2027-03-07", "2027-03-08"] }, "shape"],
      [{ listIds: [S1, S1], days: ["2027-03-02"] }, "shape"], [{ listIds: ["ABCDEF00-0000-4000-8000-000000000011"], days: ["2027-03-02"] }, "shape"],
      [{ listIds: [S1], days: ["2027-02-30"] }, "shape"], [{ listIds: [S1], days: ["2/3/2027"] }, "shape"],
      [{ listIds: [S1], days: ["2027-03-02"], nodes: [] }, "shape"], [{ listIds: [S1] }, "shape"],
      [{ listIds: [XS], days: ["2027-03-02"] }, "unknown_stop"], [{ listIds: [randomUUID()], days: ["2027-03-02"] }, "unknown_stop"],
      [{ listIds: [S1], days: ["2027-03-05"] }, "day_outside"], [{ listIds: [T1], days: ["2027-03-01"] }, "day_outside"],
    ]) {
      const r = await f.scope(owner, rid, sc);
      refused(r, "22023", "scope_invalid");
      assert.deepEqual(r.detail, { reason }, JSON.stringify(sc));
    }
    // Stored sorted; the state shows it.
    assert.deepEqual((await f.scope(owner, rid, { listIds: [T1, S2, S1], days: ["2027-03-04", "2027-03-02"] })).data.run.scope,
      { listIds: [S1, S2, T1].sort(), days: ["2027-03-02", "2027-03-04"] });
    // Someone else's run, another trip's, or one that isn't a questionnaire any more.
    refused(await f.scope(tripAdmin, rid), "42501", "consent_required");
    const [xr] = await f.seedRuns({ trip_id: XR, user_id: owner });
    refused(await f.scope(owner, xr), "22023", "run_not_found");
    assert.equal((await f.begin(owner, rid)).data.allowed, true);
    refused(await f.scope(owner, rid), "P0001", "run_active");
    // A local trip's scope is checked against its upload.
    const LT = randomUUID(), LS = randomUUID();
    const snap = { nodes: [{ id: LT, parentId: null, name: "Home", startDate: null, endDate: null, zone: null, place: null },
      { id: LS, parentId: LT, name: "Bath", startDate: "2027-05-01", endDate: "2027-05-03", zone: "Europe/London", place: null }], plans: [] };
    const lr = (await f.open(editor, "once", LT)).data.run.id;
    refused(await f.scope(editor, lr, { listIds: [LS], days: ["2027-05-01"] }, LT), "22023", "snapshot_required");
    refused(await f.scope(editor, lr, { listIds: [LT], days: ["2027-05-01"] }, LT, snap), "22023", "trip_incomplete");
    refused(await f.scope(editor, lr, { listIds: [LS], days: ["2027-05-04"] }, LT, snap), "22023", "scope_invalid");
    assert.equal((await f.scope(editor, lr, { listIds: [LS], days: ["2027-05-03"] }, LT, snap)).ok, true);
  } finally { await f.db.close(); }
});

test("the trip-ai Apple service has its own per-account limits and spends the shared Maps budget", async () => {
  const f = await runsFixture();
  try {
    const reserve = (uid, service, cost) => f.svc("clearlist_reserve_apple_call", { p_user: uid, p_service: service, p_cost: cost });
    const rows = async (uid, endpoint) => (await f.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage WHERE user_id=$1 AND endpoint=$2", [uid, endpoint])).rows[0].n;
    const maps = async () => (await f.db.query("SELECT calls FROM clearlist_apple_budget WHERE product='maps' AND day=(now() AT TIME ZONE 'UTC')::date")).rows[0]?.calls ?? 0;
    assert.deepEqual((await reserve(owner, "trip-ai", 12)).data, { allowed: true, reason: null, retry_after: null });
    assert.deepEqual([await rows(owner, "trip-ai"), await rows(owner, "places"), await rows(owner, "eta"), await maps()], [12, 0, 0, 12]);
    // 60 a minute.
    await f.db.query("INSERT INTO clearlist_api_usage(user_id, endpoint, success, called_at) SELECT $1, 'trip-ai', true, now() - interval '20 seconds' FROM generate_series(1, 47)", [owner]);
    assert.equal((await reserve(owner, "trip-ai", 1)).data.allowed, true);
    const minute = (await reserve(owner, "trip-ai", 1)).data;
    assert.deepEqual([minute.allowed, minute.reason], [false, "rate_limited"]);
    near(minute.retry_after, 40);
    // The user's own place search and routes are untouched by it.
    assert.equal((await reserve(owner, "places", 1)).data.allowed, true);
    assert.equal((await reserve(owner, "eta", 1)).data.allowed, true);
    // 120 an hour and 240 a day.
    await f.db.query("DELETE FROM clearlist_api_usage WHERE endpoint='trip-ai'");
    await f.db.query("INSERT INTO clearlist_api_usage(user_id, endpoint, success, called_at) SELECT $1, 'trip-ai', true, now() - interval '30 minutes' FROM generate_series(1, 120)", [tripAdmin]);
    assert.equal((await reserve(tripAdmin, "trip-ai", 1)).data.reason, "rate_limited");
    await f.db.query("UPDATE clearlist_api_usage SET called_at = now() - interval '2 hours' WHERE user_id=$1 AND endpoint='trip-ai'", [tripAdmin]);
    await f.db.query("INSERT INTO clearlist_api_usage(user_id, endpoint, success, called_at) SELECT $1, 'trip-ai', true, now() - interval '3 hours' FROM generate_series(1, 120)", [tripAdmin]);
    const day = (await reserve(tripAdmin, "trip-ai", 1)).data;
    assert.deepEqual([day.allowed, day.reason], [false, "rate_limited"]);
    near(day.retry_after, 21 * 3600);
    // Generations' own usage rows aren't Apple calls.
    await f.seedUsage(editor, 300, "1 minute");
    assert.equal((await reserve(editor, "trip-ai", 12)).data.allowed, true);
    // The shared Maps budget: spent, it refuses trip-ai and places alike.
    await f.db.query("UPDATE clearlist_apple_budget SET calls = 20000 WHERE product='maps'");
    for (const service of ["trip-ai", "places"]) assert.equal((await reserve(stranger, service, 1)).data.reason, "budget_exhausted", service);
    // Unknown services and costs are still refused.
    refused(await reserve(owner, "trip-ai-generation", 1), "22023");
    refused(await reserve(owner, "trip-ai", 13), "22023");
  } finally { await f.db.close(); }
});

test("trip-ai usage leaves the receipt allowance and link-preview limits alone", async () => {
  const f = await runsFixture();
  try {
    await f.seedUsage(owner, 40, "10 minutes");
    await f.seedUsage(owner, 20, "20 minutes", false);
    await f.db.query("INSERT INTO clearlist_api_usage(user_id, endpoint, success) SELECT $1, 'trip-ai', true FROM generate_series(1, 30)", [owner]);
    assert.deepEqual((await f.call(owner, "clearlist_scan_balance")).data.freeScansRemaining, 4);
    assert.deepEqual((await f.svc("clearlist_reserve_link_preview", { p_user: owner })).data, { allowed: true, reason: null, retry_after: null });
    assert.equal((await f.svc("clearlist_reserve_receipt_scan", { p_user: owner })).data.allowed, true);
    for (const service of ["places", "eta", "weather"]) assert.equal((await f.svc("clearlist_reserve_apple_call", { p_user: owner, p_service: service, p_cost: 1 })).data.allowed, true, service);
  } finally { await f.db.close(); }
});

test("retention removes old runs and drafts and keeps recent ones", async () => {
  const f = await runsFixture();
  try {
    const days = n => new Date(Date.now() - n * 86400000).toISOString();
    const [oldRun, recentRun, staleGen, lapsed] = await f.seedRuns(
      { status: "ready", finished_at: days(31), created_at: days(31) }, { status: "failed", finished_at: days(29), created_at: days(29) },
      { user_id: tripAdmin, status: "generating", updated_at: new Date(Date.now() - 300000).toISOString() },
      { user_id: editor, consent_expires_at: days(0.01) });
    const [goneTripRun] = await f.seedRuns({ trip_id: randomUUID(), status: "ready", finished_at: days(1) });
    const [oldDiscard, newDiscard, oldSuper, oldLocal, newLocal, oldAccepted, newAccepted, oldSuggested, goneTrip, onOldRun] = await f.seedDrafts(
      { status: "discarded", decided_at: days(31) }, { status: "discarded", decided_at: days(29) },
      { status: "superseded", updated_at: days(31) },
      { mode: "local", owner_user_id: owner, created_at: days(31) }, { mode: "local", owner_user_id: owner, created_at: days(29) },
      { status: "accepted", accepted_item_id: randomUUID(), decided_at: days(91) }, { status: "accepted", accepted_item_id: randomUUID(), decided_at: days(89) },
      { created_at: days(200) }, { trip_id: randomUUID() }, { run_id: oldRun });
    await f.db.query("INSERT INTO trip_ai_votes(suggestion_id, user_id, revision, value) VALUES ($1, $2, 1, 'yes')", [oldDiscard, viewer]);
    await f.db.query("INSERT INTO trip_ai_consents(trip_id, user_id, mode, policy_version, revoked_at) VALUES ($1, $2, 'shared', 1, $3), ($1, $4, 'shared', 1, $5), ($1, $6, 'shared', 1, NULL)",
      [R, owner, days(31), tripAdmin, days(29), editor]);
    const result = await f.serviceCall("clearlist_trip_ai_cleanup", {});
    assert.deepEqual(result, { expired: 1, interrupted: 1, runs: 2, drafts: 5, consents: 1 });
    const left = async (table, ids) => (await f.db.query(`SELECT id FROM ${table} WHERE id = ANY($1)`, [ids])).rows.map(r => r.id).sort();
    assert.deepEqual(await left("trip_ai_runs", [oldRun, recentRun, staleGen, lapsed, goneTripRun]), [recentRun, staleGen, lapsed].sort());
    assert.deepEqual([(await f.run(staleGen)).status, (await f.run(staleGen)).error_code, (await f.run(lapsed)).status], ["failed", "interrupted", "expired"]);
    assert.deepEqual(await left("trip_ai_suggestions", [oldDiscard, newDiscard, oldSuper, oldLocal, newLocal, oldAccepted, newAccepted, oldSuggested, goneTrip, onOldRun]),
      [newDiscard, newLocal, newAccepted, oldSuggested, onOldRun].sort());
    // A draft outlives its run (run_id cleared); votes go with their drafts; recent and unrevoked consents stay.
    assert.equal((await f.db.query("SELECT run_id FROM trip_ai_suggestions WHERE id=$1", [onOldRun])).rows[0].run_id, null);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM trip_ai_votes")).rows[0].n, 0);
    assert.deepEqual((await f.db.query("SELECT user_id FROM trip_ai_consents ORDER BY user_id")).rows.map(r => r.user_id), [editor, tripAdmin].sort());
    // Run again: nothing left to do.
    assert.deepEqual(await f.serviceCall("clearlist_trip_ai_cleanup", {}), { expired: 0, interrupted: 0, runs: 0, drafts: 0, consents: 0 });
    // Scheduled daily at 03:45 UTC, once, however often the file's statements run.
    const jobs = async () => (await f.db.query("SELECT schedule, command FROM cron.job WHERE jobname='cleanup-trip-ai'")).rows;
    assert.deepEqual(await jobs(), [{ schedule: "45 3 * * *", command: "SELECT public.clearlist_trip_ai_cleanup()" }]);
    const step = sqlForPglite(patch("20261216150000")).match(/SELECT cron\.unschedule[\s\S]*?clearlist_trip_ai_cleanup\(\)\$\$\);/)[0];
    await f.db.exec(step);
    assert.equal((await jobs()).length, 1);
  } finally { await f.db.close(); }
});
