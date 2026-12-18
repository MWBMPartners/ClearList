import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import {
  DRAFT, EB, editor, id, INV, INVALID_MEMBERS, L, membersFixture, NOT_ON_LIST, owner, OWNER_ONLY, P, p1, p2, pending, pR, pT, R, RB, refused,
  S1, S2, SB, ST, stranger, T1, TRIP_LISTS, tripAdmin, viewer,
} from "./members-fixture.mjs";

// Leaving, ownership transfer and succession (20261217120000_membership_succession;
// contract android/docs/API_CONTRACT.md §2.3, §3.33-§3.35). Olive owns trip R
// (stops S1, S2, sub-stop T1) with Eddie (editor, joined 2 January), Vera
// (viewer, 3 January), Pat (admin since 15 January, account being deleted) and
// Ada (joined 5 January, admin since 1 February); plain list L with Eddie and
// Vera; personal trip P. See members-fixture.mjs for the bills, invites,
// consents and votes.

const tree = f => f.db.query(`SELECT id, user_id, name, layout, parent_list_id, root_list_id, sort_order_in_parent, is_archived, archive_reason,
  is_pinned, deleted_at, updated_at FROM grocery_lists WHERE id = ANY($1) ORDER BY id`, [TRIP_LISTS]).then(r => r.rows);
const bump = () => new Promise(resolve => setTimeout(resolve, 5));

test("the owner leaves a trip: the delegated admin with the earliest active grant takes over the whole tree at once", async () => {
  const f = await membersFixture();
  try {
    const before = await tree(f);
    const items = (await f.db.query("SELECT id, user_id, added_by FROM list_items WHERE id = ANY($1) ORDER BY id", [[pR, p1, p2, pT]])).rows;
    await bump();
    // Pat's grant is older, but his account is being deleted: Ada is next.
    assert.equal((await f.members(owner)).data.successorId, tripAdmin);
    const r = await f.leave(owner);
    assert.deepEqual(r.data, { listId: R, left: true, newOwnerId: tripAdmin });
    // Root, stops and sub-stop: one owner, the shape and filing as they were, updated_at bumped for every delta pull.
    const after = await tree(f);
    for (const [i, row] of after.entries()) {
      assert.equal(row.user_id, tripAdmin, row.id);
      const { user_id: _u, updated_at: was, ...rest } = before[i];
      const { user_id: _v, updated_at: now, ...same } = row;
      assert.deepEqual(same, rest, row.id);
      assert.ok(now > was, row.id);
    }
    assert.deepEqual(await f.roles(), { [editor]: "editor", [viewer]: "viewer", [pending]: "editor", [tripAdmin]: "owner" });
    // The owner needs no grant; Pat keeps his (it counts once his deletion is cancelled, or goes with his account).
    assert.deepEqual(await f.grants(), [`${pending}|${owner}`]);
    // Only the usable link is revoked; used, expired and already revoked ones are left as they were.
    assert.deepEqual(await f.invites(), { [INV.usable]: `revoked|${owner}`, [INV.used]: `open|${owner}`, [INV.expired]: `open|${owner}`,
      [INV.revoked]: `revoked|${owner}` });
    assert.equal((await f.row("share_invites", INV.revoked, "revoked_at")).revoked_at.toISOString(), "2026-12-01T00:00:00.000Z");
    assert.deepEqual((await f.as(stranger, "SELECT accept_invite('usable-link') AS r"))[0].r, { error: "This invite has been revoked" });
    // The leaver's consent, plan votes and AI votes go, as any leaver's; Ada's stay.
    assert.deepEqual(await f.consents(), [tripAdmin]);
    assert.deepEqual((await f.db.query("SELECT user_id FROM plan_votes")).rows.map(v => v.user_id), [editor]);
    assert.deepEqual((await f.db.query("SELECT user_id FROM trip_ai_votes WHERE suggestion_id=$1", [DRAFT])).rows.map(v => v.user_id), [tripAdmin]);
    // "Olive left the list", then "Ada is now the owner".
    assert.deepEqual(await f.feed(), [["left", owner, null], ["became_owner", tripAdmin, "Ada"]]);
    // Items keep their author.
    assert.deepEqual((await f.db.query("SELECT id, user_id, added_by FROM list_items WHERE id = ANY($1) ORDER BY id", [[pR, p1, p2, pT]])).rows, items);
    // Ada is the owner everywhere the apps look; Olive sees nothing of the trip.
    const ai = (await f.state(tripAdmin)).data;
    assert.deepEqual([ai.isOwner, ai.canManage, ai.ownerId, ai.adminIds], [true, true, tripAdmin, []]);
    assert.equal(await f.manager(R, owner), false);
    assert.deepEqual(await f.visible(owner, "grocery_lists"), [P, id(61), L].sort());
    refused(assert, await f.members(owner), "42501", NOT_ON_LIST, "forbidden");
    const mine = (await f.members(tripAdmin)).data;
    assert.deepEqual([mine.myRole, mine.canTransfer, mine.canManageAdmins, mine.successorId], ["owner", true, true, editor]);
  } finally { await f.db.close(); }
});

