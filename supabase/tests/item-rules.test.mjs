import assert from "node:assert/strict";
import test from "node:test";
import {
  A, B, CHORES, D, EVERYDAY, G, GA, GE, groupsFixture, GV, LE, LV, NAMES, O, Q, R, refused, S,
} from "./groups-fixture.mjs";

// Item rules (docs/groups/DESIGN.md §2.5, §2.6, §6.2; 20261219100100_item_rules_history): who may remove, tick,
// untick and cross out an item, as the server enforces it for every client write, under every List Rules set.
// A refused or pending write is never an error: the row comes back (2xx) with what the server stored.

const RULESETS = {
  everyday: EVERYDAY,
  chores: CHORES,
  "add off": { ...EVERYDAY, membersAdd: false },
  "tick off": { ...EVERYDAY, membersTick: false },
  "approval on": { ...EVERYDAY, tickApproval: true },
  "clear off": { ...EVERYDAY, membersClear: false },
  "delete own off": { ...EVERYDAY, membersDeleteOwn: false },
  "approval, clear off": { ...EVERYDAY, tickApproval: true, membersClear: false },
  "approval, delete own off": { ...EVERYDAY, tickApproval: true, membersDeleteOwn: false },
  "approval, both off": { ...EVERYDAY, tickApproval: true, membersClear: false, membersDeleteOwn: false },
};
const STATES = ["unticked", "ticked", "pending", "crossed"];
// [label, actor, list, item author, is the actor an admin of the list, the actor's role]. Gail is a delegated admin
// of the group (on A) and of the trip (on its stop S); the trip's rules are its root's.
const CELLS = [
  ["owner", O, A, GE, true, "owner"], ["group admin", GA, A, GE, true, "editor"], ["trip admin on a stop", GA, S, GE, true, "editor"],
  ["editor, own item", GE, A, GE, false, "editor"], ["editor, someone else's item", GE, A, LE, false, "editor"],
  ["list-only editor, own item", LE, A, LE, false, "editor"], ["editor on a stop, someone else's item", GE, S, O, false, "editor"],
  ["viewer", GV, A, GE, false, "viewer"], ["list-only viewer", LV, A, LE, false, "viewer"],
];
const omit = (o, ...keys) => Object.fromEntries(Object.entries(o).filter(([k]) => !keys.includes(k)));
const rulesOf = list => list === S ? R : list;
const STAMP = "removed_at, removed_by, removed_kind, deleted_at, is_checked, checked_by, checked_by_id, crossed_out_at, crossed_out_by, tick_pending_by, tick_pending_at, tick_pending_name";

/** An item of [author] on [list] in [state] (superuser, as a pull would find it); [pender] holds a pending tick. */
async function seedItem(f, list, author, state, pender = LV === author ? LE : author) {
  const extra = state === "ticked" ? { is_checked: true, checked_at: new Date().toISOString(), checked_by: "Someone", checked_by_id: O }
    : state === "pending" ? { tick_pending_by: pender, tick_pending_at: new Date().toISOString(), tick_pending_name: NAMES[pender] ?? "Someone" }
      : state === "crossed" ? { crossed_out_at: new Date().toISOString(), crossed_out_by: "Someone" } : {};
  return f.item(list, author, `Item ${Math.random().toString(36).slice(2, 8)}`, extra);
}

/** The removal rule (D20): an admin, a ticked item with clearing on, or an unticked one its author deletes with deleting on. */
const mayRemove = (admin, role, own, state, rules) => role !== "viewer"
  && (admin || (state === "ticked" ? rules.membersClear : own && rules.membersDeleteOwn));

