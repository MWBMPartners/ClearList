import assert from "node:assert/strict";
import test from "node:test";
import {
  A, ADMINS_ONLY, B, B2, G, GA, GE, groupsFixture, GV, INV_A, INV_G, LE, LV, O, OWNER_ONLY, refused, X,
} from "./groups-fixture.mjs";

// The membership rules at group level (docs/groups/DESIGN.md D9-D11, §6.5; scope 10; 20261219100000_list_groups):
// any admin manages non-admins, only the owner manages admins and transfers, anyone leaves, and succession goes to
// the oldest admin, else the longest-standing member, for the whole group.

const ADMINS_ONLY_MEMBERS = "Only admins can manage members";
const members = (f, uid, list) => f.call(uid, "clearlist_list_members", { p_list: list });
const setRole = (f, uid, list, member, role) => f.call(uid, "clearlist_set_member_role", { p_list: list, p_member: member, p_role: role });
const removeMember = (f, uid, list, member) => f.call(uid, "clearlist_remove_member", { p_list: list, p_member: member });
const leave = (f, uid, list) => f.call(uid, "clearlist_leave_list", { p_list: list });
const transfer = (f, uid, list, to) => f.call(uid, "clearlist_transfer_ownership", { p_list: list, p_new_owner: to });
const setAdmin = (f, uid, root, member, on) => f.call(uid, "clearlist_set_trip_admin", { p_trip: root, p_member: member, p_enabled: on });
const roles = async (f, list) => Object.fromEntries((await f.db.query("SELECT user_id, role FROM list_shares WHERE list_id=$1", [list])).rows.map(r => [r.user_id, r.role]));
const owners = async (f, lists) => Object.fromEntries((await f.db.query("SELECT id, user_id FROM grocery_lists WHERE id = ANY($1)", [lists])).rows.map(r => [r.id, r.user_id]));

test("on the group: any admin manages non-admins; only the owner manages admins; anyone leaves", async () => {
  const f = await groupsFixture();
  try {
    const g = (await members(f, O, G)).data;
    assert.deepEqual([g.isGroup, g.canManageMembers, g.canManageAdmins, g.canTransfer, g.successorId], [true, true, true, true, GA]);
    assert.deepEqual(g.members.filter(m => m.isAdmin).map(m => m.userId), [GA]);
    const ga = (await members(f, GA, G)).data;
    assert.deepEqual([ga.canManageMembers, ga.canManageAdmins, ga.canTransfer], [true, false, false]);
    // Gail (admin) manages Gene and Gwen; Gene (editor) manages nobody.
    assert.equal((await setRole(f, GA, G, GE, "viewer")).ok, true);
    assert.equal((await setRole(f, GA, G, GE, "editor")).ok, true);
    refused(assert, await setRole(f, GE, G, GV, "editor"), "42501", ADMINS_ONLY_MEMBERS, "not_admin");
    assert.equal((await removeMember(f, GA, G, GV)).ok, true);
    // Only Olive appoints admins and changes them.
    refused(assert, await setAdmin(f, GA, G, GE, true), "42501", OWNER_ONLY, "owner_only");
    assert.deepEqual((await setAdmin(f, O, G, B2, true)).data, { tripId: G, adminIds: [GA, B2].sort(), memberRole: "editor" });
    refused(assert, await setRole(f, GA, G, B2, "viewer"), "42501", OWNER_ONLY, "owner_only");
    refused(assert, await removeMember(f, GA, G, B2), "42501", OWNER_ONLY, "owner_only");
    refused(assert, await transfer(f, GA, G, GE), "42501", OWNER_ONLY, "owner_only");
    // An admin may step down.
    assert.deepEqual((await setAdmin(f, B2, G, B2, false)).data.adminIds, [GA]);
    // Anyone leaves.
    assert.deepEqual((await leave(f, GE, G)).data, { listId: G, left: true, newOwnerId: null });
    assert.deepEqual(Object.keys(await roles(f, G)).sort(), [O, GA, B2, "00000000-0000-4000-8000-000000000109"].sort());
    // A grouped list or a stop takes no admins of its own.
    refused(assert, await setAdmin(f, O, A, LE, true), "22023", "Invalid trip AI request", "invalid_request");
  } finally { await f.db.close(); }
});