test("bills, settlements and recurring bills follow the owner", async () => {
  const f = await membersFixture();
  try {
    const managers = async () => {
      const out = {};
      for (const [name, uid] of [["olive", owner], ["ada", tripAdmin]]) {
        out[name] = [await f.serviceCall("clearlist_bill_manager", { p_bill: SB, p_user: uid }),
          await f.serviceCall("clearlist_bill_manager", { p_bill: EB, p_user: uid }),
          (await f.as(uid, "SELECT clearlist_manages_recurrence($1) AS m", [RB]))[0].m];
      }
      return out;
    };
    assert.deepEqual(await managers(), { olive: [true, true, true], ada: [false, false, false] });
    assert.equal((await f.leave(owner)).data.newOwnerId, tripAdmin);
    assert.deepEqual(await managers(), { olive: [false, false, false], ada: [true, true, true] });
    // The owner's powers: edit Eddie's bill, undo a confirmed settlement between others; Olive's are gone.
    assert.deepEqual(await f.as(owner, "UPDATE bills SET merchant='Olive' WHERE id=$1 RETURNING id", [EB]), []);
    assert.deepEqual(await f.as(owner, "UPDATE bill_settlements SET deleted_at=now() WHERE id=$1 RETURNING id", [ST]), []);
    assert.equal((await f.as(tripAdmin, "UPDATE bills SET merchant='Gelateria' WHERE id=$1 RETURNING id", [EB])).length, 1);
    assert.equal((await f.as(tripAdmin, "UPDATE bill_settlements SET deleted_at=now() WHERE id=$1 RETURNING id", [ST])).length, 1);
    // New bills on the trip: the new owner's are accepted, the old owner's refused.
    await f.as(tripAdmin, "INSERT INTO bills(id,list_id,created_by,currency) VALUES ($1,$2,$3,'EUR')", [id(110), S2, tripAdmin]);
    await assert.rejects(f.as(owner, "INSERT INTO bills(id,list_id,created_by,currency) VALUES ($1,$2,$3,'EUR')", [id(111), S2, owner]),
      f.refusal("42501"));
    // A transfer keeps the previous owner's own bills theirs (creator) and gives the new owner the rest.
    assert.equal((await f.transfer(tripAdmin, editor)).ok, true);
    assert.equal(await f.serviceCall("clearlist_bill_manager", { p_bill: id(110), p_user: tripAdmin }), true);
    assert.equal(await f.serviceCall("clearlist_bill_manager", { p_bill: SB, p_user: tripAdmin }), false);
    assert.equal(await f.serviceCall("clearlist_bill_manager", { p_bill: SB, p_user: editor }), true);
  } finally { await f.db.close(); }
});

test("tree shaping follows the owner: the new one adds and moves stops, the old one is refused", async () => {
  const f = await membersFixture();
  try {
    assert.equal((await f.transfer(owner, viewer)).ok, true);
    const naples = id(120);
    await f.as(viewer, "INSERT INTO grocery_lists(id,user_id,name,layout,parent_list_id,sort_order_in_parent,is_archived,archive_reason) VALUES ($1,$2,'Naples','itinerary',$3,2,true,'In a trip')",
      [naples, viewer, R]);
    assert.equal((await f.row("grocery_lists", naples, "root_list_id")).root_list_id, R);
    await f.as(viewer, "UPDATE grocery_lists SET parent_list_id=$2 WHERE id=$1", [T1, S2]);
    assert.equal((await f.row("grocery_lists", T1, "parent_list_id")).parent_list_id, S2);
    // Olive (an editor and admin now) can't add a stop, and her shape writes are kept out.
    await assert.rejects(f.as(owner, "INSERT INTO grocery_lists(id,user_id,name,layout,parent_list_id,sort_order_in_parent) VALUES ($1,$2,'Capri','itinerary',$3,3)",
      [id(121), owner, R]), f.refusal("23514", undefined, "other_owner"));
    await f.as(owner, "UPDATE grocery_lists SET parent_list_id=$2 WHERE id=$1", [T1, S1]);
    assert.equal((await f.row("grocery_lists", T1, "parent_list_id")).parent_list_id, S2);
    // Deleting a stop is the owner's too (deleted_at is owner-only).
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [naples]);
    assert.equal((await f.row("grocery_lists", naples, "deleted_at")).deleted_at, null);
  } finally { await f.db.close(); }
});