test("the removal matrix: every actor, item state and List Rules set (D20, D22)", async () => {
  const f = await groupsFixture();
  try {
    let cells = 0;
    for (const [setName, rules] of Object.entries(RULESETS)) {
      for (const [label, actor, list, author, admin, role] of CELLS) {
        for (const state of STATES) {
          await f.tx(async () => {
            await f.setRules(rulesOf(list), rules);
            const item = await seedItem(f, list, author, state);
            const before = await f.row("list_items", item, STAMP);
            const name = (await f.row("list_items", item, "name")).name;
            // As an older app removes an item (contract §5.7): the "deleted" feed row first, then the PATCH.
            await f.attempt(actor, "INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES ($1,$2,'x','deleted',$3)", [list, actor, name]);
            const reply = await f.attempt(actor, "UPDATE list_items SET deleted_at = now() WHERE id=$1 RETURNING id, deleted_at", [item]);
            const after = await f.row("list_items", item, STAMP);
            const where = `${setName} / ${label} / ${state}`;
            const feedRows = (await f.feed(list, ["deleted"])).filter(r => r.item_name === name).length;
            if (role === "viewer") {
              // RLS: a viewer's write reaches no row (no app sends one); the feed row is theirs to post, as before.
              assert.deepEqual(reply, { ok: true, rows: [] }, where);
              assert.deepEqual(after, before, where);
              return;
            }
            assert.equal(reply.ok, true, where);
            assert.equal(reply.rows.length, 1, `${where}: the row comes back`);
            const allowed = mayRemove(admin, role, author === actor, state, rules);
            if (allowed) {
              assert.notEqual(after.deleted_at, null, where);
              assert.equal(after.removed_by, actor, where);
              assert.equal(after.removed_kind, state === "ticked" ? "cleared" : "removed", where);
              assert.ok(after.removed_at instanceof Date, where);
              assert.deepEqual([after.tick_pending_by, after.tick_pending_at, after.tick_pending_name], [null, null, null], where);
              assert.equal(feedRows, 1, `${where}: the feed row stays`);
            } else {
              assert.equal(reply.rows[0].deleted_at, null, `${where}: refused, returned live`);
              assert.deepEqual(after, before, `${where}: nothing stored changed`);
              assert.equal(feedRows, 0, `${where}: the feed row is retracted`);
            }
            // Ticks, cross-outs and who ticked are never changed by a removal.
            assert.deepEqual([after.is_checked, after.checked_by, after.checked_by_id, after.crossed_out_at, after.crossed_out_by],
              [before.is_checked, before.checked_by, before.checked_by_id, before.crossed_out_at, before.crossed_out_by], where);
            cells++;
          });
        }
      }
    }
    assert.equal(cells, Object.keys(RULESETS).length * (CELLS.length - 2) * STATES.length);
  } finally { await f.db.close(); }
});

/** The tick rule (D32, D33, P1) for a non-admin: [may] is "Members can tick items off" or the item is theirs. */
function tickOutcome(action, state, admin, own, rules, actor) {
  const may = rules.membersTick || own;
  const ticked = state === "ticked", crossed = state === "crossed", pending = state === "pending";
  if (action === "tick") {
    // Re-sending a tick only renames who ticked, for those who may tick it.
    if (ticked) return admin || may ? "retext" : "same";
    if (admin) return "ticked";
    if (!may) return "same";
    if (rules.tickApproval) return pending ? "same" : "pending";
    return "ticked";
  }
  if (action === "untick") return !ticked ? "same" : admin || may ? "unticked" : "same";
  // Re-sending a cross-out only renames who crossed it out, for those who may tick it.
  if (action === "cross") return ticked ? "same" : crossed ? (admin || may ? "recross" : "same") : admin || (may && !rules.tickApproval) ? "crossed" : "same";
  return !crossed ? "same" : admin || may ? "uncrossed" : "same";
}
const PATCH = {
  tick: "is_checked = true, checked_by = 'Sent name', checked_at = now()",
  untick: "is_checked = false, checked_by = NULL, checked_at = NULL",
  cross: "crossed_out_at = now(), crossed_out_by = 'Sent name'",
  uncross: "crossed_out_at = NULL, crossed_out_by = NULL",
};

