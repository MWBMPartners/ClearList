// Ask ClearList's SQL (20261227100000_assistant_records): what a person may see of the records a question names, what an
// approved change does on a shared list, and what undo puts back. On the groups world (groups-fixture.mjs), as each person.
import assert from "node:assert/strict";
import test, { after, before } from "node:test";
import { A, a1, a2, a4, B, B2, b1, CHORES, D, EVERYDAY, G, g1, GA, GE, groupsFixture, GV, id, LE, LV, O, P, Q, R, refused, S, s1, X } from "./groups-fixture.mjs";

let f;
before(async () => { f = await groupsFixture(); });
after(() => f.db.close());

const KEY = "ab".repeat(32), ZONE = "Europe/London";
const look = async (uid, records, picked = [A, P, R], zone = ZONE) => {
  const r = await f.call(uid, "clearlist_assistant_look_up", { p_records: JSON.stringify(records.map(([type, rid, ...names]) => ({ type, id: rid, names }))), p_picked: picked, p_zone: zone });
  assert.ok(r.ok, JSON.stringify(r));
  return r.data;
};
const revision = async (uid, type, rid) => (await look(uid, [[type, rid]]))[0].revision;
const apply = async (uid, action, target, revision, params, key = KEY, zone = ZONE) => {
  const r = await f.call(uid, "clearlist_assistant_apply", { p_action: action, p_target: target, p_revision: revision, p_params: JSON.stringify(params), p_key: key, p_zone: zone });
  assert.ok(r.ok, JSON.stringify(r));
  return r.data;
};
const undo = async (uid, action, target, value) => {
  const r = await f.call(uid, "clearlist_assistant_undo", { p_action: action, p_target: target, p_undo: JSON.stringify(value) });
  assert.ok(r.ok, JSON.stringify(r));
  return r.data;
};
const live = async list => (await f.db.query("SELECT name, user_id, added_by, version FROM list_items WHERE list_id=$1 AND deleted_at IS NULL ORDER BY sort_order, created_at, id", [list])).rows;

// ---------------------------------------------------------------- grants

test("grants: the person's three run only as a signed-in person, with their rights; the function's two only as the service role", async () => {
  const { rows } = await f.db.query(`SELECT p.proname AS name, p.prosecdef AS definer, has_function_privilege('anon', p.oid, 'EXECUTE') AS anon,
    has_function_privilege('authenticated', p.oid, 'EXECUTE') AS signed_in, has_function_privilege('service_role', p.oid, 'EXECUTE') AS service
    FROM pg_proc p WHERE p.proname LIKE 'clearlist_assistant_%' OR p.proname = 'clearlist_ai_feature_status' ORDER BY 1`);
  const person = { definer: false, anon: false, signed_in: true, service: false }, server = { definer: true, anon: false, signed_in: false, service: true };
  assert.deepEqual(rows, [
    { name: "clearlist_ai_feature_status", ...server }, { name: "clearlist_assistant_apply", ...person }, { name: "clearlist_assistant_look_up", ...person },
    { name: "clearlist_assistant_name", ...person }, { name: "clearlist_assistant_names", ...server }, { name: "clearlist_assistant_revision", ...person },
    { name: "clearlist_assistant_undo", ...person }, { name: "clearlist_assistant_zone", ...person }]);
});

// ---------------------------------------------------------------- the switch

test("status: yes only with the flag on and every limit above 0, and it never says which is missing", () => f.tx(async () => {
  const status = async () => (await f.service("SELECT clearlist_ai_feature_status($1, 'assistant') AS r", [O]))[0].r;
  assert.deepEqual(await status(), { available: false, consent: false, consent_version: 1, rate_limited: true }, "as the migration leaves it");
  await f.service("SELECT inbox_set_flag('purpose:assistant', 'on', 'test')");
  assert.equal((await status()).available, false, "on, with limits of 0");
  const all = { monthly_tasks: 10, monthly_spend_cap_pence: 100, task_ceiling_pence: 1, daily_cap_pence: 10, max_concurrent: 1, tasks_per_minute: 1, calls_per_task: 1 };
  for (const [k, v] of Object.entries(all)) await f.service(`UPDATE clearlist_ai_feature_limits SET ${k} = $1`, [v]);
  assert.equal((await status()).available, true);
  for (const k of ["daily_cap_pence", "max_concurrent", "tasks_per_minute", "calls_per_task", "monthly_tasks"]) {
    await f.service(`UPDATE clearlist_ai_feature_limits SET ${k} = 0`);
    assert.equal((await status()).available, false, k);
    await f.service(`UPDATE clearlist_ai_feature_limits SET ${k} = $1`, [all[k]]);
  }
  await f.service("SELECT clearlist_ai_set_consent($1, 'assistant', 1)", [O]);
  assert.deepEqual(await status(), { available: true, consent: true, consent_version: 1, rate_limited: false });
  await f.service("UPDATE clearlist_ai_feature_limits SET consent_version = 2");
  assert.deepEqual(await status(), { available: true, consent: false, consent_version: 2, rate_limited: false }, "new wording asks again");
  await f.service("INSERT INTO clearlist_ai_tasks (user_id, feature, unit_ref, tier, lane, period_month, ceiling_micro_usd) VALUES ($1, 'assistant', 'u', 'free', 'instant', '2026-12-01', 1)", [O]);
  assert.equal((await status()).rate_limited, true, "one a minute, and one was asked");
  assert.equal((await f.service("SELECT clearlist_ai_feature_status($1, 'assistant') AS r", [D]))[0].r.available, false, "an account being deleted");
}));