test("without an active admin, the member who joined first takes over (a viewer becomes the owner); ties go to the lower user id", async () => {
  const f = await membersFixture();
  try {
    // Grant ties, then join ties, decided by user id (checked in rolled-back transactions).
    await f.tx(async () => {
      await f.db.query("UPDATE trip_admins SET granted_at='2026-03-01T00:00:00Z' WHERE trip_id=$1", [R]);
      await f.db.query("INSERT INTO trip_admins(trip_id,user_id,granted_at) VALUES ($1,$2,'2026-03-01T00:00:00Z')", [R, editor]);
      assert.equal((await f.members(viewer)).data.successorId, editor);
    });
    await f.tx(async () => {
      await f.db.query("UPDATE list_shares SET joined_at='2026-01-02T00:00:00Z' WHERE list_id=$1 AND user_id=$2", [L, viewer]);
      assert.equal((await f.members(viewer, L)).data.successorId, editor);
    });
    // Ada steps down: Pat is the only admin left and his account is being deleted, so Eddie, who joined first.
    assert.equal((await f.setAdmin(tripAdmin, tripAdmin, false)).ok, true);
    assert.equal((await f.members(viewer)).data.successorId, editor);
    assert.deepEqual((await f.leave(owner)).data, { listId: R, left: true, newOwnerId: editor });
    assert.equal((await f.roles())[editor], "owner");
    // On the plain list Vera joined first this time: a viewer becomes the owner, with the owner's role.
    await f.db.query("UPDATE list_shares SET joined_at='2025-12-31T00:00:00Z' WHERE list_id=$1 AND user_id=$2", [L, viewer]);
    assert.deepEqual((await f.leave(owner, L)).data, { listId: L, left: true, newOwnerId: viewer });
    assert.deepEqual(await f.roles(L), { [editor]: "editor", [viewer]: "owner" });
    assert.equal((await f.row("grocery_lists", L, "user_id")).user_id, viewer);
    assert.deepEqual(await f.invites(L), { [INV.plain]: `revoked|${owner}` });
    assert.deepEqual(await f.feed(L), [["left", owner, null], ["became_owner", viewer, "Vera"]]);
    // A plain list never gets admin grants.
    assert.deepEqual((await f.db.query("SELECT * FROM trip_admins WHERE trip_id=$1", [L])).rows, []);
    // Vera, owner now, adds items and manages members as an owner does.
    await f.as(viewer, "INSERT INTO list_items(list_id,user_id,name) VALUES ($1,$2,'Milk')", [L, viewer]);
    assert.equal((await f.setRole(viewer, editor, "viewer", L)).ok, true);
  } finally { await f.db.close(); }
});

test("the owner can't leave with nobody to take over, or a deleted list; nothing changes", async () => {
  const f = await membersFixture();
  try {
    const before = await f.world();
    refused(assert, await f.leave(owner, P), "23514", "clearlist_members: nobody else can take over", "sole_member");
    // Only someone whose account is being deleted is left on the list.
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id IN ($2,$3)", [L, editor, viewer]);
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role) VALUES ($1,$2,'editor')", [L, pending]);
    const alone = await f.world();
    refused(assert, await f.leave(owner, L), "23514", undefined, "sole_member");
    assert.deepEqual(await f.world(), alone);
    assert.equal((await f.members(owner, L)).data.successorId, null);
    // A deleted trip.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [R]);
    refused(assert, await f.leave(owner), "23514", "clearlist_members: the list was deleted", "deleted");
    assert.deepEqual((await f.world()).shares.filter(s => s.startsWith(R)), before.shares.filter(s => s.startsWith(R)));
  } finally { await f.db.close(); }
});

test("members, viewers and admins leave with their grant, consent and votes; leaving again, or a list you aren't on, answers left: false", async () => {
  const f = await membersFixture();
  try {
    assert.deepEqual((await f.leave(tripAdmin)).data, { listId: R, left: true, newOwnerId: null });
    assert.deepEqual(await f.grants(), [`${pending}|${owner}`]);
    assert.deepEqual(await f.consents(), [owner]);
    assert.deepEqual((await f.db.query("SELECT user_id FROM trip_ai_votes")).rows.map(v => v.user_id), [owner]);
    // Through a stop: memberships are the trip's.
    assert.deepEqual((await f.leave(viewer, T1)).data, { listId: R, left: true, newOwnerId: null });
    assert.deepEqual((await f.leave(editor, L)).data, { listId: L, left: true, newOwnerId: null });
    assert.deepEqual(await f.roles(), { [owner]: "owner", [editor]: "editor", [pending]: "editor" });
    assert.deepEqual(await f.feed(), [["left", tripAdmin, null], ["left", viewer, null]]);
    // Again, and from people who aren't on it, any id: nothing changes and nothing is revealed.
    const now = await f.world();
    assert.deepEqual((await f.leave(tripAdmin)).data, { listId: R, left: false, newOwnerId: null });
    assert.deepEqual((await f.leave(viewer, S1)).data, { listId: S1, left: false, newOwnerId: null });
    const nowhere = randomUUID();
    for (const list of [R, L, P, nowhere]) assert.deepEqual((await f.leave(stranger, list)).data, { listId: list, left: false, newOwnerId: null });
    refused(assert, await f.leave(pending), "42501", NOT_ON_LIST, "account_unavailable");
    refused(assert, await f.leave(null), "42501", /permission denied/);
    refused(assert, await f.leave(editor, null), "22023", INVALID_MEMBERS, "invalid_request");
    assert.deepEqual(await f.world(), now);
    // A member of a deleted list can still leave it (an app cleaning up).
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [R]);
    assert.equal((await f.leave(editor)).data.left, true);
  } finally { await f.db.close(); }
});

