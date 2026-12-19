import assert from "node:assert/strict";
import test from "node:test";
import {
  A, ADMINS_ONLY, B, CHORES, D, EVERYDAY, G, GA, GE, groupsFixture, GV, INVALID, LE, LV, NOT_ON_LIST, O, OWNER_ONLY, P, Q, R, refused, S, X,
} from "./groups-fixture.mjs";

// List Rules and the history RPCs (docs/groups/DESIGN.md §2.6, §3.2 10, §6.2; 20261219100100_item_rules_history):
// clearlist_set_list_rules, clearlist_review_ticks, clearlist_restore_items, clearlist_empty_item_history and
// clearlist_item_history.

const setRules = (f, uid, list, rules) => f.call(uid, "clearlist_set_list_rules", { p_list: list, p_rules: rules });
const followGroup = (f, uid, list) => f.call(uid, "clearlist_set_list_rules", { p_list: list, p_follow_group: true });
const columns = async (f, list) => (await f.db.query(`SELECT rule_members_add AS "membersAdd", rule_members_tick AS "membersTick",
  rule_tick_approval AS "tickApproval", rule_members_clear AS "membersClear", rule_members_delete_own AS "membersDeleteOwn",
  rules_follow_group AS follow, rules_rev AS rev FROM grocery_lists WHERE id=$1`, [list])).rows[0];
const rulesOnly = ({ follow, rev, ...r }) => r;

