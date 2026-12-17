import assert from "node:assert/strict";
import test from "node:test";
import { baseDb, patch, pendingPatches } from "./schema-fixture.mjs";
import { editor, id, other, owner, p1, p2, pending, PLANS, pR, pT, px, R, S1, S2, stranger, T1, token, TREE, TRIPS, tripFixture, viewer, XR, XS } from "./trips-fixture.mjs";

// Later files whose triggers or policies need the tree columns (plan votes, AI trips, membership succession) are left out with it.
const WITHOUT_TRIPS = [TRIPS, "20261107190000", "20261216150000", "20261217120000"];

// Trips (20261107150000) against the recovered live schema and every pending
// migration: access to a stop or sub-stop and their plans comes from the
// trip's root, memberships and invites exist only on roots, and every policy
// answers as before for lists that aren't in a tree.

test("a member of the root reaches every list and plan in the tree with their root role", async () => {
  const f = await tripFixture();
  try {
    // Eddie (editor) reads the whole tree, and nothing of Xavi's trip.
    assert.deepEqual(await f.visible(editor, "grocery_lists"), [...TREE].sort());
    assert.deepEqual(await f.visible(editor, "list_items"), [...PLANS].sort());
    // He edits a stop's details, a sub-stop's plan, and adds and deletes plans there.
    assert.deepEqual(await f.as(editor, "UPDATE grocery_lists SET name='Roma', emoji='🏛️' WHERE id=$1 RETURNING id", [S1]), [{ id: S1 }]);
    assert.deepEqual(await f.as(editor, "UPDATE list_items SET name='Dinner at 8', notes='Booked' WHERE id=$1 RETURNING id", [pT]), [{ id: pT }]);
    await f.as(editor, "INSERT INTO list_items(id,list_id,user_id,name) VALUES($1,$2,$3,'Gelato')", [id(40), T1, editor]);
    assert.deepEqual(await f.as(editor, "UPDATE list_items SET deleted_at=now() WHERE id=$1 RETURNING id", [id(40)]), [{ id: id(40) }]);
    assert.deepEqual(await f.as(editor, "DELETE FROM list_items WHERE id=$1 RETURNING id", [id(40)]), [{ id: id(40) }]);
    await f.as(editor, "INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES($1,$2,'x','added','Gelato')", [T1, editor]);
    assert.equal((await f.row("grocery_lists", S1, "name")).name, "Roma");
    assert.equal((await f.row("list_items", pT, "last_modified_by")).last_modified_by, editor);

    // Vera (viewer) reads all of it, the feed included, and changes nothing.
    assert.deepEqual(await f.visible(viewer, "grocery_lists"), [...TREE].sort());
    assert.deepEqual(await f.visible(viewer, "list_items"), [...PLANS].sort());
    assert.equal((await f.as(viewer, "SELECT id FROM list_activity WHERE list_id=$1", [T1])).length, 1);
    for (const stop of [S1, T1]) {
      assert.deepEqual(await f.as(viewer, "UPDATE grocery_lists SET name='Mine' WHERE id=$1 RETURNING id", [stop]), [], stop);
      await assert.rejects(f.as(viewer, "INSERT INTO list_items(list_id,user_id,name) VALUES($1,$2,'Mine')", [stop, viewer]), f.refusal("42501"), stop);
    }
    for (const plan of [p1, pT]) {
      assert.deepEqual(await f.as(viewer, "UPDATE list_items SET is_checked=true WHERE id=$1 RETURNING id", [plan]), [], plan);
      assert.deepEqual(await f.as(viewer, "DELETE FROM list_items WHERE id=$1 RETURNING id", [plan]), [], plan);
    }
    // Viewers may post to the feed, as on any shared list (unchanged).
    await f.as(viewer, "INSERT INTO list_activity(list_id,user_id,user_name,action) VALUES($1,$2,'x','joined')", [S2, viewer]);

    // The owner reaches everything, and Xavi only his own trip.
    assert.deepEqual(await f.visible(owner, "list_items"), [...PLANS].sort());
    assert.deepEqual(await f.visible(other, "grocery_lists"), [XR, XS].sort());
    assert.deepEqual(await f.visible(other, "list_items"), [px]);
  } finally { await f.db.close(); }
});

