import assert from "node:assert/strict";
import test from "node:test";
import {
  A, B, b1, b2, G, GA, GE, groupsFixture, GV, id, INV_A, INV_G, LE, LV, O, Q,
} from "./groups-fixture.mjs";

// Account deletion with groups (docs/groups/DESIGN.md D11, D12, D42-D44, §6.5; 20261219100000, 20261219100100), as
// delete-account runs it: clearlist_handover_shared_items (service role), then the Auth delete. Also the export and
// the backup prune with groups.

/** Starts the deletion of [user] and runs the database step delete-account runs before the Auth delete. */
async function deleteAccount(f, user) {
  await f.db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,'apple_revoked')", [user.replace(/-/g, "").padEnd(64, "a"), user]);
  await f.service("SELECT public.clearlist_handover_shared_items($1)", [user]);
}
const owners = async (f, lists) => Object.fromEntries((await f.db.query("SELECT id, user_id, group_id FROM grocery_lists WHERE id = ANY($1)", [lists])).rows
  .map(r => [r.id, `${r.user_id}|${r.group_id ?? "-"}`]));

test("a shared group goes whole to its successor; its lists keep their own members", async () => {
  const f = await groupsFixture();
  try {
    await deleteAccount(f, O);
    assert.deepEqual(await owners(f, [G, A, B]), { [G]: `${GA}|-`, [A]: `${GA}|${G}`, [B]: `${GA}|${G}` });
    assert.equal((await f.db.query("SELECT role FROM list_shares WHERE list_id=$1 AND user_id=$2", [G, GA])).rows[0].role, "owner");
    assert.deepEqual((await f.db.query("SELECT user_id, role FROM list_shares WHERE list_id=$1 ORDER BY user_id", [A])).rows.map(r => [r.user_id, r.role]),
      [[GA, "owner"], [LE, "editor"], [LV, "viewer"], ["00000000-0000-4000-8000-000000000107", "editor"]].sort());
    assert.ok((await f.db.query("SELECT revoked_at FROM share_invites WHERE id = ANY($1)", [[INV_G, INV_A]])).rows.every(i => i.revoked_at));
    assert.deepEqual((await f.feed(G, ["became_owner"])).map(x => x.user_id), [GA]);
    // Olive's items on the group's lists are Gail's now, without Olive's name; the Auth delete takes nothing of the group.
    assert.deepEqual(await f.row("list_items", b1, "user_id, added_by"), { user_id: GA, added_by: null });
    // A retried step finds nothing left to hand over.
    await f.service("SELECT public.clearlist_handover_shared_items($1)", [O]);
    assert.deepEqual(await owners(f, [G, A, B]), { [G]: `${GA}|-`, [A]: `${GA}|${G}`, [B]: `${GA}|${G}` });
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [O]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM grocery_lists WHERE id = ANY($1)", [[G, A, B]])).rows[0].n, 3);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM list_items WHERE list_id = ANY($1)", [[G, A, B]])).rows[0].n, 7);
  } finally { await f.db.close(); }
});

test("a personal group with one list shared on its own: that list leaves the group to its successor; the rest goes with the account", async () => {
  const f = await groupsFixture();
  try {
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1", [G]);
    await f.db.query("DELETE FROM bills WHERE list_id=$1", [A]);
    await deleteAccount(f, O);
    // A's successor: its earliest member (list-level admins don't exist inside a group).
    assert.deepEqual(await owners(f, [G, A, B]), { [G]: `${O}|-`, [A]: `${LE}|-`, [B]: `${O}|${G}` });
    assert.equal((await f.db.query("SELECT role FROM list_shares WHERE list_id=$1 AND user_id=$2", [A, LE])).rows[0].role, "owner");
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [O]);
    assert.deepEqual((await f.db.query("SELECT id FROM grocery_lists WHERE id = ANY($1)", [[G, A, B]])).rows, [{ id: A }]);
  } finally { await f.db.close(); }
});

test("a shared group whose members are all leaving: nobody takes over; its lists shared on their own still go to theirs", async () => {
  const f = await groupsFixture();
  try {
    // Everyone else on G is being deleted too.
    for (const u of [GA, GE, GV, "00000000-0000-4000-8000-000000000107"]) {
      await f.db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,'apple_revoked')", [u.replace(/-/g, "").padEnd(64, "b"), u]);
    }
    await f.db.query("DELETE FROM bills WHERE list_id=$1", [A]);
    await deleteAccount(f, O);
    assert.deepEqual(await owners(f, [G, A, B]), { [G]: `${O}|-`, [A]: `${LE}|-`, [B]: `${O}|${G}` });
  } finally { await f.db.close(); }
});