test("on a grouped list: its own members, managed by the group's admins; the group's admins only by the owner", async () => {
  const f = await groupsFixture();
  try {
    const a = (await members(f, GA, A)).data;
    assert.deepEqual([a.isGroup, a.groupId, a.canManageMembers, a.canManageAdmins, a.canTransfer, a.successorId], [false, G, true, false, false, null]);
    assert.deepEqual(a.members.map(m => [m.userId, m.role, m.isAdmin]), [[O, "owner", false], [LE, "editor", false], [LV, "viewer", false], [B2, "editor", false]]);
    // Gail (group admin) manages A's own members; Leo (A's editor) manages nobody.
    assert.equal((await setRole(f, GA, A, LE, "viewer")).ok, true);
    assert.equal((await setRole(f, GA, A, LE, "editor")).ok, true);
    refused(assert, await setRole(f, LE, A, LV, "editor"), "42501", ADMINS_ONLY_MEMBERS, "not_admin");
    // Bea becomes a group admin: on A only Olive changes or removes her row.
    assert.equal((await setAdmin(f, O, G, B2, true)).ok, true);
    refused(assert, await setRole(f, GA, A, B2, "viewer"), "42501", OWNER_ONLY, "owner_only");
    refused(assert, await removeMember(f, GA, A, B2), "42501", OWNER_ONLY, "owner_only");
    assert.equal((await removeMember(f, O, A, B2)).ok, true);
    // Bea still reaches A through the group, as an editor.
    assert.equal((await f.attempt(B2, "SELECT public.clearlist_tree_role($1) AS r", [A])).rows[0].r, "editor");
    // Gail removes Lena (A's own viewer); a removed member's own leave answers left: false.
    assert.equal((await removeMember(f, GA, A, LV)).ok, true);
    assert.deepEqual((await leave(f, LV, A)).data, { listId: A, left: false, newOwnerId: null });
    // Gene (group editor, no row on A) leaves A: nothing to leave.
    assert.deepEqual((await leave(f, GE, A)).data, { listId: A, left: false, newOwnerId: null });
    assert.deepEqual((await leave(f, LE, A)).data, { listId: A, left: true, newOwnerId: null });
    // The owner can't leave or transfer one list of the group: ownership follows the group.
    refused(assert, await leave(f, O, A), "23514", "clearlist_members: leave the group instead", "in_group");
    refused(assert, await transfer(f, O, A, B2), "23514", "clearlist_members: transfer the group instead", "in_group");
    refused(assert, await transfer(f, GA, A, B2), "42501", OWNER_ONLY, "owner_only");
    // Someone on nothing.
    refused(assert, await members(f, X, A), "42501", "Not a member of this list", "forbidden");
  } finally { await f.db.close(); }
});

test("the owner leaves the group: the oldest admin takes the whole group, else the longest-standing member", async () => {
  const f = await groupsFixture();
  try {
    await f.tx(async () => {
      assert.deepEqual((await leave(f, O, G)).data, { listId: G, left: true, newOwnerId: GA });
      assert.deepEqual(await owners(f, [G, A, B]), { [G]: GA, [A]: GA, [B]: GA });
      // On G: Gail is the owner; Olive's row went. On A: Olive's owner row went, Gail has the owner row.
      assert.equal((await roles(f, G))[GA], "owner");
      assert.equal((await roles(f, G))[O], undefined);
      assert.deepEqual(await roles(f, A), { [GA]: "owner", [LE]: "editor", [LV]: "viewer", [B2]: "editor" });
      // Every usable invite of the group and of its lists is revoked.
      assert.deepEqual((await f.db.query("SELECT revoked_at IS NOT NULL AS r FROM share_invites WHERE id = ANY($1) ORDER BY id", [[INV_G, INV_A]])).rows, [{ r: true }, { r: true }]);
      assert.deepEqual((await f.feed(G, ["left", "became_owner"])).map(x => [x.action, x.user_id]), [["left", O], ["became_owner", GA]]);
    });
    // Without admins: the longest-standing member (Gail joined first, then Gene).
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [G, GA]);
    assert.deepEqual((await leave(f, O, G)).data.newOwnerId, GE);
    assert.deepEqual(await owners(f, [G, A, B]), { [G]: GE, [A]: GE, [B]: GE });
    // List-only members are never candidates: a group with nobody else on it can't be left.
    const f2 = await groupsFixture();
    try {
      await f2.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id <> $2", [G, O]);
      refused(assert, await leave(f2, O, G), "23514", "clearlist_members: nobody else can take over", "sole_member");
    } finally { await f2.db.close(); }
  } finally { await f.db.close(); }
});

