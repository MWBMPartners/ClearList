import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import {
  ACTORS, ADMINS_ONLY, editor, id, INVALID, L, NOT_MEMBER, other, owner, P, pending, R, removed, S1, S2, stranger, T1,
  tripAdmin, tripAiFixture, viewer, XR, XS,
} from "./trip-ai-fixture.mjs";

// AI trip drafts, polls, votes, consents and runs (20261216150000_trip_ai,
// part 2; the AI trips plan's batch B1b; contract android/docs/API_CONTRACT.md
// §2.15, §3.22-§3.27). Olive owns trip R, shared with Eddie (editor), Vera
// (viewer), Ada (editor, admin) and Pat (editor, admin, account being
// deleted); Remy was removed; Sam is on nothing; Xavi owns trip XR.

const ago = (hours) => new Date(Date.now() - hours * 3600000).toISOString();
const TIMED = { day_date: "2027-03-02", start_at: "2027-03-02T09:00:00Z", end_at: "2027-03-02T11:00:00Z" };
const at = (day, hh, hours = 2) => ({ day_date: day, start_at: `${day}T${hh}:00:00Z`, end_at: new Date(Date.parse(`${day}T${hh}:00:00Z`) + hours * 3600000).toISOString() });
const refused = (r, code, message, hint) => {
  assert.equal(r.ok, false, JSON.stringify(r));
  assert.equal(r.code, code, JSON.stringify(r));
  if (message instanceof RegExp) assert.match(r.message, message); else if (message !== undefined) assert.equal(r.message, message);
  if (hint !== undefined) assert.equal(r.hint, hint, JSON.stringify(r));
};
const noExecute = fn => new RegExp(`permission denied for function ${fn}`);
/** The refusal every caller who isn't a member gets for a draft, by actor name (for a trip, see alone()). */
const OUTSIDE = {
  stranger: ["42501", NOT_MEMBER, "forbidden"], other: ["42501", NOT_MEMBER, "forbidden"], removed: ["42501", NOT_MEMBER, "forbidden"],
  deleting: ["42501", NOT_MEMBER, "account_unavailable"],
};

/** [r] is [uid]'s own empty local trip of [trip], exactly what an id that doesn't exist answers: an id someone isn't on
 *  tells them nothing (F1 review L1). */
function alone(r, uid, trip) {
  assert.equal(r.ok, true, JSON.stringify(r));
  const { serverTime: _t, ...rest } = r.data;
  assert.deepEqual(rest, { tripId: trip, mode: "local", available: false, policyVersion: 1, isOwner: true, canManage: true, ownerId: uid,
    adminIds: [], memberCount: 1, consent: { always: false, grantedAt: null }, run: null, suggestions: [] }, `${uid} on ${trip}`);
}

async function draftsFixture() {
  const f = await tripAiFixture();
  const vote = (uid, suggestion, revision, value) => f.call(uid, "clearlist_trip_ai_vote", { p_suggestion: suggestion, p_revision: revision, p_value: value });
  const poll = (uid, suggestion, revision, open) => f.call(uid, "clearlist_trip_ai_poll", { p_suggestion: suggestion, p_revision: revision, p_open: open });
  const discard = (uid, items) => f.call(uid, "clearlist_trip_ai_discard", { p_items: JSON.stringify(items) });
  const restore = (uid, suggestion, revision) => f.call(uid, "clearlist_trip_ai_restore", { p_suggestion: suggestion, p_revision: revision });
  const revoke = (uid, trip) => f.call(uid, "clearlist_trip_ai_revoke_consent", { p_trip: trip });
  const draft = async sid => (await f.db.query("SELECT status, revision, validation, poll_open, decided_by, decided_at FROM trip_ai_suggestions WHERE id=$1", [sid])).rows[0];
  const votes = async sid => (await f.db.query("SELECT user_id || '|' || value || '|' || revision AS k FROM trip_ai_votes WHERE suggestion_id=$1 ORDER BY 1", [sid])).rows.map(r => r.k);
  const one = (state, sid) => state.suggestions.find(s => s.id === sid);
  return { ...f, vote, poll, discard, restore, revoke, draft, votes, one };
}