// ---------------------------------------------------------------- looking up

test("look up: each person sees what the app would show them, and not theirs, deleted and never existed are one answer", async () => {
  const names = async (uid, records) => (await look(uid, records)).map(r => r?.title ?? null);
  assert.deepEqual(await names(O, [["list", A], ["group", G], ["trip", R], ["trip", S], ["item", a1], ["list", Q]]), ["Groceries", "Family", "Italy", "Rome", "Milk", "Mine"]);
  assert.deepEqual(await names(LE, [["list", A], ["group", G], ["trip", R], ["item", b1], ["list", Q], ["list", id(999)]]), ["Groceries", null, null, null, null, null]);
  assert.deepEqual(await names(GV, [["list", A], ["list", B], ["list", P]]), ["Groceries", "Chores", null], "a group member sees the group's lists");
  assert.deepEqual(await names(X, [["list", A], ["item", a1], ["person", O]]), [null, null, null]);
  await f.tx(async () => {
    await f.db.query("UPDATE list_items SET deleted_at = now() WHERE id = $1", [a1]);
    await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id = $1", [P]);
    assert.deepEqual(await names(O, [["item", a1], ["list", P]]), [null, null]);
    await f.db.query("DELETE FROM list_shares WHERE list_id = $1 AND user_id = $2", [A, LE]);
    assert.deepEqual(await names(LE, [["list", A], ["item", a2]]), [null, null], "removed from the list");
  });
});

test("look up: a record asked for as another type isn't found", async () => {
  assert.deepEqual(await look(O, [["trip", A], ["project", G], ["list", R], ["list", a1], ["item", A], ["capture", A]]), [null, null, null, null, null, null]);
});

test("look up: personal means only the caller can reach it, and picked follows the list and its trip", async () => {
  const [own, shared, stop, item, other] = await look(O, [["list", Q], ["list", A], ["trip", S], ["item", a1], ["list", B]], [A, R]);
  assert.deepEqual([own, shared, stop, item, other].map(r => [r.personal, r.picked]), [[true, false], [false, true], [false, true], [false, true], [false, false]]);
});

test("look up: a list's items are only the ones named, as they stand now, with brackets and spaces as the app writes them", () => f.tx(async () => {
  await f.item(A, GE, "Tea  [big]", { notes: "Not the green one", price: 3.5, sort_order: 5 });
  await f.db.query("UPDATE list_items SET due_at = '2026-06-01T23:30:00Z', assignee_id = $2 WHERE id = $1", [a1, LE]);
  const [r] = await look(LE, [["list", A, "Milk", "Tea (big)", "Bins", "Nothing"]]);
  assert.deepEqual(r.items.map(i => [i.name, i.done, i.due, i.for, i.note, i.price]), [["Milk", false, "2026-06-02", "Leo", null, null], ["Tea (big)", false, null, null, "Not the green one", 3.5]]);
  assert.deepEqual((await look(LE, [["list", A]]))[0].items, []);
}));

