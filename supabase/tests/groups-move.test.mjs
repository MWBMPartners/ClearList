import assert from "node:assert/strict";
import test from "node:test";
import {
  A, ADMINS_ONLY, B, b1, B2, BILL, G, GA, GE, groupsFixture, id, INVALID, LE, M, NOT_ON_LIST, O, OWNER_ONLY, P, Q, R, refused, S, X,
} from "./groups-fixture.mjs";

// Moving lists in and out of groups (docs/groups/DESIGN.md D13-D17, §6.4; 20261219100000_list_groups).

const add = (f, uid, group, list) => f.call(uid, "clearlist_group_add_list", { p_group: group, p_list: list });
const remove = (f, uid, list) => f.call(uid, "clearlist_group_remove_list", { p_list: list });
const shares = async (f, list) => Object.fromEntries((await f.db.query("SELECT user_id, role FROM list_shares WHERE list_id=$1", [list])).rows.map(r => [r.user_id, r.role]));
const reads = async (f, uid, list) => (await f.attempt(uid, "SELECT id FROM grocery_lists WHERE id=$1", [list])).rows.length === 1;
const TREE = "clearlist_tree: ";

test("the owner moves a list in: its shares stay, the group's members gain it, its rules follow the group", async () => {
  const f = await groupsFixture();
  try {
    assert.equal(await reads(f, GE, Q), false);
    const r = await add(f, O, G, Q);
    assert.deepEqual(r.data, { groupId: G, listId: Q, ownerId: O, moved: true });
    assert.equal((await f.row("grocery_lists", Q, "group_id")).group_id, G);
    for (const uid of [GA, GE, B2]) assert.equal(await reads(f, uid, Q), true, uid);
    assert.equal(await reads(f, LE, Q), false);
    // Again: nothing changes.
    assert.deepEqual((await add(f, O, G, Q)).data, { groupId: G, listId: Q, ownerId: O, moved: false });
    // P keeps its own members (Gene editor, Leo viewer) inside the group; a personal list gets no membership.
    assert.equal((await f.service("DELETE FROM bills WHERE list_id=$1 RETURNING id", [P])).length, 0);
    assert.equal((await add(f, O, G, P)).data.moved, true);
    assert.deepEqual(await shares(f, P), { [O]: "owner", [GE]: "editor", [LE]: "viewer" });
    assert.deepEqual(await shares(f, Q), {});
    // Leo, a list-only viewer of P, doesn't see the group; Gene's role on P is the higher of the two (editor).
    assert.equal((await f.call(LE, "clearlist_list_members", { p_list: P })).data.groupId, null);
    assert.equal((await f.attempt(GE, "SELECT public.clearlist_tree_role($1) AS r", [P])).rows[0].r, "editor");
  } finally { await f.db.close(); }
});

test("an admin moves their own list in: it goes to the group's owner, their row becomes an editor's, its invites are revoked", async () => {
  const f = await groupsFixture();
  try {
    await f.db.query("INSERT INTO share_invites(list_id,invited_by,role,token,expires_at) VALUES ($1,$2,'editor','gails-link',now() + interval '6 days')", [M, GA]);
    const r = await add(f, GA, G, M);
    assert.deepEqual(r.data, { groupId: G, listId: M, ownerId: O, moved: true });
    assert.deepEqual(await f.row("grocery_lists", M, "user_id, group_id"), { user_id: O, group_id: G });
    assert.deepEqual(await shares(f, M), { [O]: "owner", [GA]: "editor", [LE]: "editor" });
    assert.ok((await f.db.query("SELECT revoked_at FROM share_invites WHERE list_id=$1", [M])).rows.every(i => i.revoked_at !== null));
    // Gail keeps her power through the group: she manages M's members and removes items there.
    assert.equal((await f.call(GA, "clearlist_list_members", { p_list: M })).data.canManageMembers, true);
    // Leo kept his own membership; his invite link is dead ("revoked").
    assert.deepEqual((await f.call(X, "accept_invite", { p_token: "gails-link" })).data, { error: "This invite has been revoked" });
    // A personal list of an admin: handed over with no membership created.
    const gailsOwn = id(298);
    await f.db.query("INSERT INTO grocery_lists(id,user_id,name) VALUES ($1,$2,'Gail personal')", [gailsOwn, GA]);
    assert.equal((await add(f, GA, G, gailsOwn)).data.ownerId, O);
    assert.deepEqual(await shares(f, gailsOwn), {});
    assert.equal((await f.row("grocery_lists", gailsOwn, "user_id")).user_id, O);
  } finally { await f.db.close(); }
});