test("the tick matrix: tick, untick, cross out and restore under every List Rules set (D32-D35, P1)", async () => {
  const f = await groupsFixture();
  try {
    let cells = 0;
    for (const [setName, rules] of Object.entries(RULESETS)) {
      for (const [label, actor, list, author, admin, role] of CELLS) {
        if (role === "viewer") continue;
        for (const state of STATES) {
          for (const action of Object.keys(PATCH)) {
            await f.tx(async () => {
              await f.setRules(rulesOf(list), rules);
              const pender = author === LE ? LV : GV;   // someone else's pending tick, for the "pending" state
              const item = await seedItem(f, list, author, state, state === "pending" ? (author === actor ? pender : author) : undefined);
              const before = await f.row("list_items", item, STAMP);
              // As the apps send it (contract §5.3): the check group, or the cross-out pair.
              const reply = await f.attempt(actor, `UPDATE list_items SET ${PATCH[action]} WHERE id=$1 AND deleted_at IS NULL RETURNING id, is_checked, tick_pending_by`, [item]);
              const after = await f.row("list_items", item, STAMP);
              const where = `${setName} / ${label} / ${state} / ${action}`;
              assert.equal(reply.ok, true, where);
              assert.equal(reply.rows.length, 1, where);
              const outcome = tickOutcome(action, state, admin, author === actor, rules, actor);
              if (outcome === "same") {
                assert.deepEqual(after, before, `${where}: the stored values stay`);
              } else if (outcome === "recross") {
                assert.deepEqual(omit(after, "crossed_out_by", "crossed_out_at"), omit(before, "crossed_out_by", "crossed_out_at"), where);
                assert.equal(after.crossed_out_by, "Sent name", where);
              } else if (outcome === "retext") {
                assert.deepEqual(omit(after, "checked_by"), omit(before, "checked_by"), where);
                assert.equal(after.checked_by, "Sent name", where);
              } else if (outcome === "ticked") {
                assert.deepEqual([after.is_checked, after.checked_by_id, after.checked_by, after.crossed_out_at], [true, actor, "Sent name", null], where);
                assert.deepEqual([after.tick_pending_by, after.tick_pending_at, after.tick_pending_name], [null, null, null], where);
              } else if (outcome === "pending") {
                assert.deepEqual([after.is_checked, after.checked_by_id, after.checked_by], [false, before.checked_by_id, before.checked_by], where);
                assert.deepEqual([after.tick_pending_by, after.tick_pending_name], [actor, NAMES[actor]], where);
                assert.ok(after.tick_pending_at instanceof Date, where);
                assert.deepEqual([after.crossed_out_at, after.crossed_out_by], [before.crossed_out_at, before.crossed_out_by], where);
              } else if (outcome === "unticked") {
                assert.deepEqual([after.is_checked, after.checked_by_id, after.checked_by], [false, null, null], where);
              } else if (outcome === "crossed") {
                assert.deepEqual([after.crossed_out_by, after.is_checked], ["Sent name", false], where);
              } else {
                assert.deepEqual([after.crossed_out_at, after.crossed_out_by], [null, null], where);
              }
              // Nothing but the server moves the removal stamps.
              assert.deepEqual([after.deleted_at, after.removed_at, after.removed_by], [null, null, null], where);
              cells++;
            });
          }
        }
      }
    }
    assert.equal(cells, Object.keys(RULESETS).length * (CELLS.length - 2) * STATES.length * Object.keys(PATCH).length);
  } finally { await f.db.close(); }
});