test("DB-01 on history rows: the leaver's id and name leave who removed, who ticked and the pending ticks of others' items", async () => {
  const f = await groupsFixture();
  try {
    const removed = await f.item(B, GA, "Hoover", { deleted_at: new Date().toISOString(), removed_at: new Date().toISOString(), removed_by: GE, removed_kind: "removed" });
    const ticked = await f.item(B, GA, "Bins", { is_checked: true, checked_by: "Gene", checked_by_id: GE, checked_at: new Date().toISOString() });
    const pendingTick = await f.item(B, GA, "Mop", { tick_pending_by: GE, tick_pending_at: new Date().toISOString(), tick_pending_name: "Gene" });
    const othersPending = await f.item(B, GA, "Sweep", { tick_pending_by: GV, tick_pending_at: new Date().toISOString(), tick_pending_name: "Gwen" });
    // Gene's own item, which he ticked, removed and had pending: handed to the list's owner, cleared of him.
    const own = await f.item(B, GE, "Gene's", { deleted_at: new Date().toISOString(), removed_at: new Date().toISOString(), removed_by: GE, removed_kind: "cleared",
      is_checked: true, checked_by: "Gene", checked_by_id: GE, checked_at: new Date().toISOString() });
    await deleteAccount(f, GE);
    assert.deepEqual(await f.row("list_items", removed, "removed_by, removed_kind, deleted_at IS NOT NULL AS gone"), { removed_by: null, removed_kind: "removed", gone: true });
    assert.deepEqual(await f.row("list_items", ticked, "checked_by, checked_by_id, is_checked"), { checked_by: null, checked_by_id: null, is_checked: true });
    assert.deepEqual(await f.row("list_items", pendingTick, "tick_pending_by, tick_pending_at, tick_pending_name, is_checked"),
      { tick_pending_by: null, tick_pending_at: null, tick_pending_name: null, is_checked: false });
    assert.deepEqual(await f.row("list_items", othersPending, "tick_pending_by"), { tick_pending_by: GV });
    assert.deepEqual(await f.row("list_items", own, "user_id, added_by, checked_by, checked_by_id, removed_by, removed_kind"),
      { user_id: O, added_by: null, checked_by: null, checked_by_id: null, removed_by: null, removed_kind: "cleared" });
    assert.deepEqual(await f.row("list_items", b2, "user_id"), { user_id: O });
    assert.deepEqual((await f.db.query("SELECT id FROM list_items WHERE $1 IN (removed_by, checked_by_id, tick_pending_by, user_id)", [GE])).rows, []);
    // Nobody's history shows his name any more.
    const history = (await f.call(O, "clearlist_item_history", { p_list: B })).data.entries;
    assert.ok(history.every(e => e.removedBy !== "Gene" && e.checkedBy !== "Gene"), JSON.stringify(history));
  } finally { await f.db.close(); }
});

test("the export covers group roots, rules, memberships and history rows", async () => {
  const f = await groupsFixture();
  try {
    const gone = await f.item(B, O, "Cleared by Gene", { is_checked: true, checked_by_id: GV, checked_by: "Gwen", checked_at: new Date().toISOString() });
    await f.attempt(GE, "UPDATE list_items SET deleted_at = now() WHERE id=$1", [gone]);
    const pend = await f.item(B, O, "Pending by Gene", { tick_pending_by: GE, tick_pending_at: new Date().toISOString(), tick_pending_name: "Gene" });
    const page = async uid => (await f.call(uid, "clearlist_account_export", { p_limit: 1000 })).data.sections;
    const olive = await page(O);
    const g = olive.lists.find(l => l.id === G);
    assert.deepEqual([g.layout, g.group_id, g.rule_members_add, g.rule_tick_approval, g.rules_follow_group, g.rules_rev], ["group", null, true, false, true, 0]);
    assert.equal(olive.lists.find(l => l.id === A).group_id, G);
    const gene = await page(GE);
    assert.ok(gene.memberships.some(m => m.list_id === G && m.list_name === "Family"));
    const items = gene.items.map(i => i.id);
    assert.ok(items.includes(gone) && items.includes(pend), "rows he removed and has pending on lists he is still on");
    // Gwen ticked "Cleared by Gene": it is hers too while she is on the list.
    assert.ok((await page(GV)).items.some(i => i.id === gone));
    // Not once he has left.
    await f.call(GE, "clearlist_leave_list", { p_list: G });
    await f.call(GE, "clearlist_leave_list", { p_list: "00000000-0000-4000-8000-000000000204" });
    await f.call(GE, "clearlist_leave_list", { p_list: "00000000-0000-4000-8000-000000000207" });
    assert.ok(!((await page(GE)).items ?? []).some(i => i.id === gone));
  } finally { await f.db.close(); }
});

test("backup prune: a grouped list of a shared group is skipped; a personal group root is pruned and its lists detached (D43)", async () => {
  const f = await groupsFixture();
  try {
    const prune = (uid, lists, forget) => f.call(uid, "clearlist_backup_prune", { p_lists: lists, p_forget: forget });
    // B has no membership of its own, but its group is shared: skipped.
    assert.deepEqual((await prune(O, [{ list_id: B, item_ids: [] }], [])).data, { items_deleted: 0, lists_deleted: 0, skipped: [B] });
    assert.deepEqual((await prune(O, [], [B])).data.skipped, [B]);
    // A personal group: G2 with lists L1 and L2, nobody on any of them.
    const G2 = id(270), L1 = id(271), L2 = id(272);
    await f.db.query("INSERT INTO grocery_lists(id,user_id,name,layout) VALUES ($1,$2,'Home','group')", [G2, O]);
    await f.db.query("INSERT INTO grocery_lists(id,user_id,name,group_id) VALUES ($1,$3,'One',$2),($4,$3,'Two',$2)", [L1, G2, O, L2]);
    const kept = await f.item(L1, O, "Keep"), dropped = await f.item(L1, O, "Drop");
    assert.deepEqual((await prune(O, [{ list_id: L1, item_ids: [kept] }], [])).data, { items_deleted: 1, lists_deleted: 0, skipped: [] });
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM list_items WHERE id=$1", [dropped])).rows[0].n, 0);
    assert.deepEqual((await prune(O, [], [G2])).data, { items_deleted: 0, lists_deleted: 1, skipped: [] });
    assert.deepEqual(await owners(f, [L1, L2]), { [L1]: `${O}|-`, [L2]: `${O}|-` });
    // A grouped list whose group is personal but which is shared on its own: skipped.
    await f.db.query("UPDATE grocery_lists SET group_id = NULL WHERE id = $1", [Q]);
    assert.deepEqual((await prune(O, [{ list_id: A, item_ids: [] }], [])).data.skipped, [A]);
  } finally { await f.db.close(); }
});
