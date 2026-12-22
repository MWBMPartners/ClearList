import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import {
  ACTORS, ADMINS_ONLY, editor, NOT_MEMBER, other, owner, P, p1, p2, pR, pT, px, R, S1, S2, stranger, T1, tripAdmin, tripAiFixture,
  viewer, XR, XS,
} from "./trip-ai-fixture.mjs";

// Accepting and editing AI trip drafts under the trip lock (20261216150000_trip_ai,
// part 4; the AI trips plan's batch B2b; contract android/docs/API_CONTRACT.md
// §2.16). Olive owns trip R: Italy (dates, no place), stops S1 Rome (1-4 March
// 2027) and S2 Florence (4-7 March), both Europe/Rome (UTC+1 in March), and S1's
// sub-stop T1 Trastevere (2-3 March, Rome's zone). Ada is an admin, Eddie an
// editor, Vera a viewer, Pat an admin being deleted; Remy was removed; Sam is on
// nothing; Xavi owns trip XR. PGlite is one connection: these tests prove the
// order and atomicity of the locks, not a race (the F1 staging scripts do).

const CHECKS = { validation: "current", travelMinutes: 9, routeSource: "apple", routeCheckedAt: "2026-12-16T10:00:00Z" };
const PLACE = { place_name: "Galleria Borghese", place_address: "Piazzale Scipione Borghese 5", place_lat: 41.9142, place_lng: 12.4922,
  place_maps_id: "I5E7A", place_tz: "Europe/Rome" };
/** Draft columns for a slot on [day] from [start] to [end] (UTC "HH:MM"). */
const slot = (day, start, end) => ({ day_date: day, start_at: `${day}T${start}:00Z`, end_at: `${day}T${end}:00Z` });
/** The same slot as an edit's time group. */
const times = (day, start, end) => ({ dayDate: day, startAt: `${day}T${start}:00Z`, endAt: `${day}T${end}:00Z` });
const item = (sid, revision = 1) => ({ suggestionId: sid, revision });
const refused = (r, code, hint, message) => {
  assert.equal(r.ok, false, JSON.stringify(r));
  assert.equal(r.code, code, JSON.stringify(r));
  if (hint !== undefined) assert.equal(r.hint, hint, JSON.stringify(r));
  if (message instanceof RegExp) assert.match(r.message, message); else if (message !== undefined) assert.equal(r.message, message);
};
/** A conflict naming exactly [expected] ([suggestionId, reason] pairs), in order. */
const conflicts = (r, expected) => {
  refused(r, "P0001", "conflict");
  assert.deepEqual(r.detail, { conflicts: expected.map(([suggestionId, reason]) => ({ suggestionId, reason })) });
};
/** Each refusal of a caller who may not decide, by actor name. Anyone not on R names their own local trip of that id
 *  (F1 review L1), with their own upload: R's drafts aren't theirs, the same answer as for a draft that doesn't exist. */
const OUTSIDERS = new Set(["stranger", "other", "removed"]);
const NOT_ALLOWED = {
  editor: ["42501", "forbidden", ADMINS_ONLY], viewer: ["42501", "forbidden", ADMINS_ONLY],
  stranger: ["42501", "forbidden", NOT_MEMBER], other: ["42501", "forbidden", NOT_MEMBER], removed: ["42501", "forbidden", NOT_MEMBER],
  deleting: ["42501", "account_unavailable", NOT_MEMBER], anon: ["42501", "account_unavailable", NOT_MEMBER],
};

async function acceptFixture() {
  const f = await tripAiFixture();
  /** A service-role call: {ok, data} or {ok: false, code, hint, detail, message}. */
  const svc = async (fn, args) => {
    try { return { ok: true, data: await f.serviceCall(fn, args) }; } catch (e) {
      return { ok: false, code: e.code, hint: e.hint ?? null, detail: e.detail ? JSON.parse(e.detail) : null, message: e.message };
    }
  };
  const snap = async (trip = R) => (await f.db.query("SELECT clearlist_trip_ai_snapshot($1) AS s", [trip])).rows[0].s;
  const hashOf = async (trip = R) => (await f.db.query("SELECT clearlist_trip_ai_hash(clearlist_trip_ai_snapshot($1)) AS h", [trip])).rows[0].h;
  const hashOfJson = async j => (await f.db.query("SELECT clearlist_trip_ai_hash($1::jsonb) AS h", [JSON.stringify(j)])).rows[0].h;
  const json = v => v === null ? null : JSON.stringify(v);
  const accept = async (actor, items, { trip = R, hash, local = null } = {}) => svc("clearlist_trip_ai_accept", { p_actor: actor, p_trip: trip,
    p_items: JSON.stringify(items), p_snapshot_hash: hash !== undefined ? hash : local ? await hashOfJson(local) : await hashOf(trip), p_local: json(local) });
  const edit = async (actor, sid, revision, changes, { trip = R, checks = null, hash, local = null } = {}) => svc("clearlist_trip_ai_edit", {
    p_actor: actor, p_trip: trip, p_suggestion: sid, p_revision: revision, p_changes: JSON.stringify(changes), p_checks: json(checks),
    p_snapshot_hash: hash !== undefined ? hash : local ? await hashOfJson(local) : await hashOf(trip), p_local: json(local) });
  /** Every list_items row, whole, by id. */
  const plans = async () => (await f.db.query("SELECT * FROM list_items ORDER BY id")).rows;
  const draft = async sid => (await f.db.query(`SELECT status, revision, accepted_item_id, decided_by, poll_open, poll_revised_at, validation,
    list_id, zone, day_date, start_at, end_at, travel_mode, transport, travel_minutes, route_source, route_checked_at, name, updated_at
    FROM trip_ai_suggestions WHERE id=$1`, [sid])).rows[0];
  const vote = (uid, sid, revision, value) => f.call(uid, "clearlist_trip_ai_vote", { p_suggestion: sid, p_revision: revision, p_value: value });
  const one = (state, sid) => state.suggestions.find(s => s.id === sid);
  return { ...f, svc, snap, hashOf, hashOfJson, accept, edit, plans, draft, vote, one };
}

