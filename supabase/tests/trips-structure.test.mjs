import assert from "node:assert/strict";
import test from "node:test";
import { baseDb, patch, pendingPatches } from "./schema-fixture.mjs";
import { editor, id, other, owner, p1, p2, pending, PLANS, pR, pT, px, R, S1, S2, stranger, T1, TRIPS, tripFixture, viewer, XR, XS } from "./trips-fixture.mjs";

// Trips (20261107150000): only the owner shapes a tree, which is at most three
// levels and fifty lists, has one owner and no cycles; deleting a stop deletes
// what's under it; older apps' writes keep the shape and the plan fields; and
// the plan columns' CHECKs and times rule.

const TREE_COLUMNS = "layout, parent_list_id, root_list_id, sort_order_in_parent";
const shape = async (f, list) => f.row("grocery_lists", list, TREE_COLUMNS);
const tree = (code, hint) => e => e.code === "23514" && e.message.startsWith("clearlist_tree: ") && e.hint === hint;

test("only the owner shapes the tree", async () => {
  const f = await tripFixture();
  try {
    const before = await shape(f, S1);
    assert.deepEqual(before, { layout: "itinerary", parent_list_id: R, root_list_id: R, sort_order_in_parent: 0 });
    // Eddie (editor) may edit S1's details, but each tree column, and all four
    // together, keep their values (the write itself goes through).
    for (const [sets, params] of [["parent_list_id=$1", [S2]], ["parent_list_id=NULL", []], ["root_list_id=$1", [XR]], ["sort_order_in_parent=$1", [99]],
      ["layout=NULL", []], ["layout='board'", []], [`layout=NULL, parent_list_id=$1, root_list_id=$1, sort_order_in_parent=7, name='Roma'`, [T1]]]) {
      assert.deepEqual(await f.as(editor, `UPDATE grocery_lists SET ${sets} WHERE id=$${params.length + 1} RETURNING id`, [...params, S1]), [{ id: S1 }], sets);
      assert.deepEqual(await shape(f, S1), before, sets);
    }
    assert.equal((await f.row("grocery_lists", S1, "name")).name, "Roma");
    // Nor can he move a sub-stop out, or turn the trip back into a list.
    await f.as(editor, "UPDATE grocery_lists SET parent_list_id=NULL, root_list_id=NULL WHERE id=$1", [T1]);
    assert.equal((await shape(f, T1)).parent_list_id, S1);
    await f.as(editor, "UPDATE grocery_lists SET layout=NULL WHERE id=$1", [R]);
    assert.equal((await shape(f, R)).layout, "itinerary");
    // ...or delete a stop (deleted_at is owner-only, so nothing cascades).
    await f.as(editor, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [S1]);
    assert.deepEqual([(await f.row("grocery_lists", S1, "deleted_at")).deleted_at, (await f.row("list_items", pT, "deleted_at")).deleted_at], [null, null]);
    // He can't add a stop: as himself the parent isn't his (guard), as the owner RLS refuses.
    await assert.rejects(f.as(editor, "INSERT INTO grocery_lists(id,user_id,name,layout,parent_list_id) VALUES($1,$2,'Pisa','itinerary',$3)", [id(50), editor, R]),
      tree("23514", "other_owner"));
    await assert.rejects(f.as(editor, "INSERT INTO grocery_lists(id,user_id,name,layout,parent_list_id) VALUES($1,$2,'Pisa','itinerary',$3)", [id(50), owner, R]),
      f.refusal("42501"));
    // Viewers change nothing at all.
    assert.deepEqual(await f.as(viewer, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2 RETURNING id", [S2, S1]), []);
    // The owner reorders and moves.
    await f.as(owner, "UPDATE grocery_lists SET sort_order_in_parent=1 WHERE id=$1", [S1]);
    await f.as(owner, "UPDATE grocery_lists SET sort_order_in_parent=0 WHERE id=$1", [S2]);
    assert.deepEqual([(await shape(f, S1)).sort_order_in_parent, (await shape(f, S2)).sort_order_in_parent], [1, 0]);
    await f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [S2, T1]);
    assert.deepEqual(await shape(f, T1), { layout: "itinerary", parent_list_id: S2, root_list_id: R, sort_order_in_parent: 0 });
  } finally { await f.db.close(); }
});

test("a list can't join another owner's tree, even by naming that owner", async () => {
  const f = await tripFixture();
  try {
    const mine = id(50);
    await f.as(owner, "INSERT INTO grocery_lists(id,user_id,name,layout) VALUES($1,$2,'Mine','itinerary')", [mine, owner]);
    // Under Xavi's trip or stop, as herself.
    for (const parent of [XR, XS]) {
      await assert.rejects(f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [parent, mine]), tree("23514", "other_owner"), parent);
      await assert.rejects(f.as(owner, "INSERT INTO grocery_lists(id,user_id,name,parent_list_id) VALUES($1,$2,'Sneaky',$3)", [id(51), owner, parent]),
        tree("23514", "other_owner"), parent);
    }
    // Sending Xavi's id with the move: clearlist_stamp_modified (which runs after
    // the guard) keeps her as the owner, so the guard judges her, not the id sent.
    await assert.rejects(f.as(owner, "UPDATE grocery_lists SET user_id=$1, parent_list_id=$2 WHERE id=$3", [other, XR, mine]), tree("23514", "other_owner"));
    // The same through merge-duplicates upserts: in her own name the guard refuses
    // the proposed row; in Xavi's, RLS refuses it (INSERT's check applies to it
    // even when it conflicts), and the UPDATE pass would judge the stored owner.
    const upsert = asOwner => f.as(owner, `INSERT INTO grocery_lists(id,user_id,name,parent_list_id) VALUES($1,$2,'Mine',$3)
      ON CONFLICT (id) DO UPDATE SET user_id=EXCLUDED.user_id, name=EXCLUDED.name, parent_list_id=EXCLUDED.parent_list_id`, [mine, asOwner, XR]);
    await assert.rejects(upsert(owner), tree("23514", "other_owner"));
    await assert.rejects(upsert(other), f.refusal("42501"));
    // A new row in Xavi's name is refused by RLS.
    await assert.rejects(f.as(owner, "INSERT INTO grocery_lists(id,user_id,name,parent_list_id) VALUES($1,$2,'Sneaky',$3)", [id(51), other, XR]), f.refusal("42501"));
    assert.deepEqual(await f.row("grocery_lists", mine, `user_id, ${TREE_COLUMNS}`),
      { user_id: owner, layout: "itinerary", parent_list_id: null, root_list_id: null, sort_order_in_parent: null });
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM grocery_lists WHERE root_list_id=$1", [XR])).rows[0].n, 1);
    // Xavi can't pull someone else's list into his tree either: the row isn't his to update.
    assert.deepEqual(await f.as(other, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2 RETURNING id", [XR, mine]), []);
    // Every list in every tree has its root's owner.
    assert.deepEqual((await f.db.query(`SELECT c.id FROM grocery_lists c JOIN grocery_lists r ON r.id = c.root_list_id
      JOIN grocery_lists p ON p.id = c.parent_list_id WHERE c.user_id <> r.user_id OR c.user_id <> p.user_id`)).rows, []);
  } finally { await f.db.close(); }
});

test("re-parenting refuses non-leaves, depth beyond three, shared lists, plain parents and missing ones", async () => {
  const f = await tripFixture();
  try {
    const move = (list, parent) => f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [parent, list]);
    const L = id(50), plain = id(51), shared = id(52), withMembers = id(53);
    await f.as(owner, `INSERT INTO grocery_lists(id,user_id,name,layout) VALUES($1,$5,'Loose','itinerary'),($2,$5,'Plain',NULL),
      ($3,$5,'Shared','itinerary'),($4,$5,'With members',NULL)`, [L, plain, shared, withMembers, owner]);
    // Only a list without stops (live or deleted) can move.
    await assert.rejects(move(S1, S2), tree("23514", "has_children"));
    await assert.rejects(move(R, XS), tree("23514", "has_children"));
    await assert.rejects(f.as(owner, "UPDATE grocery_lists SET parent_list_id=NULL WHERE id=$1", [S1]), tree("23514", "has_children"));
    // Three levels: nothing under a sub-stop, by insert or move.
    await assert.rejects(f.as(owner, "INSERT INTO grocery_lists(id,user_id,name,parent_list_id) VALUES($1,$2,'Deep',$3)", [id(54), owner, T1]),
      tree("23514", "too_deep"));
    await assert.rejects(move(L, T1), tree("23514", "too_deep"));
    // A shared list (an owner row, or members) can't become a stop.
    await f.as(owner, "INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES($1,$2,'owner','Olive')", [shared, owner]);
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role) VALUES($1,$2,'owner'),($1,$3,'viewer')", [withMembers, owner, stranger]);
    for (const list of [shared, withMembers]) await assert.rejects(move(list, R), tree("23514", "shared"), list);
    // Stops go in trips only.
    await assert.rejects(move(L, plain), tree("23514", "not_a_trip"));
    await assert.rejects(f.as(owner, "INSERT INTO grocery_lists(id,user_id,name,parent_list_id) VALUES($1,$2,'Under plain',$3)", [id(54), owner, plain]),
      tree("23514", "not_a_trip"));
    // A missing or deleted parent.
    await assert.rejects(move(L, id(999)), tree("23514", "parent_missing"));
    await assert.rejects(f.as(owner, "INSERT INTO grocery_lists(id,user_id,name,parent_list_id) VALUES($1,$2,'Orphan',$3)", [id(54), owner, id(999)]),
      tree("23514", "parent_missing"));
    // Its own parent: the shape CHECK (a plain list fails the guard first).
    await assert.rejects(move(L, L), e => e.code === "23514" && e.constraint === "grocery_lists_tree_shape");
    await assert.rejects(move(plain, plain), tree("23514", "not_a_trip"));
    // Nothing above changed anything.
    for (const list of [L, plain, shared, withMembers]) assert.equal((await shape(f, list)).parent_list_id, null, list);
    assert.deepEqual([(await shape(f, S1)).parent_list_id, (await shape(f, R)).parent_list_id], [R, null]);
    // Leaves move freely within the owner's trees: in, across, out.
    await move(L, S2);
    assert.deepEqual(await shape(f, L), { layout: "itinerary", parent_list_id: S2, root_list_id: R, sort_order_in_parent: null });
    await move(T1, S2);
    assert.deepEqual(await shape(f, T1), { layout: "itinerary", parent_list_id: S2, root_list_id: R, sort_order_in_parent: 0 });
    await f.as(owner, "UPDATE grocery_lists SET parent_list_id=NULL WHERE id=$1", [T1]);
    assert.deepEqual(await shape(f, T1), { layout: "itinerary", parent_list_id: null, root_list_id: null, sort_order_in_parent: null });
    await move(plain, R);
    assert.deepEqual(await shape(f, plain), { layout: "itinerary", parent_list_id: R, root_list_id: R, sort_order_in_parent: null });
  } finally { await f.db.close(); }
});