test("a non-member reaches nothing in the tree: strangers, other owners, accounts being deleted and anon", async () => {
  const f = await tripFixture();
  try {
    for (const uid of [stranger, other, pending]) {
      assert.deepEqual(await f.visible(uid, "grocery_lists", "id = ANY($1)", [TREE]), [], uid);
      assert.deepEqual(await f.visible(uid, "list_items", "list_id = ANY($1)", [TREE]), [], uid);
      assert.deepEqual(await f.visible(uid, "list_activity", "list_id = ANY($1)", [TREE]), [], uid);
      assert.deepEqual(await f.as(uid, "UPDATE grocery_lists SET name='x' WHERE id = ANY($1) RETURNING id", [TREE]), [], uid);
      assert.deepEqual(await f.as(uid, "UPDATE list_items SET name='x' WHERE id = ANY($1) RETURNING id", [PLANS]), [], uid);
      assert.deepEqual(await f.as(uid, "DELETE FROM list_items WHERE id = ANY($1) RETURNING id", [PLANS]), [], uid);
      for (const list of [S1, T1]) {
        await assert.rejects(f.as(uid, "INSERT INTO list_items(list_id,user_id,name) VALUES($1,$2,'x')", [list, uid]), f.refusal("42501"), `${uid} ${list}`);
        await assert.rejects(f.as(uid, "INSERT INTO list_activity(list_id,user_id,user_name,action) VALUES($1,$2,'x','joined')", [list, uid]),
          f.refusal("42501"), `${uid} ${list}`);
      }
    }
    // Anon can't run the policies at all, as before (no EXECUTE on the helpers).
    for (const table of ["grocery_lists", "list_items", "list_activity"]) {
      await assert.rejects(f.as(null, `SELECT id FROM ${table}`), f.refusal("42501", /permission denied for function/), table);
    }
  } finally { await f.db.close(); }
});

test("stop sharing the root cuts off the whole tree in one statement", async () => {
  const f = await tripFixture();
  try {
    // What realtime checks per event: the SELECT policy, as the subscriber.
    assert.deepEqual(await f.visible(editor, "list_items", "id=$1", [pT]), [pT]);
    // The DELETE every app version sends for Stop Sharing.
    assert.equal((await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 RETURNING id", [R])).length, 4);
    for (const uid of [editor, viewer]) {
      assert.deepEqual(await f.visible(uid, "grocery_lists"), [], uid);
      assert.deepEqual(await f.visible(uid, "list_items"), [], uid);
      assert.deepEqual(await f.visible(uid, "list_activity"), [], uid);
      assert.deepEqual(await f.as(uid, "UPDATE grocery_lists SET name='x' RETURNING id"), [], uid);
      assert.deepEqual(await f.as(uid, "UPDATE list_items SET name='x' RETURNING id"), [], uid);
      await assert.rejects(f.as(uid, "INSERT INTO list_items(list_id,user_id,name) VALUES($1,$2,'x')", [T1, uid]), f.refusal("42501"), uid);
    }
    // The owner keeps the tree as it was.
    assert.deepEqual(await f.visible(owner, "list_items"), [...PLANS].sort());
    assert.equal((await f.row("grocery_lists", T1, "root_list_id")).root_list_id, R);
  } finally { await f.db.close(); }
});

test("removing one member cuts only them off and releases their plans in every stop", async () => {
  const f = await tripFixture();
  try {
    // Olive gives Eddie the Colosseum (S1) and dinner (T1), and Vera the Uffizi (S2).
    await f.as(owner, "UPDATE list_items SET assignee_id=$1 WHERE id = ANY($2)", [editor, [p1, pT]]);
    await f.as(owner, "UPDATE list_items SET assignee_id=$1 WHERE id=$2", [viewer, p2]);
    const before = (await f.row("list_items", pT, "updated_at")).updated_at;
    assert.deepEqual(await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2 RETURNING user_id", [R, editor]), [{ user_id: editor }]);
    assert.deepEqual(await f.visible(editor, "grocery_lists"), []);
    assert.deepEqual(await f.visible(editor, "list_items"), []);
    assert.deepEqual(await f.visible(viewer, "list_items"), [...PLANS].sort());
    for (const plan of [p1, pT]) {
      assert.deepEqual(await f.row("list_items", plan, "assignee_id, assignee_name"), { assignee_id: null, assignee_name: null }, plan);
    }
    // Bumped, so delta pulls and realtime carry the release.
    assert.ok((await f.row("list_items", pT, "updated_at")).updated_at > before);
    assert.deepEqual(await f.row("list_items", p2, "assignee_id, assignee_name"), { assignee_id: viewer, assignee_name: "Vera" });
    // Leaving by oneself does the same.
    await f.as(viewer, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, viewer]);
    assert.deepEqual(await f.row("list_items", p2, "assignee_id, assignee_name"), { assignee_id: null, assignee_name: null });
    // Another trip's plans are untouched by this trip's memberships.
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role) VALUES($1,$2,'editor')", [XR, editor]);
    await f.as(other, "UPDATE list_items SET assignee_id=$1 WHERE id=$2", [editor, px]);
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role) VALUES($1,$2,'editor')", [R, editor]);
    await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, editor]);
    assert.equal((await f.row("list_items", px, "assignee_id")).assignee_id, editor);
  } finally { await f.db.close(); }
});