test("accepting writes one ordinary plan per draft, attributed to the admin, and leaves every other plan untouched", async () => {
  const f = await acceptFixture();
  try {
    // A plan already on Rome's 2 March (sort order 4), and the trip's other plans.
    await f.db.query("UPDATE list_items SET day_date='2027-03-02', start_at='2027-03-02T13:00:00Z', end_at='2027-03-02T14:00:00Z', sort_order=4 WHERE id=$1", [p1]);
    const [timed, idea] = await f.seedDrafts({ ...slot("2027-03-02", "09:00", "11:00"), ...PLACE, name: "Galleria Borghese", travel_mode: "transit",
      transport: "transit", poll_open: true }, { list_id: S2, name: "Boboli Gardens", category: "nature" });
    await f.vote(viewer, timed, 1, "yes");
    const before = await f.plans();
    const r = await f.accept(tripAdmin, [item(timed), item(idea)]);
    assert.equal(r.ok, true, JSON.stringify(r));
    const ids = r.data.acceptedItemIds;
    assert.deepEqual(Object.keys(ids).sort(), [timed, idea].sort());
    const after = await f.plans();
    // Every plan that was there is byte for byte as it was: nothing moved, nothing re-stamped.
    assert.deepEqual(after.filter(p => before.some(b => b.id === p.id)), before);
    assert.equal(after.length, before.length + 2);
    const row = id => after.find(p => p.id === id);
    const pick = (p, keys) => Object.fromEntries(keys.map(k => [k, p[k]]));
    const KEYS = ["list_id", "user_id", "last_modified_by", "added_by", "name", "quantity", "unit", "category", "source", "sort_order", "day_date",
      "start_at", "end_at", "duration_minutes", "place_name", "place_address", "place_lat", "place_lng", "place_maps_id", "place_tz",
      "travel_mode_to_next", "is_checked", "deleted_at", "version"];
    const day = d => new Date(`${d}T00:00:00`);
    assert.deepEqual(pick(row(ids[timed]), KEYS), { list_id: S1, user_id: tripAdmin, last_modified_by: tripAdmin, added_by: "Ada",
      name: "Galleria Borghese", quantity: "1.00", unit: "each", category: "other", source: "manual", sort_order: 5, day_date: day("2027-03-02"),
      start_at: new Date("2027-03-02T09:00:00Z"), end_at: new Date("2027-03-02T11:00:00Z"), duration_minutes: null,
      place_name: "Galleria Borghese", place_address: "Piazzale Scipione Borghese 5", place_lat: 41.9142, place_lng: 12.4922,
      place_maps_id: "I5E7A", place_tz: "Europe/Rome", travel_mode_to_next: "transit", is_checked: false, deleted_at: null, version: 1 });
    // The Idea joins Florence's undated plans after the Uffizi (sort order 0).
    assert.deepEqual(pick(row(ids[idea]), ["list_id", "name", "day_date", "start_at", "end_at", "place_name", "sort_order", "user_id", "added_by"]),
      { list_id: S2, name: "Boboli Gardens", day_date: null, start_at: null, end_at: null, place_name: null, sort_order: 1, user_id: tripAdmin, added_by: "Ada" });
    // The drafts are decided by Ada, with their plans; the poll closed and the vote kept.
    for (const sid of [timed, idea]) {
      const d = await f.draft(sid);
      assert.deepEqual([d.status, d.accepted_item_id, d.decided_by, d.poll_open, d.revision], ["accepted", ids[sid], tripAdmin, false, 1]);
    }
    const shown = f.one(r.data.state, timed);
    assert.deepEqual([shown.status, shown.acceptedItemId, shown.decidedBy, shown.interested, shown.pollOpen], ["accepted", ids[timed], tripAdmin, 1, false]);
    // An ordinary plan: every member reads it as one, and the next generation's snapshot holds it.
    for (const uid of [owner, editor, viewer, tripAdmin]) assert.ok((await f.visible(uid, "list_items")).includes(ids[timed]), uid);
    assert.ok(!(await f.visible(stranger, "list_items")).includes(ids[timed]));
    assert.ok((await f.snap()).plans.some(p => p.id === ids[timed] && p.startAt === "2027-03-02T09:00:00Z"));
  } finally { await f.db.close(); }
});

test("a retried accept returns the same item ids and writes nothing", async () => {
  const f = await acceptFixture();
  try {
    const [a, b] = await f.seedDrafts(slot("2027-03-02", "09:00", "10:00"), { name: "Trevi Fountain" });
    const h0 = await f.hashOf();
    const first = await f.accept(owner, [item(a), item(b)], { hash: h0 });
    assert.equal(first.ok, true, JSON.stringify(first));
    const plans = await f.plans();
    const drafts = [await f.draft(a), await f.draft(b)];
    // The same call again (the reply was lost): the snapshot now holds the new plans, so h0 is stale, and that's fine.
    for (const hash of [h0, await f.hashOf(), "0".repeat(64)]) {
      const again = await f.accept(owner, [item(a), item(b)], { hash });
      assert.equal(again.ok, true, JSON.stringify(again));
      assert.deepEqual(again.data.acceptedItemIds, first.data.acceptedItemIds);
      assert.deepEqual(await f.plans(), plans);
      assert.deepEqual([await f.draft(a), await f.draft(b)], drafts);
    }
    // Either one alone too, in either order.
    assert.deepEqual((await f.accept(owner, [item(b)], { hash: h0 })).data.acceptedItemIds, { [b]: first.data.acceptedItemIds[b] });
    assert.equal((await f.plans()).length, plans.length);
  } finally { await f.db.close(); }
});

