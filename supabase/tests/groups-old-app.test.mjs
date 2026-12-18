import assert from "node:assert/strict";
import test from "node:test";
import {
  A, B, CHORES, EVERYDAY, G, g1, GE, groupsFixture, GV, LE, O, P, R, refused, S,
} from "./groups-fixture.mjs";

// Older apps against groups and List Rules (docs/groups/DESIGN.md §2.7, §6.3): the apps released today replay their
// exact requests (android/docs/API_CONTRACT.md §5.2, §5.3, §5.6, §5.7, §5.9, §5.10, §5.17, §8), and the server's
// side of D22, D34 and D35 holds. A refused action answers 2xx (soft delete: a non-empty array; insert: 201), the
// stored state is the server's, the next delta pull returns the row, and nothing is left that the app re-sends.

/** The app's delta pull (§5.6): the rows of [list] changed after [since], tombstones included. */
const pull = async (f, uid, list, since) => (await f.attempt(uid, `SELECT * FROM list_items WHERE list_id=$1 AND ($2::timestamptz IS NULL OR updated_at > $2)
  ORDER BY updated_at, id LIMIT 500`, [list, since])).rows;
/** The cursor an app holds after a completed pull: the latest updated_at it received (§5.6). */
const cursorOf = async (f, list) => (await f.db.query("SELECT max(updated_at) AS t FROM list_items WHERE list_id=$1", [list])).rows[0].t;
/** §5.7: "deleted" in the feed first, then PATCH list_items?id=eq.{id}&select=id with return=representation. */
async function softDelete(f, uid, list, item, name) {
  await f.attempt(uid, "INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES ($1,$2,'Me','deleted',$3)", [list, uid, name]);
  return f.attempt(uid, "UPDATE list_items SET deleted_at = '2026-12-19T10:00:00Z' WHERE id=$1 RETURNING id", [item]);
}
/** §5.2: the merge-duplicates upsert (return=minimal) of a shared list's full row. */
const upsert = (f, uid, row) => {
  const cols = Object.keys(row);
  return f.attempt(uid, `INSERT INTO list_items(${cols.join(",")}) VALUES (${cols.map((_, i) => `$${i + 1}`).join(",")})
    ON CONFLICT (id) DO UPDATE SET ${cols.filter(c => c !== "id").map(c => `${c} = EXCLUDED.${c}`).join(", ")}`, Object.values(row));
};
/** §5.3: a field PATCH of a live item (list_items?id=eq.{id}&deleted_at=is.null&select=id). */
const patch = (f, uid, item, sets) => f.attempt(uid, `UPDATE list_items SET ${sets} WHERE id=$1 AND deleted_at IS NULL RETURNING id`, [item]);

test("a refused removal: acknowledged, the feed row retracted, the item back at the next pull, nothing queued (D22)", async () => {
  const f = await groupsFixture();
  try {
    await f.setRules(A, CHORES);
    const item = await f.item(A, LE, "Leo's tea");
    const since = await cursorOf(f, A);
    const reply = await softDelete(f, GE, A, item, "Leo's tea");
    // "A non-empty array means done": the app drops the tombstone from its queue.
    assert.deepEqual(reply, { ok: true, rows: [{ id: item }] });
    const stored = await f.row("list_items", item, "deleted_at, removed_at, last_modified_by");
    assert.deepEqual([stored.deleted_at, stored.removed_at, stored.last_modified_by], [null, null, GE]);
    assert.deepEqual((await f.feed(A, ["deleted"])).filter(x => x.item_name === "Leo's tea"), []);
    // The next delta pull brings the live row (pulls aren't echo-filtered): the app re-creates the item.
    const rows = await pull(f, GE, A, since);
    assert.deepEqual(rows.map(r => [r.id, r.deleted_at]), [[item, null]]);
    // The check the app runs on an empty reply (GET ?select=deleted_at) is never needed; it would say "live" too.
    assert.deepEqual((await f.attempt(GE, "SELECT deleted_at FROM list_items WHERE id=$1", [item])).rows, [{ deleted_at: null }]);
    // Sending it again changes nothing either: no loop.
    assert.deepEqual(await softDelete(f, GE, A, item, "Leo's tea"), { ok: true, rows: [{ id: item }] });
    assert.equal((await f.row("list_items", item, "deleted_at")).deleted_at, null);
    // Moving the item to another list (a copy, then a removal): the copy lands, the original stays (D27).
    const copy = "00000000-0000-4000-8000-000000000999";
    assert.equal((await upsert(f, GE, { id: copy, list_id: B, user_id: GE, name: "Leo's tea" })).ok, true);
    await softDelete(f, GE, A, item, "Leo's tea");
    assert.deepEqual([(await f.row("list_items", copy, "deleted_at")).deleted_at, (await f.row("list_items", item, "deleted_at")).deleted_at], [null, null]);
  } finally { await f.db.close(); }
});