test("state matrix: every member reads drafts, tallies and their own vote; anyone else gets their own empty local trip, as for an id that doesn't exist; anon and accounts being deleted get 42501", async () => {
  const f = await draftsFixture();
  try {
    const [open, idea, undoable, oldDiscard, accepted, oldAccepted, superseded] = await f.seedDrafts(
      { ...at("2027-03-02", "09"), poll_open: true },
      { list_id: S2, name: "Boboli Gardens", category: "nature", day_date: null },
      { ...at("2027-03-01", "09"), status: "discarded", decided_at: ago(1), decided_by: owner },
      { ...at("2027-03-01", "13"), status: "discarded", decided_at: ago(48), decided_by: owner },
      { ...at("2027-03-02", "08", 1), status: "accepted", accepted_item_id: randomUUID(), decided_at: ago(240), decided_by: tripAdmin },
      { status: "accepted", accepted_item_id: randomUUID(), decided_at: ago(24 * 91), decided_by: owner },
      { status: "superseded" });
    assert.equal((await f.vote(editor, open, 1, "yes")).ok, true);
    assert.equal((await f.vote(viewer, open, 1, "no")).ok, true);
    const expected = { owner: [true, true, null], admin: [false, true, null], editor: [false, false, "yes"], viewer: [false, false, "no"] };
    for (const [name, uid] of ACTORS) {
      const r = await f.state(uid);
      if (name === "anon") { refused(r, "42501", noExecute("clearlist_trip_ai_state")); continue; }
      if (name === "deleting") { refused(r, ...OUTSIDE[name]); continue; }
      if (OUTSIDE[name]) { alone(r, uid, R); continue; }
      const [isOwner, canManage, myVote] = expected[name];
      assert.equal(r.ok, true, name);
      // Discarded in the last day (undo), accepted in the last 90 days; never superseded; by day, time, creation.
      assert.deepEqual(r.data.suggestions.map(s => s.id), [undoable, accepted, open, idea], name);
      assert.deepEqual([r.data.isOwner, r.data.canManage, r.data.mode, r.data.ownerId], [isOwner, canManage, "shared", owner], name);
      const o = f.one(r.data, open);
      assert.deepEqual([o.interested, o.notInterested, o.myVote, o.pollOpen], [1, 1, myVote, true], name);
      assert.deepEqual(r.data.adminIds, [tripAdmin]);
      assert.equal(r.data.memberCount, 4);
    }
    const olives = (await f.state(owner)).data;
    for (const hidden of [oldDiscard, oldAccepted, superseded]) assert.equal(f.one(olives, hidden), undefined);
    // Someone else's shared trip, and its stop: the same as for R and for an id that doesn't exist, for anyone not on it.
    for (const uid of [owner, editor, stranger]) alone(await f.state(uid, XR), uid, XR);
    alone(await f.state(stranger, XS), stranger, XS);
    const nowhere = randomUUID();
    alone(await f.state(stranger, nowhere), stranger, nowhere);
    // A member naming a stop, a sub-stop or a list that isn't a trip: invalid. Someone not on L: their own, as above.
    for (const list of [S1, T1, L]) refused(await f.state(viewer, list), "22023", INVALID, "invalid_request");
    alone(await f.state(tripAdmin, L), tripAdmin, L);
    refused(await f.state(owner, null), "22023", INVALID);
    // The service-role form answers the same for the same person, and clients can't call it.
    assert.deepEqual((await f.serviceCall("clearlist_trip_ai_state_for", { p_user: viewer, p_trip: R })).suggestions.map(s => s.id),
      [undoable, accepted, open, idea]);
    refused(await f.call(owner, "clearlist_trip_ai_state_for", { p_user: owner, p_trip: R }), "42501", noExecute("clearlist_trip_ai_state_for"));
  } finally { await f.db.close(); }
});

test("local state is the caller's own: two accounts with the same trip id never see each other's drafts", async () => {
  const f = await draftsFixture();
  try {
    const LT = randomUUID();
    const [eddies, sams] = await f.seedDrafts(
      { trip_id: LT, mode: "local", owner_user_id: editor, list_id: randomUUID(), name: "Eddie's idea" },
      { trip_id: LT, mode: "local", owner_user_id: stranger, list_id: randomUUID(), name: "Sam's idea" });
    const e = (await f.state(editor, LT)).data, s = (await f.state(stranger, LT)).data;
    assert.deepEqual([e.mode, e.ownerId, e.isOwner, e.canManage, e.adminIds, e.memberCount], ["local", editor, true, true, [], 1]);
    assert.deepEqual(e.suggestions.map(x => x.id), [eddies]);
    assert.deepEqual([s.ownerId, s.suggestions.map(x => x.id)], [stranger, [sams]]);
    // Nor can either touch the other's: one answer, as for an id that doesn't exist.
    refused(await f.discard(editor, [{ suggestionId: sams, revision: 1 }]), "42501", NOT_MEMBER);
    refused(await f.restore(editor, sams, 1), "42501", NOT_MEMBER);
    refused(await f.vote(editor, sams, 1, "yes"), "42501", NOT_MEMBER);
    refused(await f.vote(editor, randomUUID(), 1, "yes"), "42501", NOT_MEMBER);
    // Their own local draft has no poll.
    refused(await f.vote(editor, eddies, 1, "yes"), "23514", undefined, "local_draft");
    refused(await f.poll(editor, eddies, 1, true), "23514", undefined, "local_draft");
    // A local discard is theirs to make.
    assert.equal((await f.discard(editor, [{ suggestionId: eddies, revision: 1 }])).ok, true);
    assert.equal((await f.draft(eddies)).status, "discarded");
    assert.equal((await f.draft(sams)).status, "suggested");
  } finally { await f.db.close(); }
});

test("a shared trip's state never shows local drafts, and someone else's personal list id gives an empty local state", async () => {
  const f = await draftsFixture();
  try {
    const [shared, olivesLocalOnR, olivesLocalOnP] = await f.seedDrafts({},
      { mode: "local", owner_user_id: owner, name: "Before it was shared" },
      { trip_id: P, mode: "local", owner_user_id: owner, list_id: P, name: "Lisbon idea" });
    assert.deepEqual((await f.state(owner)).data.suggestions.map(s => s.id), [shared]);
    // Olive's own personal trip is local for her: her private drafts.
    const mine = (await f.state(owner, P)).data;
    assert.deepEqual([mine.mode, mine.suggestions.map(s => s.id)], ["local", [olivesLocalOnP]]);
    // The same id for Sam is his own empty local trip: nothing of Olive's, not even that it exists.
    const sams = (await f.state(stranger, P)).data;
    assert.deepEqual([sams.mode, sams.ownerId, sams.suggestions, sams.run, sams.consent.always], ["local", stranger, [], null, false]);
    // Stop Sharing makes R local: its shared drafts go dark and Olive sees her private ones.
    await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1", [R]);
    const after = (await f.state(owner)).data;
    assert.deepEqual([after.mode, after.suggestions.map(s => s.id)], ["local", [olivesLocalOnR]]);
    // Eddie, no longer on it, gets his own (empty) local state for the id.
    assert.deepEqual((await f.state(editor)).data.suggestions, []);
  } finally { await f.db.close(); }
});