test("accept day is all or nothing and names each conflicting draft with its reason", async () => {
  const f = await acceptFixture();
  try {
    await f.db.query("UPDATE list_items SET day_date='2027-03-02', start_at='2027-03-02T10:00:00Z', end_at='2027-03-02T11:00:00Z' WHERE id=$1", [p1]);
    const [fine, clash, gone, edited, late, alsoFine] = await f.seedDrafts(
      slot("2027-03-02", "08:00", "09:00"),
      slot("2027-03-02", "10:30", "11:30"),
      { ...slot("2027-03-02", "12:00", "13:00"), status: "discarded", decided_at: new Date().toISOString(), decided_by: owner },
      { ...slot("2027-03-02", "14:00", "15:00"), revision: 2 },
      { ...slot("2027-03-03", "09:00", "10:00"), list_id: T1, day_date: "2027-03-05", start_at: "2027-03-05T09:00:00Z", end_at: "2027-03-05T10:00:00Z" },
      slot("2027-03-02", "16:00", "17:00"));
    const before = await f.plans();
    const day = [fine, clash, gone, edited, late, alsoFine].map(sid => item(sid));
    conflicts(await f.accept(tripAdmin, day), [[clash, "overlap"], [gone, "not_suggested"], [edited, "revision_changed"], [late, "outside_stop"]]);
    // Nothing written: no plan, every draft as it was.
    assert.deepEqual(await f.plans(), before);
    for (const sid of [fine, clash, alsoFine]) assert.equal((await f.draft(sid)).status, "suggested");
    // Without the conflicting ones (and the edit's revision), the rest go in together.
    const ok = await f.accept(tripAdmin, [item(fine), item(edited, 2), item(alsoFine)]);
    assert.equal(ok.ok, true, JSON.stringify(ok));
    assert.deepEqual(Object.keys(ok.data.acceptedItemIds).sort(), [fine, edited, alsoFine].sort());
    assert.equal((await f.plans()).length, before.length + 3);
    // Discard Remaining takes the drafts that are left; the accepted ones stay accepted.
    const rest = await f.call(tripAdmin, "clearlist_trip_ai_discard", { p_items: JSON.stringify([item(clash)]) });
    assert.equal(rest.ok, true, JSON.stringify(rest));
    assert.deepEqual((await f.draft(clash)).status, "discarded");
    for (const sid of [fine, edited, alsoFine]) assert.equal((await f.draft(sid)).status, "accepted");
    // Malformed batches are refused before anything: empty, over 24, a repeated id, extra keys, a string revision.
    const bad = [[], Array.from({ length: 25 }, () => item(randomUUID())), [item(fine), item(fine)], [{ ...item(fine), note: "x" }],
      [{ suggestionId: fine, revision: "1" }], [{ suggestionId: fine.toUpperCase(), revision: 1 }], [item(fine, 1.5)]];
    for (const items of bad) refused(await f.accept(tripAdmin, items), "22023", "invalid_request");
    refused(await f.accept(tripAdmin, [item(fine)], { hash: "nope" }), "22023", "invalid_request");
  } finally { await f.db.close(); }
});

test("drafts accepted together are checked against each other", async () => {
  const f = await acceptFixture();
  try {
    // X 09-10, Y 09:30-10:30 overlaps X, Z 10:15-11:00 overlaps only Y; W 10:00-10:15 touches X and Z.
    const [x, y, z, w] = await f.seedDrafts(slot("2027-03-02", "09:00", "10:00"), slot("2027-03-02", "09:30", "10:30"),
      slot("2027-03-02", "10:15", "11:00"), { ...slot("2027-03-02", "10:00", "10:15"), list_id: T1 });
    // The later draft of an overlapping pair is the one named; a draft that failed blocks nobody after it.
    conflicts(await f.accept(owner, [item(x), item(y), item(z)]), [[y, "overlap"]]);
    conflicts(await f.accept(owner, [item(y), item(x), item(z)]), [[x, "overlap"], [z, "overlap"]]);
    // Drafts on different stops are one party in one place at a time, too.
    conflicts(await f.accept(owner, [item(y), item(w)]), [[w, "overlap"]]);
    // Touching is fine.
    const ok = await f.accept(owner, [item(x), item(z), item(w)]);
    assert.equal(ok.ok, true, JSON.stringify(ok));
    // And now Y overlaps the accepted plans.
    conflicts(await f.accept(owner, [item(y)]), [[y, "overlap"]]);
  } finally { await f.db.close(); }
});

test("a plan added, moved or deleted since validation makes accept answer trip_changed and write nothing", async () => {
  const f = await acceptFixture();
  try {
    await f.db.query("UPDATE list_items SET day_date='2027-03-02', start_at='2027-03-02T07:00:00Z', end_at='2027-03-02T08:00:00Z' WHERE id=$1", [p1]);
    const [d] = await f.seedDrafts(slot("2027-03-02", "09:00", "10:00"));
    const changes = [
      ["added", "INSERT INTO list_items(id, list_id, user_id, name, day_date, start_at, end_at) VALUES ($1, $2, $3, 'Gelato', '2027-03-05', '2027-03-05T15:00:00Z', '2027-03-05T15:30:00Z')", [randomUUID(), S2, editor]],
      ["moved", "UPDATE list_items SET start_at='2027-03-02T07:30:00Z' WHERE id=$1", [p1]],
      ["deleted", "UPDATE list_items SET deleted_at=now() WHERE id=$1", [pT]],
      ["stop dates", "UPDATE grocery_lists SET event_end_at='2027-03-08T18:00:00Z' WHERE id=$1", [S2]],
    ];
    for (const [label, sql, params] of changes) {
      const h0 = await f.hashOf();
      await f.db.query(sql, params);
      const before = await f.plans();
      refused(await f.accept(owner, [item(d)], { hash: h0 }), "P0001", "trip_changed", undefined);
      assert.deepEqual(await f.plans(), before, label);
      assert.equal((await f.draft(d)).status, "suggested", label);
    }
    // Notes and costs aren't in the snapshot: the hash holds and the accept goes ahead.
    const h1 = await f.hashOf();
    await f.db.query("UPDATE list_items SET notes='Bring cash', cost_minor=1200, currency='EUR' WHERE id=$1", [p1]);
    assert.equal((await f.accept(owner, [item(d)], { hash: h1 })).ok, true);
  } finally { await f.db.close(); }
});