test("only the owner sets List Rules; a transfer moves the right; the reply and the presets", async () => {
  const f = await groupsFixture();
  try {
    for (const uid of [GA, GE, GV, LE, LV]) refused(assert, await setRules(f, uid, A, CHORES), "42501", OWNER_ONLY, "owner_only");
    refused(assert, await setRules(f, X, A, CHORES), "42501", NOT_ON_LIST, "forbidden");
    refused(assert, await setRules(f, D, A, CHORES), "42501", NOT_ON_LIST, "account_unavailable");
    refused(assert, await setRules(f, null, A, CHORES), "42501", /permission denied/);
    const r = await setRules(f, O, P, CHORES);
    assert.deepEqual(r.data, { listId: P, rules: CHORES, followGroup: false, inGroup: false, groupId: null, rev: 1, preset: "chores" });
    assert.deepEqual((await setRules(f, O, P, EVERYDAY)).data.preset, "everyday");
    assert.deepEqual((await setRules(f, O, P, { ...EVERYDAY, membersClear: false })).data.preset, "custom");
    assert.deepEqual((await f.feed(P, ["rules_changed"])).map(x => [x.user_id, x.item_name]), [[O, "chores"], [O, "everyday"], [O, "custom"]]);
    // A stop's rules are its trip's.
    assert.deepEqual((await setRules(f, O, S, CHORES)).data.listId, R);
    assert.deepEqual(rulesOnly(await columns(f, R)), CHORES);
    // Transfer: Gene owns P now and sets its rules; Olive no longer can.
    assert.equal((await f.call(O, "clearlist_transfer_ownership", { p_list: P, p_new_owner: GE })).ok, true);
    refused(assert, await setRules(f, O, P, CHORES), "42501", OWNER_ONLY, "owner_only");
    assert.equal((await setRules(f, GE, P, CHORES)).data.preset, "chores");
    // Bad requests.
    for (const bad of [null, {}, { ...CHORES, extra: true }, { ...CHORES, membersAdd: "yes" }, [], { membersAdd: true }]) {
      refused(assert, await setRules(f, O, Q, bad), "22023", INVALID, "invalid_request");
    }
    refused(assert, await followGroup(f, O, Q), "22023", INVALID, "invalid_request");
    refused(assert, await f.call(O, "clearlist_set_list_rules", { p_list: Q, p_rules: CHORES, p_follow_group: null }), "22023", INVALID);
    // Clients never write the columns themselves.
    await f.attempt(O, "UPDATE grocery_lists SET rule_members_add = false, rules_rev = 99, rules_follow_group = false WHERE id=$1", [Q]);
    assert.deepEqual(await columns(f, Q), { ...EVERYDAY, follow: true, rev: 0 });
    // A deleted list's rules can't be set.
    await f.attempt(O, "UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [Q]);
    refused(assert, await setRules(f, O, Q, CHORES), "42501", NOT_ON_LIST, "forbidden");
  } finally { await f.db.close(); }
});

test("an unchanged call writes nothing; each change moves rules_rev and logs one rules_changed row", async () => {
  const f = await groupsFixture();
  try {
    const before = await f.row("grocery_lists", P, "updated_at, rules_rev");
    assert.equal((await setRules(f, O, P, EVERYDAY)).data.rev, 0);
    assert.deepEqual(await f.row("grocery_lists", P, "updated_at, rules_rev"), before);
    assert.deepEqual(await f.feed(P, ["rules_changed"]), []);
    assert.equal((await setRules(f, O, P, CHORES)).data.rev, 1);
    assert.equal((await setRules(f, O, P, CHORES)).data.rev, 1);
    assert.equal((await f.feed(P, ["rules_changed"])).length, 1);
  } finally { await f.db.close(); }
});

test("a group's rules reach every list that follows it, a list may be customised and reset, and only its rules change (D31)", async () => {
  const f = await groupsFixture();
  try {
    // A customised; then the group goes to Chores: B follows, A keeps its own.
    const custom = { ...EVERYDAY, membersAdd: false };
    const a = await setRules(f, O, A, custom);
    assert.deepEqual(a.data, { listId: A, rules: custom, followGroup: false, inGroup: true, groupId: G, rev: 1, preset: "custom" });
    const g = await setRules(f, O, G, CHORES);
    assert.deepEqual(g.data, { listId: G, rules: CHORES, followGroup: false, inGroup: false, groupId: null, rev: 1, preset: "chores" });
    assert.deepEqual(await columns(f, B), { ...CHORES, follow: true, rev: 1 });
    assert.deepEqual(await columns(f, A), { ...custom, follow: false, rev: 1 });
    // Feed: on G, and on each following list with memberships of its own (B has none, A doesn't follow).
    assert.deepEqual((await f.feed(G, ["rules_changed"])).map(x => x.item_name), ["chores"]);
    assert.deepEqual(await f.feed(B, ["rules_changed"]), []);
    assert.deepEqual((await f.feed(A, ["rules_changed"])).map(x => x.item_name), ["custom"]);
    // Reset A: it follows the group again.
    const reset = await followGroup(f, O, A);
    assert.deepEqual(reset.data, { listId: A, rules: CHORES, followGroup: true, inGroup: true, groupId: G, rev: 2, preset: "chores" });
    assert.deepEqual((await f.feed(A, ["rules_changed"])).map(x => x.item_name), ["custom", "group"]);
    // The next group change reaches A, and its list-only members see it in A's feed.
    await setRules(f, O, G, EVERYDAY);
    assert.deepEqual(await columns(f, A), { ...EVERYDAY, follow: true, rev: 3 });
    assert.deepEqual((await f.feed(A, ["rules_changed"])).map(x => x.item_name), ["custom", "group", "everyday"]);
    assert.equal((await f.attempt(LE, "SELECT count(*)::int AS n FROM list_activity WHERE list_id=$1 AND action='rules_changed'", [A])).rows[0].n, 3);
    // A deleted list that follows the group follows it too (it may be restored).
    await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [B]);
    await f.db.query("UPDATE grocery_lists SET group_id = $2 WHERE id=$1", [B, G]);
    await setRules(f, O, G, CHORES);
    assert.deepEqual(rulesOnly(await columns(f, B)), CHORES);
  } finally { await f.db.close(); }
});

test("moving in starts following the group; moving out keeps the effective rules as the list's own (D31)", async () => {
  const f = await groupsFixture();
  try {
    await setRules(f, O, G, CHORES);
    await setRules(f, O, Q, { ...EVERYDAY, membersTick: false });
    assert.equal((await f.call(O, "clearlist_group_add_list", { p_group: G, p_list: Q })).data.moved, true);
    assert.deepEqual(await columns(f, Q), { ...CHORES, follow: true, rev: 2 });
    assert.equal((await f.call(O, "clearlist_group_remove_list", { p_list: Q })).data.moved, true);
    assert.deepEqual(await columns(f, Q), { ...CHORES, follow: true, rev: 2 });
    assert.deepEqual((await setRules(f, O, Q, CHORES)).data, { listId: Q, rules: CHORES, followGroup: false, inGroup: false, groupId: null, rev: 2, preset: "chores" });
    // A client creating a list in the group gets the group's rules, whatever it sends.
    const fresh = "00000000-0000-4000-8000-000000000299";
    await f.attempt(O, "INSERT INTO grocery_lists(id,user_id,name,group_id,rule_members_add,rules_rev) VALUES ($1,$2,'New',$3,true,7)", [fresh, O, G]);
    assert.deepEqual(await columns(f, fresh), { ...CHORES, follow: true, rev: 0 });
    // The owner's direct write of group_id (a personal group, D15) follows too.
    await f.attempt(O, "UPDATE grocery_lists SET group_id = NULL WHERE id=$1", [fresh]);
    await setRules(f, O, G, EVERYDAY);
    assert.deepEqual(rulesOnly(await columns(f, fresh)), CHORES);
    await f.attempt(O, "UPDATE grocery_lists SET group_id = $2 WHERE id=$1", [fresh, G]);
    assert.deepEqual(await columns(f, fresh), { ...EVERYDAY, follow: true, rev: 1 });
  } finally { await f.db.close(); }
});