test("state shows any admin's generating run with mine=false and only the caller's own preferences and consent expiry", async () => {
  const f = await draftsFixture();
  try {
    const scope = { listIds: [S1], days: ["2027-03-02"] };
    const [adas] = await f.seedRuns({ user_id: tripAdmin, status: "generating", stage: "places", scope: JSON.stringify(scope),
      preferences: JSON.stringify({ interests: ["food"], needs: { children: true, stepFree: true, meals: false } }), attempts: 1 });
    for (const uid of [owner, editor, viewer]) {
      const st = (await f.state(uid)).data;
      assert.deepEqual(st.run, { ...st.run, id: adas, status: "generating", stage: "places", mine: false, requestedBy: tripAdmin, scope, error: null, consentExpiresAt: null }, uid);
      // Preferences are never in anyone's state, the requester's included.
      assert.doesNotMatch(JSON.stringify(st), /stepFree|children|interests/);
    }
    const hers = (await f.state(tripAdmin)).data.run;
    assert.equal(hers.mine, true);
    assert.match(hers.consentExpiresAt, /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ$/);
    assert.deepEqual(Object.keys(hers).sort(), ["consentExpiresAt", "createdAt", "error", "id", "mine", "requestedBy", "scope", "stage", "status", "updatedAt"]);
    // With no generation running, each caller sees their own latest run of the last hour, nobody else's.
    await f.db.query("UPDATE trip_ai_runs SET status='ready', stage=NULL WHERE id=$1", [adas]);
    const [olives] = await f.seedRuns({ created_at: ago(0.2) });
    await f.seedRuns({ created_at: ago(2), status: "ready" });
    assert.equal((await f.state(owner)).data.run.id, olives);
    assert.equal((await f.state(tripAdmin)).data.run.id, adas);
    assert.equal((await f.state(editor)).data.run, null);
  } finally { await f.db.close(); }
});

test("a stale generating run is reported interrupted", async () => {
  const f = await draftsFixture();
  try {
    const [run] = await f.seedRuns({ user_id: tripAdmin, status: "generating", stage: "model", updated_at: new Date(Date.now() - 241000).toISOString() });
    // Not the trip's live run any more: others see none; the requester sees it failed.
    assert.equal((await f.state(owner)).data.run, null);
    const hers = (await f.state(tripAdmin)).data.run;
    assert.deepEqual([hers.id, hers.status, hers.error, hers.stage], [run, "failed", "interrupted", null]);
    // A heartbeat within 240 seconds keeps it live.
    await f.db.query("UPDATE trip_ai_runs SET updated_at = now() - interval '200 seconds' WHERE id=$1", [run]);
    assert.equal((await f.state(owner)).data.run.status, "generating");
    // A questionnaire past its consent reads as expired.
    const [q] = await f.seedRuns({ user_id: editor, consent_expires_at: ago(0.01) });
    await f.db.query("UPDATE trip_ai_runs SET status='cancelled', error_code='cancelled' WHERE id=$1", [run]);
    const eddie = (await f.state(editor)).data.run;
    assert.deepEqual([eddie.id, eddie.status, eddie.error], [q, "expired", null]);
  } finally { await f.db.close(); }
});

test("timestamps are whole-second UTC Z and ids lowercase", async () => {
  const f = await draftsFixture();
  try {
    await f.seedDrafts({ day_date: "2027-03-02", start_at: "2027-03-02T09:00:00.75+01:00", end_at: "2027-03-02T10:30:59.999Z",
      route_source: "apple", route_checked_at: "2026-12-16T10:11:12.345678Z", place_name: "Pantheon", place_lat: 41.8986, place_lng: 12.4769,
      place_tz: "Europe/Rome", place_maps_id: "I1A2B3C4", travel_minutes: 12, poll_open: true, poll_revised_at: "2026-12-16T09:00:00.5Z" });
    await f.seedRuns({ status: "generating", scope: JSON.stringify({ listIds: [S1], days: ["2027-03-02"] }) });
    // Sent in upper case, answered in lower case.
    const st = (await f.state(owner, R.toUpperCase())).data;
    assert.equal(st.tripId, R);
    const Z = /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ$/;
    const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
    const seen = { times: 0, ids: 0 };
    const walk = (v, key) => {
      if (Array.isArray(v)) return v.forEach(x => walk(x, key));
      if (v && typeof v === "object") return Object.entries(v).forEach(([k, x]) => walk(x, k));
      if (typeof v !== "string") return;
      if (/At$|^serverTime$/.test(key)) { assert.match(v, Z, key); seen.times++; }
      if (/Id$|^id$|Ids$|^requestedBy$|^decidedBy$/.test(key) && key !== "mapsId") { assert.match(v, UUID, key); seen.ids++; }
    };
    walk(st, "");
    assert.ok(seen.times >= 8 && seen.ids >= 6, JSON.stringify(seen));
    const s = st.suggestions[0];
    assert.deepEqual([s.startAt, s.endAt, s.routeCheckedAt, s.pollRevisedAt, s.dayDate], ["2027-03-02T08:00:00Z", "2027-03-02T10:30:59Z", "2026-12-16T10:11:12Z", "2026-12-16T09:00:00Z", "2027-03-02"]);
    assert.deepEqual(s.place, { name: "Pantheon", address: null, lat: 41.8986, lng: 12.4769, tz: "Europe/Rome", mapsId: "I1A2B3C4" });
    assert.deepEqual(Object.keys(s).sort(), ["acceptedItemId", "category", "createdAt", "dayDate", "decidedAt", "decidedBy", "endAt", "id", "interested",
      "listId", "myVote", "name", "notInterested", "place", "pollOpen", "pollRevisedAt", "reason", "revision", "routeCheckedAt", "routeSource",
      "startAt", "status", "transport", "travelMinutes", "travelMode", "validation", "zone"]);
    assert.deepEqual(Object.keys(st).sort(), ["adminIds", "available", "canManage", "consent", "isOwner", "memberCount", "mode", "ownerId",
      "policyVersion", "run", "serverTime", "suggestions", "tripId"]);
  } finally { await f.db.close(); }
});