test("cycles can't form: only childless lists move, and roots are recomputed", async () => {
  const f = await tripFixture();
  try {
    const move = (list, parent) => f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [parent, list]);
    // A trip under its own sub-stop, a stop under its own child.
    await assert.rejects(move(R, T1), tree("23514", "has_children"));
    await assert.rejects(move(S1, T1), tree("23514", "has_children"));
    // Two loose trips: one goes under the other, then the other can't follow.
    const A = id(50), B = id(51);
    await f.as(owner, "INSERT INTO grocery_lists(id,user_id,name,layout) VALUES($1,$3,'A','itinerary'),($2,$3,'B','itinerary')", [A, B, owner]);
    await move(A, B);
    await assert.rejects(move(B, A), tree("23514", "has_children"));
    // A deleted child still pins its parent.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [A]);
    await assert.rejects(move(B, R), tree("23514", "has_children"));
    // root_list_id is never the client's: it's recomputed from the parent.
    for (const root of [T1, XR, S1, id(999)]) {
      await f.as(owner, "UPDATE grocery_lists SET root_list_id=$1 WHERE id=$2", [root, T1]);
      assert.equal((await shape(f, T1)).root_list_id, R, root);
    }
    await f.as(owner, "UPDATE grocery_lists SET root_list_id=$1 WHERE id=$2", [S1, R]);
    assert.equal((await shape(f, R)).root_list_id, null);
    // So every child's root is the top of its parent chain, and no chain loops.
    const { rows } = await f.db.query(`WITH RECURSIVE up(id, ancestor, depth) AS (
        SELECT id, parent_list_id, 1 FROM grocery_lists WHERE parent_list_id IS NOT NULL
        UNION ALL SELECT up.id, g.parent_list_id, up.depth + 1 FROM up JOIN grocery_lists g ON g.id = up.ancestor
        WHERE g.parent_list_id IS NOT NULL AND up.depth < 10)
      SELECT c.id, c.root_list_id, (SELECT u.ancestor FROM up u WHERE u.id = c.id ORDER BY u.depth DESC LIMIT 1) AS top,
        (SELECT max(u.depth) FROM up u WHERE u.id = c.id) AS depth
      FROM grocery_lists c WHERE c.parent_list_id IS NOT NULL`);
    for (const r of rows) { assert.equal(r.root_list_id, r.top, r.id); assert.ok(r.depth <= 2, r.id); }
  } finally { await f.db.close(); }
});