test("pending ticks: admins confirm or reject, the ticker withdraws; only confirmed ticks count as ticked (D33)", async () => {
  const f = await groupsFixture();
  try {
    await setRules(f, O, A, CHORES);
    const tick = (uid, item) => f.attempt(uid, "UPDATE list_items SET is_checked = true, checked_by = 'x', checked_at = now() WHERE id=$1", [item]);
    const [i1, i2, i3, i4] = [await f.item(A, GE, "One"), await f.item(A, LE, "Two"), await f.item(A, O, "Three"), await f.item(A, O, "Four")];
    await tick(GE, i1); await tick(LE, i2); await tick(GE, i3); await tick(LE, i4);
    const pending = async i => (await f.row("list_items", i, "tick_pending_by")).tick_pending_by;
    assert.deepEqual([await pending(i1), await pending(i2), await pending(i3), await pending(i4)], [GE, LE, GE, LE]);
    // Members can't clear pending items (they aren't ticked) or review them.
    await f.attempt(GE, "UPDATE list_items SET deleted_at = now() WHERE id=$1", [i3]);
    assert.equal((await f.row("list_items", i3, "deleted_at")).deleted_at, null);
    for (const uid of [GE, LE, GV]) {
      refused(assert, await f.call(uid, "clearlist_review_ticks", { p_list: A, p_items: [i1], p_action: "confirm" }), "42501", ADMINS_ONLY, "not_admin");
    }
    // Leo withdraws his own; Gene's is skipped for him.
    const w = await f.call(LE, "clearlist_review_ticks", { p_list: A, p_items: [i2, i1], p_action: "withdraw" });
    assert.deepEqual(w.data, { listId: A, confirmed: [], rejected: [], withdrawn: [i2], skipped: [i1] });
    assert.equal(await pending(i2), null);
    // Gail confirms two of Gene's in his name and time; rejects Leo's other one.
    const at = (await f.row("list_items", i1, "tick_pending_at")).tick_pending_at;
    const c = await f.call(GA, "clearlist_review_ticks", { p_list: A, p_items: [i3, i1, i2], p_action: "confirm" });
    assert.deepEqual(c.data, { listId: A, confirmed: f.sorted([i1, i3]), rejected: [], withdrawn: [], skipped: [i2] });
    assert.deepEqual(await f.row("list_items", i1, "is_checked, checked_by, checked_by_id, checked_at, tick_pending_by"),
      { is_checked: true, checked_by: "Gene", checked_by_id: GE, checked_at: at, tick_pending_by: null });
    const r = await f.call(GA, "clearlist_review_ticks", { p_list: A, p_items: [i4], p_action: "reject" });
    assert.deepEqual(r.data.rejected, [i4]);
    assert.deepEqual(await f.row("list_items", i4, "is_checked, tick_pending_by"), { is_checked: false, tick_pending_by: null });
    // An admin's withdraw is a reject.
    await tick(GE, i4);
    assert.deepEqual((await f.call(O, "clearlist_review_ticks", { p_list: A, p_items: [i4], p_action: "withdraw" })).data.rejected, [i4]);
    // Feed: one row per confirm or reject, none for a withdraw.
    assert.deepEqual((await f.feed(A, ["tick_confirmed", "tick_rejected"])).map(x => [x.action, x.user_id, x.item_count, x.item_name, x.target_name]),
      [["tick_confirmed", GA, 2, null, "Gene"], ["tick_rejected", GA, 1, "Four", "Leo"], ["tick_rejected", O, 1, "Four", "Gene"]]);
    // The reviews, for the "reviewed" alert (P6).
    assert.deepEqual((await f.db.query("SELECT ticker_id, reviewer_id, outcome FROM clearlist_tick_reviews ORDER BY id")).rows.map(x => [x.ticker_id, x.reviewer_id, x.outcome]),
      [[GE, GA, "confirmed"], [GE, GA, "confirmed"], [LE, GA, "rejected"], [GE, O, "rejected"]]);
    // Gene now clears his confirmed tick? Chores turns clearing off: only admins clear.
    await f.attempt(GE, "UPDATE list_items SET deleted_at = now() WHERE id=$1", [i1]);
    assert.equal((await f.row("list_items", i1, "deleted_at")).deleted_at, null);
    // Turning approval off leaves pending ticks pending and reviewable.
    await tick(LE, i2);
    await setRules(f, O, A, EVERYDAY);
    assert.equal(await pending(i2), LE);
    assert.deepEqual((await f.call(GA, "clearlist_review_ticks", { p_list: A, p_items: [i2], p_action: "confirm" })).data.confirmed, [i2]);
    // Bad requests and outsiders.
    for (const args of [{ p_list: A, p_items: [], p_action: "confirm" }, { p_list: A, p_items: [i1], p_action: "approve" },
      { p_list: A, p_items: [i1, null], p_action: "confirm" }, { p_list: null, p_items: [i1], p_action: "confirm" }]) {
      refused(assert, await f.call(GA, "clearlist_review_ticks", args), "22023", INVALID, "invalid_request");
    }
    refused(assert, await f.call(X, "clearlist_review_ticks", { p_list: A, p_items: [i1], p_action: "withdraw" }), "42501", NOT_ON_LIST, "forbidden");
    refused(assert, await f.call(LE, "clearlist_review_ticks", { p_list: B, p_items: [i1], p_action: "withdraw" }), "42501", NOT_ON_LIST, "forbidden");
  } finally { await f.db.close(); }
});