test("transfer: the tree, memberships, admins and invites move at once; the previous owner stays an editor and a delegated admin", async () => {
  const f = await membersFixture();
  try {
    const r = await f.transfer(owner, viewer);
    assert.equal(r.ok, true, JSON.stringify(r));
    assert.deepEqual(Object.values(await f.owners()), [viewer, viewer, viewer, viewer]);
    assert.deepEqual(await f.roles(), { [owner]: "editor", [editor]: "editor", [viewer]: "owner", [pending]: "editor", [tripAdmin]: "editor" });
    // Olive becomes an admin (granted by the new owner); Ada and Pat keep theirs; every consent and vote stays.
    assert.deepEqual(await f.grants(), [`${owner}|${viewer}`, `${pending}|${owner}`, `${tripAdmin}|${owner}`].sort());
    assert.deepEqual(await f.consents(), [owner, tripAdmin]);
    assert.deepEqual((await f.db.query("SELECT user_id FROM plan_votes ORDER BY 1")).rows.map(v => v.user_id), [owner, editor]);
    assert.deepEqual(await f.invites(), { [INV.usable]: `revoked|${owner}`, [INV.used]: `open|${owner}`, [INV.expired]: `open|${owner}`,
      [INV.revoked]: `revoked|${owner}` });
    assert.deepEqual(await f.feed(), [["owner_changed", owner, "Vera"]]);
    for (const uid of [owner, viewer, tripAdmin]) assert.equal(await f.manager(R, uid), true, uid);
    // The reply is Olive's view now.
    assert.deepEqual([r.data.ownerId, r.data.myRole, r.data.canManageMembers, r.data.canManageAdmins, r.data.canTransfer, r.data.successorId],
      [viewer, "editor", true, false, false, tripAdmin]);
    // Olive's admin tenure starts now: Ada, appointed in February, would take over first.
    assert.equal(r.data.members.find(m => m.userId === owner).isAdmin, true);

    // Old links are dead; the new owner's work, and a new member joins.
    assert.deepEqual((await f.as(stranger, "SELECT accept_invite('usable-link') AS r"))[0].r, { error: "This invite has been revoked" });
    await f.as(viewer, "INSERT INTO share_invites(list_id,invited_by,role,token) VALUES ($1,$2,'viewer','veras-link')", [R, viewer]);
    assert.equal((await f.as(stranger, "SELECT accept_invite('veras-link') AS r"))[0].r.success, true);

    // Olive, a delegated admin now: she manages editors and viewers, not admins, and can't appoint or transfer.
    assert.equal((await f.setRole(owner, stranger, "editor")).ok, true);
    refused(assert, await f.setRole(owner, tripAdmin, "viewer"), "42501", OWNER_ONLY, "owner_only");
    refused(assert, await f.setAdmin(owner, editor, true), "42501", OWNER_ONLY, "owner_only");
    refused(assert, await f.transfer(owner, owner), "42501", OWNER_ONLY, "owner_only");
    refused(assert, await f.transfer(owner, editor), "42501", OWNER_ONLY, "owner_only");
    // Vera hands it back: Olive is the owner again (her grant goes), Vera stays as an admin.
    assert.equal((await f.transfer(viewer, owner)).ok, true);
    assert.deepEqual(await f.grants(), [`${pending}|${owner}`, `${tripAdmin}|${owner}`, `${viewer}|${owner}`].sort());
    assert.deepEqual((await f.roles())[viewer], "editor");
    assert.deepEqual((await f.feed()).filter(e => e[0] === "owner_changed"), [["owner_changed", owner, "Vera"], ["owner_changed", viewer, "Olive"]]);
  } finally { await f.db.close(); }
});