test("a trip holds at most fifty lists", async () => {
  const f = await tripFixture();
  try {
    const addStops = (n, parent = R) => f.as(owner, `INSERT INTO grocery_lists(id,user_id,name,parent_list_id)
      SELECT gen_random_uuid(), $1, 'Stop ' || g, $2 FROM generate_series(1, $3::int) g`, [owner, parent, n]);
    const count = async () => (await f.db.query("SELECT count(*)::int AS n FROM grocery_lists WHERE (id=$1 OR root_list_id=$1) AND deleted_at IS NULL", [R])).rows[0].n;
    // R, S1, S2 and T1, then 46 more: 50 (in one statement, which counts as it goes).
    await assert.rejects(addStops(47), tree("23514", "too_many"));
    assert.equal(await count(), 4);
    await addStops(46);
    assert.equal(await count(), 50);
    // The 51st, as a stop, a sub-stop or a list moved in, is refused.
    await assert.rejects(addStops(1), tree("23514", "too_many"));
    await assert.rejects(addStops(1, S1), tree("23514", "too_many"));
    const loose = id(50);
    await f.as(owner, "INSERT INTO grocery_lists(id,user_id,name) VALUES($1,$2,'Loose')", [loose, owner]);
    await assert.rejects(f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [R, loose]), tree("23514", "too_many"));
    // Lists already in the tree still upsert and move within it.
    await f.as(owner, `INSERT INTO grocery_lists(id,user_id,name,${TREE_COLUMNS}) VALUES($1,$2,'Florence','itinerary',$3,$3,4)
      ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, layout=EXCLUDED.layout, parent_list_id=EXCLUDED.parent_list_id,
      root_list_id=EXCLUDED.root_list_id, sort_order_in_parent=EXCLUDED.sort_order_in_parent`, [S2, owner, R]);
    await f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [S2, T1]);
    assert.equal((await shape(f, S2)).sort_order_in_parent, 4);
    // A deleted stop frees its place.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [T1]);
    await addStops(1);
    assert.equal(await count(), 50);
    // Another trip has its own fifty.
    await f.as(other, "INSERT INTO grocery_lists(id,user_id,name,parent_list_id) VALUES($1,$2,'Seville',$3)", [id(51), other, XR]);
  } finally { await f.db.close(); }
});

test("the server keeps root, layout and order consistent whatever a client sends", async () => {
  const f = await tripFixture();
  try {
    const insert = (rowID, columns, values) => f.as(owner, `INSERT INTO grocery_lists(id,user_id,name,${columns.join(",")})
      VALUES($1,$2,'New'${columns.map((_, i) => `,$${i + 3}`).join("")})`, [rowID, owner, ...values]);
    // A stop with a wrong root or no layout gets its parent's root and the itinerary layout.
    await insert(id(50), ["layout", "parent_list_id", "root_list_id", "sort_order_in_parent"], [null, S1, XR, 3]);
    assert.deepEqual(await shape(f, id(50)), { layout: "itinerary", parent_list_id: S1, root_list_id: R, sort_order_in_parent: 3 });
    await insert(id(51), ["layout", "parent_list_id"], ["board", R]);
    assert.deepEqual(await shape(f, id(51)), { layout: "itinerary", parent_list_id: R, root_list_id: R, sort_order_in_parent: null });
    // A top-level list has no root or order, whatever is sent.
    await insert(id(52), ["root_list_id", "sort_order_in_parent"], [R, 5]);
    assert.deepEqual(await shape(f, id(52)), { layout: null, parent_list_id: null, root_list_id: null, sort_order_in_parent: null });
    await f.as(owner, "UPDATE grocery_lists SET sort_order_in_parent=9 WHERE id=$1", [R]);
    assert.equal((await shape(f, R)).sort_order_in_parent, null);
    // Moving a sub-stop to the top level clears its root and order.
    await f.as(owner, "UPDATE grocery_lists SET parent_list_id=NULL WHERE id=$1", [id(50)]);
    assert.deepEqual(await shape(f, id(50)), { layout: "itinerary", parent_list_id: null, root_list_id: null, sort_order_in_parent: null });
    // Orders are bounded.
    for (const order of [-1000001, 1000001]) {
      await assert.rejects(f.as(owner, "UPDATE grocery_lists SET sort_order_in_parent=$1 WHERE id=$2", [order, S1]),
        e => e.code === "23514" && e.constraint === "grocery_lists_sort_order_in_parent_range", String(order));
    }
    await f.as(owner, "UPDATE grocery_lists SET sort_order_in_parent=-1000000 WHERE id=$1", [S1]);
    assert.equal((await shape(f, S1)).sort_order_in_parent, -1000000);
    // A trip with live stops stays a trip; once they're all deleted it can become a list again.
    for (const layout of [null, "board"]) {
      await f.as(owner, "UPDATE grocery_lists SET layout=$1 WHERE id=$2", [layout, R]);
      assert.equal((await shape(f, R)).layout, "itinerary", layout);
    }
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE parent_list_id=$1", [R]);
    await f.as(owner, "UPDATE grocery_lists SET layout=NULL WHERE id=$1", [R]);
    assert.equal((await shape(f, R)).layout, null);
    // Unknown layouts are kept on roots (new clients read them as plain lists); malformed ones are refused.
    await f.as(owner, "UPDATE grocery_lists SET layout='board' WHERE id=$1", [R]);
    assert.equal((await shape(f, R)).layout, "board");
    for (const layout of ["Itinerary", "", "a".repeat(33), "trip2", "café"]) {
      await assert.rejects(f.as(owner, "UPDATE grocery_lists SET layout=$1 WHERE id=$2", [layout, R]),
        e => e.code === "23514" && e.constraint === "grocery_lists_layout_format", JSON.stringify(layout));
    }
    // The shape CHECK holds for a writer that gets past the guard.
    await f.db.exec("ALTER TABLE grocery_lists DISABLE TRIGGER grocery_lists_tree_guard");
    for (const [sets, why] of [["root_list_id=NULL", "a parent without a root"], ["parent_list_id=NULL", "a root without a parent"],
      ["parent_list_id=NULL, root_list_id=NULL", "an order at the top level"], [`root_list_id='${S1}'`, "its own root"]]) {
      await assert.rejects(f.db.query(`UPDATE grocery_lists SET ${sets} WHERE id=$1`, [S1]),
        e => e.code === "23514" && e.constraint === "grocery_lists_tree_shape", why);
    }
    await f.db.exec("ALTER TABLE grocery_lists ENABLE TRIGGER grocery_lists_tree_guard");
  } finally { await f.db.close(); }
});