test("restores: the author and the admins, within 30 days, unscrubbed; a cleared item comes back unticked (D23)", async () => {
  const f = await groupsFixture();
  try {
    const ticked = await f.item(A, GE, "Milk again", { is_checked: true, checked_by: "Gene", checked_by_id: GE, checked_at: new Date().toISOString() });
    const plain = await f.item(A, GE, "Eggs again");
    const leos = await f.item(A, LE, "Leo's");
    for (const i of [ticked, plain, leos]) await f.attempt(GA, "UPDATE list_items SET deleted_at = now() WHERE id=$1", [i]);
    // Gene restores his own two; Leo's is skipped for him; Gwen (viewer, not the author) restores nothing.
    refused(assert, await f.call(X, "clearlist_restore_items", { p_list: A, p_items: [plain] }), "42501", NOT_ON_LIST, "forbidden");
    assert.deepEqual((await f.call(GV, "clearlist_restore_items", { p_list: A, p_items: [plain] })).data, { listId: A, restored: [], skipped: [plain] });
    const r = await f.call(GE, "clearlist_restore_items", { p_list: A, p_items: [ticked, plain, leos] });
    assert.deepEqual(r.data, { listId: A, restored: f.sorted([ticked, plain]), skipped: [leos] });
    assert.deepEqual(await f.row("list_items", ticked, "deleted_at, removed_at, removed_by, removed_kind, is_checked, checked_by, checked_by_id"),
      { deleted_at: null, removed_at: null, removed_by: null, removed_kind: null, is_checked: false, checked_by: null, checked_by_id: null });
    assert.deepEqual((await f.feed(A, ["restored"])).map(x => [x.user_id, x.item_count, x.item_name]), [[GE, 2, null]]);
    // Adding off: the author can't restore (it would be an add); an admin can, which approves a not_added entry.
    await setRules(f, O, A, { ...EVERYDAY, membersAdd: false });
    const notAdded = (await f.attempt(LE, "INSERT INTO list_items(list_id,user_id,name) VALUES ($1,$2,'Cake') RETURNING id", [A, LE])).rows[0].id;
    assert.deepEqual((await f.call(LE, "clearlist_restore_items", { p_list: A, p_items: [notAdded] })).data.skipped, [notAdded]);
    assert.deepEqual((await f.call(O, "clearlist_restore_items", { p_list: A, p_items: [notAdded, leos] })).data.restored, f.sorted([notAdded, leos]));
    assert.equal((await f.row("list_items", notAdded, "deleted_at")).deleted_at, null);
    // Older than 30 days, scrubbed, live or another list's: skipped.
    const old = await f.item(A, O, "Old", { deleted_at: new Date(Date.now() - 31 * 864e5).toISOString(), removed_at: new Date(Date.now() - 31 * 864e5).toISOString(), removed_kind: "removed" });
    const legacy = await f.item(A, O, "Legacy", { deleted_at: new Date().toISOString() });
    const scrubbed = await f.item(A, O, "Scrubbed", { deleted_at: new Date().toISOString(), removed_at: new Date().toISOString(), removed_kind: "removed", purged_at: new Date().toISOString() });
    const otherList = await f.item(B, O, "B's", { deleted_at: new Date().toISOString(), removed_at: new Date().toISOString(), removed_kind: "removed" });
    assert.deepEqual((await f.call(O, "clearlist_restore_items", { p_list: A, p_items: [old, legacy, scrubbed, otherList, plain] })).data,
      { listId: A, restored: [], skipped: f.sorted([old, legacy, scrubbed, otherList, plain]) });
    for (const args of [{ p_list: A, p_items: [] }, { p_list: A, p_items: Array(101).fill(plain) }, { p_list: A, p_items: null }]) {
      refused(assert, await f.call(O, "clearlist_restore_items", args), "22023", INVALID, "invalid_request");
    }
  } finally { await f.db.close(); }
});