test("look up: a trip's days and times are in its own zone, a stop's in the trip's, and an unknown stored zone is passed over", () => f.tx(async () => {
  await f.db.query("UPDATE grocery_lists SET event_at='2026-06-01T03:00:00Z', event_end_at='2026-06-04T03:00:00Z', event_place='Tokyo', place_name='Tokyo', place_lat=1, place_lng=1, place_tz='Asia/Tokyo' WHERE id=$1", [R]);
  await f.db.query("UPDATE list_items SET day_date='2026-06-02', start_at='2026-06-02T00:30:00Z' WHERE id=$1", [s1]);
  const [trip, stop] = await look(O, [["trip", R], ["trip", S, "Colosseum"]]);
  assert.deepEqual([trip.starts, trip.ends, trip.place], ["2026-06-01", "2026-06-04", "Tokyo"]);
  assert.deepEqual([stop.items[0].day, stop.items[0].time], ["2026-06-02", "09:30"]);
  await f.db.query("UPDATE grocery_lists SET place_tz='Mars/Base' WHERE id=$1", [R]);
  assert.equal((await look(O, [["trip", S, "Colosseum"]]))[0].items[0].time, "01:30", "the person's own zone");
  refused(assert, await f.call(O, "clearlist_assistant_look_up", { p_records: JSON.stringify([{ type: "trip", id: R }]), p_picked: [], p_zone: "Nowhere/Here" }), "22023");
}));

test("look up: a person is someone on a list the caller is on, picked when it is one of the lists chosen", async () => {
  assert.deepEqual((await look(LE, [["person", LV], ["person", GE], ["person", GV]], [A])).map(r => r && [r.title, r.picked, r.revision]),
    [["Lena", true, "member"], ["Gene", false, "member"], null], "Gene is on the party list with Leo; Gwen is on the group, which Leo isn't");
});

test("look up: an account being deleted, and a malformed request, are refused", async () => {
  const args = (records, picked = []) => ({ p_records: JSON.stringify(records), p_picked: picked, p_zone: ZONE });
  refused(assert, await f.call(D, "clearlist_assistant_look_up", args([{ type: "group", id: G }])), "42501", undefined, "account_unavailable");
  refused(assert, await f.call(O, "clearlist_assistant_look_up", args({})), "22023", undefined, "invalid_request");
  refused(assert, await f.call(O, "clearlist_assistant_look_up", args(Array.from({ length: 31 }, () => ({ type: "list", id: A })))), "22023", undefined, "invalid_request");
  assert.equal((await f.call(null, "clearlist_assistant_look_up", args([]))).code, "42501");
});

test("names: the caller's and everyone's on their lists and groups, under both their names; nobody else's", () => f.tx(async () => {
  await f.db.query("UPDATE clearlist_profiles SET display_name = 'Leonard' WHERE id = $1", [LE]);
  await f.db.query("UPDATE list_shares SET display_name = 'Owner' WHERE list_id = $1 AND user_id = $2", [P, O]);
  const names = async uid => (await f.service("SELECT clearlist_assistant_names($1) AS r", [uid]))[0].r;
  assert.deepEqual(await names(LV), ["Bea", "Dora", "Gail", "Gene", "Gwen", "Lena", "Leo", "Leonard", "Olive"], "the group's members see her list too");
  assert.deepEqual(await names(X), ["Xena"]);
}));

// ---------------------------------------------------------------- adding

test("item.add: adds as the person, once however often it is sent, and undo takes back only what it added", () => f.tx(async () => {
  const at = await revision(LE, "list", A), before = await live(A);
  const done = await apply(LE, "item.add", A, at, { items: ["Tea", "Jam"] });
  assert.equal(done.state, "done");
  assert.deepEqual((await live(A)).slice(before.length), [{ name: "Tea", user_id: LE, added_by: "Leo", version: 1 }, { name: "Jam", user_id: LE, added_by: "Leo", version: 1 }]);
  assert.deepEqual(await apply(LE, "item.add", A, at, { items: ["Tea", "Jam"] }), done, "the lost reply, asked again");
  assert.equal((await live(A)).length, before.length + 2);
  assert.deepEqual((await f.feed(A, ["added"])).filter(r => r.user_id === LE).map(r => r.item_name).sort(), ["Jam", "Tea"], "said once");
  assert.deepEqual(await undo(LE, "item.add", A, done.undo), { state: "undone", kept: 0 });
  assert.deepEqual(await undo(LE, "item.add", A, done.undo), { state: "undone", kept: 0 });
  assert.deepEqual(await live(A), before);
  assert.equal((await apply(LE, "item.add", A, at, { items: ["Tea", "Jam"] })).state, "changed", "an old approval doesn't bring them back");
}));