test("vote matrix: members including viewers vote while the poll is open; closed poll, old revision, decided draft and local draft are refused with their hints", async () => {
  const f = await draftsFixture();
  try {
    const [open, closed, decided, local] = await f.seedDrafts({ poll_open: true }, {},
      { status: "discarded", decided_at: ago(1), decided_by: owner }, { mode: "local", owner_user_id: owner });
    for (const [name, uid] of ACTORS) {
      const r = await f.vote(uid, open, 1, "yes");
      if (name === "anon") { refused(r, "42501", noExecute("clearlist_trip_ai_vote")); continue; }
      if (OUTSIDE[name]) { refused(r, ...OUTSIDE[name]); continue; }
      assert.equal(r.ok, true, name);
      assert.deepEqual([r.data.id, r.data.myVote, r.data.revision], [open, "yes", 1], name);
    }
    assert.equal((await f.votes(open)).length, 4);
    for (const uid of [owner, viewer]) {
      refused(await f.vote(uid, closed, 1, "yes"), "23514", "clearlist_trip_ai: voting is closed", "poll_closed");
      refused(await f.vote(uid, open, 2, "yes"), "23514", "clearlist_trip_ai: the suggestion has changed", "revision_changed");
      refused(await f.vote(uid, decided, 1, "no"), "23514", "clearlist_trip_ai: the suggestion was already decided", "not_suggested");
      refused(await f.vote(uid, open, 1, "maybe"), "22023", INVALID);
      refused(await f.vote(uid, null, 1, "yes"), "22023", INVALID);
    }
    refused(await f.vote(owner, local, 1, "yes"), "23514", undefined, "local_draft");
    refused(await f.vote(viewer, local, 1, "yes"), "42501", NOT_MEMBER);
    // A stranger learns nothing about which drafts exist.
    for (const sid of [open, closed, decided, local, randomUUID()]) refused(await f.vote(stranger, sid, 1, "yes"), "42501", NOT_MEMBER, "forbidden");
  } finally { await f.db.close(); }
});

test("one vote per member and revision: change, remove, and a new revision starts empty", async () => {
  const f = await draftsFixture();
  try {
    const [d] = await f.seedDrafts({ poll_open: true });
    await f.vote(editor, d, 1, "yes");
    assert.equal((await f.vote(editor, d, 1, "no")).data.notInterested, 1);
    assert.deepEqual(await f.votes(d), [`${editor}|no|1`]);
    const removedVote = (await f.vote(editor, d, 1, null)).data;
    assert.deepEqual([removedVote.myVote, removedVote.interested, removedVote.notInterested], [null, 0, 0]);
    assert.deepEqual(await f.votes(d), []);
    await f.vote(editor, d, 1, "yes");
    await f.vote(viewer, d, 1, "yes");
    // A material edit (B2b) moves the draft to revision 2: the old votes count for nothing.
    await f.db.query("UPDATE trip_ai_suggestions SET revision=2 WHERE id=$1", [d]);
    const fresh = f.one((await f.state(editor)).data, d);
    assert.deepEqual([fresh.revision, fresh.interested, fresh.myVote], [2, 0, null]);
    refused(await f.vote(editor, d, 1, "yes"), "23514", undefined, "revision_changed");
    const again = (await f.vote(editor, d, 2, "no")).data;
    assert.deepEqual([again.notInterested, again.interested, again.myVote], [1, 0, "no"]);
    assert.deepEqual(await f.votes(d), [`${editor}|no|2`, `${viewer}|yes|1`].sort());
  } finally { await f.db.close(); }
});

test("tallies count current members only; memberCount and haven't-voted add up", async () => {
  const f = await draftsFixture();
  try {
    const [d] = await f.seedDrafts({ poll_open: true });
    for (const [uid, v] of [[owner, "yes"], [editor, "yes"], [tripAdmin, "yes"], [viewer, "no"]]) assert.equal((await f.vote(uid, d, 1, v)).ok, true);
    // Votes that must not count (written by hand: the RPC refuses them): an account being deleted, someone removed.
    await f.db.query("INSERT INTO trip_ai_votes(suggestion_id,user_id,revision,value) VALUES ($1,$2,1,'yes'),($1,$3,1,'no')", [d, pending, removed]);
    const tally = async () => { const st = (await f.state(owner)).data; const s = f.one(st, d); return [st.memberCount, s.interested, s.notInterested, st.memberCount - s.interested - s.notInterested]; };
    assert.deepEqual(await tally(), [4, 3, 1, 0]);
    // Vera leaves: her vote goes, and so does she from the count; Sam joins and hasn't voted.
    await f.as(viewer, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, viewer]);
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'viewer','Sam')", [R, stranger]);
    assert.deepEqual(await tally(), [4, 3, 0, 1]);
  } finally { await f.db.close(); }
});