test("the history: admins see every entry, others their own; viewers too; newest first, paged with a cursor", async () => {
  const f = await groupsFixture();
  try {
    const ids = [];
    for (let n = 0; n < 7; n++) {
      const author = n % 2 ? LE : GE;
      ids.push(await f.item(A, author, `Item ${n}`, { deleted_at: new Date().toISOString(), removed_at: new Date(Date.now() - (7 - n) * 1000).toISOString(),
        removed_by: GA, removed_kind: n === 3 ? "cleared" : "removed" }));
    }
    await f.item(A, GE, "Too old", { deleted_at: new Date().toISOString(), removed_at: new Date(Date.now() - 31 * 864e5).toISOString(), removed_kind: "removed" });
    await f.item(A, GE, "Legacy", { deleted_at: new Date().toISOString() });
    const page = async (uid, before = null, limit = 3) => (await f.call(uid, "clearlist_item_history", { p_list: A, p_before: before, p_limit: limit })).data;
    const all = async uid => { const out = []; let cursor = null; do { const p = await page(uid, cursor); out.push(...p.entries.map(e => e.id)); cursor = p.cursor; } while (cursor); return out; };
    assert.deepEqual(await all(GA), [...ids].reverse());
    assert.deepEqual(await all(O), [...ids].reverse());
    assert.deepEqual(await all(GE), [ids[6], ids[4], ids[2], ids[0]]);
    assert.deepEqual(await all(LE), [ids[5], ids[3], ids[1]]);
    assert.deepEqual(await all(GV), []);
    const first = await page(GA);
    assert.equal(first.canEmpty, true);
    assert.equal((await page(GE)).canEmpty, false);
    assert.match(first.cursor, /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{6}Z\|[0-9a-f-]{36}$/);
    const entry = first.entries[0];
    assert.deepEqual(Object.keys(entry).sort(), ["addedAt", "addedBy", "addedById", "canRestore", "checkedAt", "checkedBy", "checkedById", "crossedOutAt",
      "crossedOutBy", "emoji", "id", "kind", "name", "notes", "quantity", "removedAt", "removedBy", "removedById", "unit"].sort());
    assert.deepEqual([entry.name, entry.addedById, entry.removedById, entry.removedBy, entry.kind, entry.canRestore], ["Item 6", GE, GA, "Gail", "removed", true]);
    // canRestore for a member: their own entry, while members may add.
    assert.equal((await page(GE)).entries[0].canRestore, true);
    await setRules(f, O, A, { ...EVERYDAY, membersAdd: false });
    assert.equal((await page(GE)).entries[0].canRestore, false);
    // Refusals.
    refused(assert, await f.call(X, "clearlist_item_history", { p_list: A }), "42501", NOT_ON_LIST, "forbidden");
    refused(assert, await f.call(LE, "clearlist_item_history", { p_list: B }), "42501", NOT_ON_LIST, "forbidden");
    for (const args of [{ p_list: A, p_limit: 0 }, { p_list: A, p_limit: 201 }, { p_list: A, p_before: "yesterday" }, { p_list: A, p_before: "2026-01-01T00:00:00Z|x" }]) {
      refused(assert, await f.call(GA, "clearlist_item_history", args), "22023", INVALID, "invalid_request");
    }
  } finally { await f.db.close(); }
});