test("transfer to a delegated admin drops the grant they no longer need and keeps their consent; on a plain list the previous owner stays an editor", async () => {
  const f = await membersFixture();
  try {
    assert.equal((await f.transfer(owner, tripAdmin)).ok, true);
    assert.deepEqual(await f.grants(), [`${owner}|${tripAdmin}`, `${pending}|${owner}`].sort());
    assert.deepEqual(await f.consents(), [owner, tripAdmin]);
    assert.equal((await f.state(tripAdmin)).data.isOwner, true);
    // The plain list: Eddie owns it, Olive is an editor, no grant anywhere, the link revoked, one feed row.
    assert.equal((await f.transfer(owner, editor, L)).ok, true);
    assert.deepEqual(await f.roles(L), { [owner]: "editor", [editor]: "owner", [viewer]: "viewer" });
    assert.equal((await f.row("grocery_lists", L, "user_id")).user_id, editor);
    assert.deepEqual((await f.db.query("SELECT * FROM trip_admins WHERE trip_id=$1", [L])).rows, []);
    assert.deepEqual(await f.invites(L), { [INV.plain]: `revoked|${owner}` });
    assert.deepEqual(await f.feed(L), [["owner_changed", owner, "Eddie"]]);
    // Olive, an editor of the plain list, manages nobody there.
    refused(assert, await f.setRole(owner, viewer, "editor", L), "42501", undefined, "not_admin");
  } finally { await f.db.close(); }
});

test("account deletion: the owner's shared lists go to their successors, the rest goes with the account", async () => {
  const f = await membersFixture();
  try {
    await f.as(owner, "INSERT INTO list_items(id,list_id,user_id,name) VALUES ($1,$2,$3,'Bread')", [id(130), L, owner]);
    await f.startDeletion(owner, "c".repeat(64));
    assert.deepEqual(await f.service("SELECT clearlist_handover_shared_items($1) AS n", [owner]), [{ n: 5 }]);
    assert.deepEqual(Object.values(await f.owners()), [tripAdmin, tripAdmin, tripAdmin, tripAdmin]);
    assert.equal((await f.row("grocery_lists", L, "user_id")).user_id, editor);
    assert.equal((await f.row("grocery_lists", P, "user_id")).user_id, owner);
    // Her items there are the new owners' now, so they survive the Auth delete.
    assert.deepEqual((await f.db.query("SELECT user_id FROM list_items WHERE id = ANY($1) ORDER BY id", [[pR, p1, id(130)]])).rows.map(r => r.user_id),
      [tripAdmin, tripAdmin, editor]);
    assert.deepEqual(await f.feed(), [["became_owner", tripAdmin, "Ada"]]);
    assert.deepEqual(await f.feed(L), [["became_owner", editor, "Eddie"]]);
    // A retry finds nothing more to do.
    const once = await f.world();
    assert.deepEqual(await f.service("SELECT clearlist_handover_shared_items($1) AS n", [owner]), [{ n: 0 }]);
    assert.deepEqual(await f.world(), once);
    await f.service("SELECT clearlist_release_bills($1)", [owner]);
    assert.equal((await f.row("bills", SB, "created_by")).created_by, null);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [owner]);
    // Both shared lists live on; her personal trip went with her account.
    assert.deepEqual(await f.visible(tripAdmin, "grocery_lists", "id = ANY($1)", [TRIP_LISTS]), [...TRIP_LISTS].sort());
    assert.deepEqual(await f.visible(viewer, "grocery_lists", "id = $1", [L]), [L]);
    assert.deepEqual((await f.db.query("SELECT id FROM grocery_lists WHERE id = ANY($1)", [[P, id(61)]])).rows, []);
    assert.deepEqual(await f.feed(), [["became_owner", tripAdmin, "Ada"]]);
    assert.equal((await f.visible(tripAdmin, "list_items", "id = ANY($1)", [[pR, p1, p2, pT]])).length, 4);
  } finally { await f.db.close(); }
});