test("item.add undo: an item somebody has changed since stays, and says so", () => f.tx(async () => {
  const done = await apply(LE, "item.add", A, await revision(LE, "list", A), { items: ["Tea", "Jam"] });
  await f.db.query("UPDATE list_items SET notes = 'Mine' WHERE id = $1", [done.undo.ids[0]]);
  assert.deepEqual(await undo(LE, "item.add", A, done.undo), { state: "partly", kept: 1 });
  await f.db.query("UPDATE list_items SET notes = 'Mine' WHERE id = $1", [done.undo.ids[1]]);
  assert.ok((await live(A)).some(i => i.name === "Tea"));
}));

test("item.add: list rules hold: refused leaves nothing behind, and an undo they don't allow is refused", () => f.tx(async () => {
  await f.setRules(A, { ...EVERYDAY, membersAdd: false });
  const at = await revision(LE, "list", A), count = async () => (await f.db.query("SELECT count(*)::int AS n FROM list_items")).rows[0].n, rows = await count();
  assert.deepEqual(await apply(LE, "item.add", A, at, { items: ["Tea"] }), { state: "refused", undo: null });
  assert.equal(await count(), rows, "not even a filed-away row");
  await f.setRules(A, CHORES);
  const done = await apply(LE, "item.add", A, await revision(LE, "list", A), { items: ["Tea"] }, "cd".repeat(32));
  assert.equal(done.state, "done");
  assert.deepEqual(await undo(LE, "item.add", A, done.undo), { state: "refused", kept: 1 });
}));

test("every change: a viewer, a stranger, someone removed since and a deleted target change nothing", () => f.tx(async () => {
  const at = await revision(O, "list", A), snapshot = async () => (await f.db.query("SELECT to_jsonb(i) AS r FROM list_items i ORDER BY id")).rows;
  const before = await snapshot();
  assert.equal((await apply(LV, "item.add", A, at, { items: ["Tea"] })).state, "read_only");
  assert.equal((await apply(LV, "item.mark", a1, "1", { state: "done" })).state, "read_only");
  assert.equal((await apply(X, "item.add", A, at, { items: ["Tea"] })).state, "not_found");
  assert.equal((await apply(X, "item.mark", a1, "1", { state: "done" })).state, "not_found");
  assert.equal((await apply(X, "assignment.propose", a1, "1", { assignee: X })).state, "not_found");
  assert.equal((await apply(LE, "trip.change", R, at, { field: "title", value: "Mine" })).state, "not_found");
  assert.equal((await apply(O, "trip.change", A, at, { field: "title", value: "A list isn't a trip" })).state, "not_found");
  assert.equal((await undo(X, "item.add", A, { ids: [a1] })).state, "not_found");
  await f.db.query("DELETE FROM list_shares WHERE list_id = $1 AND user_id = $2", [A, LE]);
  assert.equal((await apply(LE, "item.add", A, at, { items: ["Tea"] })).state, "not_found", "revoked between the proposal and the approval");
  assert.deepEqual(await snapshot(), before);
  await f.db.query("UPDATE list_items SET deleted_at = now() WHERE id = $1", [a1]);
  assert.equal((await apply(O, "item.mark", a1, "2", { state: "done" })).state, "not_found");
}));

test("every change: a target that moved on since is left alone", () => f.tx(async () => {
  const at = await revision(O, "list", A), trip = await revision(O, "trip", R);
  await f.db.query("UPDATE grocery_lists SET name = name || '!', updated_at = now() + interval '1 second' WHERE id IN ($1, $2)", [A, R]);
  await f.db.query("ALTER TABLE grocery_lists DISABLE TRIGGER trg_grocery_lists_updated_at");
  await f.db.query("UPDATE grocery_lists SET updated_at = now() + interval '1 second' WHERE id IN ($1, $2)", [A, R]);
  await f.db.query("UPDATE list_items SET name = 'Oat milk' WHERE id = $1", [a1]);
  assert.equal((await apply(O, "item.add", A, at, { items: ["Tea"] })).state, "changed");
  assert.equal((await apply(O, "item.mark", a1, "1", { state: "done" })).state, "changed");
  assert.equal((await apply(O, "assignment.propose", a1, "1", { assignee: LE })).state, "changed");
  assert.equal((await apply(O, "trip.change", R, trip, { field: "title", value: "Italia" })).state, "changed");
  assert.deepEqual((await f.row("list_items", a1, "is_checked, assignee_id")), { is_checked: false, assignee_id: null });
}));

// ---------------------------------------------------------------- ticking