test("who may move a list in: the list's owner, who is the group's owner or admin", async () => {
  const f = await groupsFixture();
  try {
    const genes = id(297);
    await f.db.query("INSERT INTO grocery_lists(id,user_id,name) VALUES ($1,$2,'Gene''s')", [genes, GE]);
    refused(assert, await add(f, GE, G, genes), "42501", ADMINS_ONLY, "not_admin");
    refused(assert, await add(f, GE, G, P), "42501", OWNER_ONLY, "owner_only");
    refused(assert, await add(f, LE, G, M), "42501", OWNER_ONLY, "owner_only");
    refused(assert, await add(f, X, G, P), "42501", NOT_ON_LIST, "forbidden");
    refused(assert, await add(f, LE, G, A), "42501", OWNER_ONLY, "owner_only");
    // Leo owns nothing in G and isn't on G.
    const leos = id(296);
    await f.db.query("INSERT INTO grocery_lists(id,user_id,name) VALUES ($1,$2,'Leo''s')", [leos, LE]);
    refused(assert, await add(f, LE, G, leos), "42501", NOT_ON_LIST, "forbidden");
    refused(assert, await add(f, O, null, Q), "22023", INVALID, "invalid_request");
    refused(assert, await add(f, null, G, Q), "42501", /permission denied/);
    assert.equal((await f.row("grocery_lists", genes, "group_id")).group_id, null);
  } finally { await f.db.close(); }
});

test("every refusal of D13: trip, stop, group, children, other group, not a group, bills, deleted, missing group, full at 50", async () => {
  const f = await groupsFixture();
  try {
    const G2 = id(290), T2 = id(291), T2S = id(292);
    await f.db.query(`INSERT INTO grocery_lists(id,user_id,name,layout) VALUES ($1,$2,'Work','group'),($3,$2,'Old trip','itinerary')`, [G2, O, T2]);
    await f.db.query("INSERT INTO grocery_lists(id,user_id,name,layout,parent_list_id,sort_order_in_parent,deleted_at) VALUES ($1,$2,'Gone stop','itinerary',$3,0,now())", [T2S, O, T2]);
    await f.db.query("UPDATE grocery_lists SET layout = NULL WHERE id=$1", [T2]);
    const tree = hint => [new RegExp(`^${TREE}`), hint];
    refused(assert, await add(f, O, G, R), "23514", ...tree("in_group"));
    refused(assert, await add(f, O, G, S), "23514", ...tree("in_group"));
    refused(assert, await add(f, O, G, G2), "23514", ...tree("group_top_level"));
    refused(assert, await add(f, O, G, T2), "23514", ...tree("has_children"));
    refused(assert, await add(f, O, G2, A), "23514", ...tree("in_other_group"));
    // Into someone else's group, where Olive is an admin: refused before any handover could take A out of G.
    const G3 = id(293);
    await f.db.query("INSERT INTO grocery_lists(id,user_id,name,layout) VALUES ($1,$2,'Gail''s group','group')", [G3, GA]);
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'owner','Gail'),($1,$3,'editor','Olive')", [G3, GA, O]);
    await f.db.query("INSERT INTO trip_admins(trip_id,user_id,granted_by) VALUES ($1,$2,$3)", [G3, O, GA]);
    refused(assert, await add(f, O, G3, A), "23514", ...tree("in_other_group"));
    assert.deepEqual(await f.row("grocery_lists", A, "user_id, group_id"), { user_id: O, group_id: G });
    refused(assert, await add(f, O, A, Q), "23514", ...tree("not_a_group"));
    // Bills (live or deleted) pin a list: bill access follows list access.
    await f.db.query("INSERT INTO bills(id,list_id,created_by,source,currency,merchant,deleted_at) VALUES (gen_random_uuid(),$1,$2,'manual','GBP','Old',now())", [P, O]);
    refused(assert, await add(f, O, G, P), "23514", ...tree("has_bills"));
    // Deleted list; deleted group.
    await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [Q]);
    refused(assert, await add(f, O, G, Q), "23514", ...tree("deleted"));
    await f.db.query("UPDATE grocery_lists SET deleted_at = NULL WHERE id=$1", [Q]);
    await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [G2]);
    refused(assert, await add(f, O, G2, Q), "23514", ...tree("group_missing"));
    // Full: 50 live lists (A, B and 48 more); a deleted one doesn't count.
    await f.db.query(`INSERT INTO grocery_lists(user_id,name,group_id) SELECT $1, 'Filler ' || i, $2 FROM generate_series(1, 48) i`, [O, G]);
    refused(assert, await add(f, O, G, Q), "23514", ...tree("too_many"));
    await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [B]);
    assert.equal((await add(f, O, G, Q)).data.moved, true);
    // Nothing a refusal touched moved.
    assert.deepEqual((await f.db.query("SELECT id FROM grocery_lists WHERE group_id=$1 AND id = ANY($2)", [G, [R, S, G2, T2, P]])).rows, []);
  } finally { await f.db.close(); }
});

