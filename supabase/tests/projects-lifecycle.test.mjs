import assert from "node:assert/strict";
import test from "node:test";
import {
  A, G, GA, GE, GV, id, J, K, LE, M, NOT_ON_LIST, O, P, PROJECTS, projectsFixture, Q, refused, RG, RO, t2, X,
} from "./projects-fixture.mjs";
import { baseDb, patch, sqlForPglite } from "./schema-fixture.mjs";

// A project is a list with layout 'project' (20261223100000_projects; docs/clearlist-v2/ARCHITECTURE.md A5): what the
// released apps do to one, and what every rule that reads a list's layout, owner or group makes of it.

/** The columns the released apps send of a list (API_CONTRACT §2.1): no project_* among them. */
const OLD_APP = ["name", "emoji", "is_archived", "budget", "event_at", "event_end_at"];
/** §2.1: an older app's full-row upsert of [row] (merge-duplicates), as [uid]. */
const upsert = (f, uid, row) => {
  const cols = Object.keys(row);
  return f.attempt(uid, `INSERT INTO grocery_lists(${cols.join(",")}) VALUES (${cols.map((_, i) => `$${i + 1}`).join(",")})
    ON CONFLICT (id) DO UPDATE SET ${cols.filter(c => c !== "id" && c !== "user_id").map(c => `${c} = EXCLUDED.${c}`).join(", ")}`, Object.values(row));
};
const FIELDS = "layout, project_type, project_budget_minor::int AS minor, project_budget_currency AS currency";
const admins = async (f, list) => (await f.db.query("SELECT user_id FROM trip_admins WHERE trip_id=$1 ORDER BY user_id", [list])).rows.map(r => r.user_id);
const roles = async (f, list) => Object.fromEntries((await f.db.query("SELECT user_id, role FROM list_shares WHERE list_id=$1", [list])).rows.map(r => [r.user_id, r.role]));
async function deleteAccount(f, user) {
  await f.db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,'apple_revoked')", [user.replace(/-/g, "").padEnd(64, "a"), user]);
  await f.service("SELECT public.clearlist_handover_shared_items($1)", [user]);
  await f.db.query("DELETE FROM auth.users WHERE id=$1", [user]);
}

test("the project's fields: owners and editors write them, viewers read them, and a wrong value is refused", async () => {
  const f = await projectsFixture();
  try {
    const set = (uid, list, type, minor, currency) => f.attempt(uid,
      "UPDATE grocery_lists SET project_type=$2, project_budget_minor=$3, project_budget_currency=$4 WHERE id=$1 RETURNING id", [list, type, minor, currency]);
    for (const [uid, type] of [[O, "dinner_party"], [GE, "meal_plan"], [GA, "general"]]) {
      assert.deepEqual((await set(uid, J, type, 25000, "EUR")).rows, [{ id: J }]);
      assert.deepEqual(await f.row("grocery_lists", J, FIELDS), { layout: "project", project_type: type, minor: 25000, currency: "EUR" });
    }
    for (const uid of [GV, X]) assert.deepEqual(await set(uid, J, "trip", 1, "GBP"), { ok: true, rows: [] });
    assert.deepEqual((await f.attempt(GV, `SELECT ${FIELDS} FROM grocery_lists WHERE id=$1`, [J])).rows, [{ layout: "project", project_type: "general", minor: 25000, currency: "EUR" }]);
    for (const [type, minor, currency] of [["wedding", null, null], [null, 100, null], [null, null, "EUR"], [null, 0, "EUR"], [null, -1, "EUR"],
      [null, 1000000001, "EUR"], [null, 100, "eur"], [null, 100, "EURO"]]) refused(assert, await set(O, J, type, minor, currency), "23514");
    assert.deepEqual((await set(O, J, null, null, null)).rows, [{ id: J }]);
  } finally { await f.db.close(); }
});