test("poll matrix: only owner and admins open and close; members and strangers can't", async () => {
  const f = await draftsFixture();
  try {
    const [d, decided, local] = await f.seedDrafts({}, { status: "accepted", accepted_item_id: randomUUID(), decided_at: ago(1) }, { mode: "local", owner_user_id: owner });
    for (const [name, uid] of ACTORS) {
      for (const open of [true, false]) {
        const r = await f.poll(uid, d, 1, open);
        if (name === "anon") { refused(r, "42501", noExecute("clearlist_trip_ai_poll")); continue; }
        if (OUTSIDE[name]) { refused(r, ...OUTSIDE[name]); continue; }
        if (name === "editor" || name === "viewer") { refused(r, "42501", ADMINS_ONLY, "forbidden"); continue; }
        assert.equal(r.data.pollOpen, open, `${name} ${open}`);
      }
    }
    // Closing keeps the votes, and reopening shows them again; repeating changes nothing.
    await f.poll(owner, d, 1, true);
    await f.vote(viewer, d, 1, "yes");
    assert.equal((await f.poll(tripAdmin, d, 1, false)).data.interested, 1);
    assert.equal((await f.poll(tripAdmin, d, 1, false)).data.pollOpen, false);
    refused(await f.vote(viewer, d, 1, "no"), "23514", undefined, "poll_closed");
    assert.equal((await f.poll(owner, d, 1, true)).data.interested, 1);
    refused(await f.poll(owner, d, 2, false), "23514", undefined, "revision_changed");
    refused(await f.poll(owner, decided, 1, true), "23514", undefined, "not_suggested");
    refused(await f.poll(owner, local, 1, true), "23514", undefined, "local_draft");
    refused(await f.poll(owner, d, 1, null), "22023", INVALID);
  } finally { await f.db.close(); }
});

test("discard is all or nothing for a batch, idempotent on retry, refuses mixed trips, and marks same-day neighbours stale", async () => {
  const f = await draftsFixture();
  try {
    const [a, b, nextDay, otherStop, unchecked, idea, accepted] = await f.seedDrafts(
      { ...at("2027-03-02", "09"), poll_open: true }, at("2027-03-02", "13"), at("2027-03-03", "09"),
      { ...at("2027-03-02", "10"), list_id: S2 }, { ...at("2027-03-02", "16"), validation: "needs_checking" }, {},
      { status: "accepted", accepted_item_id: randomUUID(), decided_at: ago(1) });
    const [localOnR] = await f.seedDrafts({ mode: "local", owner_user_id: owner });
    // A second shared trip of Olive's, and Xavi's.
    const TR = id(80);
    await f.db.exec(`INSERT INTO grocery_lists(id,user_id,name,layout) VALUES ('${TR}','${owner}','Paris','itinerary');
      INSERT INTO list_shares(list_id,user_id,role) VALUES ('${TR}','${owner}','owner'),('${TR}','${editor}','editor');`);
    const [onTR, onXR] = await f.seedDrafts({ trip_id: TR, list_id: TR, zone: "Europe/Paris" }, { trip_id: XR, list_id: XS, zone: "Europe/Madrid" });
    await f.vote(viewer, a, 1, "yes");
    const untouched = async () => (await f.db.query("SELECT id, status, validation FROM trip_ai_suggestions ORDER BY id")).rows;
    const before = await untouched();
    // All or nothing: one stale revision, one decided draft, a mixed batch, a draft of a trip she isn't on.
    refused(await f.discard(owner, [{ suggestionId: a, revision: 1 }, { suggestionId: b, revision: 2 }]), "23514", undefined, "revision_changed");
    refused(await f.discard(owner, [{ suggestionId: a, revision: 1 }, { suggestionId: accepted, revision: 1 }]), "23514", undefined, "not_suggested");
    for (const mixed of [onTR, localOnR]) refused(await f.discard(owner, [{ suggestionId: a, revision: 1 }, { suggestionId: mixed, revision: 1 }]), "22023", INVALID);
    refused(await f.discard(owner, [{ suggestionId: a, revision: 1 }, { suggestionId: onXR, revision: 1 }]), "42501", NOT_MEMBER);
    // Malformed batches.
    for (const items of [[], Array.from({ length: 51 }, () => ({ suggestionId: randomUUID(), revision: 1 })), [{ suggestionId: a }],
      [{ suggestionId: a, revision: 1, extra: true }], [{ suggestionId: a, revision: 1 }, { suggestionId: a, revision: 1 }],
      [{ suggestionId: a.toUpperCase(), revision: 1 }], [{ suggestionId: a, revision: "1" }], { suggestionId: a, revision: 1 }]) {
      refused(await f.discard(owner, items), "22023", INVALID, "invalid_request");
    }
    // Who may.
    for (const [name, uid] of ACTORS) {
      if (name === "owner" || name === "admin") continue;
      const r = await f.discard(uid, [{ suggestionId: a, revision: 1 }]);
      if (name === "anon") refused(r, "42501", noExecute("clearlist_trip_ai_discard"));
      else if (OUTSIDE[name]) refused(r, ...OUTSIDE[name]);
      else refused(r, "42501", ADMINS_ONLY);
    }
    assert.deepEqual(await untouched(), before);

    const st = (await f.discard(tripAdmin, [{ suggestionId: a, revision: 1 }])).data;
    assert.equal(st.tripId, R);
    const da = await f.draft(a);
    assert.deepEqual([da.status, da.poll_open, da.decided_by], ["discarded", false, tripAdmin]);
    // Neighbours on the same stop and day become stale; another day, another stop, an Idea and one already needing checks don't.
    const validation = async sid => (await f.draft(sid)).validation;
    assert.deepEqual(await Promise.all([b, nextDay, otherStop, unchecked, idea].map(validation)), ["stale", "current", "current", "needs_checking", "current"]);
    // Votes are kept for an undo.
    assert.deepEqual(await f.votes(a), [`${viewer}|yes|1`]);
    // A retry changes nothing.
    const decidedAt = da.decided_at;
    assert.equal((await f.discard(owner, [{ suggestionId: a, revision: 1 }])).ok, true);
    assert.deepEqual((await f.draft(a)).decided_at, decidedAt);
    assert.equal((await f.draft(a)).decided_by, tripAdmin);
  } finally { await f.db.close(); }
});