test("accept and edit matrix: editors, viewers, strangers, removed or demoted admins and accounts being deleted can't, and another trip's suggestion id is not found", async () => {
  const f = await acceptFixture();
  try {
    const [d, forEdit, mine, adas] = await f.seedDrafts({ poll_open: true }, { poll_open: true }, {}, {});
    const plans = await f.plans();
    const rows = async () => (await f.db.query("SELECT * FROM trip_ai_suggestions ORDER BY id")).rows;
    const drafts = await rows();
    const theirs = { nodes: [{ id: R, parentId: null, name: "Italy", startDate: null, endDate: null, zone: null, place: null }], plans: [] };
    for (const [name, uid] of ACTORS.filter(([n]) => NOT_ALLOWED[n])) {
      const opts = OUTSIDERS.has(name) ? { local: theirs } : {};
      refused(await f.accept(uid, [item(d)], opts), ...NOT_ALLOWED[name]);
      refused(await f.edit(uid, forEdit, 1, { name: "Mine now" }, opts), ...NOT_ALLOWED[name]);
      refused(await f.edit(uid, forEdit, 1, times("2027-03-02", "09:00", "10:00"), opts), ...NOT_ALLOWED[name]);
      // Without an upload, their own local trip can't be checked at all.
      if (OUTSIDERS.has(name)) refused(await f.accept(uid, [item(d)]), "22023", "snapshot_required");
    }
    assert.deepEqual(await f.plans(), plans);
    assert.deepEqual(await rows(), drafts);
    // Owner and admin may.
    assert.equal((await f.accept(owner, [item(mine)])).ok, true);
    assert.equal((await f.accept(tripAdmin, [item(adas)])).ok, true);
    assert.equal((await f.edit(tripAdmin, forEdit, 1, { name: "Pantheon at dusk" })).ok, true);
    // Ada demoted to viewer loses it (her grant goes with the role); made an editor again, she's still not an admin.
    await f.as(owner, "UPDATE list_shares SET role='viewer' WHERE list_id=$1 AND user_id=$2", [R, tripAdmin]);
    refused(await f.accept(tripAdmin, [item(d)]), "42501", "forbidden", ADMINS_ONLY);
    await f.as(owner, "UPDATE list_shares SET role='editor' WHERE list_id=$1 AND user_id=$2", [R, tripAdmin]);
    refused(await f.edit(tripAdmin, d, 1, { name: "x" }), "42501", "forbidden", ADMINS_ONLY);
    // Forged ids: another trip's draft, a draft of this trip named under another trip, someone else's local draft on the
    // same trip id, an unknown id; alone or in a batch with a good one. One answer, and nothing written.
    const [onXR] = await f.seedDrafts({ trip_id: XR, list_id: XS, zone: "Europe/Madrid" });
    const LT = randomUUID();
    const local = { nodes: [{ id: LT, parentId: null, name: "Home", startDate: "2027-05-01", endDate: "2027-05-02", zone: "Europe/London", place: null }], plans: [] };
    const [samsLocal] = await f.seedDrafts({ trip_id: LT, list_id: LT, mode: "local", owner_user_id: stranger, zone: "Europe/London" });
    for (const [uid, items, opts] of [[owner, [item(onXR)], {}], [owner, [item(d), item(onXR)], {}], [other, [item(d)], { trip: XR }],
      [editor, [item(samsLocal)], { trip: LT, local }], [owner, [item(randomUUID())], {}]]) {
      refused(await f.accept(uid, items, opts), "42501", "forbidden", NOT_MEMBER);
      refused(await f.edit(uid, items.at(-1).suggestionId, 1, { name: "Forged" }, opts), "42501", "forbidden", NOT_MEMBER);
    }
    assert.equal((await f.draft(d)).status, "suggested");
    assert.equal((await f.draft(onXR)).status, "suggested");
    // Clients can't call either: only the Edge function, as the service role.
    for (const [fn, args] of [["clearlist_trip_ai_accept", { p_actor: owner, p_trip: R, p_items: JSON.stringify([item(d)]), p_snapshot_hash: "0".repeat(64), p_local: null }],
      ["clearlist_trip_ai_edit", { p_actor: owner, p_trip: R, p_suggestion: d, p_revision: 1, p_changes: '{"name":"x"}', p_checks: null, p_snapshot_hash: "0".repeat(64), p_local: null }],
      ["clearlist_trip_ai_lock_trip", { p_trip: R }]]) {
      for (const uid of [owner, null]) refused(await f.call(uid, fn, args), "42501", undefined, new RegExp(`permission denied for function ${fn}`));
    }
  } finally { await f.db.close(); }
});