test("the feed gate: an older app's rows for refused or pending actions are skipped; admins' always stay (D36)", async () => {
  const f = await groupsFixture();
  try {
    const post = async (uid, action, name, list = A) => {
      const before = (await f.feed(list)).length;
      assert.equal((await f.attempt(uid, "INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES ($1,$2,'x',$3,$4)", [list, uid, action, name])).ok, true);
      return (await f.feed(list)).length > before;
    };
    await f.item(A, GE, "Gene's own");
    for (const [setName, rules] of Object.entries(RULESETS)) {
      await f.tx(async () => {
        await f.setRules(A, rules);
        const where = setName;
        assert.equal(await post(GE, "added", "x"), rules.membersAdd, `${where} added`);
        assert.equal(await post(GE, "checked", "Milk"), !rules.tickApproval && rules.membersTick, `${where} checked other`);
        assert.equal(await post(GE, "checked", "Gene's own"), !rules.tickApproval, `${where} checked own`);
        assert.equal(await post(GE, "unchecked", "Milk"), rules.membersTick, `${where} unchecked other`);
        assert.equal(await post(GE, "unchecked", "Gene's own"), true, `${where} unchecked own`);
        assert.equal(await post(GE, "cleared", null), rules.membersClear, `${where} cleared`);
        // Rows the gate doesn't judge, and every admin row.
        assert.equal(await post(GE, "assigned", "Milk"), true, `${where} assigned`);
        for (const action of ["added", "checked", "unchecked", "cleared"]) assert.equal(await post(GA, action, "Milk"), true, `${where} admin ${action}`);
      });
    }
    // The server's own actions are refused to clients, as the admin actions are.
    for (const action of ["restored", "rules_changed", "tick_confirmed", "tick_rejected", "history_emptied"]) {
      refused(assert, await f.attempt(O, "INSERT INTO list_activity(list_id,user_id,user_name,action) VALUES ($1,$2,'x',$3)", [A, O, action]), "42501");
    }
    // The new client action: one row for a bulk clear, with its count.
    assert.equal((await f.attempt(GE, "INSERT INTO list_activity(list_id,user_id,user_name,action,item_count) VALUES ($1,$2,'x','cleared',6) RETURNING item_count", [A, GE])).rows[0].item_count, 6);
    refused(assert, await f.attempt(GE, "INSERT INTO list_activity(list_id,user_id,user_name,action,item_count) VALUES ($1,$2,'x','cleared',0)", [A, GE]), "23514");
  } finally { await f.db.close(); }
});

test("adds: with adding off a member's item is stored as a not_added tombstone; with approval on its tick waits (D34)", async () => {
  const f = await groupsFixture();
  try {
    const add = (uid, list, name, extra = "") => f.attempt(uid, `INSERT INTO list_items(list_id,user_id,name${extra ? ",is_checked,checked_by,checked_at,crossed_out_at,crossed_out_by" : ""})
      VALUES ($1,$2,$3${extra}) RETURNING id, deleted_at, removed_kind, removed_by, is_checked, tick_pending_by`, [list, uid, name]);
    await f.setRules(A, { ...EVERYDAY, membersAdd: false });
    const refusedAdd = await add(GE, A, "Crisps");
    assert.equal(refusedAdd.ok, true);
    const stored = await f.row("list_items", refusedAdd.rows[0].id, "deleted_at, removed_at, removed_by, removed_kind, user_id, name");
    assert.ok(stored.deleted_at && stored.removed_at);
    assert.deepEqual([stored.removed_by, stored.removed_kind, stored.user_id, stored.name], [GE, "not_added", GE, "Crisps"]);
    // Admins add; a list-only editor is refused the same way; a viewer still gets RLS's 42501, as before.
    assert.equal((await add(GA, A, "Admin's")).rows[0].deleted_at, null);
    assert.equal((await add(O, A, "Owner's")).rows[0].deleted_at, null);
    assert.equal((await add(LE, A, "Leo's")).rows[0].removed_kind, "not_added");
    refused(assert, await add(GV, A, "Viewer's"), "42501");
    // A client can't send its own server columns.
    const sneaky = await f.attempt(GE, `INSERT INTO list_items(list_id,user_id,name,removed_kind,purged_at,checked_by_id,tick_pending_by,tick_pending_at,tick_pending_name)
      VALUES ($1,$2,'Sneaky','removed',now(),$3,$3,now(),'X') RETURNING id`, [B, GE, O]);
    assert.deepEqual(await f.row("list_items", sneaky.rows[0].id, "removed_kind, purged_at, checked_by_id, tick_pending_by, tick_pending_name"),
      { removed_kind: null, purged_at: null, checked_by_id: null, tick_pending_by: null, tick_pending_name: null });

    // Approval on: a ticked insert waits, a crossed-out one loses its cross-out; an admin's insert is as sent.
    await f.setRules(A, { ...EVERYDAY, tickApproval: true });
    const pendingAdd = await add(GE, A, "Tea", ",true,'Gene',now(),now(),'Gene'");
    const t = await f.row("list_items", pendingAdd.rows[0].id, "is_checked, checked_by, checked_by_id, tick_pending_by, tick_pending_name, crossed_out_at");
    assert.deepEqual(t, { is_checked: false, checked_by: null, checked_by_id: null, tick_pending_by: GE, tick_pending_name: "Gene", crossed_out_at: null });
    const adminAdd = await add(GA, A, "Coffee", ",true,'Gail',now(),NULL,NULL");
    assert.deepEqual(await f.row("list_items", adminAdd.rows[0].id, "is_checked, checked_by_id, tick_pending_by"), { is_checked: true, checked_by_id: GA, tick_pending_by: null });
    // Everyday: the insert is as sent, with who ticked it stamped.
    const ticked = await add(GE, B, "Bins bags", ",true,'Gene',now(),NULL,NULL");
    assert.deepEqual(await f.row("list_items", ticked.rows[0].id, "is_checked, checked_by_id"), { is_checked: true, checked_by_id: GE });
  } finally { await f.db.close(); }
});