test("moving out: admins only; group-only members lose the list with their assignments and RSVPs; bills keep it in", async () => {
  const f = await groupsFixture();
  try {
    assert.equal((await add(f, GA, G, M)).data.moved, true);
    const item = await f.item(M, O, "Paint");
    const item2 = await f.item(M, O, "Brushes");
    await f.db.query("UPDATE list_items SET assignee_id=$2, assignee_name='Gene' WHERE id=$1", [item, GE]);
    await f.db.query("UPDATE list_items SET assignee_id=$2, assignee_name='Leo' WHERE id=$1", [item2, LE]);
    await f.db.query("INSERT INTO list_rsvps(list_id,user_id,status) VALUES ($1,$2,'going'),($1,$3,'maybe')", [M, GE, LE]);
    refused(assert, await remove(f, GE, M), "42501", ADMINS_ONLY, "not_admin");
    refused(assert, await remove(f, LE, M), "42501", ADMINS_ONLY, "not_admin");
    refused(assert, await remove(f, X, M), "42501", NOT_ON_LIST, "forbidden");
    const r = await remove(f, GA, M);
    assert.deepEqual(r.data, { groupId: G, listId: M, ownerId: O, moved: true });
    // Gail kept her own (editor) membership of M; it isn't in a group now.
    assert.deepEqual((await remove(f, GA, M)).data, { groupId: null, listId: M, ownerId: O, moved: false });
    // Gene reached M only through the group: his assignment and RSVP go; Leo's stay.
    assert.deepEqual(await f.row("list_items", item, "assignee_id, assignee_name"), { assignee_id: null, assignee_name: null });
    assert.deepEqual(await f.row("list_items", item2, "assignee_id"), { assignee_id: LE });
    assert.deepEqual((await f.db.query("SELECT user_id FROM list_rsvps WHERE list_id=$1", [M])).rows, [{ user_id: LE }]);
    assert.equal(await reads(f, GE, M), false);
    assert.equal(await reads(f, GA, M), true);   // Gail kept her own membership (an editor's)
    assert.equal(await reads(f, LE, M), true);
    // A has a bill: it stays.
    refused(assert, await remove(f, O, A), "23514", /^clearlist_tree: /, "has_bills");
    // So does an owner's direct write.
    refused(assert, await f.attempt(O, "UPDATE grocery_lists SET group_id = NULL WHERE id=$1", [A]), "23514", /^clearlist_tree: /, "has_bills");
    assert.equal((await f.row("grocery_lists", A, "group_id")).group_id, G);
    assert.equal((await f.row("bills", BILL, "list_id")).list_id, A);
  } finally { await f.db.close(); }
});