test("item.mark: ticks as the person with the app's feed row, a lost reply is still undoable, and undo unticks", () => f.tx(async () => {
  const done = await apply(LE, "item.mark", a1, "1", { state: "done" });
  assert.deepEqual(done, { state: "done", undo: { version: 2, done: false } });
  assert.deepEqual(await f.row("list_items", a1, "is_checked, checked_by, checked_by_id"), { is_checked: true, checked_by: "Leo", checked_by_id: LE });
  assert.deepEqual(await apply(LE, "item.mark", a1, "1", { state: "done" }), done);
  assert.deepEqual((await f.feed(A, ["checked"])).map(r => [r.user_id, r.item_name]), [[LE, "Milk"]]);
  assert.equal((await undo(LE, "item.mark", a1, done.undo)).state, "undone");
  assert.equal((await undo(LE, "item.mark", a1, done.undo)).state, "undone");
  assert.equal((await f.row("list_items", a1, "is_checked")).is_checked, false);
  assert.deepEqual(await apply(LE, "item.mark", a4, "1", { state: "done" }), { state: "already", undo: null });
}));

test("item.mark: approval makes it wait, a refused tick stays off, and an undo never overwrites a newer change", () => f.tx(async () => {
  await f.setRules(A, CHORES);
  assert.deepEqual(await apply(LE, "item.mark", a1, "1", { state: "done" }), { state: "pending", undo: null });
  assert.deepEqual(await apply(LE, "item.mark", a1, "1", { state: "done" }), { state: "pending", undo: null });
  assert.deepEqual(await f.row("list_items", a1, "is_checked, tick_pending_by"), { is_checked: false, tick_pending_by: LE });
  await f.setRules(A, { ...EVERYDAY, membersTick: false });
  assert.deepEqual(await apply(LE, "item.mark", a2, "1", { state: "done" }), { state: "refused", undo: null });
  assert.deepEqual(await f.row("list_items", a2, "is_checked, version"), { is_checked: false, version: 1 });
  const done = await apply(O, "item.mark", a2, "1", { state: "done" });
  await f.db.query("UPDATE list_items SET notes = 'Sourdough' WHERE id = $1", [a2]);
  assert.equal((await undo(O, "item.mark", a2, done.undo)).state, "changed");
  assert.equal((await f.row("list_items", a2, "is_checked")).is_checked, true);
}));

// ---------------------------------------------------------------- assigning

test("assignment: only someone on the list, with the app's feed row, and undo puts the last person back", () => f.tx(async () => {
  assert.equal((await apply(O, "assignment.propose", a1, "1", { assignee: X })).state, "not_found");
  assert.equal((await apply(LE, "assignment.propose", g1, "1", { assignee: LE })).state, "not_found", "an item Leo can't see");
  const first = await apply(O, "assignment.propose", a1, "1", { assignee: LE });
  assert.deepEqual(first, { state: "done", undo: { version: 2, assignee_id: null, assignee_name: null } });
  const second = await apply(O, "assignment.propose", a1, "2", { assignee: O });
  assert.deepEqual((await f.feed(A, ["assigned", "claimed"])).map(r => [r.action, r.target_name]).sort(), [["assigned", "Leo"], ["claimed", "Olive"]].sort());
  assert.equal((await apply(O, "assignment.propose", a1, "2", { assignee: O })).state, "done", "the lost reply, asked again");
  assert.equal((await undo(O, "assignment.propose", a1, second.undo)).state, "undone");
  assert.equal((await undo(O, "assignment.propose", a1, second.undo)).state, "undone");
  assert.deepEqual(await f.row("list_items", a1, "assignee_id, assignee_name"), { assignee_id: LE, assignee_name: "Leo" });
  assert.equal((await undo(O, "assignment.propose", a1, first.undo)).state, "changed", "a newer change stands");
}));

test("assignment undo: someone who has left the list since isn't put back", () => f.tx(async () => {
  await f.db.query("UPDATE list_items SET assignee_id = $2 WHERE id = $1", [a1, LE]);
  const done = await apply(O, "assignment.propose", a1, "2", { assignee: O });
  await f.db.query("DELETE FROM list_shares WHERE list_id = $1 AND user_id = $2", [A, LE]);
  assert.equal((await undo(O, "assignment.propose", a1, done.undo)).state, "undone");
  assert.deepEqual(await f.row("list_items", a1, "assignee_id, assignee_name"), { assignee_id: null, assignee_name: null });
}));

// ---------------------------------------------------------------- trips