test("a tombstone is never revived or re-dated by a client; the server columns are pinned; restores go through the RPC (D23)", async () => {
  const f = await groupsFixture();
  try {
    const item = await f.item(A, GE, "Jam");
    await f.attempt(GE, "UPDATE list_items SET deleted_at = now() WHERE id=$1", [item]);
    const removed = await f.row("list_items", item, "deleted_at, removed_at, removed_by, removed_kind");
    for (const uid of [GE, O]) {
      const r = await f.attempt(uid, "UPDATE list_items SET deleted_at = NULL WHERE id=$1 RETURNING deleted_at", [item]);
      assert.notEqual(r.rows[0].deleted_at, null);
      await f.attempt(uid, "UPDATE list_items SET deleted_at = '2020-01-01Z', removed_at = '2020-01-01Z', removed_by = $2, removed_kind = 'cleared', purged_at = now() WHERE id=$1", [item, X_ID]);
      assert.deepEqual(await f.row("list_items", item, "deleted_at, removed_at, removed_by, removed_kind"), removed);
      assert.equal((await f.row("list_items", item, "purged_at")).purged_at, null);
    }
    // Who ticked and pending ticks are the server's too.
    const other = await f.item(A, GE, "Ham");
    await f.attempt(O, "UPDATE list_items SET checked_by_id = $2, tick_pending_by = $2, tick_pending_at = now(), tick_pending_name = 'Fake' WHERE id=$1", [other, LE]);
    assert.deepEqual(await f.row("list_items", other, "checked_by_id, tick_pending_by, tick_pending_name"), { checked_by_id: null, tick_pending_by: null, tick_pending_name: null });
    // The restore RPC brings it back.
    assert.deepEqual((await f.call(GE, "clearlist_restore_items", { p_list: A, p_items: [item] })).data, { listId: A, restored: [item], skipped: [] });
    assert.equal((await f.row("list_items", item, "deleted_at")).deleted_at, null);
  } finally { await f.db.close(); }
});
const X_ID = "00000000-0000-4000-8000-000000000108";

test("a leaver's items stay: unticked ones only admins remove, ticked ones anyone clears; a rejoiner is their author again (scope 17)", async () => {
  const f = await groupsFixture();
  try {
    const mine = await f.item(A, LE, "Leo's tea");
    const ticked = await f.item(A, LE, "Leo's milk", { is_checked: true, checked_by_id: LE, checked_by: "Leo", checked_at: new Date().toISOString() });
    assert.equal((await f.call(LE, "clearlist_leave_list", { p_list: A })).data.left, true);
    // Left: Leo reaches nothing; his items stay his.
    assert.deepEqual((await f.attempt(LE, "UPDATE list_items SET deleted_at = now() WHERE id=$1 RETURNING id", [mine])).rows, []);
    assert.equal((await f.row("list_items", mine, "user_id")).user_id, LE);
    // Gene (editor) can't remove Leo's unticked item, but clears his ticked one; Gail (admin) removes either.
    await f.attempt(GE, "UPDATE list_items SET deleted_at = now() WHERE id=$1", [mine]);
    assert.equal((await f.row("list_items", mine, "deleted_at")).deleted_at, null);
    await f.attempt(GE, "UPDATE list_items SET deleted_at = now() WHERE id=$1", [ticked]);
    assert.equal((await f.row("list_items", ticked, "removed_kind")).removed_kind, "cleared");
    // Rejoined (a new invite), Leo removes his own unticked item again.
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'editor','Leo')", [A, LE]);
    await f.attempt(LE, "UPDATE list_items SET deleted_at = now() WHERE id=$1", [mine]);
    assert.equal((await f.row("list_items", mine, "removed_by")).removed_by, LE);
  } finally { await f.db.close(); }
});