test("the owner's direct writes (personal groups, D15) and the backup's batches, groups first", async () => {
  const f = await groupsFixture();
  try {
    // PATCH group_id in and out.
    assert.deepEqual((await f.attempt(O, "UPDATE grocery_lists SET group_id=$2 WHERE id=$1 RETURNING group_id", [Q, G])).rows, [{ group_id: G }]);
    assert.deepEqual((await f.attempt(O, "UPDATE grocery_lists SET group_id=NULL WHERE id=$1 RETURNING group_id", [Q])).rows, [{ group_id: null }]);
    // Someone else's write keeps group_id, without an error.
    assert.deepEqual((await f.attempt(GE, "UPDATE grocery_lists SET group_id=NULL, name='Shopping' WHERE id=$1 RETURNING group_id, name", [A])).rows,
      [{ group_id: G, name: "Shopping" }]);
    // The personal backup (§8): sole-writer rows with the structure group, the group before its list.
    const PG = id(280), PL = id(281);
    const row = (rid, name, layout, group) => ({ id: rid, user_id: O, name, layout, parent_list_id: null, root_list_id: null, sort_order_in_parent: null, group_id: group });
    const upsert = rows => {
      const cols = Object.keys(rows[0]);
      const values = rows.map((_, r) => `(${cols.map((__, c) => `$${r * cols.length + c + 1}`).join(",")})`).join(",");
      return f.attempt(O, `INSERT INTO grocery_lists(${cols.join(",")}) VALUES ${values}
        ON CONFLICT (id) DO UPDATE SET ${cols.filter(c => c !== "id").map(c => `${c} = EXCLUDED.${c}`).join(", ")}`, rows.flatMap(r => Object.values(r)));
    };
    // A list before its group in one batch: the group doesn't exist yet when the list's row is checked.
    refused(assert, await upsert([row(PL, "Packing", null, PG), row(PG, "Holiday", "group", null)]), "23514", /^clearlist_tree: /, "not_a_group");
    assert.equal((await upsert([row(PG, "Holiday", "group", null), row(PL, "Packing", null, PG)])).ok, true);
    assert.deepEqual(await f.row("grocery_lists", PL, "group_id"), { group_id: PG });
    // Re-sent unchanged, and again as an older app would (no group_id key): the group stays.
    assert.equal((await upsert([row(PG, "Holiday", "group", null), row(PL, "Packing", null, PG)])).ok, true);
    const { group_id: _, ...old } = row(PL, "Packing", null, PG);
    assert.equal((await upsert([old])).ok, true);
    assert.deepEqual(await f.row("grocery_lists", PL, "group_id"), { group_id: PG });
    // A group can't stop being one while it has lists; an empty one can.
    await f.attempt(O, "UPDATE grocery_lists SET layout = NULL WHERE id=$1", [PG]);
    assert.equal((await f.row("grocery_lists", PG, "layout")).layout, "group");
    // Owner mismatch and missing groups.
    refused(assert, await f.attempt(GA, "INSERT INTO grocery_lists(user_id,name,group_id) VALUES ($1,'Mine',$2)", [GA, G]), "23514", /^clearlist_tree: /, "other_owner");
    refused(assert, await f.attempt(O, "UPDATE grocery_lists SET group_id=$2 WHERE id=$1", [Q, A]), "23514", /^clearlist_tree: /, "not_a_group");
  } finally { await f.db.close(); }
});

test("deleting a group keeps its lists (they leave it); deleting them first deletes them; archiving keeps the rows (D16, D17)", async () => {
  const f = await groupsFixture();
  try {
    // Archive: the group root only.
    await f.attempt(O, "UPDATE grocery_lists SET is_archived = true WHERE id=$1", [G]);
    assert.deepEqual((await f.db.query("SELECT id, is_archived, group_id FROM grocery_lists WHERE id = ANY($1) ORDER BY id", [[A, B]])).rows,
      [{ id: A, is_archived: false, group_id: G }, { id: B, is_archived: false, group_id: G }]);
    // Only the owner archives or deletes it.
    await f.attempt(GA, "UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [G]);
    assert.equal((await f.row("grocery_lists", G, "deleted_at")).deleted_at, null);
    // "Delete group and its lists": the app deletes each list first (and its items, §5.10), then the group.
    await f.attempt(O, "UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [B]);
    await f.attempt(O, "UPDATE list_items SET deleted_at = now() WHERE list_id=$1 AND deleted_at IS NULL", [B]);
    await f.attempt(O, "UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [G]);
    // A survives as Olive's top-level list with its own members; B stays deleted, still naming the group.
    assert.deepEqual(await f.row("grocery_lists", A, "group_id, deleted_at"), { group_id: null, deleted_at: null });
    assert.equal((await f.row("grocery_lists", B, "group_id")).group_id, G);
    assert.ok((await f.row("grocery_lists", B, "deleted_at")).deleted_at);
    assert.equal((await f.row("list_items", b1, "removed_kind")).removed_kind, "removed");
    // Group-only members lost A; its own members kept it.
    assert.equal(await reads(f, GE, A), false);
    assert.equal(await reads(f, LE, A), true);
    // Moving into a deleted group is refused; a list a device created there offline is kept, outside the group.
    refused(assert, await add(f, O, G, Q), "23514", /^clearlist_tree: /, "group_missing");
    refused(assert, await f.attempt(O, "UPDATE grocery_lists SET group_id=$2 WHERE id=$1", [Q, G]), "23514", /^clearlist_tree: /, "group_missing");
    const offline = id(295);
    assert.deepEqual((await f.attempt(O, "INSERT INTO grocery_lists(id,user_id,name,group_id) VALUES ($1,$2,'Offline',$3) RETURNING group_id", [offline, O, G])).rows,
      [{ group_id: null }]);
  } finally { await f.db.close(); }
});