test("older apps after the owner left: every queued write is refused or reaches nothing, and the personal backup can't claim the list back", async () => {
  const f = await membersFixture();
  try {
    assert.equal((await f.leave(owner)).data.newOwnerId, tripAdmin);
    const before = { world: await f.world(), tree: await tree(f),
      items: (await f.db.query("SELECT id, name, user_id, deleted_at, updated_at FROM list_items ORDER BY id")).rows };
    const refusedWrite = codes => e => codes.includes(e.code);
    // Olive's other device, an older app that still thinks she owns the trip.
    await assert.rejects(f.as(owner, "INSERT INTO list_items(id,list_id,user_id,name) VALUES ($1,$2,$3,'Offline add')", [id(140), S1, owner]), refusedWrite(["42501"]));
    await assert.rejects(f.as(owner, `INSERT INTO list_items(id,list_id,user_id,name) VALUES ($1,$2,$3,'Colosseo')
      ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, user_id=EXCLUDED.user_id`, [p1, S1, owner]), refusedWrite(["42501"]));
    assert.deepEqual(await f.as(owner, "UPDATE list_items SET name='Edited offline' WHERE id=$1 AND deleted_at IS NULL RETURNING id", [p1]), []);
    assert.deepEqual(await f.as(owner, "UPDATE grocery_lists SET name='Renamed offline' WHERE id=$1 RETURNING id", [R]), []);
    assert.deepEqual(await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1 RETURNING id", [R]), []);
    // The personal backup's and the first share's sole-writer rows (merge-duplicates upserts), root first.
    const upsert = `INSERT INTO grocery_lists(id,user_id,name,is_pinned,is_archived,layout,parent_list_id,root_list_id,sort_order_in_parent)
      VALUES ($1,$2,$3,$4,$5,'itinerary',$6,$7,$8)
      ON CONFLICT (id) DO UPDATE SET user_id=EXCLUDED.user_id, name=EXCLUDED.name, is_pinned=EXCLUDED.is_pinned, is_archived=EXCLUDED.is_archived,
        layout=EXCLUDED.layout, parent_list_id=EXCLUDED.parent_list_id, root_list_id=EXCLUDED.root_list_id, sort_order_in_parent=EXCLUDED.sort_order_in_parent`;
    await assert.rejects(f.as(owner, upsert, [R, owner, "Italy", true, false, null, null, null]), refusedWrite(["42501"]));
    await assert.rejects(f.as(owner, upsert, [S1, owner, "Rome", false, true, R, R, 0]), refusedWrite(["42501", "23514"]));
    await assert.rejects(f.as(owner, upsert, [id(141), owner, "Naples", false, true, R, R, 2]), f.refusal("23514", undefined, "other_owner"));
    // Re-sharing, inviting, stop sharing, the feed, bills, and her own old link.
    await assert.rejects(f.as(owner, "INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'owner','Olive')", [R, owner]), refusedWrite(["42501"]));
    await assert.rejects(f.as(owner, "INSERT INTO share_invites(list_id,invited_by,role,token) VALUES ($1,$2,'editor','late-link')", [R, owner]), refusedWrite(["42501"]));
    assert.deepEqual(await f.as(owner, "DELETE FROM share_invites WHERE list_id=$1 RETURNING id", [R]), []);
    assert.deepEqual(await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 RETURNING id", [R]), []);
    await assert.rejects(f.as(owner, "INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES ($1,$2,'x','added','x')", [S1, owner]), refusedWrite(["42501"]));
    await assert.rejects(f.as(owner, "INSERT INTO bills(id,list_id,created_by,currency) VALUES ($1,$2,$3,'EUR')", [id(142), S1, owner]), refusedWrite(["42501"]));
    assert.deepEqual((await f.as(owner, "SELECT accept_invite('usable-link') AS r"))[0].r, { error: "This invite has been revoked" });
    assert.deepEqual(await f.world(), before.world);
    assert.deepEqual(await tree(f), before.tree);
    assert.deepEqual((await f.db.query("SELECT id, name, user_id, deleted_at, updated_at FROM list_items ORDER BY id")).rows, before.items);
    // Her backup of a list of her own still lands.
    await f.as(owner, upsert, [id(143), owner, "Personal", false, false, null, null, null]);
    assert.equal((await f.row("grocery_lists", id(143), "user_id")).user_id, owner);
  } finally { await f.db.close(); }
});

test("older apps after a transfer: the previous owner's stale owner writes keep the new owner's columns, and its Stop Sharing takes only itself off", async () => {
  const f = await membersFixture();
  try {
    assert.equal((await f.transfer(owner, viewer)).ok, true);
    // Olive's older app still thinks she owns it: a full row with her id, her pin, an archive and another shape.
    await f.as(owner, `INSERT INTO grocery_lists(id,user_id,name,is_pinned,is_archived,layout,parent_list_id) VALUES ($1,$2,'Italia',true,true,'checklist',NULL)
      ON CONFLICT (id) DO UPDATE SET user_id=EXCLUDED.user_id, name=EXCLUDED.name, is_pinned=EXCLUDED.is_pinned, is_archived=EXCLUDED.is_archived,
        layout=EXCLUDED.layout, parent_list_id=EXCLUDED.parent_list_id`, [R, owner]);
    assert.deepEqual(await f.row("grocery_lists", R, "user_id, name, is_pinned, is_archived, layout"),
      { user_id: viewer, name: "Italia", is_pinned: false, is_archived: false, layout: "itinerary" });
    await f.as(owner, "UPDATE grocery_lists SET parent_list_id=NULL, deleted_at=now() WHERE id=$1", [S1]);
    assert.deepEqual(await f.row("grocery_lists", S1, "parent_list_id, deleted_at"), { parent_list_id: R, deleted_at: null });
    assert.deepEqual(await f.as(owner, "UPDATE list_shares SET role='viewer' WHERE list_id=$1 AND user_id=$2 RETURNING id", [R, editor]), []);
    await assert.rejects(f.as(owner, "INSERT INTO share_invites(list_id,invited_by,role,token) VALUES ($1,$2,'editor','stale-link')", [R, owner]), f.refusal("42501"));
    // Its Stop Sharing: the invites aren't hers to delete, and of the memberships only her own row goes. She has left.
    assert.deepEqual(await f.as(owner, "DELETE FROM share_invites WHERE list_id=$1 RETURNING id", [R]), []);
    assert.deepEqual((await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 RETURNING user_id", [R])).map(r => r.user_id), [owner]);
    assert.deepEqual(await f.roles(), { [editor]: "editor", [viewer]: "owner", [pending]: "editor", [tripAdmin]: "editor" });
    assert.ok(!(await f.grants()).some(g => g.startsWith(owner)));
    // Vera's older app reads her role from list_shares: it is the owner's app now, through the plain REST paths.
    assert.equal((await f.as(viewer, "UPDATE list_shares SET role='viewer' WHERE list_id=$1 AND user_id=$2 RETURNING id", [R, editor])).length, 1);
    await f.as(viewer, "INSERT INTO share_invites(list_id,invited_by,role,token) VALUES ($1,$2,'editor','from-vera')", [R, viewer]);
    assert.equal((await f.as(stranger, "SELECT accept_invite('from-vera') AS r"))[0].r.success, true);
    assert.equal((await f.as(viewer, "DELETE FROM share_invites WHERE list_id=$1 RETURNING id", [R])).length, 5);
    assert.equal((await f.as(viewer, "DELETE FROM list_shares WHERE list_id=$1 RETURNING id", [R])).length, 5);
  } finally { await f.db.close(); }
});

test("races, staged in order: each call takes the list's lock, then its rows in one order, then reads its rights again", async () => {
  const f = await membersFixture();
  try {
    const def = async fn => (await f.db.query("SELECT pg_get_functiondef($1::regprocedure) AS d", [`public.${fn}`])).rows[0].d;
    const order = (body, ...patterns) => {
      const at = patterns.map(p => { const i = body.search(p); assert.ok(i >= 0, `${p}`); return i; });
      assert.deepEqual([...at].sort((a, b) => a - b), at, patterns.join(" < "));
    };
    order(await def("clearlist_members_lock(uuid,boolean)"), /pg_advisory_xact_lock\(hashtextextended\('trip-admins:'/,
      /FROM public\.share_invites i WHERE i\.list_id = p_root ORDER BY i\.id FOR UPDATE/, /FROM public\.list_shares s WHERE s\.list_id = p_root ORDER BY s\.id FOR UPDATE/,
      /FROM public\.trip_admins a WHERE a\.trip_id = p_root ORDER BY a\.user_id FOR UPDATE/, /FROM public\.grocery_lists l WHERE .* ORDER BY l\.id FOR UPDATE/);
    order(await def("clearlist_succeed(uuid,uuid,boolean)"), /clearlist_members_lock\(p_root, false\)/, /l\.user_id = p_leaving/,
      /clearlist_members_lock\(p_root, true\)/, /clearlist_successor\(/, /clearlist_hand_over\(/, /DELETE FROM public\.list_shares/);
    order(await def("clearlist_transfer_ownership(uuid,uuid)"), /clearlist_members_lock\(v_root, false\)/, /IF v_uid <> v_owner/,
      /clearlist_members_lock\(v_root, true\)/, /not a member of this list/, /clearlist_hand_over\(/);
    order(await def("clearlist_leave_list(uuid)"), /clearlist_members_lock\(v_root, false\)/, /SELECT l\.user_id, l\.deleted_at INTO v_list/,
      /FOR UPDATE;\s+IF NOT FOUND/, /DELETE FROM public\.list_shares/, /clearlist_succeed\(/);
    for (const fn of ["clearlist_set_member_role(uuid,uuid,text)", "clearlist_remove_member(uuid,uuid)"]) {
      const body = await def(fn);
      const first = body.search(/clearlist_member_admin\(v_root, v_uid\)/);
      order(body, /clearlist_member_admin\(v_root, v_uid\)/, /clearlist_members_lock\(v_root, false\)/,
        /s\.user_id IN \(v_uid, p_member\) ORDER BY s\.id FOR UPDATE/);
      const recheck = body.indexOf("clearlist_member_admin(v_root, v_uid)", body.search(/ORDER BY s\.id FOR UPDATE/));
      assert.ok(recheck > first, fn);
      assert.ok(recheck < body.search(fn.startsWith("clearlist_set") ? /UPDATE public\.list_shares/ : /DELETE FROM public\.list_shares/), fn);
    }
    // The lock is held to the end of the transaction.
    const advisory = async () => (await f.db.query("SELECT count(*)::int AS n FROM pg_locks WHERE locktype = 'advisory'")).rows[0].n;
    await f.db.exec("BEGIN");
    try {
      await f.asUser(owner);
      await f.db.query("SELECT clearlist_leave_list($1)", [R]);
      assert.equal(await advisory(), 1);
    } finally { await f.db.exec("ROLLBACK"); await f.admin(); }
    assert.equal(await advisory(), 0);
    assert.equal((await f.roles())[owner], "owner");
  } finally { await f.db.close(); }
});

test("two owners-in-waiting leave in either order: the same people end up in charge", async () => {
  const ends = [];
  for (const first of [tripAdmin, owner]) {
    const f = await membersFixture();
    try {
      for (const uid of first === owner ? [owner, tripAdmin] : [tripAdmin, owner]) assert.equal((await f.leave(uid)).data.left, true, uid);
      ends.push({ owners: Object.values(await f.owners()), roles: await f.roles(), grants: await f.grants() });
      // Whoever went second as the owner handed it on: Eddie, who joined first (Pat's account is being deleted).
      assert.equal((await f.feed()).filter(e => e[0] === "became_owner").at(-1)[1], editor);
    } finally { await f.db.close(); }
  }
  assert.deepEqual(ends[0], ends[1]);
  assert.deepEqual(ends[0].owners, [editor, editor, editor, editor]);
  assert.deepEqual(ends[0].roles, { [editor]: "owner", [viewer]: "viewer", [pending]: "editor" });
});

test("a leave racing a role change, a transfer or an older app's leave: whichever lands first, the second sees it", async () => {
  // The owner makes Ada a viewer, then leaves: Ada is no admin, so Eddie takes over. The other way round, Olive is off the list.
  let f = await membersFixture();
  try {
    assert.equal((await f.setRole(owner, tripAdmin, "viewer")).ok, true);
    assert.equal((await f.leave(owner)).data.newOwnerId, editor);
  } finally { await f.db.close(); }
  f = await membersFixture();
  try {
    assert.equal((await f.leave(owner)).data.newOwnerId, tripAdmin);
    refused(assert, await f.setRole(owner, tripAdmin, "viewer"), "42501", NOT_ON_LIST, "forbidden");
    // An admin changing Eddie while Eddie is made the owner: the change after the transfer meets the owner.
    assert.equal((await f.transfer(tripAdmin, editor)).ok, true);
    refused(assert, await f.setRole(viewer, editor, "viewer"), "42501", undefined, "not_admin");
    assert.equal((await f.setAdmin(editor, viewer, true)).ok, true);
    refused(assert, await f.setRole(viewer, editor, "viewer"), "23514", undefined, "owner");
    // Ada (the previous owner, an admin now) leaves: a plain leave, her grant goes; Eddie stays the owner.
    assert.deepEqual((await f.leave(tripAdmin)).data, { listId: R, left: true, newOwnerId: null });
    assert.equal((await f.row("grocery_lists", R, "user_id")).user_id, editor);
  } finally { await f.db.close(); }
  // Ada makes Eddie a viewer, then Olive makes Eddie the owner: a viewer becomes the owner.
  f = await membersFixture();
  try {
    assert.equal((await f.setRole(tripAdmin, editor, "viewer")).ok, true);
    assert.equal((await f.transfer(owner, editor)).ok, true);
    assert.equal((await f.roles())[editor], "owner");
    // Two transfers from Olive: the second finds her no longer the owner.
    refused(assert, await f.transfer(owner, viewer), "42501", OWNER_ONLY, "owner_only");
  } finally { await f.db.close(); }
  // Olive leaves while Ada's older app is leaving too: Ada became the owner first, so her plain DELETE would leave the
  // trip with members and no owner row, and is refused; her leave through the RPC hands it on.
  f = await membersFixture();
  try {
    assert.equal((await f.leave(owner)).data.newOwnerId, tripAdmin);
    await assert.rejects(f.as(tripAdmin, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, tripAdmin]),
      f.refusal("42501", "The owner can't leave this way", "owner_leave"));
    assert.equal((await f.roles())[tripAdmin], "owner");
    assert.deepEqual((await f.leave(tripAdmin)).data, { listId: R, left: true, newOwnerId: editor });
  } finally { await f.db.close(); }
});