test("a refused add: 201, stored as a not_added tombstone that the next pull deletes and a full pull keeps out (D34)", async () => {
  const f = await groupsFixture();
  try {
    await f.setRules(A, { ...EVERYDAY, membersAdd: false });
    const since = await cursorOf(f, A);
    const id = "00000000-0000-4000-8000-000000000901";
    await f.attempt(GE, "INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES ($1,$2,'Me','added','Crisps')", [A, GE]);
    const reply = await upsert(f, GE, { id, list_id: A, user_id: GE, source: "manual", added_by: "Gene", name: "Crisps", emoji: "", quantity: 1, unit: "each",
      category: "snacks", is_checked: false, sort_order: 3, notes: null, price: null, recipe_source: null, checked_by: null, checked_at: null });
    assert.deepEqual(reply, { ok: true, rows: [] });
    const stored = await f.row("list_items", id, "deleted_at, removed_kind, removed_by");
    assert.ok(stored.deleted_at);
    assert.deepEqual([stored.removed_kind, stored.removed_by], ["not_added", GE]);
    // The feed row for it was skipped.
    assert.deepEqual((await f.feed(A, ["added"])).filter(x => x.item_name === "Crisps"), []);
    // The delta pull carries the tombstone: the app deletes the item locally.
    assert.deepEqual((await pull(f, GE, A, since)).map(r => [r.id, r.deleted_at !== null]), [[id, true]]);
    // A full pull includes tombstones, so the app never re-pushes it as "missing from the server".
    assert.ok((await pull(f, GE, A, null)).some(r => r.id === id && r.deleted_at !== null));
    // An edit made before that pull: the PATCH matches no live row, the fallback upsert keeps the tombstone (§5.3).
    assert.deepEqual(await patch(f, GE, id, "name = 'Crisps (salted)'"), { ok: true, rows: [] });
    assert.equal((await upsert(f, GE, { id, list_id: A, user_id: GE, name: "Crisps (salted)", is_checked: false })).ok, true);
    assert.ok((await f.row("list_items", id, "deleted_at")).deleted_at);
  } finally { await f.db.close(); }
});

test("a refused tick, untick or cross-out: acknowledged, reverted at the next pull; a pending tick shows unticked (D33, D35)", async () => {
  const f = await groupsFixture();
  try {
    const item = await f.item(A, LE, "Leo's bread");
    // Ticking off: someone else's tick is dropped.
    await f.setRules(A, { ...EVERYDAY, membersTick: false });
    let since = await cursorOf(f, A);
    assert.deepEqual(await patch(f, GE, item, "is_checked = true, checked_by = 'Gene', checked_at = now()"), { ok: true, rows: [{ id: item }] });
    assert.deepEqual((await pull(f, GE, A, since)).map(r => [r.id, r.is_checked, r.checked_by]), [[item, false, null]]);
    // The app posts "checked" first; it is skipped.
    await f.attempt(GE, "INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES ($1,$2,'Me','checked','Leo''s bread')", [A, GE]);
    assert.deepEqual(await f.feed(A, ["checked"]), []);
    // A cross-out is dropped the same way.
    since = await cursorOf(f, A);
    assert.deepEqual(await patch(f, GE, item, "crossed_out_at = now(), crossed_out_by = 'Gene'"), { ok: true, rows: [{ id: item }] });
    assert.deepEqual((await pull(f, GE, A, since)).map(r => [r.crossed_out_at, r.crossed_out_by]), [[null, null]]);
    // Approval on: the tick becomes Gene's pending tick, stored unticked; the older app shows it unticked.
    await f.setRules(A, CHORES);
    since = await cursorOf(f, A);
    assert.deepEqual(await patch(f, GE, item, "is_checked = true, checked_by = 'Gene', checked_at = now()"), { ok: true, rows: [{ id: item }] });
    const [r] = await pull(f, GE, A, since);
    assert.deepEqual([r.is_checked, r.tick_pending_by, r.tick_pending_name], [false, GE, "Gene"]);
    // Unticking a confirmed tick with ticking off: kept ticked.
    await f.setRules(A, { ...EVERYDAY, membersTick: false });
    await f.db.query("UPDATE list_items SET is_checked = true, checked_by = 'Olive', checked_at = now(), checked_by_id = $2, tick_pending_by = NULL, tick_pending_at = NULL, tick_pending_name = NULL WHERE id=$1", [item, O]);
    since = await cursorOf(f, A);
    assert.deepEqual(await patch(f, GE, item, "is_checked = false, checked_by = NULL, checked_at = NULL"), { ok: true, rows: [{ id: item }] });
    assert.deepEqual((await pull(f, GE, A, since)).map(x => [x.is_checked, x.checked_by]), [[true, "Olive"]]);
  } finally { await f.db.close(); }
});