test("undo discard keeps the revision and votes within 24 hours; later, superseded or accepted drafts can't be restored", async () => {
  const f = await draftsFixture();
  try {
    const [d, old, superseded, accepted] = await f.seedDrafts({ poll_open: true, revision: 3 },
      { status: "discarded", decided_at: ago(25), decided_by: owner }, { status: "superseded" },
      { status: "accepted", accepted_item_id: randomUUID(), decided_at: ago(1) });
    await f.vote(viewer, d, 3, "yes");
    await f.vote(editor, d, 3, "no");
    await f.discard(owner, [{ suggestionId: d, revision: 3 }]);
    refused(await f.restore(editor, d, 3), "42501", ADMINS_ONLY);
    refused(await f.restore(stranger, d, 3), "42501", NOT_MEMBER);
    refused(await f.restore(owner, d, 2), "23514", undefined, "revision_changed");
    const back = f.one((await f.restore(tripAdmin, d, 3)).data, d);
    assert.deepEqual([back.status, back.revision, back.validation, back.pollOpen, back.interested, back.notInterested, back.decidedBy, back.decidedAt],
      ["suggested", 3, "stale", false, 1, 1, null, null]);
    // A retried undo changes nothing.
    assert.equal((await f.restore(owner, d, 3)).ok, true);
    assert.equal((await f.draft(d)).status, "suggested");
    for (const sid of [old, superseded, accepted]) refused(await f.restore(owner, sid, 1), "23514", "clearlist_trip_ai: the suggestion can't be restored", "not_restorable");
    // A day after the discard is too late.
    await f.discard(owner, [{ suggestionId: d, revision: 3 }]);
    await f.db.query("UPDATE trip_ai_suggestions SET decided_at = now() - interval '24 hours 1 second' WHERE id=$1", [d]);
    refused(await f.restore(owner, d, 3), "23514", undefined, "not_restorable");
  } finally { await f.db.close(); }
});

test("revoking consent works for anyone for themselves and cancels only their own live runs", async () => {
  const f = await draftsFixture();
  try {
    await f.db.query("INSERT INTO trip_ai_consents(trip_id,user_id,mode,policy_version) VALUES ($1,$2,'shared',1),($1,$3,'shared',1),($4,$2,'local',1)", [R, owner, tripAdmin, P]);
    const [gen, q, done, adas, onP] = await f.seedRuns({ status: "generating", stage: "model", attempts: 1 }, { created_at: ago(0.1) },
      { status: "ready", created_at: ago(0.5) }, { user_id: tripAdmin }, { trip_id: P, mode: "local" });
    assert.equal((await f.state(owner)).data.consent.always, true);
    assert.deepEqual((await f.revoke(owner, R)).data, { revoked: true });
    const run = async rid => (await f.db.query("SELECT status, error_code, consent_expires_at <= now() AS over FROM trip_ai_runs WHERE id=$1", [rid])).rows[0];
    assert.deepEqual(await run(gen), { status: "cancelled", error_code: "consent_revoked", over: true });
    assert.deepEqual(await run(q), { status: "cancelled", error_code: "consent_revoked", over: true });
    // A finished run keeps its status, but its session is over (no retry).
    assert.deepEqual(await run(done), { status: "ready", error_code: null, over: true });
    // Ada's consent and run on R, and Olive's on another trip, are untouched.
    assert.deepEqual(await run(adas), { status: "questions", error_code: null, over: false });
    assert.deepEqual(await run(onP), { status: "questions", error_code: null, over: false });
    const consents = (await f.db.query("SELECT trip_id, user_id, revoked_at IS NOT NULL AS revoked FROM trip_ai_consents ORDER BY trip_id, user_id")).rows;
    assert.deepEqual(consents.map(c => [c.trip_id, c.user_id, c.revoked]), [[R, owner, true], [R, tripAdmin, false], [P, owner, false]]);
    const st = (await f.state(owner)).data;
    assert.deepEqual(st.consent, { always: false, grantedAt: null });
    assert.equal((await f.state(tripAdmin)).data.consent.always, true);
    // Again: nothing left. Anyone may revoke for themselves, members or not; anon and accounts being deleted can't.
    assert.deepEqual((await f.revoke(owner, R)).data, { revoked: false });
    assert.deepEqual((await f.revoke(stranger, R)).data, { revoked: false });
    assert.deepEqual((await f.revoke(viewer, randomUUID())).data, { revoked: false });
    refused(await f.revoke(pending, R), "42501", NOT_MEMBER, "account_unavailable");
    refused(await f.revoke(null, R), "42501", noExecute("clearlist_trip_ai_revoke_consent"));
    refused(await f.revoke(owner, null), "22023", INVALID);
  } finally { await f.db.close(); }
});