test("the second of two admins accepting the same draft gets the accepted state and no second plan", async () => {
  const f = await acceptFixture();
  try {
    const [d] = await f.seedDrafts(slot("2027-03-02", "09:00", "10:00"));
    // Both looked at the trip before either committed.
    const h0 = await f.hashOf();
    const olive = await f.accept(owner, [item(d)], { hash: h0 });
    const ada = await f.accept(tripAdmin, [item(d)], { hash: h0 });
    assert.equal(ada.ok, true, JSON.stringify(ada));
    assert.deepEqual(ada.data.acceptedItemIds, olive.data.acceptedItemIds);
    const shown = f.one(ada.data.state, d);
    assert.deepEqual([shown.status, shown.decidedBy, shown.acceptedItemId], ["accepted", owner, olive.data.acceptedItemIds[d]]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM list_items WHERE name = 'Pantheon'")).rows[0].n, 1);
    // A batch that holds it and a new draft: the new one is checked against the trip as it is now.
    const [e] = await f.seedDrafts({ ...slot("2027-03-02", "09:30", "10:30"), name: "Trevi Fountain" });
    conflicts(await f.accept(tripAdmin, [item(d), item(e)], { hash: h0 }), [[e, "overlap"]]);
  } finally { await f.db.close(); }
});

test("a deleted or moved-out stop refuses its drafts", async () => {
  const f = await acceptFixture();
  try {
    const [onS2, onT1, idea] = await f.seedDrafts({ ...slot("2027-03-05", "09:00", "10:00"), list_id: S2 },
      { ...slot("2027-03-02", "09:00", "10:00"), list_id: T1 }, { list_id: S2, name: "Boboli Gardens" });
    // Florence deleted: its drafts, timed or not.
    await f.db.query("UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [S2]);
    conflicts(await f.accept(owner, [item(onS2), item(onT1), item(idea)]), [[onS2, "stop_gone"], [idea, "stop_gone"]]);
    // Trastevere moved to Olive's Lisbon trip.
    await f.db.query("UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [P, T1]);
    conflicts(await f.accept(owner, [item(onT1)]), [[onT1, "stop_gone"]]);
    // Nor can an edit move a draft onto a stop that isn't the trip's.
    const [d] = await f.seedDrafts({});
    for (const list of [S2, T1, XS, randomUUID()]) conflicts(await f.edit(owner, d, 1, { listId: list }), [[d, "stop_gone"]]);
    assert.equal((await f.draft(d)).revision, 1);
    // Restored, Florence's drafts can be accepted again.
    await f.db.query("UPDATE grocery_lists SET deleted_at=NULL WHERE id=$1", [S2]);
    assert.equal((await f.accept(owner, [item(onS2), item(idea)])).ok, true);
  } finally { await f.db.close(); }
});

test("a local accept writes no plan and returns fresh ids", async () => {
  const f = await acceptFixture();
  try {
    const LT = randomUUID(), LS = randomUUID();
    const local = {
      nodes: [{ id: LT, parentId: null, name: "Home", startDate: null, endDate: null, zone: null, place: null },
        { id: LS, parentId: LT, name: "Bath", startDate: "2027-05-01", endDate: "2027-05-03", zone: "Europe/London", place: null }],
      plans: [{ id: randomUUID(), listId: LS, name: "Spa", dayDate: "2027-05-01", startAt: "2027-05-01T10:00:00Z", endAt: "2027-05-01T11:00:00Z",
        durationMinutes: null, place: null, travelMode: null, booked: false }] };
    const mine = { trip_id: LT, list_id: LS, mode: "local", owner_user_id: editor, zone: "Europe/London" };
    const [timed, idea, clash] = await f.seedDrafts({ ...mine, ...slot("2027-05-01", "12:00", "13:00") }, { ...mine, name: "Roman Baths" },
      { ...mine, ...slot("2027-05-01", "10:30", "11:30") });
    const before = await f.plans();
    // The upload is the snapshot: the Spa blocks 10:00-11:00.
    conflicts(await f.accept(editor, [item(timed), item(clash)], { trip: LT, local }), [[clash, "overlap"]]);
    const r = await f.accept(editor, [item(timed), item(idea)], { trip: LT, local });
    assert.equal(r.ok, true, JSON.stringify(r));
    const ids = r.data.acceptedItemIds;
    assert.equal(new Set(Object.values(ids)).size, 2);
    for (const v of Object.values(ids)) assert.match(v, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    // No plan anywhere: the app inserts them once, with these ids.
    assert.deepEqual(await f.plans(), before);
    assert.deepEqual([(await f.draft(timed)).status, (await f.draft(timed)).accepted_item_id], ["accepted", ids[timed]]);
    assert.deepEqual(r.data.state.suggestions.filter(s => s.status === "accepted").map(s => [s.id, s.acceptedItemId]).sort(),
      [[timed, ids[timed]], [idea, ids[idea]]].sort());
    // Retried: the same ids.
    assert.deepEqual((await f.accept(editor, [item(timed), item(idea)], { trip: LT, local })).data.acceptedItemIds, ids);
    // The upload is required, its hash must be the one the Edge function checked, and a shared trip takes none.
    refused(await f.svc("clearlist_trip_ai_accept", { p_actor: editor, p_trip: LT, p_items: JSON.stringify([item(clash)]),
      p_snapshot_hash: "0".repeat(64), p_local: null }), "22023", "snapshot_required");
    const [other1] = await f.seedDrafts({ ...mine, ...slot("2027-05-02", "12:00", "13:00") });
    refused(await f.accept(editor, [item(other1)], { trip: LT, local, hash: "0".repeat(64) }), "P0001", "trip_changed");
    const [shared] = await f.seedDrafts({});
    refused(await f.accept(owner, [item(shared)], { local }), "22023", "snapshot_not_allowed");
    // Someone else using the same trip id can't touch them.
    refused(await f.accept(stranger, [item(other1)], { trip: LT, local }), "42501", "forbidden", NOT_MEMBER);
  } finally { await f.db.close(); }
});

test("edit: a name change keeps the revision and votes; a time, day, stop or mode change starts a new revision, closes the poll and marks it revised", async () => {
  const f = await acceptFixture();
  try {
    const [d] = await f.seedDrafts({ ...slot("2027-03-02", "09:00", "10:00"), poll_open: true, validation: "stale", travel_minutes: 12,
      route_source: "apple", route_checked_at: "2026-12-15T10:00:00Z" });
    await f.vote(viewer, d, 1, "yes");
    await f.vote(editor, d, 1, "no");
    const plans = await f.plans();
    const shown = async () => f.one((await f.state(viewer)).data, d);
    // A name: same revision, poll and votes, even with a stale hash (no lock needed).
    let r = await f.edit(tripAdmin, d, 1, { name: "Pantheon at dusk" }, { hash: "0".repeat(64) });
    assert.equal(r.ok, true, JSON.stringify(r));
    let s = await shown();
    assert.deepEqual([s.name, s.revision, s.pollOpen, s.interested, s.notInterested, s.myVote, s.pollRevisedAt, s.validation],
      ["Pantheon at dusk", 1, true, 1, 1, "yes", null, "stale"]);
    // Sending the same day and times again changes nothing material.
    assert.equal((await f.edit(tripAdmin, d, 1, times("2027-03-02", "09:00", "10:00"))).ok, true);
    assert.equal((await shown()).revision, 1);
    // New times: revision 2, poll closed and marked revised, votes no longer count, the route from the Edge function's check.
    r = await f.edit(tripAdmin, d, 1, times("2027-03-02", "13:00", "14:30"), { checks: CHECKS });
    assert.equal(r.ok, true, JSON.stringify(r));
    s = await shown();
    assert.deepEqual([s.revision, s.pollOpen, s.interested, s.notInterested, s.myVote, s.startAt, s.endAt, s.validation, s.travelMinutes,
      s.routeCheckedAt], [2, false, 0, 0, null, "2027-03-02T13:00:00Z", "2027-03-02T14:30:00Z", "current", 9, "2026-12-16T10:00:00Z"]);
    const revisedAt = s.pollRevisedAt;
    assert.ok(Math.abs(Date.parse(revisedAt) - Date.now()) < 5000, revisedAt);
    // The old revision is gone; votes are per revision.
    conflicts(await f.edit(tripAdmin, d, 1, { name: "Old" }), [[d, "revision_changed"]]);
    // Another stop (Trastevere, Rome's zone): revision 3; the poll was already closed, so pollRevisedAt stays. Without a
    // check from the Edge function the placement needs checking and has no route.
    assert.equal((await f.edit(owner, d, 2, { listId: T1 })).ok, true);
    s = await shown();
    assert.deepEqual([s.revision, s.listId, s.zone, s.pollRevisedAt, s.validation, s.travelMinutes, s.routeSource, s.routeCheckedAt],
      [3, T1, "Europe/Rome", revisedAt, "needs_checking", null, null, null]);
    // A mode: the transport follows it (drive keeps a car or taxi already chosen, else a car).
    await f.db.query("UPDATE trip_ai_suggestions SET transport='taxi' WHERE id=$1", [d]);
    for (const [mode, transport, rev] of [["drive", "taxi", 4], ["walk", "walk", 5], ["drive", "car", 6], ["transit", "transit", 7]]) {
      assert.equal((await f.edit(owner, d, rev - 1, { travelMode: mode })).ok, true);
      assert.deepEqual([(await f.draft(d)).travel_mode, (await f.draft(d)).transport, (await f.draft(d)).revision], [mode, transport, rev]);
    }
    // To a stop in another zone: the draft takes the stop's zone, and its day and times are checked in it.
    await f.db.query("UPDATE grocery_lists SET place_tz='Europe/Zurich' WHERE id=$1", [S2]);
    conflicts(await f.edit(owner, d, 7, { listId: S2 }), [[d, "outside_stop"]]);
    assert.equal((await f.edit(owner, d, 7, { listId: S2, ...times("2027-03-05", "09:00", "10:00") })).ok, true);
    assert.deepEqual([(await f.draft(d)).zone, (await f.draft(d)).list_id, (await f.draft(d)).revision], ["Europe/Zurich", S2, 8]);
    // A day's Idea, then a plain Idea: still material.
    assert.equal((await f.edit(owner, d, 8, { dayDate: "2027-03-06", startAt: null, endAt: null })).ok, true);
    assert.equal((await f.edit(owner, d, 9, { dayDate: null, startAt: null, endAt: null })).ok, true);
    assert.deepEqual([(await f.draft(d)).revision, (await f.draft(d)).day_date, (await f.draft(d)).start_at], [10, null, null]);
    // A decided draft can't be edited.
    await f.call(owner, "clearlist_trip_ai_discard", { p_items: JSON.stringify([item(d, 10)]) });
    conflicts(await f.edit(owner, d, 10, { name: "Late" }), [[d, "not_suggested"]]);
    // Edits never touch a plan.
    assert.deepEqual(await f.plans(), plans);
  } finally { await f.db.close(); }
});

test("an edit's new placement is checked like an accept, and malformed changes are refused before anything", async () => {
  const f = await acceptFixture();
  try {
    await f.db.query("UPDATE list_items SET day_date='2027-03-02', start_at='2027-03-02T10:00:00Z', end_at='2027-03-02T11:00:00Z' WHERE id=$1", [p1]);
    const [d] = await f.seedDrafts({ ...slot("2027-03-02", "08:00", "09:00"), poll_open: true });
    const unchanged = await f.draft(d);
    // Hard rules: the plan's hour, a day Rome doesn't have, past local midnight (23:30-00:30 in Rome), Florence's days.
    conflicts(await f.edit(owner, d, 1, times("2027-03-02", "10:30", "11:30")), [[d, "overlap"]]);
    conflicts(await f.edit(owner, d, 1, times("2027-03-06", "10:30", "11:30")), [[d, "outside_stop"]]);
    conflicts(await f.edit(owner, d, 1, times("2027-03-02", "22:30", "23:30")), [[d, "outside_stop"]]);
    conflicts(await f.edit(owner, d, 1, { listId: S2 }), [[d, "outside_stop"]]);
    // The trip changed since the Edge function looked (a material change only).
    const h0 = await f.hashOf();
    await f.db.query("UPDATE list_items SET start_at='2027-03-02T10:15:00Z' WHERE id=$1", [p1]);
    refused(await f.edit(owner, d, 1, times("2027-03-02", "12:00", "13:00"), { hash: h0 }), "P0001", "trip_changed");
    assert.deepEqual(await f.draft(d), unchanged);
    // Malformed: invalid_request, nothing changed.
    const bad = [{}, { note: "x" }, { name: 1 }, { name: "" }, { name: "x".repeat(201) }, { name: "Tab\there" }, { dayDate: "2027-03-02" },
      { startAt: "2027-03-02T12:00:00Z", endAt: "2027-03-02T13:00:00Z" }, times("2027-02-30", "12:00", "13:00"),
      { ...times("2027-03-02", "12:00", "13:00"), startAt: "2027-03-02T12:00:00.000Z" }, times("2027-03-02", "13:00", "12:00"),
      { dayDate: "2027-03-02", startAt: "2027-03-02T12:00:00Z", endAt: null }, { dayDate: null, startAt: "2027-03-02T12:00:00Z", endAt: "2027-03-02T13:00:00Z" },
      { dayDate: "2027-03-02", startAt: "2027-03-02T01:00:00Z", endAt: "2027-03-02T10:00:00Z" }, { travelMode: "fly" }, { travelMode: "car" },
      { listId: "ABCDEF00-0000-4000-8000-000000000011" }, { listId: 7 }, { revision: 2 }, { status: "accepted" }];
    for (const changes of bad) refused(await f.edit(owner, d, 1, changes), "22023", "invalid_request", undefined);
    for (const checks of [{ ...CHECKS, extra: 1 }, { ...CHECKS, validation: "stale" }, { ...CHECKS, travelMinutes: 601 },
      { ...CHECKS, travelMinutes: 1.5 }, { ...CHECKS, routeSource: "google" }, { ...CHECKS, routeCheckedAt: "yesterday" }, (({ routeSource, ...c }) => c)(CHECKS), []]) {
      refused(await f.edit(owner, d, 1, times("2027-03-02", "12:00", "13:00"), { checks }), "22023", "invalid_request", undefined);
    }
    refused(await f.edit(owner, d, 1, { name: "x" }, { hash: null }), "22023", "invalid_request");
    refused(await f.edit(owner, d, 1, { name: "x" }, { local: { nodes: [], plans: [] } }), "22023", "snapshot_not_allowed");
    assert.deepEqual(await f.draft(d), unchanged);
  } finally { await f.db.close(); }
});

test("what blocks a draft: plans by instant on any stop, an unknown end is an hour, stays and untimed plans block nothing, and a draft keeps to its stop's local day", async () => {
  const f = await acceptFixture();
  try {
    // A hotel stay across Rome's days; Da Enzo at 12:00 with no end; the passports at 15:00 for 30 minutes; the Uffizi with a day only;
    // a crossed-out plan at 17:00 and a ticked one at 19:00.
    await f.db.query("UPDATE list_items SET start_at='2027-03-01T14:00:00Z', end_at='2027-03-04T09:00:00Z', day_date='2027-03-01' WHERE id=$1", [p1]);
    await f.db.query("UPDATE list_items SET start_at='2027-03-02T12:00:00Z', day_date='2027-03-02' WHERE id=$1", [pT]);
    await f.db.query("UPDATE list_items SET start_at='2027-03-02T15:00:00Z', duration_minutes=30, day_date='2027-03-02' WHERE id=$1", [pR]);
    await f.db.query("UPDATE list_items SET day_date='2027-03-02' WHERE id=$1", [p2]);
    await f.db.query(`INSERT INTO list_items(id, list_id, user_id, name, day_date, start_at, end_at, crossed_out_at, is_checked) VALUES
      ($1, $3, $4, 'Skipped', '2027-03-02', '2027-03-02T17:00:00Z', '2027-03-02T18:00:00Z', now(), false),
      ($2, $3, $4, 'Done', '2027-03-02', '2027-03-02T19:00:00Z', '2027-03-02T20:00:00Z', now(), true)`, [randomUUID(), randomUUID(), S1, owner]);
    const snapshot = await f.snap();
    const reason = async (list, day, start, end, snap = snapshot) => f.serviceCall("clearlist_trip_ai_conflict", { p_snapshot: JSON.stringify(snap),
      p_list: list, p_day: day, p_start: start && `${day}T${start}:00Z`, p_end: end && `${day}T${end}:00Z`, p_taken: "{}" });
    for (const [list, day, start, end, expected] of [
      [S1, "2027-03-02", "09:00", "11:00", null], // inside the stay
      [S1, "2027-03-02", "12:30", "13:30", "overlap"], // Da Enzo's assumed hour
      [S1, "2027-03-02", "11:30", "12:01", "overlap"],
      [S1, "2027-03-02", "13:00", "14:00", null], // touching
      [S1, "2027-03-02", "15:15", "16:00", "overlap"], // the passports' 30 minutes
      [S1, "2027-03-02", "15:30", "16:30", null],
      [S1, "2027-03-02", "17:15", "17:45", null], // crossed out
      [S1, "2027-03-02", "19:15", "19:45", "overlap"], // crossed out but ticked
      [T1, "2027-03-02", "15:10", "15:20", "overlap"], // a plan on the root blocks every stop
      [S1, "2027-03-02", "22:00", "23:00", null], // ends at local midnight
      [S1, "2027-03-02", "22:30", "23:30", "outside_stop"], // past it
      [S1, "2027-03-02", "23:30", "23:45", "outside_stop"], // starts on the 3rd in Rome
      [S1, "2027-03-05", "09:00", "10:00", "outside_stop"], // Rome ends on the 4th
      [S1, "2027-03-02", null, null, null], // a day's Idea
      [S1, "2027-03-09", null, null, "outside_stop"],
      [S1, null, null, null, null], // an Idea
      [R, "2027-03-02", null, null, "outside_stop"], // Italy has no zone
      [XS, null, null, null, "stop_gone"],
    ]) assert.equal(await reason(list, day, start, end), expected, `${list} ${day} ${start}-${end}`);
    // A local upload's zone the server doesn't know is no zone.
    const mars = { nodes: [{ ...snapshot.nodes.find(n => n.id === S1), zone: "Mars/Olympus" }], plans: [] };
    assert.equal(await reason(S1, "2027-03-02", "09:00", "10:00", mars), "outside_stop");
    // Through accept, the same answers.
    const [stay, enzo] = await f.seedDrafts(slot("2027-03-02", "09:00", "11:00"), slot("2027-03-02", "12:30", "13:30"));
    conflicts(await f.accept(owner, [item(stay), item(enzo)]), [[enzo, "overlap"]]);
  } finally { await f.db.close(); }
});

test("undo discard and decisions: a discarded draft can't be accepted until it is restored, and an accepted one can't be discarded or restored", async () => {
  const f = await acceptFixture();
  try {
    const [d, neighbour] = await f.seedDrafts({ ...slot("2027-03-02", "09:00", "10:00"), poll_open: true },
      { ...slot("2027-03-02", "12:00", "13:00"), name: "Trevi Fountain" });
    await f.vote(viewer, d, 1, "yes");
    const discard = items => f.call(owner, "clearlist_trip_ai_discard", { p_items: JSON.stringify(items) });
    const restore = (sid, rev) => f.call(owner, "clearlist_trip_ai_restore", { p_suggestion: sid, p_revision: rev });
    assert.equal((await discard([item(d)])).ok, true);
    conflicts(await f.accept(owner, [item(d)]), [[d, "not_suggested"]]);
    conflicts(await f.edit(owner, d, 1, { name: "x" }), [[d, "not_suggested"]]);
    // Undo: the same revision, stale, and it can be accepted; the vote it had still counts.
    assert.equal((await restore(d, 1)).ok, true);
    const r = await f.accept(owner, [item(d)]);
    assert.equal(r.ok, true, JSON.stringify(r));
    const shown = f.one(r.data.state, d);
    assert.deepEqual([shown.status, shown.revision, shown.interested, shown.pollOpen], ["accepted", 1, 1, false]);
    // Accepted is final: no discard, no restore (the neighbour was stale already and stays suggested).
    const st = await discard([item(d)]);
    assert.deepEqual([st.ok, st.hint], [false, "not_suggested"]);
    assert.deepEqual([(await restore(d, 1)).hint], ["not_restorable"]);
    assert.equal((await f.draft(neighbour)).status, "suggested");
    // And accepting it again answers the same plan.
    assert.deepEqual((await f.accept(owner, [item(d)])).data.acceptedItemIds, r.data.acceptedItemIds);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM list_items WHERE id=$1", [r.data.acceptedItemIds[d]])).rows[0].n, 1);
  } finally { await f.db.close(); }
});

test("accepted plans are valid rows for older apps", async () => {
  const f = await acceptFixture();
  try {
    const [d] = await f.seedDrafts({ ...slot("2027-03-02", "09:00", "10:30"), ...PLACE, name: "Galleria Borghese" });
    const r = await f.accept(owner, [item(d)]);
    const id = r.data.acceptedItemIds[d];
    const row = (await f.db.query("SELECT * FROM list_items WHERE id=$1", [id])).rows[0];
    // Every column an older build reads or writes, as its own inserts leave them; the stamp trigger ran.
    const NULLS = ["emoji", "checked_at", "checked_by", "recipe_source", "estimated_price", "notes", "price", "cloudkit_record_id", "deleted_at",
      "assignee_id", "assignee_name", "due_at", "link", "crossed_out_at", "crossed_out_by", "duration_minutes", "booking_ref", "cost_minor",
      "currency", "link_price_minor", "link_price_currency", "link_price_at", "link_price_key", "meal", "meal_shopping", "cancel_by", "facts",
      // The server's own columns of 20261219100100 (who ticked, a pending tick, the removal and the scrub).
      "checked_by_id", "tick_pending_by", "tick_pending_at", "tick_pending_name", "removed_at", "removed_by", "removed_kind", "purged_at"];
    for (const c of NULLS) assert.equal(row[c], null, c);
    assert.deepEqual([row.quantity, row.unit, row.category, row.source, row.is_checked, row.version, row.user_id, row.last_modified_by, row.added_by],
      ["1.00", "each", "other", "manual", false, 1, owner, owner, "Olive"]);
    assert.ok(row.last_modified_at && row.created_at && row.updated_at);
    assert.equal(Object.keys(row).length, NULLS.length + 26, Object.keys(row).join(","));
    // Members treat it as any plan: an editor edits it, the owner deletes it, as the apps do.
    await f.as(editor, "UPDATE list_items SET notes='Book ahead', start_at='2027-03-02T09:30:00Z', end_at='2027-03-02T11:00:00Z' WHERE id=$1", [id]);
    const edited = (await f.db.query("SELECT notes, version, last_modified_by, added_by, user_id FROM list_items WHERE id=$1", [id])).rows[0];
    assert.deepEqual(edited, { notes: "Book ahead", version: 2, last_modified_by: editor, added_by: "Olive", user_id: owner });
    await f.as(owner, "UPDATE list_items SET deleted_at=now() WHERE id=$1", [id]);
    // The draft stays accepted (undo accept isn't offered); a deleted plan never comes back from the server.
    assert.equal((await f.draft(d)).status, "accepted");
    assert.equal((await f.accept(owner, [item(d)])).data.acceptedItemIds[d], id);
    assert.ok((await f.db.query("SELECT deleted_at FROM list_items WHERE id=$1", [id])).rows[0].deleted_at);
  } finally { await f.db.close(); }
});

test("the lock is taken on the trip's lists then plans in id order", async () => {
  const f = await acceptFixture();
  try {
    // The order, from the bodies: lists, then plans (deleted ones too, so restoring one waits: F1 review L6), then the
    // snapshot; accept locks the admin's standing, then the trip, reads their rights again, then locks the drafts,
    // checks them, then the hash, then writes.
    const body = async fn => (await f.db.query("SELECT pg_get_functiondef($1::regprocedure) AS d", [fn])).rows[0].d;
    const order = (text, patterns) => {
      const at = patterns.map(p => { const m = p.exec(text); assert.ok(m, `${p}`); return m.index; });
      assert.deepEqual([...at].sort((a, b) => a - b), at, JSON.stringify(at));
    };
    const lockTrip = await body("public.clearlist_trip_ai_lock_trip(uuid)");
    order(lockTrip, [/FROM public\.grocery_lists l WHERE l\.id = p_trip OR l\.root_list_id = p_trip ORDER BY l\.id FOR UPDATE/,
      /l\.root_list_id = p_trip\)\s+ORDER BY i\.id FOR UPDATE/, /RETURN public\.clearlist_trip_ai_snapshot\(p_trip\)/]);
    assert.ok(!/deleted_at/.test(lockTrip), "deleted plans are locked too");
    order(await body("public.clearlist_trip_ai_accept(uuid,uuid,jsonb,text,jsonb)"), [/clearlist_trip_ai_lock_actor\(p_trip, p_actor\)/,
      /clearlist_trip_ai_decision_snapshot\(v_mode, p_trip, p_local\)/, /clearlist_trip_ai_recheck\(p_actor, p_trip, v_mode\)/,
      /clearlist_trip_ai_own_drafts\(/, /WHERE s\.id = ANY\(v_ids\) ORDER BY s\.id FOR UPDATE/, /clearlist_trip_ai_conflict\(/,
      /HINT = 'conflict'/, /HINT = 'trip_changed'/, /INSERT INTO public\.list_items/]);
    // Inside one transaction: exactly the trip's lists (a deleted one too) and its plans (a deleted one too) are locked;
    // another trip's and the drafts' tables' neighbours aren't.
    await f.db.query("UPDATE list_items SET deleted_at=now() WHERE id=$1", [pT]);
    const [d] = await f.seedDrafts(slot("2027-03-02", "09:00", "10:00"));
    const hash = await f.hashOf();
    await f.db.exec("BEGIN");
    try {
      await f.asUser(null, "service_role");
      await f.db.query("SELECT clearlist_trip_ai_accept($1, $2, $3, $4, NULL)", [owner, R, JSON.stringify([item(d)]), hash]);
      await f.db.exec("RESET ROLE");
      const txid = (await f.db.query("SELECT txid_current()::text AS t")).rows[0].t;
      const locked = async table => (await f.db.query(`SELECT id FROM ${table} WHERE xmax::text = $1 ORDER BY id`, [txid])).rows.map(r => r.id);
      assert.deepEqual(await locked("grocery_lists"), [R, S1, S2, T1].sort());
      assert.deepEqual(await locked("list_items"), [pR, p1, p2, pT].sort());
      assert.ok(!(await locked("list_items")).includes(px));
      const modes = (await f.db.query(`SELECT c.relname, l.mode FROM pg_locks l JOIN pg_class c ON c.oid = l.relation
        WHERE l.locktype = 'relation' AND c.relname IN ('grocery_lists', 'list_items') AND l.mode = 'RowShareLock' ORDER BY 1`)).rows;
      assert.deepEqual(modes.map(m => m.relname), ["grocery_lists", "list_items"]);
    } finally { await f.db.exec("ROLLBACK"); await f.admin(); }
    assert.equal((await f.draft(d)).status, "suggested");
    // A name-only edit locks nothing of the trip; a material one locks it as an accept does.
    for (const [changes, lists] of [[{ name: "Pantheon at dusk" }, []], [times("2027-03-02", "12:00", "13:00"), [R, S1, S2, T1].sort()]]) {
      await f.db.exec("BEGIN");
      try {
        await f.asUser(null, "service_role");
        await f.db.query("SELECT clearlist_trip_ai_edit($1, $2, $3, 1, $4, NULL, $5, NULL)", [owner, R, d, JSON.stringify(changes), hash]);
        await f.db.exec("RESET ROLE");
        const txid = (await f.db.query("SELECT txid_current()::text AS t")).rows[0].t;
        assert.deepEqual((await f.db.query("SELECT id FROM grocery_lists WHERE xmax::text = $1 ORDER BY id", [txid])).rows.map(r => r.id), lists);
      } finally { await f.db.exec("ROLLBACK"); await f.admin(); }
    }
  } finally { await f.db.close(); }
});