test("an author whose account was deleted: their items go to the list's owner, and members treat them as someone else's", async () => {
  const f = await groupsFixture();
  try {
    const doras = await f.item(B, D, "Dora's broom");
    const dorasTicked = await f.item(B, D, "Dora's mop", { is_checked: true, checked_by_id: D, checked_by: "Dora", checked_at: new Date().toISOString() });
    await f.service("SELECT public.clearlist_handover_shared_items($1)", [D]);
    assert.deepEqual(await f.row("list_items", doras, "user_id, added_by"), { user_id: O, added_by: null });
    assert.equal((await f.row("list_items", dorasTicked, "checked_by_id")).checked_by_id, null);
    await f.attempt(GE, "UPDATE list_items SET deleted_at = now() WHERE id = ANY($1)", [[doras, dorasTicked]]);
    assert.equal((await f.row("list_items", doras, "deleted_at")).deleted_at, null);
    assert.equal((await f.row("list_items", dorasTicked, "removed_kind")).removed_kind, "cleared");
  } finally { await f.db.close(); }
});

test("the owner's list-wide delete and a stop's delete take the admin path; a refused bulk removal keeps every row", async () => {
  const f = await groupsFixture();
  try {
    await f.setRules(R, CHORES);
    // Deleting the stop tombstones its plans (grocery_lists_tree_delete runs as the owner): stamped, not refused.
    await f.attempt(O, "UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [S]);
    assert.deepEqual((await f.db.query("SELECT removed_kind, removed_by FROM list_items WHERE list_id=$1 ORDER BY id", [S])).rows,
      [{ removed_kind: "removed", removed_by: O }, { removed_kind: "removed", removed_by: O }]);
    // Contract §5.10: the owner's PATCH of every live item of a list.
    await f.attempt(O, "UPDATE list_items SET deleted_at = now() WHERE list_id=$1 AND deleted_at IS NULL", [B]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM list_items WHERE list_id=$1 AND removed_by=$2", [B, O])).rows[0].n, 2);
    // An editor's bulk clear under Chores: nothing is removed, every row answers.
    await f.setRules(A, CHORES);
    const r = await f.attempt(GE, "UPDATE list_items SET deleted_at = now() WHERE list_id=$1 AND deleted_at IS NULL RETURNING id, deleted_at", [A]);
    assert.equal(r.rows.length, 4);
    assert.deepEqual(r.rows.filter(x => x.deleted_at !== null), []);
  } finally { await f.db.close(); }
});

test("hard DELETE: only the owner, only on a personal list (D26)", async () => {
  const f = await groupsFixture();
  try {
    const personal = await f.item(Q, O, "Mine");
    const shared = await f.item(B, GE, "Shared");
    const grouped = await f.item(A, O, "Grouped");
    assert.equal((await f.attempt(O, "DELETE FROM list_items WHERE id=$1 RETURNING id", [personal])).rows.length, 1);
    for (const [uid, item] of [[O, shared], [O, grouped], [GE, shared], [GA, grouped], [LE, grouped]]) {
      assert.deepEqual((await f.attempt(uid, "DELETE FROM list_items WHERE id=$1 RETURNING id", [item])).rows, [], `${uid} ${item}`);
    }
    // A personal grouped list (no membership on it or its group) is personal too.
    await f.db.query("DELETE FROM list_shares WHERE list_id IN ($1, $2)", [G, A]);
    assert.equal((await f.attempt(O, "DELETE FROM list_items WHERE id=$1 RETURNING id", [grouped])).rows.length, 1);
  } finally { await f.db.close(); }
});

test("race safety: a tick and a removal on one item, in either order, end as the two applied one after the other (D21)", async () => {
  // PGlite has one connection, so the two orders are staged serially; the trigger judges OLD, which an UPDATE re-reads
  // under the row lock (the latest committed row), so two connections can only produce one of these two outcomes.
  const f = await groupsFixture();
  try {
    const tickThenRemove = async rules => f.tx(async () => {
      await f.setRules(A, rules);
      const item = await f.item(A, O, "Race");
      await f.attempt(GE, "UPDATE list_items SET is_checked = true, checked_by = 'Gene', checked_at = now() WHERE id=$1", [item]);
      await f.attempt(LE, "UPDATE list_items SET deleted_at = now() WHERE id=$1", [item]);
      return f.row("list_items", item, "is_checked, deleted_at IS NOT NULL AS removed, removed_kind, tick_pending_by");
    });
    const removeThenTick = async rules => f.tx(async () => {
      await f.setRules(A, rules);
      const item = await f.item(A, O, "Race");
      await f.attempt(LE, "UPDATE list_items SET deleted_at = now() WHERE id=$1", [item]);
      await f.attempt(GE, "UPDATE list_items SET is_checked = true, checked_by = 'Gene', checked_at = now() WHERE id=$1", [item]);
      return f.row("list_items", item, "is_checked, deleted_at IS NOT NULL AS removed, removed_kind, tick_pending_by");
    });
    // Everyday: ticked then cleared; or (Leo can't remove Olive's unticked item) refused, then ticked.
    assert.deepEqual(await tickThenRemove(EVERYDAY), { is_checked: true, removed: true, removed_kind: "cleared", tick_pending_by: null });
    assert.deepEqual(await removeThenTick(EVERYDAY), { is_checked: true, removed: false, removed_kind: null, tick_pending_by: null });
    // Approval on: the tick waits, so the removal still sees an unticked item and is refused, in either order.
    const pending = { is_checked: false, removed: false, removed_kind: null, tick_pending_by: GE };
    assert.deepEqual(await tickThenRemove({ ...EVERYDAY, tickApproval: true }), pending);
    assert.deepEqual(await removeThenTick({ ...EVERYDAY, tickApproval: true }), pending);
    // The decision reads only OLD and the list's rules: no second read of the item that a racing write could slip past.
    const body = (await f.db.query("SELECT pg_get_functiondef('public.list_items_rules_remove()'::regprocedure) AS d")).rows[0].d;
    assert.match(body, /v_ticked boolean := OLD\.is_checked/);
    assert.doesNotMatch(body, /FROM public\.list_items/);
    const trigger = (await f.db.query("SELECT pg_get_triggerdef(oid) AS d FROM pg_trigger WHERE tgname = 'list_items_rules_remove'")).rows[0].d;
    assert.match(trigger, /BEFORE UPDATE OF deleted_at/);
  } finally { await f.db.close(); }
});

test("the rules are the root's: a stop follows its trip, a grouped list its own columns, and G's other items its group's", async () => {
  const f = await groupsFixture();
  try {
    await f.setRules(R, { ...EVERYDAY, membersAdd: false });
    assert.equal((await f.attempt(GE, "INSERT INTO list_items(list_id,user_id,name) VALUES ($1,$2,'Pizza') RETURNING removed_kind", [S, GE])).rows[0].removed_kind, "not_added");
    await f.setRules(G, { ...EVERYDAY, membersAdd: false });
    // A keeps its own copy until the group's owner changes them through the RPC (list-rules.test.mjs).
    assert.equal((await f.attempt(GE, "INSERT INTO list_items(list_id,user_id,name) VALUES ($1,$2,'Rice') RETURNING removed_kind", [A, GE])).rows[0].removed_kind, null);
    assert.equal((await f.attempt(GE, "INSERT INTO list_items(list_id,user_id,name) VALUES ($1,$2,'Glue') RETURNING removed_kind", [G, GE])).rows[0].removed_kind, "not_added");
  } finally { await f.db.close(); }
});