test("leaving or being removed deletes your votes and consent on that trip", async () => {
  const f = await draftsFixture();
  try {
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'editor','Eddie')", [XR, editor]);
    const [d] = await f.seedDrafts({ poll_open: true });
    const [x] = await f.seedDrafts({ trip_id: XR, list_id: XS, zone: "Europe/Madrid", poll_open: true });
    for (const uid of [owner, editor, viewer]) await f.vote(uid, d, 1, "yes");
    await f.vote(editor, x, 1, "yes");
    await f.db.query("INSERT INTO trip_ai_consents(trip_id,user_id,mode,policy_version) VALUES ($1,$2,'shared',1),($1,$3,'shared',1),($1,$4,'shared',1),($5,$3,'shared',1)", [R, owner, editor, viewer, XR]);
    const consents = async () => (await f.db.query("SELECT trip_id || '|' || user_id AS k FROM trip_ai_consents ORDER BY 1")).rows.map(r => r.k);
    // Eddie leaves R: his votes and consent on R go; on Xavi's trip they stay.
    await f.as(editor, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, editor]);
    assert.deepEqual(await f.votes(d), [`${owner}|yes|1`, `${viewer}|yes|1`].sort());
    assert.deepEqual(await f.votes(x), [`${editor}|yes|1`]);
    assert.deepEqual(await consents(), [`${R}|${owner}`, `${R}|${viewer}`, `${XR}|${editor}`].sort());
    // Olive removes Vera.
    await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, viewer]);
    assert.deepEqual(await f.votes(d), [`${owner}|yes|1`]);
    // Stop Sharing takes everyone's, Olive's own included.
    await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1", [R]);
    assert.deepEqual(await f.votes(d), []);
    assert.deepEqual(await consents(), [`${XR}|${editor}`]);
    // Deleting an account cascades: Eddie's vote and consent on XR.
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [editor]);
    assert.deepEqual([await f.votes(x), await consents()], [[], []]);
  } finally { await f.db.close(); }
});

test("drafts never touch list_items, grocery_lists or anything an older app reads", async () => {
  const f = await draftsFixture();
  try {
    const TABLES = ["grocery_lists", "list_items", "list_shares", "list_activity", "plan_votes", "share_invites", "list_rsvps"];
    const fingerprint = async () => {
      const out = {};
      for (const t of TABLES) out[t] = (await f.db.query(`SELECT count(*)::int AS n, md5(COALESCE(string_agg(x::text, ',' ORDER BY x::text), '')) AS h FROM ${t} x`)).rows[0];
      return out;
    };
    const before = await fingerprint();
    const [a, b] = await f.seedDrafts({ ...TIMED, poll_open: true }, { ...TIMED, list_id: T1 });
    await f.db.query("INSERT INTO trip_ai_consents(trip_id,user_id,mode,policy_version) VALUES ($1,$2,'shared',1)", [R, owner]);
    await f.seedRuns({});
    for (const uid of [owner, editor, viewer, tripAdmin]) await f.state(uid);
    await f.vote(viewer, a, 1, "yes");
    await f.poll(owner, a, 1, false);
    await f.discard(tripAdmin, [{ suggestionId: a, revision: 1 }, { suggestionId: b, revision: 1 }]);
    await f.restore(owner, a, 1);
    await f.revoke(owner, R);
    assert.deepEqual(await fingerprint(), before);
  } finally { await f.db.close(); }
});