test("an older app: sees a list, edits it and its tasks, and keeps the layout, the type, the budget and the links", async () => {
  const f = await projectsFixture();
  try {
    await f.db.query("UPDATE grocery_lists SET project_type='dinner_party', project_budget_minor=20000, project_budget_currency='EUR' WHERE id = ANY($1)", [[J, K]]);
    const linkID = (await f.link(O, J, "menu", { recipe: RO })).data.linkId;
    const kept = { layout: "project", project_type: "dinner_party", minor: 20000, currency: "EUR" };
    // The pull decodes it; the metadata PATCH of the owner and of an editor names no new column (API_CONTRACT §5.9).
    for (const uid of [O, GE]) {
      assert.equal((await f.attempt(uid, `SELECT id, user_id, ${OLD_APP.join(", ")}, layout FROM grocery_lists WHERE id=$1`, [J])).rows[0].layout, "project");
      const name = `Dinner by ${uid === O ? "Olive" : "Gene"}`;
      assert.equal((await f.attempt(uid, "UPDATE grocery_lists SET name=$2, budget=99, is_archived=false WHERE id=$1 AND deleted_at IS NULL RETURNING id", [J, name])).rows.length, 1);
      assert.deepEqual(await f.row("grocery_lists", J, FIELDS), kept);
    }
    assert.equal((await f.row("grocery_lists", J, "name")).name, "Dinner by Gene");
    // The owner's app round-trips the structure group whole, the unknown layout with it.
    const row = await f.row("grocery_lists", J, `id, user_id, ${OLD_APP.join(", ")}, layout, parent_list_id, sort_order_in_parent`);
    assert.equal((await upsert(f, O, row)).ok, true);
    // An editor's stale structure is kept out (grocery_lists_tree_guard).
    assert.equal((await f.attempt(GE, "UPDATE grocery_lists SET layout = NULL WHERE id=$1 RETURNING id", [J])).ok, true);
    assert.deepEqual(await f.row("grocery_lists", J, FIELDS), kept);
    assert.deepEqual((await f.links(GE, J)).data.links.map(l => l.id), [linkID]);
    // Its tasks: added, assigned with a date, ticked, removed, as on any list.
    const task = id(530);
    assert.equal((await f.attempt(GE, "INSERT INTO list_items(id,list_id,user_id,name,assignee_id,due_at) VALUES ($1,$2,$3,'Buy candles',$4,'2027-01-10T18:00:00Z')", [task, J, GE, GV])).ok, true);
    assert.equal((await f.attempt(GA, "UPDATE list_items SET is_checked = true WHERE id=$1 RETURNING id", [task])).rows.length, 1);
    assert.equal((await f.row("list_items", task, "is_checked")).is_checked, true);
    assert.equal((await f.attempt(GE, "UPDATE list_items SET deleted_at = now() WHERE id=$1 RETURNING id", [task])).rows.length, 1);
    // Created, by an app that only knows the layout as text: a project with nothing known about it.
    assert.equal((await upsert(f, O, { id: id(531), user_id: O, name: "Copied", layout: "project" })).ok, true);
    assert.deepEqual(await f.row("grocery_lists", id(531), FIELDS), { layout: "project", project_type: null, minor: null, currency: null });
    assert.equal((await f.link(O, id(531), "shopping", { list: Q })).data.added, true);
  } finally { await f.db.close(); }
});

test("an older owner's 'Make This a Trip' on a project: allowed outside a group, refused in one, and nothing is lost", async () => {
  const f = await projectsFixture();
  try {
    await f.db.query("UPDATE grocery_lists SET project_type='trip', project_budget_minor=50000, project_budget_currency='GBP' WHERE id=$1", [K]);
    const linkID = (await f.link(O, K, "shopping", { list: P })).data.linkId;
    const shape = (list, layout) => f.attempt(O, "UPDATE grocery_lists SET layout=$2 WHERE id=$1 RETURNING id", [list, layout]);
    assert.equal((await shape(K, "itinerary")).ok, true);
    assert.deepEqual(await f.row("grocery_lists", K, FIELDS), { layout: "itinerary", project_type: "trip", minor: 50000, currency: "GBP" });
    // Its links still read and can be cleared, but no more are made until it is a project again.
    assert.deepEqual((await f.links(GE, K)).data.links.map(l => l.id), [linkID]);
    refused(assert, await f.link(O, K, "menu", { recipe: RO }), "23514", /^clearlist_project: /, "not_a_project");
    // "Turn back into a list", then a newer app makes it a project again.
    assert.equal((await shape(K, null)).ok, true);
    assert.equal((await shape(K, "project")).ok, true);
    assert.deepEqual((await f.links(O, K)).data.links.map(l => [l.id, l.name]), [[linkID, "Party"]]);
    assert.equal((await f.row("grocery_lists", K, "project_type")).project_type, "trip");
    assert.deepEqual((await f.db.query("SELECT id FROM list_items WHERE list_id=$1", [K])).rows, [{ id: t2 }]);
    // In a group the server refuses it, so the older app puts the structure back.
    refused(assert, await shape(J, "itinerary"), "23514", /^clearlist_tree: /, "in_group");
    assert.equal((await f.row("grocery_lists", J, "layout")).layout, "project");
    // Stops go in trips only: nothing can be filed under a project (parent_list_id is never used).
    refused(assert, await f.attempt(O, "UPDATE grocery_lists SET parent_list_id=$2, layout='itinerary' WHERE id=$1 RETURNING id", [Q, K]), "23514", /^clearlist_tree: /);
  } finally { await f.db.close(); }
});