test("emptying the history: admins only, scrubs every unpurged tombstone at once, one feed row (D24)", async () => {
  const f = await groupsFixture();
  try {
    const gone = await f.item(A, GE, "Gone", { notes: "secret", added_by: "Gene" });
    await f.attempt(GE, "UPDATE list_items SET deleted_at = now() WHERE id=$1", [gone]);
    const legacy = await f.item(A, LE, "Legacy", { deleted_at: new Date().toISOString() });
    for (const uid of [GE, LE, GV]) refused(assert, await f.call(uid, "clearlist_empty_item_history", { p_list: A }), "42501", ADMINS_ONLY, "not_admin");
    assert.deepEqual((await f.call(GA, "clearlist_empty_item_history", { p_list: A })).data, { listId: A, purged: 2 });
    for (const i of [gone, legacy]) {
      const r = await f.row("list_items", i, "name, notes, added_by, user_id, purged_at, deleted_at, last_modified_by");
      assert.deepEqual([r.name, r.notes, r.added_by, r.user_id, r.last_modified_by], ["", null, null, O, null]);
      assert.ok(r.purged_at && r.deleted_at);
    }
    assert.deepEqual((await f.feed(A, ["history_emptied"])).map(x => [x.user_id, x.item_count]), [[GA, 2]]);
    assert.deepEqual((await f.call(GA, "clearlist_empty_item_history", { p_list: A })).data, { listId: A, purged: 0 });
    assert.equal((await f.feed(A, ["history_emptied"])).length, 1);
    assert.deepEqual((await f.call(GA, "clearlist_item_history", { p_list: A })).data.entries, []);
  } finally { await f.db.close(); }
});

test("the RPCs are the clients': authenticated only, definer, with an empty search_path", async () => {
  const f = await groupsFixture();
  try {
    const fns = ["clearlist_set_list_rules(uuid,jsonb,boolean)", "clearlist_review_ticks(uuid,uuid[],text)", "clearlist_item_history(uuid,text,integer)",
      "clearlist_restore_items(uuid,uuid[])", "clearlist_empty_item_history(uuid)", "clearlist_group_add_list(uuid,uuid)", "clearlist_group_remove_list(uuid)"];
    for (const fn of fns) {
      const r = (await f.db.query(`SELECT p.prosecdef, p.proconfig, has_function_privilege('anon', p.oid, 'EXECUTE') AS anon,
        has_function_privilege('authenticated', p.oid, 'EXECUTE') AS auth, has_function_privilege('service_role', p.oid, 'EXECUTE') AS service
        FROM pg_proc p WHERE p.oid = $1::regprocedure`, [`public.${fn}`])).rows[0];
      assert.deepEqual(r, { prosecdef: true, proconfig: ["search_path=\"\""], anon: false, auth: true, service: false }, fn);
    }
    const internal = ["clearlist_scrub_items(uuid[])", "clearlist_purge_item_history(integer)", "clearlist_item_rules(uuid)", "clearlist_item_admin(uuid,uuid)",
      "clearlist_role_max(text,text)", "clearlist_retract_removal_feed(uuid,uuid,text)", "clearlist_ticker_name(uuid,text)", "clearlist_group_key_lock(uuid)"];
    for (const fn of internal) {
      const r = (await f.db.query(`SELECT has_function_privilege('anon', p.oid, 'EXECUTE') AS anon, has_function_privilege('authenticated', p.oid, 'EXECUTE') AS auth
        FROM pg_proc p WHERE p.oid = $1::regprocedure`, [`public.${fn}`])).rows[0];
      assert.deepEqual(r, { anon: false, auth: false }, fn);
    }
    // No client reads the review rows.
    refused(assert, await f.attempt(O, "SELECT * FROM clearlist_tick_reviews"), "42501");
  } finally { await f.db.close(); }
});