test("suggestion rows refuse out-of-range values", async () => {
  const f = await draftsFixture();
  try {
    const bad = {
      trip_ai_suggestions_name_text: [{ name: "" }, { name: "x".repeat(201) }, { name: "bell\u0007" }, { name: "line\nbreak" }],
      trip_ai_suggestions_reason_text: [{ reason: "r".repeat(501) }, { reason: "esc\u001b[31m" }, { reason: "c1\u0085" }],
      trip_ai_suggestions_category_values: [{ category: "sports" }],
      trip_ai_suggestions_zone_format: [{ zone: "Not a zone" }, { zone: "../etc/passwd" }],
      trip_ai_suggestions_place_complete: [{ place_name: "Pantheon" }, { place_lat: 1, place_lng: 1 }, { place_tz: "Europe/Rome" }],
      trip_ai_suggestions_place_lat_range: [{ place_name: "P", place_lat: 91, place_lng: 0 }],
      trip_ai_suggestions_place_lng_range: [{ place_name: "P", place_lat: 0, place_lng: -181 }],
      trip_ai_suggestions_place_maps_id_format: [{ place_name: "P", place_lat: 0, place_lng: 0, place_maps_id: "has space" }],
      trip_ai_suggestions_travel_minutes_range: [{ travel_minutes: -1 }, { travel_minutes: 601 }],
      trip_ai_suggestions_travel_mode_values: [{ travel_mode: "fly" }],
      trip_ai_suggestions_transport_values: [{ transport: "bike" }],
      trip_ai_suggestions_route_source_values: [{ route_source: "google" }],
      trip_ai_suggestions_validation_values: [{ validation: "ok" }],
      trip_ai_suggestions_revision_range: [{ revision: 0 }, { revision: 1001 }],
      trip_ai_suggestions_status_values: [{ status: "maybe" }],
      trip_ai_suggestions_times: [{ day_date: "2027-03-02", start_at: "2027-03-02T09:00:00Z" },
        { day_date: "2027-03-02", start_at: "2027-03-02T09:00:00Z", end_at: "2027-03-02T09:00:00Z" },
        { day_date: "2027-03-02", start_at: "2027-03-02T09:00:00Z", end_at: "2027-03-02T17:00:01Z" },
        { start_at: "2027-03-02T09:00:00Z", end_at: "2027-03-02T10:00:00Z" }],
      trip_ai_suggestions_start_at_finite: [{ day_date: "2027-03-02", start_at: "-infinity", end_at: "2027-03-02T10:00:00Z" }],
      trip_ai_suggestions_poll_open: [{ poll_open: true, mode: "local", owner_user_id: owner }, { poll_open: true, status: "superseded" }],
      trip_ai_suggestions_accepted_item: [{ status: "accepted" }, { accepted_item_id: randomUUID() }],
      trip_ai_suggestions_local_owner: [{ mode: "local" }, { owner_user_id: owner }],
      trip_ai_suggestions_mode_values: [{ mode: "public" }],
    };
    for (const [constraint, rows] of Object.entries(bad)) {
      for (const row of rows) await assert.rejects(f.seedDrafts(row), new RegExp(constraint), `${constraint} ${JSON.stringify(row)}`);
    }
    // The edges that pass: 200 code points, 500-character reasons, exactly 8 hours, 0 and 600 minutes.
    assert.equal((await f.seedDrafts({ name: "n".repeat(200), reason: "r".repeat(500), travel_minutes: 0 },
      { day_date: "2027-03-02", start_at: "2027-03-02T09:00:00Z", end_at: "2027-03-02T17:00:00Z", travel_minutes: 600 })).length, 2);
    // Votes and runs.
    const [d] = await f.seedDrafts({ poll_open: true });
    for (const [sql, constraint] of [
      [`INSERT INTO trip_ai_votes(suggestion_id,user_id,revision,value) VALUES ('${d}','${owner}',1,'maybe')`, "trip_ai_votes_value_values"],
      [`INSERT INTO trip_ai_votes(suggestion_id,user_id,revision,value) VALUES ('${d}','${owner}',0,'yes')`, "trip_ai_votes_revision_range"],
    ]) await assert.rejects(f.db.query(sql), new RegExp(constraint));
    for (const [row, constraint] of [[{ status: "paused" }, "trip_ai_runs_status_values"], [{ stage: "review" }, "trip_ai_runs_stage_values"],
      [{ attempts: 3 }, "trip_ai_runs_attempts_range"], [{ snapshot_hash: "ABC" }, "trip_ai_runs_snapshot_hash_format"],
      [{ error_code: "Bad Code" }, "trip_ai_runs_error_code_format"], [{ consent: "forever" }, "trip_ai_runs_consent_values"],
      [{ scope: "[]" }, "trip_ai_runs_scope_object"], [{ preferences: "\"x\"" }, "trip_ai_runs_preferences_object"],
      [{ replace_ids: `{${Array.from({ length: 51 }, () => randomUUID()).join(",")}}` }, "trip_ai_runs_replace_ids_count"],
      [{ mode: "public" }, "trip_ai_runs_mode_values"]]) {
      await assert.rejects(f.seedRuns(row), new RegExp(constraint), constraint);
    }
    // One live generation per shared trip; per account on a local trip.
    const LT = randomUUID();
    await f.seedRuns({ status: "generating" }, { trip_id: LT, mode: "local", status: "generating" }, { trip_id: LT, mode: "local", user_id: editor, status: "generating" });
    await assert.rejects(f.seedRuns({ user_id: tripAdmin, status: "generating" }), /trip_ai_runs_one_live_shared/);
    await assert.rejects(f.seedRuns({ trip_id: LT, mode: "local", status: "generating" }), /trip_ai_runs_one_live_local/);
  } finally { await f.db.close(); }
});

test("hostile text round-trips as plain JSON strings", async () => {
  const f = await draftsFixture();
  try {
    const hostile = ["<script>alert('x')</script><img src=x onerror=alert(1)>", "[Book now](https://evil.example/?a=1) **free**", "\"},{\"status\":\"accepted",
      "😀".repeat(200), "👨\u200D👩\u200D👧 family", "'; DROP TABLE list_items; --", "\\u0000 not a null"];
    // Bidi overrides and invisible characters never get in at all (F1 review L8): no draft can spoof its reading order.
    for (const bad of ["\u202Eevil\u202C", "zero\u200Bwidth\uFEFF"]) {
      await assert.rejects(f.seedDrafts({ name: bad }), /trip_ai_suggestions_name_text/);
      await assert.rejects(f.seedDrafts({ reason: bad }), /trip_ai_suggestions_reason_text/);
    }
    const ids = await f.seedDrafts(...hostile.map(name => ({ name, reason: name.slice(0, 500), place_name: name.slice(0, 200), place_lat: 1, place_lng: 1 })));
    const st = (await f.state(viewer)).data;
    for (const [i, sid] of ids.entries()) {
      const s = f.one(st, sid);
      assert.equal(s.name, hostile[i]);
      assert.equal(s.reason, hostile[i].slice(0, 500));
      assert.equal(s.place.name, hostile[i].slice(0, 200));
      assert.equal(s.status, "suggested");
    }
    // 201 emoji are one too many.
    await assert.rejects(f.seedDrafts({ name: "😀".repeat(201) }), /trip_ai_suggestions_name_text/);
    // The whole reply is one valid JSON document whose drafts are exactly the inserted ones.
    assert.equal(st.suggestions.length, hostile.length);
  } finally { await f.db.close(); }
});