test("assignees on stops must be members of the trip", async () => {
  const f = await tripFixture();
  try {
    const assign = (uid, plan, assignee, name = null) => f.as(uid, "UPDATE list_items SET assignee_id=$1, assignee_name=$2 WHERE id=$3", [assignee, name, plan]);
    const assignee = plan => f.row("list_items", plan, "assignee_id, assignee_name");
    // A member of the root (any role) or its owner: the id is kept, the name comes from their profile.
    await assign(editor, pT, viewer, "Someone else");
    assert.deepEqual(await assignee(pT), { assignee_id: viewer, assignee_name: "Vera" });
    await assign(editor, p1, owner);
    assert.deepEqual(await assignee(p1), { assignee_id: owner, assignee_name: "Olive" });
    await assign(owner, p2, editor, "Ed");
    assert.deepEqual(await assignee(p2), { assignee_id: editor, assignee_name: "Eddie" });
    // Not on the trip: the id is dropped and the name kept, as on any list.
    await assign(editor, pT, stranger, "Sam B");
    assert.deepEqual(await assignee(pT), { assignee_id: null, assignee_name: "Sam B" });
    await assign(owner, pT, other, "Xavi");
    assert.deepEqual(await assignee(pT), { assignee_id: null, assignee_name: "Xavi" });
    // On insert too.
    await f.as(editor, "INSERT INTO list_items(id,list_id,user_id,name,assignee_id) VALUES($1,$2,$3,'Tickets',$4)", [id(41), T1, editor, viewer]);
    assert.deepEqual(await assignee(id(41)), { assignee_id: viewer, assignee_name: "Vera" });
    // A member of a stop's root isn't a member of another trip's stop.
    await assign(other, px, editor, "Eddie?");
    assert.deepEqual(await assignee(px), { assignee_id: null, assignee_name: "Eddie?" });
  } finally { await f.db.close(); }
});

test("stops can't be shared or invited to on their own", async () => {
  const f = await tripFixture();
  try {
    const shareTheTrip = f.refusal("42501", "Share the whole trip instead.", "share_root");
    // The owner bootstrap an older app would send for a stop it shows as a plain list.
    for (const stop of [S1, T1]) {
      await assert.rejects(f.as(owner, "INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES($1,$2,'owner','Olive')", [stop, owner]),
        shareTheTrip, stop);
      await assert.rejects(f.as(owner, "INSERT INTO share_invites(list_id,invited_by,role,token) VALUES($1,$2,'editor','stop-link')", [stop, owner]),
        shareTheTrip, stop);
      // Not even the service role, or a row moved there.
      await assert.rejects(f.service("INSERT INTO list_shares(list_id,user_id,role) VALUES($1,$2,'editor')", [stop, stranger]), shareTheTrip, stop);
      await assert.rejects(f.service("INSERT INTO share_invites(list_id,invited_by,role,token) VALUES($1,$2,'editor','svc-link')", [stop, owner]), shareTheTrip, stop);
      await assert.rejects(f.as(owner, "UPDATE list_shares SET list_id=$1 WHERE list_id=$2 AND user_id=$3", [stop, R, viewer]), shareTheTrip, stop);
      await f.db.query("INSERT INTO share_invites(list_id,invited_by,role,token) VALUES($1,$2,'editor',$3)", [R, owner, `move-${stop}`]);
      await assert.rejects(f.as(owner, "UPDATE share_invites SET list_id=$1 WHERE list_id=$2", [stop, R]), shareTheTrip, stop);
    }
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM share_invites WHERE list_id = ANY($1)", [[S1, S2, T1]])).rows[0].n, 0);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM list_shares WHERE list_id = ANY($1)", [[S1, S2, T1]])).rows[0].n, 0);
    // The trip itself shares and joins as any list does; joining reaches the stops.
    await f.as(owner, "INSERT INTO share_invites(list_id,invited_by,role,token) VALUES($1,$2,'viewer','trip-link')", [R, owner]);
    const joined = (await f.as(stranger, "SELECT accept_invite('trip-link') AS r"))[0].r;
    assert.deepEqual([joined.success, joined.list_id, joined.role], [true, R, "viewer"]);
    assert.deepEqual(await f.visible(stranger, "grocery_lists"), [...TREE].sort());
    // An older app lists its shared lists through its own memberships: only the trip.
    assert.deepEqual((await f.as(stranger, "SELECT list_id FROM list_shares WHERE user_id=$1", [stranger])).map(r => r.list_id), [R]);
    assert.deepEqual((await f.as(editor, "SELECT list_id FROM list_shares WHERE user_id=$1", [editor])).map(r => r.list_id), [R]);
  } finally { await f.db.close(); }
});