test("a scrubbed tombstone: an older app's full-row upsert and PATCHes are skipped, 2xx (D24)", async () => {
  const f = await groupsFixture();
  try {
    const item = await f.item(A, GE, "Old", { deleted_at: "2026-10-01T00:00:00Z" });
    await f.service("SELECT public.clearlist_purge_item_history(10)");
    const scrubbed = await f.row("list_items", item, "name, notes, purged_at, deleted_at, updated_at");
    assert.equal(scrubbed.name, "");
    // A stale device's full-pull re-push (§5.6) and its fallback upsert (§5.3): 201, nothing written back.
    assert.equal((await upsert(f, GE, { id: item, list_id: A, user_id: GE, name: "Old", notes: "private", is_checked: true })).ok, true);
    assert.deepEqual(await f.row("list_items", item, "name, notes, purged_at, deleted_at, updated_at"), scrubbed);
    // A soft delete of it again: [] then the app's check finds deleted_at set and counts it done.
    assert.deepEqual(await softDelete(f, GE, A, item, "Old"), { ok: true, rows: [] });
    assert.notEqual((await f.attempt(GE, "SELECT deleted_at FROM list_items WHERE id=$1", [item])).rows[0].deleted_at, null);
  } finally { await f.db.close(); }
});

test("an older owner app: its backup keeps group_id, a trip or stop change snaps back with in_group, deleting the group keeps its lists", async () => {
  const f = await groupsFixture();
  try {
    // §8: the sole-writer backup row, structure group included, without group_id.
    const row = { id: A, user_id: O, name: "Groceries", emoji: "🛒", list_type: "grocery", accent_color_hex: "#007AFF", is_pinned: false, is_archived: false,
      is_permanent: false, budget: null, layout: null, parent_list_id: null, root_list_id: null, sort_order_in_parent: null };
    const cols = Object.keys(row);
    const backup = await f.attempt(O, `INSERT INTO grocery_lists(${cols.join(",")}) VALUES (${cols.map((_, i) => `$${i + 1}`).join(",")})
      ON CONFLICT (id) DO UPDATE SET ${cols.filter(c => c !== "id").map(c => `${c} = EXCLUDED.${c}`).join(", ")}`, Object.values(row));
    assert.equal(backup.ok, true, JSON.stringify(backup));
    assert.equal((await f.row("grocery_lists", A, "group_id")).group_id, G);
    // §5.4 structure PATCH: making the grouped list a trip, or filing it under one, is a tree refusal the app snaps back from.
    const shape = "id, layout, parent_list_id, root_list_id, sort_order_in_parent";
    refused(assert, await f.attempt(O, `UPDATE grocery_lists SET layout='itinerary', parent_list_id=NULL, root_list_id=NULL, sort_order_in_parent=NULL
      WHERE id=$1 AND deleted_at IS NULL RETURNING ${shape}`, [A]), "23514", /^clearlist_tree: /, "in_group");
    refused(assert, await f.attempt(O, `UPDATE grocery_lists SET layout='itinerary', parent_list_id=$2, root_list_id=$2, sort_order_in_parent=0
      WHERE id=$1 AND deleted_at IS NULL RETURNING ${shape}`, [A, R]), "23514", /^clearlist_tree: /, "in_group");
    // The group root is no trip stop either.
    refused(assert, await f.attempt(O, "UPDATE grocery_lists SET parent_list_id=$2, root_list_id=$2, sort_order_in_parent=0 WHERE id=$1 RETURNING id", [G, R]),
      "23514", /^clearlist_tree: /, "group_top_level");
    // An editor's stale shape is kept as before (no error).
    assert.deepEqual((await f.attempt(GE, `UPDATE grocery_lists SET layout='itinerary', group_id=NULL WHERE id=$1 RETURNING layout, group_id`, [A])).rows,
      [{ layout: null, group_id: G }]);
    // §5.10: Stop Sharing, then the soft delete of what the old app shows as a plain list, then its items.
    assert.equal((await f.attempt(O, "DELETE FROM list_shares WHERE list_id=$1 RETURNING id", [G])).rows.length, 6);
    await f.attempt(O, "UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [G]);
    await f.attempt(O, "UPDATE list_items SET deleted_at = now() WHERE list_id=$1 AND deleted_at IS NULL", [G]);
    assert.deepEqual((await f.db.query("SELECT id, group_id, deleted_at FROM grocery_lists WHERE id = ANY($1) ORDER BY id", [[A, B]])).rows,
      [{ id: A, group_id: null, deleted_at: null }, { id: B, group_id: null, deleted_at: null }]);
    assert.equal((await f.row("list_items", g1, "removed_kind")).removed_kind, "removed");
    // A keeps its own members; B is Olive's personal list now.
    assert.equal((await f.attempt(LE, "SELECT id FROM grocery_lists WHERE id=$1", [A])).rows.length, 1);
    assert.deepEqual((await f.attempt(GE, "SELECT id FROM grocery_lists WHERE id = ANY($1)", [[A, B]])).rows, []);
  } finally { await f.db.close(); }
});

test("an older member app: a shared group is one plain list; a list shared on its own is a normal list", async () => {
  const f = await groupsFixture();
  try {
    // importRemoteSharedLists: the memberships, then each list row; a non-trip root's children are never fetched.
    const mine = async uid => (await f.attempt(uid, "SELECT list_id FROM list_shares WHERE user_id=$1 ORDER BY list_id", [uid])).rows.map(r => r.list_id);
    assert.deepEqual(await mine(GE), [G, P, R].sort());
    const g = (await f.attempt(GE, "SELECT * FROM grocery_lists WHERE id=$1", [G])).rows[0];
    assert.deepEqual([g.name, g.parent_list_id, g.root_list_id], ["Family", null, null]);
    // The tree pull (§5.17, root_list_id=eq.<root>) finds nothing under a group: its lists don't show.
    assert.deepEqual((await f.attempt(GE, "SELECT id FROM grocery_lists WHERE root_list_id=$1", [G])).rows, []);
    // Its items are the group root's own ("Other items" in new apps).
    assert.deepEqual((await f.attempt(GE, "SELECT name FROM list_items WHERE list_id=$1", [G])).rows, [{ name: "Stamps" }]);
    // Leo's only membership in the group is A: a normal top-level list to him.
    assert.deepEqual(await mine(LE), [A, P, "00000000-0000-4000-8000-000000000206"].sort());
    const a = (await f.attempt(LE, "SELECT parent_list_id, root_list_id, layout FROM grocery_lists WHERE id=$1", [A])).rows[0];
    assert.deepEqual(a, { parent_list_id: null, root_list_id: null, layout: null });
    // The old members list (§5.12) on A shows A's own members.
    assert.equal((await f.attempt(LE, "SELECT user_id FROM list_shares WHERE list_id=$1", [A])).rows.length, 4);
    // Old apps read the feed and drop actions they don't know; the new ones are only server rows and "cleared".
    assert.equal((await f.attempt(GV, "SELECT * FROM list_activity WHERE list_id=$1 ORDER BY created_at DESC LIMIT 50", [A])).ok, true);
    // An invite accepted by an older app still works, and names the layout it ignores.
    const joined = (await f.call(GV, "accept_invite", { p_token: "list-link" })).data;
    assert.deepEqual([joined.success, joined.already_member, joined.layout], [true, false, null]);
    const toGroup = (await f.call("00000000-0000-4000-8000-000000000108", "accept_invite", { p_token: "group-link" })).data;
    assert.deepEqual([toGroup.success, toGroup.list_id, toGroup.layout], [true, G, "group"]);
  } finally { await f.db.close(); }
});

test("bulk clear collected under the defaults works for everyone; an older app's stop moves stay as before", async () => {
  const f = await groupsFixture();
  try {
    await f.db.query("UPDATE list_items SET is_checked = true, checked_by = 'Olive', checked_at = now() WHERE list_id = $1", [B]);
    for (const uid of [GE]) {
      const r = await f.attempt(uid, "UPDATE list_items SET deleted_at = now() WHERE list_id=$1 AND is_checked AND deleted_at IS NULL RETURNING id, deleted_at", [B]);
      assert.equal(r.rows.length, 2);
      assert.ok(r.rows.every(x => x.deleted_at !== null));
    }
    // A stop's plan by Olive, removed by Gene (an editor of the trip) under the defaults: someone else's unticked item.
    const s = await f.item(S, O, "Forum");
    assert.deepEqual(await softDelete(f, GE, S, s, "Forum"), { ok: true, rows: [{ id: s }] });
    assert.equal((await f.row("list_items", s, "deleted_at")).deleted_at, null);
  } finally { await f.db.close(); }
});