const dates = async trip => {
  const r = (await f.db.query("SELECT name, event_at, event_end_at FROM grocery_lists WHERE id = $1", [trip])).rows[0];
  return [r.name, r.event_at?.toISOString() ?? null, r.event_end_at?.toISOString() ?? null];
};
/** Olive's trip T, shared with Gene, with no stops: 1 to 4 June in Tokyo. */
const T = id(601);
const trip = () => f.db.exec(`INSERT INTO grocery_lists(id,user_id,name,layout,event_at,event_end_at,event_place,place_name,place_lat,place_lng,place_tz)
    VALUES ('${T}','${O}','Japan','itinerary','2026-06-01T03:00:00Z','2026-06-04T03:00:00Z','Tokyo','Tokyo',1,1,'Asia/Tokyo');
  INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ('${T}','${O}','owner','Olive'),('${T}','${GE}','editor','Gene');`);

test("trip.change: the name and the days, at noon in the trip's zone as the app stores them, and undo", () => f.tx(async () => {
  await trip();
  const before = await dates(T);
  const change = async (uid, field, value) => apply(uid, "trip.change", T, await revision(uid, "trip", T), { field, value });
  const end = await change(GE, "end_day", "2026-06-06");
  assert.equal(end.state, "done");
  assert.deepEqual(await dates(T), ["Japan", "2026-06-01T03:00:00.000Z", "2026-06-06T03:00:00.000Z"]);
  assert.equal((await change(GE, "end_day", "2026-06-06")).state, "already");
  assert.equal((await undo(GE, "trip.change", T, end.undo)).state, "undone");
  assert.deepEqual(await dates(T), before);
  assert.equal((await undo(GE, "trip.change", T, end.undo)).state, "undone");
  assert.equal((await change(O, "title", "Japan in June")).state, "done");
  assert.equal((await dates(T))[0], "Japan in June");
}));

test("trip.change: a start after the end, a year too long and a day with plans on it are the person's to sort out", () => f.tx(async () => {
  await trip();
  const at = await revision(O, "trip", T), change = (field, value) => apply(O, "trip.change", T, at, { field, value });
  assert.equal((await change("start_day", "2026-06-05")).state, "dates");
  assert.equal((await change("end_day", "2027-06-02")).state, "dates");
  await f.item(T, O, "Temple", { day_date: "2026-06-04" });
  assert.equal((await change("end_day", "2026-06-03")).state, "needs_app");
  assert.equal((await change("start_day", "2026-06-04")).state, "done", "the day with the plan stays");
  assert.deepEqual((await dates(T)).slice(1), ["2026-06-04T03:00:00.000Z", null], "one day has no end");
  const stops = await apply(O, "trip.change", R, await revision(O, "trip", R), { field: "start_day", value: "2026-06-01" });
  assert.equal(stops.state, "needs_app", "a trip with stops has their days");
}));

test("undo of a trip: a newer change stands", () => f.tx(async () => {
  await trip();
  const done = await apply(O, "trip.change", T, await revision(O, "trip", T), { field: "title", value: "Japan in June" });
  await f.db.query("ALTER TABLE grocery_lists DISABLE TRIGGER trg_grocery_lists_updated_at");
  await f.db.query("UPDATE grocery_lists SET name = 'Honshu', updated_at = now() + interval '1 second' WHERE id = $1", [T]);
  assert.equal((await undo(O, "trip.change", T, done.undo)).state, "changed");
  assert.equal((await dates(T))[0], "Honshu");
}));

test("malformed changes are refused outright", async () => {
  const send = (action, params, key = KEY) => f.call(O, "clearlist_assistant_apply", { p_action: action, p_target: A, p_revision: "x", p_params: JSON.stringify(params), p_key: key, p_zone: ZONE });
  refused(assert, await send("list.delete", {}), "22023", undefined, "invalid_request");
  refused(assert, await send("item.add", { items: ["Tea"] }, "short"), "22023", undefined, "invalid_request");
  refused(assert, await send("item.add", { items: [] }), "22023", undefined, "invalid_request");
  refused(assert, await send("item.add", { items: Array.from({ length: 51 }, () => "x") }), "22023", undefined, "invalid_request");
  refused(assert, await f.call(D, "clearlist_assistant_apply", { p_action: "item.add", p_target: G, p_revision: "x", p_params: JSON.stringify({ items: ["Tea"] }), p_key: KEY, p_zone: ZONE }), "42501", undefined, "account_unavailable");
  refused(assert, await f.call(D, "clearlist_assistant_undo", { p_action: "item.add", p_target: G, p_undo: JSON.stringify({ ids: [] }) }), "42501", undefined, "account_unavailable");
});