test("tree helpers answer only for the caller, and clearlist_list_role is internal", async () => {
  const f = await tripFixture();
  try {
    const role = async (uid, list) => (await f.as(uid, "SELECT clearlist_tree_role($1) AS r", [list]))[0].r;
    for (const list of [R, S1, T1]) {
      assert.equal(await role(owner, list), "owner", list);
      assert.equal(await role(editor, list), "editor", list);
      assert.equal(await role(viewer, list), "viewer", list);
      assert.equal(await role(stranger, list), null, list);
      assert.equal(await role(other, list), null, list);
    }
    assert.equal(await role(other, XS), "owner");
    // NULL for a list that doesn't exist too: no existence oracle.
    assert.equal(await role(owner, id(999)), null);
    await assert.rejects(f.as(null, "SELECT clearlist_tree_role($1)", [T1]), f.refusal("42501", /permission denied/));
    await assert.rejects(f.as(stranger, "SELECT clearlist_list_role($1,$2)", [T1, editor]), f.refusal("42501", /permission denied/));
    // The service role (list-notify, M7's bills) reads anyone's.
    assert.deepEqual(await f.service("SELECT clearlist_list_role($1,$2) AS e, clearlist_list_role($1,$3) AS o, clearlist_list_role($1,$4) AS s, clearlist_list_role($1,NULL) AS n",
      [T1, editor, owner, stranger]), [{ e: "editor", o: "owner", s: null, n: null }]);
    const may = async (role, fn) => (await f.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, fn])).rows[0].ok;
    for (const [fn, allowed] of [
      ["public.clearlist_tree_role(uuid)", ["authenticated", "service_role"]],
      ["public.clearlist_list_role(uuid,uuid)", ["service_role"]],
      // Trigger functions: no client EXECUTE (service_role keeps the default privilege, as for every trigger function).
      ["public.grocery_lists_tree_guard()", ["service_role"]], ["public.grocery_lists_tree_delete()", ["service_role"]],
      ["public.list_shares_tree_root()", ["service_role"]], ["public.list_items_plan_times()", ["service_role"]],
      ["public.list_items_assignee()", ["service_role"]], ["public.list_shares_release_assignments()", ["service_role"]],
      ["public.clearlist_prepare_list_notification(uuid,uuid,text,uuid[])", ["service_role"]],
    ]) {
      for (const r of ["anon", "authenticated", "service_role"]) assert.equal(await may(r, fn), allowed.includes(r), `${r} ${fn}`);
    }
  } finally { await f.db.close(); }
});