test("deleting a stop deletes its sub-stops and their plans for everyone", async () => {
  const f = await tripFixture();
  try {
    const when = "2026-11-07T12:00:00.000Z";
    const before = (await f.row("list_items", pT, "updated_at, version")).updated_at;
    // The owner's soft delete of S1 (what a deleting app, old or new, sends).
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=$1 WHERE id=$2", [when, S1]);
    const deletedAt = async (table, rowID) => (await f.row(table, rowID, "deleted_at")).deleted_at?.toISOString() ?? null;
    assert.deepEqual([await deletedAt("grocery_lists", S1), await deletedAt("grocery_lists", T1)], [when, when]);
    assert.deepEqual([await deletedAt("list_items", p1), await deletedAt("list_items", pT)], [when, when]);
    // The rest of the trip is untouched.
    assert.deepEqual([await deletedAt("grocery_lists", R), await deletedAt("grocery_lists", S2), await deletedAt("list_items", pR), await deletedAt("list_items", p2)],
      [null, null, null, null]);
    // The tombstones reach members' delta pulls (bumped, stamped by the owner).
    const plan = await f.row("list_items", pT, "updated_at, last_modified_by");
    assert.ok(plan.updated_at > before);
    assert.equal(plan.last_modified_by, owner);
    assert.deepEqual(await f.visible(editor, "list_items", "deleted_at IS NOT NULL"), [p1, pT].sort());
    assert.deepEqual(await f.visible(viewer, "grocery_lists", "deleted_at IS NOT NULL"), [S1, T1].sort());
    // Deleting the trip deletes the remaining stop and its plans; the trip's own
    // items are the client's to tombstone, as for any list (API_CONTRACT §5.10).
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [R]);
    assert.ok(await deletedAt("grocery_lists", S2));
    assert.ok(await deletedAt("list_items", p2));
    assert.equal(await deletedAt("list_items", pR), null);
    // S1 kept its own deletion time.
    assert.equal(await deletedAt("grocery_lists", T1), when);
  } finally { await f.db.close(); }
});

test("a stop added under a deleted stop arrives deleted, and nothing moves under one", async () => {
  const f = await tripFixture();
  try {
    const when = "2026-11-07T12:00:00.000Z";
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=$1 WHERE id=$2", [when, S1]);
    // A stale offline insert from another of the owner's devices.
    await f.as(owner, "INSERT INTO grocery_lists(id,user_id,name,parent_list_id) VALUES($1,$2,'Late',$3)", [id(50), owner, S1]);
    assert.equal((await f.row("grocery_lists", id(50), "deleted_at")).deleted_at.toISOString(), when);
    await f.as(owner, "INSERT INTO grocery_lists(id,user_id,name) VALUES($1,$2,'Loose')", [id(51), owner]);
    await assert.rejects(f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [S1, id(51)]), tree("23514", "parent_missing"));
  } finally { await f.db.close(); }
});

test("hard deletes cascade through the tree", async () => {
  const f = await tripFixture();
  try {
    const remaining = async () => (await f.db.query("SELECT id FROM grocery_lists ORDER BY id")).rows.map(r => r.id);
    const plans = async () => (await f.db.query("SELECT id FROM list_items ORDER BY id")).rows.map(r => r.id);
    // A stop takes its sub-stop and their plans.
    assert.deepEqual(await f.as(owner, "DELETE FROM grocery_lists WHERE id=$1 RETURNING id", [S1]), [{ id: S1 }]);
    assert.deepEqual(await remaining(), [R, S2, XR, XS].sort());
    assert.deepEqual(await plans(), [pR, p2, px].sort());
    // Only the owner hard-deletes.
    assert.deepEqual(await f.as(editor, "DELETE FROM grocery_lists WHERE id=$1 RETURNING id", [S2]), []);
    // The trip takes everything, through both foreign keys.
    await f.as(owner, "DELETE FROM grocery_lists WHERE id=$1", [R]);
    assert.deepEqual(await remaining(), [XR, XS].sort());
    assert.deepEqual(await plans(), [px]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM list_shares WHERE list_id=$1", [R])).rows[0].n, 0);
  } finally { await f.db.close(); }
});

test("rows go parents first: within one statement a child can't precede its parent", async () => {
  const f = await tripFixture();
  try {
    const A = id(50), B = id(51), C = id(52);
    // The guard reads the parent as earlier rows of the statement left it.
    await assert.rejects(f.as(owner, `INSERT INTO grocery_lists(id,user_id,name,layout,parent_list_id) VALUES($2,$3,'B','itinerary',$1),($1,$3,'A','itinerary',NULL)`,
      [A, B, owner]), tree("23514", "parent_missing"));
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM grocery_lists WHERE id = ANY($1)", [[A, B]])).rows[0].n, 0);
    // Parents first, one merge-duplicates POST can carry a new tree and an existing one (listBatches sends layers anyway).
    await f.as(owner, `INSERT INTO grocery_lists(id,user_id,name,${TREE_COLUMNS}) VALUES
        ($1,$4,'A','itinerary',NULL,NULL,NULL),($2,$4,'B','itinerary',$1,$1,0),($3,$4,'C','itinerary',$2,$1,0),
        ($5,$4,'Italy','itinerary',NULL,NULL,NULL),($6,$4,'Rome','itinerary',$5,$5,2),($7,$4,'Trastevere','itinerary',$6,$5,0)
      ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, layout=EXCLUDED.layout, parent_list_id=EXCLUDED.parent_list_id,
        root_list_id=EXCLUDED.root_list_id, sort_order_in_parent=EXCLUDED.sort_order_in_parent`, [A, B, C, owner, R, S1, T1]);
    assert.deepEqual(await shape(f, C), { layout: "itinerary", parent_list_id: B, root_list_id: A, sort_order_in_parent: 0 });
    assert.deepEqual(await shape(f, S1), { layout: "itinerary", parent_list_id: R, root_list_id: R, sort_order_in_parent: 2 });
  } finally { await f.db.close(); }
});

// ── Older apps ───────────────────────────────────────────────────────────────

const PLAN_COLUMNS = ["start_at", "end_at", "duration_minutes", "day_date", "place_name", "place_address", "place_lat", "place_lng", "place_maps_id",
  "place_tz", "booking_ref", "cost_minor", "currency", "travel_mode_to_next"];
const PLAN = { start_at: "2026-06-03T08:30:00Z", end_at: null, duration_minutes: 90, day_date: "2026-06-03", place_name: "Colosseum",
  place_address: "Piazza del Colosseo, Rome", place_lat: 41.890251, place_lng: 12.492373, place_maps_id: "I1A2B3C4D5", place_tz: "Europe/Rome",
  booking_ref: "ABC 123", cost_minor: 1800, currency: "EUR", travel_mode_to_next: "walk" };
/** The plan columns as stored, with times as ISO strings and the day as text. */
const planOf = async (f, plan) => {
  const r = (await f.db.query(`SELECT ${PLAN_COLUMNS.map(c => c === "day_date" ? "day_date::text" : c === "cost_minor" ? "cost_minor::int" : c).join(", ")}
    FROM list_items WHERE id=$1`, [plan])).rows[0];
  return { ...r, start_at: r.start_at?.toISOString().replace(".000", "") ?? null, end_at: r.end_at?.toISOString().replace(".000", "") ?? null };
};
const setPlan = (f, uid, plan, values = PLAN) => f.as(uid, `UPDATE list_items SET ${PLAN_COLUMNS.map((c, i) => `${c}=$${i + 1}`).join(", ")}
  WHERE id=$${PLAN_COLUMNS.length + 1} RETURNING id`, [...PLAN_COLUMNS.map(c => values[c] ?? null), plan]);

test("older apps keep working: their full rows and patches keep the tree and the plan fields", async () => {
  const f = await tripFixture();
  try {
    await setPlan(f, owner, p1);
    await setPlan(f, owner, pR);
    const s1 = await shape(f, S1);
    // (a) An older owner app's full list row (merge-duplicates, no tree columns): the stop keeps its shape.
    const oldListRow = uid => f.as(uid, `INSERT INTO grocery_lists(id,user_id,name,emoji,list_type,accent_color_hex,is_permanent,budget,is_pinned,is_archived)
      VALUES($1,$2,'Rome!','🏛️','general','#2DD4BF',false,NULL,false,true)
      ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, emoji=EXCLUDED.emoji, list_type=EXCLUDED.list_type, accent_color_hex=EXCLUDED.accent_color_hex,
        is_permanent=EXCLUDED.is_permanent, budget=EXCLUDED.budget, is_pinned=EXCLUDED.is_pinned, is_archived=EXCLUDED.is_archived`, [S1, owner]);
    await oldListRow(owner);
    assert.deepEqual(await shape(f, S1), s1);
    assert.equal((await f.row("grocery_lists", S1, "name")).name, "Rome!");
    // (Editors never send a list's full row: its INSERT check needs their own
    // user_id, before and after this migration; they PATCH, as below.)
    await assert.rejects(oldListRow(editor), f.refusal("42501"));
    assert.deepEqual(await shape(f, S1), s1);
    // (b) An older app's metadata PATCH of the trip keeps the trip a trip.
    await f.as(editor, "UPDATE grocery_lists SET name='Italia', emoji='🇮🇹' WHERE id=$1", [R]);
    assert.equal((await shape(f, R)).layout, "itinerary");
    // (c) Item PATCHes that name no plan column keep every plan column.
    await f.as(editor, "UPDATE list_items SET name='Colosseo', notes='Gate C' WHERE id=$1", [p1]);
    await f.as(editor, "UPDATE list_items SET is_checked=true, checked_by='Eddie', checked_at=now() WHERE id=$1", [p1]);
    await f.as(editor, "UPDATE list_items SET assignee_id=$1, assignee_name='Vera' WHERE id=$2", [viewer, p1]);
    assert.deepEqual(await planOf(f, p1), PLAN);
    // (d) An older editor's full item upsert of the trip's own plan (no plan keys) keeps them.
    await f.as(editor, `INSERT INTO list_items(id,list_id,user_id,name,emoji,quantity,unit,category,sort_order,is_checked,source,notes,price)
      VALUES($1,$2,$3,'Passports!','',1,'each','other',0,false,'manual','In the safe',NULL)
      ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, emoji=EXCLUDED.emoji, quantity=EXCLUDED.quantity, unit=EXCLUDED.unit, category=EXCLUDED.category,
        sort_order=EXCLUDED.sort_order, is_checked=EXCLUDED.is_checked, source=EXCLUDED.source, notes=EXCLUDED.notes, price=EXCLUDED.price`, [pR, R, editor]);
    assert.deepEqual(await planOf(f, pR), PLAN);
    assert.equal((await f.row("list_items", pR, "name")).name, "Passports!");
    // (e) A new app's full row carries the groups it sets; an explicit null clears one.
    await f.as(editor, "UPDATE list_items SET cost_minor=NULL, currency=NULL WHERE id=$1", [pR]);
    assert.deepEqual(await planOf(f, pR), { ...PLAN, cost_minor: null, currency: null });
    // (f) The account-deletion handover and leaving release keep them too.
    await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, viewer]);
    assert.deepEqual(await planOf(f, p1), PLAN);
  } finally { await f.db.close(); }
});