test("a transfer of the group moves every list, the owner rows on its lists and its invites; the previous owner stays an admin", async () => {
  const f = await groupsFixture();
  try {
    const r = await transfer(f, O, G, GE);
    assert.equal(r.ok, true, JSON.stringify(r));
    assert.deepEqual(await owners(f, [G, A, B]), { [G]: GE, [A]: GE, [B]: GE });
    assert.deepEqual([(await roles(f, G))[GE], (await roles(f, G))[O]], ["owner", "editor"]);
    assert.deepEqual(await roles(f, A), { [O]: "editor", [GE]: "owner", [LE]: "editor", [LV]: "viewer", [B2]: "editor" });
    assert.deepEqual(r.data.members.filter(m => m.isAdmin).map(m => m.userId).sort(), [O, GA].sort());
    assert.ok((await f.db.query("SELECT revoked_at FROM share_invites WHERE id = ANY($1)", [[INV_G, INV_A]])).rows.every(i => i.revoked_at));
    // Gene now sets the rules of the group and its lists; Olive, still an admin, manages members but not admins.
    assert.equal((await f.call(GE, "clearlist_set_list_rules", { p_list: A, p_rules: { membersAdd: true, membersTick: true, tickApproval: true, membersClear: true, membersDeleteOwn: true } })).ok, true);
    refused(assert, await f.call(O, "clearlist_set_list_rules", { p_list: G, p_follow_group: false, p_rules: null }), "42501", OWNER_ONLY, "owner_only");
    assert.equal((await setRole(f, O, G, GV, "editor")).ok, true);
    refused(assert, await setAdmin(f, O, G, GV, true), "42501", OWNER_ONLY, "owner_only");
    // A group member who isn't a member of the group can't be made its owner.
    refused(assert, await transfer(f, GE, G, LE), "23514", "clearlist_members: not a member of this list", "not_member");
  } finally { await f.db.close(); }
});

test("locks: a membership change on a grouped list takes the group's key, then its own; the handover locks the group's rows", async () => {
  const f = await groupsFixture();
  try {
    const def = async fn => (await f.db.query("SELECT pg_get_functiondef($1::regprocedure) AS d", [`public.${fn}`])).rows[0].d;
    const before = (body, a, b) => { const i = body.search(a), j = body.search(b); assert.ok(i >= 0 && j > i, `${a} < ${b}`); };
    for (const fn of ["clearlist_set_member_role(uuid,uuid,text)", "clearlist_remove_member(uuid,uuid)", "clearlist_leave_list(uuid)",
      "clearlist_transfer_ownership(uuid,uuid)", "clearlist_succeed(uuid,uuid,boolean)"]) {
      before(await def(fn), /clearlist_group_key_lock\(/, /clearlist_members_lock\((v_root|p_root), false\)/);
    }
    const lock = await def("clearlist_members_lock(uuid,boolean)");
    before(lock, /share_invites i WHERE i\.list_id = p_root/, /share_invites i\s+WHERE i\.list_id IN \(SELECT g\.id FROM public\.grocery_lists g WHERE g\.group_id = p_root\)/);
    before(lock, /list_shares s\s+WHERE s\.list_id IN/, /trip_admins a WHERE a\.trip_id = p_root/);
    assert.match(lock, /l\.group_id = p_root ORDER BY l\.id FOR UPDATE/);
    const addList = await def("clearlist_group_add_list(uuid,uuid)");
    before(addList, /clearlist_members_lock\(p_group, true\)/, /clearlist_members_lock\(p_list, true\)/);
    before(addList, /clearlist_members_lock\(p_list, true\)/, /clearlist_member_admin\(p_group, v_uid\)/);
  } finally { await f.db.close(); }
});

test("P3: a new join over 50 memberships is refused; existing members and the owner's own link are not affected", async () => {
  const f = await groupsFixture();
  try {
    // G has 6 rows; fill it to 50 with stand-in accounts.
    await f.db.query("INSERT INTO auth.users(id,email) SELECT ('00000000-0000-4000-9000-' || lpad(i::text, 12, '0'))::uuid, 'p' || i || '@example.test' FROM generate_series(1, 46) i");
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role,display_name) SELECT $1, ('00000000-0000-4000-9000-' || lpad(i::text, 12, '0'))::uuid, 'viewer', 'P' || i FROM generate_series(1, 44) i", [G]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM list_shares WHERE list_id=$1", [G])).rows[0].n, 50);
    assert.deepEqual((await f.call(X, "accept_invite", { p_token: "group-link" })).data, { error: "This group already has 50 members" });
    assert.equal((await f.call(GE, "accept_invite", { p_token: "group-link" })).data.already_member, true);
    assert.equal((await f.call(O, "accept_invite", { p_token: "group-link" })).data.already_member, true);
    // A's own memberships are counted on A alone.
    assert.equal((await f.call(X, "accept_invite", { p_token: "list-link" })).data.success, true);
    // A plain list says "list".
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [A, X]);
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role,display_name) SELECT $1, ('00000000-0000-4000-9000-' || lpad(i::text, 12, '0'))::uuid, 'viewer', 'P' || i FROM generate_series(1, 46) i", [A]);
    await f.db.query("INSERT INTO share_invites(list_id,invited_by,role,token,expires_at) VALUES ($1,$2,'viewer','list-link-2',now() + interval '6 days')", [A, O]);
    assert.deepEqual((await f.call(X, "accept_invite", { p_token: "list-link-2" })).data, { error: "This list already has 50 members" });
    // The invite wasn't used up by the refusal.
    assert.equal((await f.db.query("SELECT use_count FROM share_invites WHERE list_id=$1 AND id <> $2", [A, INV_A])).rows[0].use_count, 0);
  } finally { await f.db.close(); }
});