test("list-notify resolves stops through the trip: roles, audience and mutes", async () => {
  const f = await tripFixture();
  try {
    const register = (uid, t) => f.as(uid, "SELECT clearlist_register_push_device($1,'production')", [t]);
    await register(owner, token("a"));
    await register(editor, token("b"));
    await register(viewer, token("c"));
    await register(other, token("e"));
    const prepare = async (list, actor, kind, items = []) =>
      (await f.service("SELECT clearlist_prepare_list_notification($1,$2,$3,$4) AS r", [list, actor, kind, items]))[0].r;
    const later = () => f.db.exec("UPDATE clearlist_list_notifications SET sent_at = sent_at - interval '2 minutes'");

    // Given: Eddie gives Vera dinner in T1; she hears about it.
    await f.as(editor, "UPDATE list_items SET assignee_id=$1 WHERE id=$2", [viewer, pT]);
    const given = await prepare(T1, editor, "given", [pT]);
    assert.equal(given.status, "send");
    assert.deepEqual([given.actor, given.list.name], ["Eddie", "Trastevere"]);
    assert.deepEqual(given.batches.map(b => [b.count, b.names, b.devices.map(d => d.token)]), [[1, ["Dinner at Da Enzo"], [token("c")]]]);
    // Muting the trip (her membership is on the root) silences its stops. A stop's id mutes the trip too
    // (20261107160100 resolves it to the root; trip-bill-seams.test.mjs).
    assert.deepEqual(await f.as(viewer, "SELECT clearlist_set_list_muted($1, true) AS r", [T1]), [{ r: true }]);
    assert.equal((await f.db.query("SELECT alerts_muted FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, viewer])).rows[0].alerts_muted, true);
    assert.deepEqual(await f.as(viewer, "SELECT clearlist_set_list_muted($1, true) AS r", [R]), [{ r: true }]);
    await later();
    assert.deepEqual(await prepare(T1, editor, "given", [pT]), { status: "nothing" });

    // Collected: Eddie ticks the Colosseum (S1); the owner and Vera are the root's audience.
    await f.as(viewer, "SELECT clearlist_set_list_muted($1, false)", [R]);
    await f.as(editor, "UPDATE list_items SET is_checked=true WHERE id=$1", [p1]);
    const collected = await prepare(S1, editor, "collected");
    assert.equal(collected.status, "send");
    assert.deepEqual(collected.batches.map(b => [b.count, b.all_done, b.devices.map(d => d.token).sort()]), [[1, true, [token("a"), token("c")]]]);
    // The owner acts on a stop too; Xavi's device is never in the audience.
    await f.as(owner, "UPDATE list_items SET is_checked=true WHERE id=$1", [p2]);
    const own = await prepare(S2, owner, "collected");
    assert.deepEqual(own.batches[0].devices.map(d => d.token).sort(), [token("b"), token("c")]);

    // Who may send: owners and editors of the root only.
    for (const actor of [viewer, stranger, other, pending]) {
      assert.deepEqual(await prepare(T1, actor, "collected"), { status: "forbidden" }, actor);
    }
    // Leaving the trip ends both.
    await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, editor]);
    assert.deepEqual(await prepare(T1, editor, "given", [pT]), { status: "forbidden" });
    // A deleted stop, or one that doesn't exist, is forbidden.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [S2]);
    assert.deepEqual(await prepare(S2, owner, "shopping"), { status: "forbidden" });
    assert.deepEqual(await prepare(id(999), owner, "shopping"), { status: "forbidden" });
    // A plain shared list still works exactly as before (list-notify.test.mjs covers it in full).
    assert.equal((await prepare(R, owner, "shopping")).status, "send");
  } finally { await f.db.close(); }
});

test("realtime publishes the new columns with no publication change", async () => {
  // The schema just before this file (later files replace its functions), then this file.
  const { db } = await baseDb({ skip: pendingPatches.filter(p => p.version >= TRIPS).map(p => p.version) });
  try {
    // As production has it (20260611111837_cooperative_lists_hardening.sql:437-451): the four tables, no column list.
    await db.exec("CREATE PUBLICATION supabase_realtime FOR TABLE public.list_items, public.grocery_lists, public.list_activity, public.list_shares");
    await db.exec(patch(TRIPS));
    const published = async table => (await db.query("SELECT attnames FROM pg_publication_tables WHERE pubname='supabase_realtime' AND tablename=$1", [table])).rows[0].attnames;
    const lists = await published("grocery_lists"), items = await published("list_items");
    // The tree bindings filter on id and root_list_id; the item and activity bindings on list_id.
    for (const column of ["id", "layout", "parent_list_id", "root_list_id", "sort_order_in_parent", "deleted_at", "last_modified_by"]) {
      assert.ok(lists.includes(column), column);
    }
    for (const column of ["list_id", "start_at", "end_at", "duration_minutes", "day_date", "place_name", "place_address", "place_lat", "place_lng",
      "place_maps_id", "place_tz", "booking_ref", "cost_minor", "currency", "travel_mode_to_next", "last_modified_by"]) {
      assert.ok(items.includes(column), column);
    }
    assert.ok((await published("list_activity")).includes("list_id"));
    // The migration leaves the publication alone.
    assert.doesNotMatch(patch(TRIPS), /(ALTER|CREATE|DROP)\s+PUBLICATION/i);
  } finally { await db.close(); }
});

// ── Existing lists: the rewritten policies answer as the old ones did ───────

// Lists as they exist before any app makes a tree: shared with editors and
// viewers, personal, another owner's shared with Olive as a viewer, a list
// with only its owner's row left, a deleted shared list, a viewer's own list,
// and a list where a member was promoted to the 'owner' role.
const L = n => id(100 + n), I = n => id(200 + n), A = n => id(300 + n);
const LISTS = [1, 2, 3, 4, 5, 6, 7].map(L);
const ACTORS = [["owner", owner], ["editor", editor], ["viewer", viewer], ["stranger", stranger], ["other", other], ["pending", pending],
  ["anon", null, "anon"], ["service", null, "service_role"]];

async function existingLists({ skip = [] } = {}) {
  const f = await tripFixture({ skip, trip: false });   // no tree yet: only existing-style lists
  await f.db.exec(`INSERT INTO grocery_lists(id,user_id,name,deleted_at) VALUES
      ('${L(1)}','${owner}','Shared',NULL),('${L(2)}','${owner}','Personal',NULL),('${L(3)}','${other}','Xavi''s',NULL),
      ('${L(4)}','${owner}','Owner row only',NULL),('${L(5)}','${owner}','Deleted','2026-11-01T00:00:00Z'),
      ('${L(6)}','${viewer}','Vera''s',NULL),('${L(7)}','${editor}','Two owners',NULL);
    INSERT INTO list_shares(list_id,user_id,role) VALUES
      ('${L(1)}','${owner}','owner'),('${L(1)}','${editor}','editor'),('${L(1)}','${viewer}','viewer'),('${L(1)}','${pending}','editor'),
      ('${L(3)}','${other}','owner'),('${L(3)}','${owner}','viewer'),('${L(3)}','${editor}','editor'),
      ('${L(4)}','${owner}','owner'),('${L(5)}','${owner}','owner'),('${L(5)}','${editor}','editor'),
      ('${L(7)}','${editor}','owner'),('${L(7)}','${other}','owner'),('${L(7)}','${viewer}','viewer');
    INSERT INTO list_items(id,list_id,user_id,name,assignee_id,deleted_at) VALUES
      ('${I(11)}','${L(1)}','${owner}','Milk',NULL,NULL),('${I(12)}','${L(1)}','${editor}','Eggs','${viewer}',NULL),
      ('${I(13)}','${L(1)}','${editor}','Gone',NULL,now()),('${I(21)}','${L(2)}','${owner}','Mine',NULL,NULL),
      ('${I(31)}','${L(3)}','${other}','Tapas',NULL,NULL),('${I(32)}','${L(3)}','${editor}','Wine',NULL,NULL),
      ('${I(41)}','${L(4)}','${owner}','Alone',NULL,NULL),('${I(51)}','${L(5)}','${editor}','Old',NULL,NULL),
      ('${I(61)}','${L(6)}','${viewer}','Vera''s',NULL,NULL),('${I(71)}','${L(7)}','${other}','Co-owned',NULL,NULL);
    INSERT INTO list_activity(id,list_id,user_id,user_name,action,item_name) VALUES
      ('${A(1)}','${L(1)}','${editor}','Eddie','added','Eggs'),('${A(3)}','${L(3)}','${owner}','Olive','checked','Tapas'),
      ('${A(5)}','${L(5)}','${editor}','Eddie','added','Old'),('${A(7)}','${L(7)}','${viewer}','Vera','joined',NULL);
    INSERT INTO share_invites(list_id,invited_by,role,token) VALUES ('${L(1)}','${owner}','editor','existing-link'),('${L(7)}','${editor}','viewer','co-owned-link');
    INSERT INTO list_rsvps(list_id,user_id,status) VALUES ('${L(1)}','${viewer}','going'),('${L(3)}','${owner}','maybe');`);
  return f;
}

/** Everything each actor can read, update, delete and insert, through the real policies. */
async function observe(f) {
  // Rolled back, so each runs against the same rows. Inserts answer "ok"; reads, updates and deletes their ids.
  const attempt = async (sql, params = []) => {
    await f.db.exec("BEGIN");
    try {
      const { rows } = await f.db.query(sql, params);
      return sql.startsWith("INSERT") ? "ok" : rows.map(r => r.id).sort();
    } catch (e) { return `error:${e.code}`; } finally { await f.db.exec("ROLLBACK"); }
  };
  const seen = {};
  for (const [name, uid, role = "authenticated"] of ACTORS) {
    await f.asUser(uid, role);
    const as = seen[name] = {};
    for (const table of ["grocery_lists", "list_items", "list_activity"]) as[`select ${table}`] = await attempt(`SELECT id FROM ${table}`);
    // Natural keys where the primary key is a random default.
    as["select list_shares"] = await attempt("SELECT list_id || ':' || user_id || ':' || role AS id FROM list_shares");
    as["select share_invites"] = await attempt("SELECT list_id || ':' || invited_by || ':' || role AS id FROM share_invites");
    as["select list_rsvps"] = await attempt("SELECT list_id || ':' || user_id AS id FROM list_rsvps");
    as["update grocery_lists"] = await attempt("UPDATE grocery_lists SET name=name, emoji=emoji RETURNING id");
    as["update list_items"] = await attempt("UPDATE list_items SET name=name, is_checked=is_checked RETURNING id");
    as["update list_activity"] = await attempt("UPDATE list_activity SET item_name=item_name RETURNING id");
    for (const table of ["grocery_lists", "list_items", "list_activity"]) as[`delete ${table}`] = await attempt(`DELETE FROM ${table} RETURNING id`);
    for (const list of LISTS) {
      for (const author of [uid ?? owner, uid === owner ? editor : owner]) {
        as[`insert list_items ${list} by ${author}`] = await attempt("INSERT INTO list_items(list_id,user_id,name) VALUES($1,$2,'New')", [list, author]);
        as[`insert list_activity ${list} by ${author}`] = await attempt("INSERT INTO list_activity(list_id,user_id,user_name,action) VALUES($1,$2,'x','added')", [list, author]);
      }
    }
    await f.admin();
  }
  return seen;
}

test("existing lists: owners, members, viewers, strangers, anon and accounts being deleted reach exactly what they did before", async () => {
  const before = await existingLists({ skip: WITHOUT_TRIPS });
  let old;
  try { old = await observe(before); } finally { await before.db.close(); }
  const after = await existingLists();
  try {
    const now = await observe(after);
    for (const [name] of ACTORS) assert.deepEqual(now[name], old[name], name);
    // The matrix isn't vacuous: each kind of access is granted to someone and refused to someone.
    assert.deepEqual(old.editor["select list_items"], [I(11), I(12), I(13), I(31), I(32), I(51), I(71)].sort());
    assert.deepEqual(old.viewer["update list_items"], [I(61)]);
    assert.deepEqual(old.other["update grocery_lists"], [L(3), L(7)].sort());
    assert.equal(old.viewer[`insert list_items ${L(1)} by ${viewer}`], "error:42501");
    assert.equal(old.viewer[`insert list_activity ${L(1)} by ${viewer}`], "ok");
    assert.equal(old.editor[`insert list_items ${L(1)} by ${editor}`], "ok");
    assert.equal(old.editor[`insert list_items ${L(1)} by ${owner}`], "error:42501");
    assert.deepEqual(old.pending["select list_items"], []);
    assert.equal(old.anon["select list_items"], "error:42501");
    assert.equal(old.service["select list_items"].length, 10);
  } finally { await after.db.close(); }
});

const CHANGED = [["grocery_lists", "grocery_lists: read"], ["grocery_lists", "grocery_lists: update"], ["list_items", "list_items: read"],
  ["list_items", "list_items: insert"], ["list_items", "list_items: update"], ["list_items", "list_items: delete"],
  ["list_activity", "list_activity: member read"], ["list_activity", "list_activity: member insert"]];
const policies = async db => Object.fromEntries((await db.query(`SELECT policyname, qual, with_check FROM pg_policies
  WHERE schemaname = 'public' AND policyname = ANY($1)`, [CHANGED.map(c => c[1])])).rows.map(r => [r.policyname, r]));

test("existing lists: the new policy expressions give the old ones' answer row by row, and differ only inside trees", async () => {
  // The expressions as they stood before this migration (the live snapshot's).
  const before = await baseDb({ skip: WITHOUT_TRIPS });
  let old;
  try { old = await policies(before.db); } finally { await before.db.close(); }
  const f = await existingLists();
  try {
    const now = await policies(f.db);
    assert.deepEqual(Object.keys(now).sort(), CHANGED.map(c => c[1]).sort());
    // A shared trip beside them, so the comparison also sees rows where the meaning changes.
    const TR = id(400), TS = id(401), TP = id(402), TA = id(403);
    await f.db.exec(`INSERT INTO grocery_lists(id,user_id,name,layout,parent_list_id) VALUES ('${TR}','${owner}','Trip','itinerary',NULL),('${TS}','${owner}','Stop','itinerary','${TR}');
      INSERT INTO list_shares(list_id,user_id,role) VALUES ('${TR}','${owner}','owner'),('${TR}','${editor}','editor'),('${TR}','${viewer}','viewer');
      INSERT INTO list_items(id,list_id,user_id,name) VALUES ('${TP}','${TS}','${owner}','Plan');
      INSERT INTO list_activity(id,list_id,user_id,user_name,action) VALUES ('${TA}','${TS}','${owner}','Olive','added');`);
    const inTree = new Set([TS, TP, TA]);
    const candidates = [owner, editor, viewer, stranger, other, pending];
    let compared = 0;
    const differences = [];
    for (const [name, uid, role = "authenticated"] of ACTORS) {
      // As the superuser (RLS off), with the request's claims: the helpers read only these.
      await f.db.query("SELECT set_config('request.jwt.claim.sub', $1, false), set_config('request.jwt.claim.role', $2, false)", [uid ?? "", role]);
      for (const [table, policy] of CHANGED) {
        for (const kind of ["qual", "with_check"]) {
          if (old[policy][kind] === null) { assert.equal(now[policy][kind], null, `${policy} ${kind}`); continue; }
          // INSERT checks judge a proposed row: every (list, author) pair.
          const source = policy.endsWith("insert")
            ? `(SELECT l.id AS list_id, u.uid AS user_id, l.id::text || ':' || u.uid::text AS id FROM public.grocery_lists l CROSS JOIN unnest($1::uuid[]) AS u(uid)) AS t`
            : `public.${table}`;
          const rows = (await f.db.query(`SELECT id::text AS id, COALESCE((${old[policy][kind]}), false) AS o, COALESCE((${now[policy][kind]}), false) AS n
            FROM ${source}`, policy.endsWith("insert") ? [candidates] : [])).rows;
          for (const r of rows) {
            compared++;
            if (r.o !== r.n) differences.push({ name, uid, policy, id: r.id, old: r.o, now: r.n, inTree: [...inTree].some(t => r.id.startsWith(t)) });
          }
        }
      }
    }
    await f.admin();
    assert.ok(compared > 500, `${compared}`);
    // Every difference is on the trip's stop, its plan or its feed, and grants
    // a member of the trip's root what the old expression (which looked only at
    // the stop's own memberships) refused: any member for reads and the feed,
    // editors for writes, and an insert only under the caller's own name.
    const anyMember = new Set(["grocery_lists: read", "list_items: read", "list_activity: member read", "list_activity: member insert"]);
    for (const d of differences) {
      assert.ok(d.inTree && d.old === false && d.now === true, JSON.stringify(d));
      assert.ok(anyMember.has(d.policy) ? ["editor", "viewer"].includes(d.name) : d.name === "editor", JSON.stringify(d));
      if (d.policy.endsWith("insert")) assert.ok(d.id.endsWith(`:${d.uid}`), JSON.stringify(d));
    }
    for (const [, policy] of CHANGED) {
      assert.deepEqual([...new Set(differences.filter(d => d.policy === policy).map(d => d.name))].sort(), anyMember.has(policy) ? ["editor", "viewer"] : ["editor"], policy);
    }
  } finally { await f.db.close(); }
});