// ── Plan columns ─────────────────────────────────────────────────────────────

test("plan columns: CHECKs at and past their edges", async () => {
  const f = await tripFixture();
  try {
    const refused = (values, constraint, why) => assert.rejects(setPlan(f, editor, pT, { ...PLAN, ...values }),
      e => e.code === "23514" && e.constraint === constraint, why);
    // A full plan and an empty one.
    assert.deepEqual(await setPlan(f, editor, pT), [{ id: pT }]);
    assert.deepEqual(await planOf(f, pT), PLAN);
    await setPlan(f, editor, pT, {});
    assert.deepEqual(await planOf(f, pT), Object.fromEntries(PLAN_COLUMNS.map(c => [c, null])));
    // Edges that are in.
    for (const values of [{ duration_minutes: 1 }, { duration_minutes: 10080 }, { cost_minor: 0 }, { cost_minor: 1000000000 }, { currency: "JPY" },
      { day_date: "1970-01-01" }, { day_date: "9999-12-31" }, { day_date: "2028-02-29" }, { booking_ref: "x" }, { booking_ref: "😀".repeat(200) },
      { booking_ref: "AB C" }, { booking_ref: "AB C" }, { travel_mode_to_next: "transit" }, { travel_mode_to_next: "z".repeat(16) },
      { place_lat: 90, place_lng: -180 }, { place_name: "é".repeat(200), place_address: "a".repeat(500), place_maps_id: "!".repeat(100) + "~".repeat(100) },
      { place_address: null, place_maps_id: null, place_tz: null }, { place_tz: "America/Argentina/Buenos_Aires" }]) {
      assert.deepEqual(await setPlan(f, editor, pT, { ...PLAN, ...values }), [{ id: pT }], JSON.stringify(values).slice(0, 60));
    }
    // Cost: a pair, in range, with an uppercase ISO code.
    await refused({ currency: null }, "list_items_cost_pair", "cost without currency");
    await refused({ cost_minor: null }, "list_items_cost_pair", "currency without cost");
    for (const currency of ["gbp", "GB", "GBPX", "G1P", "€UR", ""]) await refused({ currency }, "list_items_currency_format", currency);
    for (const cost of [-1, 1000000001]) await refused({ cost_minor: cost }, "list_items_cost_range", String(cost));
    // Duration and day.
    for (const minutes of [0, -5, 10081]) await refused({ duration_minutes: minutes }, "list_items_duration_range", String(minutes));
    for (const day of ["1969-12-31", "infinity", "-infinity"]) await refused({ day_date: day }, "list_items_day_date_range", day);
    await assert.rejects(setPlan(f, editor, pT, { ...PLAN, day_date: "2026-02-29" }), e => e.code === "22008");   // not a date at all
    // Booking reference: 1-200 code points, no C0 or C1 control.
    for (const ref of ["", "x".repeat(201), "😀".repeat(201)]) await refused({ booking_ref: ref }, "list_items_booking_ref_format", `length ${[...ref].length}`);
    for (const c of ["\u0001", "\t", "\n", "\r", "\u001f", "\u007f", "\u0085", "\u009f"]) {
      await refused({ booking_ref: `AB${c}C` }, "list_items_booking_ref_format", `U+${c.codePointAt(0).toString(16)}`);
    }
    // Travel mode: 1-16 lowercase ASCII letters.
    for (const mode of ["Walk", "walk1", "", "a".repeat(17), "à", "e-bike"]) await refused({ travel_mode_to_next: mode }, "list_items_travel_mode_format", mode);
    // Place: grocery_lists' rules (20261107140000), on items.
    await refused({ place_lat: 90.0000001 }, "list_items_place_lat_range", "lat");
    await refused({ place_lng: -181 }, "list_items_place_lng_range", "lng");
    await refused({ place_lat: Number.NaN }, "list_items_place_lat_range", "NaN");
    await refused({ place_lng: Number.POSITIVE_INFINITY }, "list_items_place_lng_range", "Infinity");
    await refused({ place_lat: null }, "list_items_place_complete", "no latitude");
    await refused({ place_name: null }, "list_items_place_complete", "coordinates without a name");
    await refused({ place_name: null, place_lat: null, place_lng: null, place_address: null, place_maps_id: null }, "list_items_place_complete", "a zone alone");
    await refused({ place_name: "" }, "list_items_place_name_length", "empty name");
    await refused({ place_name: "é".repeat(201) }, "list_items_place_name_length", "201-character name");
    await refused({ place_address: "a".repeat(501) }, "list_items_place_address_length", "501-character address");
    for (const mapsID of ["", "I6FD 7682", "Ié", "x".repeat(201)]) await refused({ place_maps_id: mapsID }, "list_items_place_maps_id_format", JSON.stringify(mapsID));
    for (const tz of ["Europe/London/X/Y", "../etc", "Europe/", "A" + "b".repeat(64), "Europe/Zürich"]) await refused({ place_tz: tz }, "list_items_place_tz_format", tz);
    // Infinite times: a start is refused (no app reads them), as grocery_lists'
    // event_at; an end is dropped by the times rule first, as event_end_at is.
    for (const value of ["infinity", "-infinity"]) {
      await refused({ start_at: value }, "list_items_start_at_finite", `start_at ${value}`);
      await setPlan(f, editor, pT, { ...PLAN, end_at: value, duration_minutes: null });
      assert.equal((await planOf(f, pT)).end_at, null, `end_at ${value}`);
    }
    await f.db.exec("ALTER TABLE list_items DISABLE TRIGGER list_items_plan_times");
    await assert.rejects(f.db.query("UPDATE list_items SET end_at='infinity' WHERE id=$1", [pT]), e => e.constraint === "list_items_end_at_finite");
    await assert.rejects(f.db.query("UPDATE list_items SET duration_minutes=0 WHERE id=$1", [pT]), e => e.constraint === "list_items_duration_range");
    await f.db.exec("ALTER TABLE list_items ENABLE TRIGGER list_items_plan_times");
    // Inserts are checked the same way.
    await assert.rejects(f.as(editor, "INSERT INTO list_items(list_id,user_id,name,cost_minor) VALUES($1,$2,'x',5)", [T1, editor]),
      e => e.constraint === "list_items_cost_pair");
    // Nothing refused was stored (the last write kept was the dropped infinite end's).
    assert.deepEqual(await planOf(f, pT), { ...PLAN, duration_minutes: null });
  } finally { await f.db.close(); }
});