test("a shared list made a project, or a project made a list, keeps its members and admins; a change to or from a trip still drops the admins", async () => {
  const f = await projectsFixture();
  try {
    const shape = (list, layout) => f.attempt(O, "UPDATE grocery_lists SET layout=$2 WHERE id=$1 RETURNING id", [list, layout]);
    const promote = async list => assert.equal((await f.call(O, "clearlist_set_trip_admin", { p_trip: list, p_member: GE, p_enabled: true })).ok, true);
    const before = await roles(f, P);
    await promote(P);
    for (const layout of ["project", null, "project"]) {
      assert.equal((await shape(P, layout)).ok, true);
      assert.deepEqual([await admins(f, P), await roles(f, P)], [[GE], before], String(layout));
    }
    assert.equal((await shape(P, "itinerary")).ok, true);
    assert.deepEqual(await admins(f, P), []);
    await promote(P);
    assert.equal((await shape(P, "project")).ok, true);
    assert.deepEqual(await admins(f, P), []);
  } finally { await f.db.close(); }
});

test("a group's project follows the group: in and out, a bill holds it, the group's owner and its lists change hands together", async () => {
  const f = await projectsFixture();
  try {
    const move = (uid, fn, args) => f.call(uid, fn, args);
    const linkID = (await f.link(O, K, "shopping", { list: Q })).data.linkId;
    // K joins G: Gwen reads it through the group, Leo keeps his own membership, the link stays and stays private.
    assert.equal((await move(O, "clearlist_group_add_list", { p_group: G, p_list: K })).data.moved, true);
    assert.deepEqual((await f.links(GV, K)).data, { projectId: K, canEdit: false, links: [{ id: linkID, role: "shopping", state: "private", kind: null, targetId: null, name: null, emoji: null, archived: null }] });
    assert.equal((await f.links(LE, K)).ok, true);
    assert.equal((await move(O, "clearlist_group_remove_list", { p_list: K })).data.moved, true);
    refused(assert, await f.links(GV, K), "42501", NOT_ON_LIST, "forbidden");
    assert.equal((await f.row("grocery_lists", K, "layout")).layout, "project");
    // A project with a bill stays where it is, as a list does.
    await f.db.exec(`INSERT INTO bills(id,list_id,created_by,source,currency,merchant) VALUES ('${id(540)}','${J}','${O}','manual','EUR','Bistro'), ('${id(541)}','${K}','${O}','manual','EUR','Van')`);
    refused(assert, await move(O, "clearlist_group_remove_list", { p_list: J }), "23514", /^clearlist_tree: /, "has_bills");
    refused(assert, await move(O, "clearlist_group_add_list", { p_group: G, p_list: K }), "23514", /^clearlist_tree: /, "has_bills");
    // The group's new owner owns its project; the links and the previous owner's own private list are as they were.
    const own = (await f.link(O, J, "other", { list: Q })).data.linkId;
    assert.equal((await move(O, "clearlist_transfer_ownership", { p_list: G, p_new_owner: GA })).ok, true);
    assert.equal((await f.row("grocery_lists", J, "user_id")).user_id, GA);
    assert.deepEqual((await f.links(GA, J)).data.links.map(l => [l.id, l.state]), [[own, "private"]]);
    // The group removed: its project is its owner's own again, still a project.
    await f.attempt(GA, "UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [G]);
    assert.deepEqual(await f.row("grocery_lists", J, "group_id, layout, deleted_at"), { group_id: null, layout: "project", deleted_at: null });
    refused(assert, await f.links(GE, J), "42501", NOT_ON_LIST, "forbidden");
  } finally { await f.db.close(); }
});

test("ownership and succession of a project outside a group work as for a list", async () => {
  const f = await projectsFixture();
  try {
    const linkID = (await f.link(O, K, "shopping", { list: P })).data.linkId;
    await f.tx(async () => {
      assert.equal((await f.call(O, "clearlist_transfer_ownership", { p_list: K, p_new_owner: GE })).ok, true);
      assert.deepEqual(await f.row("grocery_lists", K, "user_id, layout"), { user_id: GE, layout: "project" });
      assert.deepEqual(await roles(f, K), { [O]: "editor", [GE]: "owner", [LE]: "viewer" });
      assert.equal((await f.links(O, K)).data.canEdit, true);
    });
    // The owner leaves: the successor has it, and the leaver has nothing.
    assert.equal((await f.call(O, "clearlist_leave_list", { p_list: K })).ok, true);
    assert.equal((await f.row("grocery_lists", K, "user_id")).user_id, GE);
    refused(assert, await f.unlink(O, K, linkID), "42501", NOT_ON_LIST, "forbidden");
    assert.equal((await f.unlink(GE, K, linkID)).data.removed, true);
  } finally { await f.db.close(); }
});

test("account deletion: shared projects are handed over with their links; the links to what goes with the account go; no trace of who made them", async () => {
  const f = await projectsFixture();
  try {
    // On J: to Olive's personal list and private recipe (they go), to her shared list P (it is handed over), to Gail's own M and recipe.
    await f.link(O, J, "other", { list: Q });
    await f.link(O, J, "menu", { recipe: RO });
    const kept = (await f.link(O, J, "shopping", { list: P })).data.linkId;
    const gails = (await f.link(GA, J, "expenses", { list: M })).data.linkId, stew = (await f.link(GA, J, "menu", { recipe: RG })).data.linkId;
    // Olive's own project, shared with nobody, goes whole; Gail's project keeps Olive's link in it, unsigned.
    await f.db.exec(`INSERT INTO grocery_lists(id,user_id,name,layout) VALUES ('${id(551)}','${O}','Alone','project'),('${id(552)}','${GA}','Gail''s project','project');
      INSERT INTO list_shares(list_id,user_id,role) VALUES ('${id(552)}','${GA}','owner'),('${id(552)}','${O}','editor');`);
    await f.link(O, id(551), "shopping", { list: P });
    const inGails = (await f.link(O, id(552), "shopping", { list: P })).data.linkId;
    await deleteAccount(f, O);
    assert.deepEqual((await f.stored(J)).map(l => [l.id, l.created_by]), [[kept, null], [gails, GA], [stew, GA]]);
    assert.deepEqual(await f.row("grocery_lists", J, "user_id, layout, group_id"), { user_id: GA, layout: "project", group_id: G });
    assert.deepEqual(await f.row("grocery_lists", K, "user_id, layout"), { user_id: GE, layout: "project" });
    assert.equal(await f.row("grocery_lists", id(551)), undefined);
    assert.deepEqual((await f.stored(id(552))).map(l => [l.id, l.created_by]), [[inGails, null]]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM project_links l WHERE to_jsonb(l)::text LIKE $1", [`%${O}%`])).rows[0].n, 0);
    assert.deepEqual((await f.links(GE, J)).data.links.map(l => [l.id, l.state]), [[kept, "open"], [gails, "private"], [stew, "private"]]);
    // A member's account: Gene's link stays, unsigned.
    await f.link(GE, J, "responsibilities", { list: A });
    await deleteAccount(f, GE);
    assert.deepEqual((await f.stored(J)).map(l => l.created_by), [null, GA, GA, null]);
  } finally { await f.db.close(); }
});

test("the account export: the project's columns with the lists, the links the person made whole, others' links on their projects without the target", async () => {
  const f = await projectsFixture();
  try {
    await f.db.query("UPDATE grocery_lists SET project_type='meal_plan', project_budget_minor=4000, project_budget_currency='GBP' WHERE id=$1", [J]);
    const mine = (await f.link(O, J, "other", { list: Q })).data.linkId, gails = (await f.link(GA, J, "expenses", { list: M })).data.linkId;
    const exported = async uid => (await f.call(uid, "clearlist_account_export", {})).data.sections;
    const olive = await exported(O);
    assert.deepEqual(olive.lists.filter(l => l.id === J).map(l => [l.layout, l.project_type, l.project_budget_minor, l.project_budget_currency]), [["project", "meal_plan", 4000, "GBP"]]);
    const byID = Object.fromEntries(olive.project_links.map(l => [l.id, l]));
    assert.deepEqual([byID[mine].target_list_id, byID[mine].created_by, byID[mine].project_id, byID[mine].role], [Q, O, J, "other"]);
    assert.deepEqual(Object.keys(byID[gails]).sort(), ["created_at", "id", "project_id", "role"]);
    assert.deepEqual(Object.keys(byID).sort(), [mine, gails].sort());
    // Gail: her own link only, not Olive's, although she can edit the project.
    assert.deepEqual((await exported(GA)).project_links.map(l => [l.id, l.target_list_id]), [[gails, M]]);
    assert.equal((await exported(GE)).project_links, undefined);
  } finally { await f.db.close(); }
});

test("the backup prune takes a forgotten project with its links, never a shared one, and leaves the targets", async () => {
  const f = await projectsFixture();
  try {
    const alone = id(561);
    await f.db.query("INSERT INTO grocery_lists(id,user_id,name,layout) VALUES ($1,$2,'Alone','project')", [alone, O]);
    await f.link(O, alone, "other", { list: Q });
    const linkID = (await f.link(O, K, "other", { list: Q })).data.linkId;
    const pruned = (await f.call(O, "clearlist_backup_prune", { p_lists: [], p_forget: [alone, J, K] })).data;
    assert.deepEqual([pruned.lists_deleted, [...pruned.skipped].sort()], [1, [J, K]]);
    assert.deepEqual([await f.stored(alone), (await f.stored(K)).map(l => l.id)], [[], [linkID]]);
    assert.equal((await f.row("grocery_lists", Q, "deleted_at")).deleted_at, null);
  } finally { await f.db.close(); }
});

// 20261226100000_recipes_and_meals and 20261226110000_cooking_sessions need this migration.
const LATER = ["20261226100000", "20261226110000"];

test("upgrade: existing rows are untouched, and running the file again changes nothing", async () => {
  // The same world one migration earlier, with the project rows an unreleased build could already have stored.
  const f = await projectsFixture({ skip: [PROJECTS, ...LATER] });
  try {
    const TABLES = ["grocery_lists", "list_items", "list_shares", "trip_admins", "bills", "recipes", "list_activity"];
    const all = async () => { const out = {}; for (const t of TABLES) out[t] = (await f.db.query(`SELECT to_jsonb(x) AS r FROM ${t} x ORDER BY to_jsonb(x)::text`)).rows.map(x => x.r); return out; };
    const before = await all();
    await f.db.exec(sqlForPglite(patch(PROJECTS)));
    const after = await all();
    const NEW_COLUMNS = { project_type: null, project_budget_minor: null, project_budget_currency: null };
    assert.deepEqual(after, { ...before, grocery_lists: after.grocery_lists });
    assert.deepEqual(after.grocery_lists.map(l => l.id).sort(), before.grocery_lists.map(l => l.id).sort());
    for (const l of before.grocery_lists) assert.deepEqual(after.grocery_lists.find(x => x.id === l.id), { ...l, ...NEW_COLUMNS });
    const linkID = (await f.link(GE, J, "shopping", { list: A })).data.linkId;
    await f.db.query("UPDATE grocery_lists SET project_type='general', project_budget_minor=1, project_budget_currency='JPY' WHERE id=$1", [J]);
    const kept = await all();
    await f.db.exec(sqlForPglite(patch(PROJECTS)));
    assert.deepEqual(await all(), kept);
    assert.deepEqual((await f.stored(J)).map(l => l.id), [linkID]);
    // Upgraded and built from nothing are the same schema, once the later files that build on this one have run.
    for (const v of LATER) await f.db.exec(sqlForPglite(patch(v)));
    const shape = async db => (await db.query(`SELECT 'c' AS k, table_name || '.' || column_name || ' ' || data_type || ' ' || is_nullable AS v FROM information_schema.columns
        WHERE table_schema='public' AND table_name IN ('grocery_lists','project_links')
      UNION ALL SELECT 'k', conrelid::regclass || ' ' || conname || ' ' || pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid IN ('public.grocery_lists'::regclass,'public.project_links'::regclass)
      UNION ALL SELECT 'i', indexdef FROM pg_indexes WHERE tablename = 'project_links'
      UNION ALL SELECT 't', tgname FROM pg_trigger WHERE tgrelid = 'public.project_links'::regclass AND NOT tgisinternal
      UNION ALL SELECT 'f', proname || ' ' || md5(pg_get_functiondef(oid)) || ' ' || COALESCE(proacl::text,'') FROM pg_proc
        WHERE proname IN ('clearlist_account_export','grocery_lists_release_trip_admins') OR proname LIKE '%project_link%' ORDER BY 1, 2`)).rows;
    const fresh = await baseDb();
    try { assert.deepEqual(await shape(f.db), await shape(fresh.db)); } finally { await fresh.db.close(); }
  } finally { await f.db.close(); }
});