test("plan times: an end without a start, before it or over a week after it is dropped, and a duration beside an end", async () => {
  const f = await tripFixture();
  try {
    const times = async () => { const p = await planOf(f, pT); return [p.start_at, p.end_at, p.duration_minutes]; };
    const write = (sets, params) => f.as(editor, `UPDATE list_items SET ${sets} WHERE id=$${params.length + 1} RETURNING id`, [...params, pT]);
    const start = "2026-06-03T08:30:00Z";
    await write("start_at=$1, end_at=$2, duration_minutes=$3", [start, "2026-06-03T08:29:59Z", 30]);
    assert.deepEqual(await times(), [start, null, 30]);
    await write("start_at=NULL, end_at=$1, duration_minutes=$2", ["2026-06-03T10:00:00Z", 30]);
    assert.deepEqual(await times(), [null, null, 30]);
    await write("start_at=$1, end_at=$2, duration_minutes=NULL", [start, "2026-06-10T08:30:01Z"]);
    assert.deepEqual(await times(), [start, null, null]);
    // Exactly a week, or no time at all, is kept; an end makes the duration redundant.
    await write("start_at=$1, end_at=$2, duration_minutes=$3", [start, "2026-06-10T08:30:00Z", 45]);
    assert.deepEqual(await times(), [start, "2026-06-10T08:30:00Z", null]);
    await write("end_at=$1", [start]);
    assert.deepEqual(await times(), [start, start, null]);
    // Each column alone fires the rule: a duration sent beside a stored end, a start moved past it.
    await write("duration_minutes=$1", [60]);
    assert.deepEqual(await times(), [start, start, null]);
    await write("start_at=$1", ["2026-06-03T09:00:00Z"]);
    assert.deepEqual(await times(), ["2026-06-03T09:00:00Z", null, null]);
    // On insert too.
    await f.as(editor, "INSERT INTO list_items(id,list_id,user_id,name,end_at,duration_minutes) VALUES($1,$2,$3,'Late',$4,15)", [id(40), T1, editor, start]);
    assert.deepEqual([(await planOf(f, id(40))).end_at, (await planOf(f, id(40))).duration_minutes], [null, 15]);
    // Writes that name none of the three leave them, and the day is independent of the times.
    await write("start_at=$1, end_at=$2, day_date=$3", [start, "2026-06-03T10:00:00Z", "2026-06-04"]);
    await write("name='Moved', day_date=NULL", []);
    assert.deepEqual([...(await times()), (await planOf(f, pT)).day_date], [start, "2026-06-03T10:00:00Z", null, null]);
  } finally { await f.db.close(); }
});

test("editors set plan fields on any list of the trip; viewers, strangers and accounts being deleted can't", async () => {
  const f = await tripFixture();
  try {
    for (const plan of [pR, p1, pT]) assert.deepEqual(await setPlan(f, editor, plan), [{ id: plan }], plan);
    assert.deepEqual(await setPlan(f, owner, p2), [{ id: p2 }]);
    for (const uid of [viewer, stranger, other, pending]) {
      for (const plan of PLANS) assert.deepEqual(await setPlan(f, uid, plan, {}), [], `${uid} ${plan}`);
    }
    for (const plan of PLANS) assert.deepEqual(await planOf(f, plan), PLAN, plan);
    // Everyone on the trip reads them; others don't.
    assert.deepEqual((await f.as(viewer, "SELECT booking_ref, cost_minor::int AS cost FROM list_items WHERE id=$1", [pT]))[0], { booking_ref: "ABC 123", cost: 1800 });
    assert.deepEqual(await f.as(stranger, "SELECT booking_ref FROM list_items WHERE id=$1", [pT]), []);
    // Anyone may plan on their own list.
    await f.as(stranger, "INSERT INTO grocery_lists(id,user_id,name,layout) VALUES($1,$2,'Mine','itinerary')", [id(50), stranger]);
    await f.as(stranger, "INSERT INTO list_items(id,list_id,user_id,name,cost_minor,currency) VALUES($1,$2,$3,'Hotel',12000,'GBP')", [id(51), id(50), stranger]);
    assert.equal((await planOf(f, id(51))).cost_minor, 12000);
  } finally { await f.db.close(); }
});

// ── What the file changes ────────────────────────────────────────────────────

/** Columns, checks, functions (with their security and grants), triggers, policies, table grants, indexes and publications. */
async function catalog(db) {
  return new Set((await db.query(`
    SELECT 'col:' || table_name || ':' || column_name || ':' || data_type AS k FROM information_schema.columns WHERE table_schema = 'public'
    UNION ALL SELECT 'con:' || conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint
      WHERE connamespace = 'public'::regnamespace AND conrelid <> 0
    UNION ALL SELECT 'fn:' || p.oid::regprocedure::text || ':' || p.prosecdef || ':' || COALESCE(p.proconfig::text, '') || ':' || COALESCE(p.proacl::text, '')
      FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace
    UNION ALL SELECT 'trg:' || tgrelid::regclass::text || ':' || pg_get_triggerdef(oid) FROM pg_trigger WHERE NOT tgisinternal
    UNION ALL SELECT 'pol:' || tablename || ':' || policyname || ':' || permissive || ':' || roles::text || ':' || cmd || ':'
      || COALESCE(qual, '') || ':' || COALESCE(with_check, '') FROM pg_policies WHERE schemaname = 'public'
    UNION ALL SELECT 'grant:' || table_name || ':' || grantee || ':' || privilege_type FROM information_schema.role_table_grants
      WHERE table_schema = 'public'
    UNION ALL SELECT 'idx:' || tablename || ':' || indexdef FROM pg_indexes WHERE schemaname = 'public'
    UNION ALL SELECT 'rls:' || relname || ':' || relrowsecurity || ':' || relforcerowsecurity FROM pg_class
      WHERE relnamespace = 'public'::regnamespace AND relkind = 'r'
    UNION ALL SELECT 'pub:' || pubname || ':' || tablename FROM pg_publication_tables`)).rows.map(r => r.k));
}
const bodies = async db => Object.fromEntries((await db.query(
  "SELECT p.oid::regprocedure::text AS fn, md5(p.prosrc) AS h FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace")).rows.map(r => [r.fn, r.h]));

const uid = "( SELECT auth.uid() AS uid)", editors = "ARRAY['owner'::text, 'editor'::text]";
const policy = (table, name, cmd, qual, check) => `pol:${table}:${name}:PERMISSIVE:{public}:${cmd}:${qual}:${check}`;

test("the migration adds the tree and plan columns, their checks, guards and helpers, rewrites eight policy expressions and three bodies, and nothing else", async () => {
  // The schema as it stood just before this file, then this file alone.
  const { db } = await baseDb({ skip: pendingPatches.filter(p => p.version >= TRIPS).map(p => p.version) });
  try {
    const before = await catalog(db), beforeBodies = await bodies(db);
    await db.exec(patch(TRIPS));
    const after = await catalog(db), afterBodies = await bodies(db);
    // Removed: only the eight policies' old expressions (same names, roles, commands and PERMISSIVE).
    assert.deepEqual([...before].filter(k => !after.has(k)).sort(), [
      policy("grocery_lists", "grocery_lists: read", "SELECT", `((user_id = ${uid}) OR is_list_member(id, ${uid}))`, ""),
      policy("grocery_lists", "grocery_lists: update", "UPDATE", `((user_id = ${uid}) OR has_list_role(id, ${uid}, ${editors}))`, `((user_id = ${uid}) OR has_list_role(id, ${uid}, ${editors}))`),
      policy("list_activity", "list_activity: member insert", "INSERT", "", `((user_id = ${uid}) AND (is_list_owner(list_id, ${uid}) OR is_list_member(list_id, ${uid})))`),
      policy("list_activity", "list_activity: member read", "SELECT", `(is_list_owner(list_id, ${uid}) OR is_list_member(list_id, ${uid}))`, ""),
      policy("list_items", "list_items: delete", "DELETE", `(is_list_owner(list_id, ${uid}) OR has_list_role(list_id, ${uid}, ${editors}))`, ""),
      policy("list_items", "list_items: insert", "INSERT", "", `((user_id = ${uid}) AND (is_list_owner(list_id, ${uid}) OR has_list_role(list_id, ${uid}, ${editors})))`),
      policy("list_items", "list_items: read", "SELECT", `(is_list_owner(list_id, ${uid}) OR is_list_member(list_id, ${uid}))`, ""),
      policy("list_items", "list_items: update", "UPDATE", `(is_list_owner(list_id, ${uid}) OR has_list_role(list_id, ${uid}, ${editors}))`, `(is_list_owner(list_id, ${uid}) OR has_list_role(list_id, ${uid}, ${editors}))`),
    ].sort());
    const added = [...after].filter(k => !before.has(k)).sort();
    const role = "(clearlist_tree_role(list_id) = ANY (ARRAY['owner'::text, 'editor'::text]))";
    assert.deepEqual(added.filter(k => k.startsWith("pol:")), [
      policy("grocery_lists", "grocery_lists: read", "SELECT", `((user_id = ${uid}) OR is_list_member(COALESCE(root_list_id, id), ${uid}))`, ""),
      policy("grocery_lists", "grocery_lists: update", "UPDATE", `((user_id = ${uid}) OR has_list_role(COALESCE(root_list_id, id), ${uid}, ${editors}))`,
        `((user_id = ${uid}) OR has_list_role(COALESCE(root_list_id, id), ${uid}, ${editors}))`),
      policy("list_activity", "list_activity: member insert", "INSERT", "", `((user_id = ${uid}) AND (clearlist_tree_role(list_id) IS NOT NULL))`),
      policy("list_activity", "list_activity: member read", "SELECT", "(clearlist_tree_role(list_id) IS NOT NULL)", ""),
      policy("list_items", "list_items: delete", "DELETE", role, ""),
      policy("list_items", "list_items: insert", "INSERT", "", `((user_id = ${uid}) AND ${role})`),
      policy("list_items", "list_items: read", "SELECT", "(clearlist_tree_role(list_id) IS NOT NULL)", ""),
      policy("list_items", "list_items: update", "UPDATE", role, role),
    ].sort());
    assert.deepEqual(added.filter(k => !/^(pol|con):/.test(k)), [
      "col:grocery_lists:layout:text", "col:grocery_lists:parent_list_id:uuid", "col:grocery_lists:root_list_id:uuid", "col:grocery_lists:sort_order_in_parent:integer",
      "col:list_items:booking_ref:text", "col:list_items:cost_minor:bigint", "col:list_items:currency:text", "col:list_items:day_date:date",
      "col:list_items:duration_minutes:integer", "col:list_items:end_at:timestamp with time zone", "col:list_items:place_address:text",
      "col:list_items:place_lat:double precision", "col:list_items:place_lng:double precision", "col:list_items:place_maps_id:text", "col:list_items:place_name:text",
      "col:list_items:place_tz:text", "col:list_items:start_at:timestamp with time zone", "col:list_items:travel_mode_to_next:text",
      // Definer helpers and guards with an empty search_path; clearlist_list_role is service-only, clearlist_tree_role
      // also authenticated's (policies run it as the caller); trigger functions keep only the default service_role grant.
      'fn:clearlist_list_role(uuid,uuid):true:{"search_path=\\"\\""}:{postgres=X/postgres,service_role=X/postgres}',
      'fn:clearlist_tree_role(uuid):true:{"search_path=\\"\\""}:{postgres=X/postgres,authenticated=X/postgres,service_role=X/postgres}',
      'fn:grocery_lists_tree_delete():false:{"search_path=\\"\\""}:{postgres=X/postgres,service_role=X/postgres}',
      'fn:grocery_lists_tree_guard():true:{"search_path=\\"\\""}:{postgres=X/postgres,service_role=X/postgres}',
      'fn:list_items_plan_times():false:{"search_path=\\"\\""}:{postgres=X/postgres,service_role=X/postgres}',
      'fn:list_shares_tree_root():true:{"search_path=\\"\\""}:{postgres=X/postgres,service_role=X/postgres}',
      "idx:grocery_lists:CREATE INDEX idx_grocery_lists_parent ON public.grocery_lists USING btree (parent_list_id) WHERE (parent_list_id IS NOT NULL)",
      "idx:grocery_lists:CREATE INDEX idx_grocery_lists_root ON public.grocery_lists USING btree (root_list_id) WHERE (root_list_id IS NOT NULL)",
      "trg:grocery_lists:CREATE TRIGGER grocery_lists_tree_delete AFTER UPDATE OF deleted_at ON public.grocery_lists FOR EACH ROW WHEN (((old.deleted_at IS NULL) AND (new.deleted_at IS NOT NULL))) EXECUTE FUNCTION grocery_lists_tree_delete()",
      "trg:grocery_lists:CREATE TRIGGER grocery_lists_tree_guard BEFORE INSERT OR UPDATE OF layout, parent_list_id, root_list_id, sort_order_in_parent ON public.grocery_lists FOR EACH ROW EXECUTE FUNCTION grocery_lists_tree_guard()",
      "trg:list_items:CREATE TRIGGER list_items_plan_times BEFORE INSERT OR UPDATE OF start_at, end_at, duration_minutes ON public.list_items FOR EACH ROW EXECUTE FUNCTION list_items_plan_times()",
      "trg:list_shares:CREATE TRIGGER list_shares_tree_root BEFORE INSERT OR UPDATE OF list_id ON public.list_shares FOR EACH ROW EXECUTE FUNCTION list_shares_tree_root()",
      "trg:share_invites:CREATE TRIGGER share_invites_tree_root BEFORE INSERT OR UPDATE OF list_id ON public.share_invites FOR EACH ROW EXECUTE FUNCTION list_shares_tree_root()",
    ]);
    assert.deepEqual(added.filter(k => k.startsWith("con:")).map(k => k.split(":").slice(0, 3).join(":")), [
      "con:grocery_lists:grocery_lists_layout_format", "con:grocery_lists:grocery_lists_parent_fk", "con:grocery_lists:grocery_lists_root_fk",
      "con:grocery_lists:grocery_lists_sort_order_in_parent_range", "con:grocery_lists:grocery_lists_tree_shape",
      "con:list_items:list_items_booking_ref_format", "con:list_items:list_items_cost_pair", "con:list_items:list_items_cost_range",
      "con:list_items:list_items_currency_format", "con:list_items:list_items_day_date_range", "con:list_items:list_items_duration_range",
      "con:list_items:list_items_end_at_finite", "con:list_items:list_items_place_address_length", "con:list_items:list_items_place_complete",
      "con:list_items:list_items_place_lat_range", "con:list_items:list_items_place_lng_range", "con:list_items:list_items_place_maps_id_format",
      "con:list_items:list_items_place_name_length", "con:list_items:list_items_place_tz_format", "con:list_items:list_items_start_at_finite",
      "con:list_items:list_items_travel_mode_format",
    ]);
    // The item place CHECKs are grocery_lists' (20261107140000), word for word but the column owner.
    for (const part of ["place_address_length", "place_complete", "place_lat_range", "place_lng_range", "place_maps_id_format", "place_name_length", "place_tz_format"]) {
      const def = (prefix, keys) => [...keys].find(k => k.startsWith(`con:${prefix}:${prefix}_${part}:`)).split(":").slice(3).join(":");
      assert.equal(def("list_items", after), def("grocery_lists", after), part);
    }
    // Function bodies replaced: exactly the three that now resolve the root (signatures, security and grants unchanged, as above).
    assert.deepEqual(Object.keys(afterBodies).filter(fn => beforeBodies[fn] !== undefined && beforeBodies[fn] !== afterBodies[fn]).sort(),
      ["clearlist_prepare_list_notification(uuid,uuid,text,uuid[])", "list_items_assignee()", "list_shares_release_assignments()"]);
    // Table-wide grants reach the new columns (RLS and the guard decide who writes).
    for (const [table, columns] of [["grocery_lists", ["layout", "parent_list_id", "root_list_id", "sort_order_in_parent"]], ["list_items", PLAN_COLUMNS]]) {
      for (const column of columns) {
        for (const priv of ["SELECT", "INSERT", "UPDATE"]) {
          assert.equal((await db.query("SELECT has_column_privilege('authenticated', $1, $2, $3) AS ok", [`public.${table}`, column, priv])).rows[0].ok, true, `${priv} ${column}`);
        }
      }
    }
  } finally { await db.close(); }
});
