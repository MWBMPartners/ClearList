import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { baseDb, patch, pendingPatches, sqlForPglite } from "./schema-fixture.mjs";
import { catalog } from "./trip-ai-fixture.mjs";
import {
  ADMINS_ONLY, ADMINS_ONLY_MEMBERS, CALLERS, editor, INVALID_MEMBERS, L, MEMBERS, membersFixture, NOT_ON_LIST, other, owner, OWNER_ONLY, P,
  pending, R, refused, removed, S1, stranger, T1, tripAdmin, viewer,
} from "./members-fixture.mjs";

// Who may change, remove and promote whom (20261217120000_membership_succession;
// contract android/docs/API_CONTRACT.md §2.3, §3.28, §3.31-§3.35). Olive owns
// trip R; Ada is a delegated admin; Eddie an editor, Vera a viewer; Pat an
// admin whose account is being deleted; Remy was removed; Sam and Xavi are
// on nothing. Plain list L: Olive, Eddie, Vera.

const BEFORE = pendingPatches.filter(p => p.version >= MEMBERS).map(p => p.version);
const RPCS = ["clearlist_leave_list(uuid)", "clearlist_list_members(uuid)", "clearlist_remove_member(uuid,uuid)",
  "clearlist_set_member_role(uuid,uuid,text)", "clearlist_transfer_ownership(uuid,uuid)"];
const INTERNAL = ["clearlist_delegated_admin(uuid,uuid)", "clearlist_hand_over(uuid,uuid,boolean)", "clearlist_member_admin(uuid,uuid)",
  "clearlist_members_feed(uuid,uuid,text,uuid,timestamp with time zone)", "clearlist_members_json(uuid,uuid)", "clearlist_members_lock(uuid,boolean)",
  "clearlist_succeed(uuid,uuid,boolean)", "clearlist_successor(uuid,uuid)"];
const TRIGGER_FUNCTIONS = ["list_shares_keep_owner()", "list_shares_write_guard()"];
const REPLACED = ["clearlist_handover_shared_items(uuid)", "clearlist_set_trip_admin(uuid,uuid,boolean)", "clearlist_stamp_modified()",
  "grocery_lists_release_trip_admins()", "list_shares_demote_trip_admin()"];
const ACTIONS = a => `CHECK ((action = ANY (ARRAY[${["added", "checked", "unchecked", "deleted", "joined", "left", "claimed", "assigned",
  "unassigned", "admin_added", "admin_removed", ...a].map(x => `'${x}'::text`).join(", ")}])))`;
const FEED_GUARD = a => `CREATE TRIGGER list_activity_admin_actions BEFORE INSERT ON public.list_activity FOR EACH ROW WHEN ((new.action = ANY (ARRAY[${a.map(x => `'${x}'::text`).join(", ")}]))) EXECUTE FUNCTION list_activity_admin_actions()`;

test("the file adds its functions, two guards on list_shares and two feed actions, and replaces five bodies in place", async () => {
  const { db } = await baseDb({ skip: BEFORE });
  try {
    const before = await catalog(db);
    const body = async fn => (await db.query(`SELECT pg_get_functiondef($1::regprocedure) AS d,
      (SELECT array_agg(a.grantee::regrole::text ORDER BY 1) FROM aclexplode((SELECT proacl FROM pg_proc WHERE oid = $1::regprocedure)) a
       WHERE a.privilege_type = 'EXECUTE') AS acl`, [`public.${fn}`])).rows[0];
    const old = {};
    for (const fn of REPLACED) old[fn] = await body(fn);
    await db.exec(sqlForPglite(patch(MEMBERS)));
    const after = await catalog(db);
    assert.deepEqual([...before].filter(k => !after.has(k)).sort(), [
      `con:list_activity:list_activity_action_check:${ACTIONS([])}`,
      `trg:list_activity:list_activity_admin_actions:${FEED_GUARD(["admin_added", "admin_removed"])}`].sort());
    const added = [...after].filter(k => !before.has(k));
    const kinds = prefix => added.filter(k => k.startsWith(prefix)).map(k => k.slice(prefix.length)).sort();
    // The constraint trigger has its pg_constraint row.
    assert.deepEqual(kinds("con:"), [`list_activity:list_activity_action_check:${ACTIONS(["owner_changed", "became_owner"])}`,
      "list_shares:list_shares_keep_owner:TRIGGER DEFERRABLE INITIALLY DEFERRED"].sort());
    assert.deepEqual(kinds("trg:"), [
      `list_activity:list_activity_admin_actions:${FEED_GUARD(["admin_added", "admin_removed", "owner_changed", "became_owner"])}`,
      "list_shares:list_shares_keep_owner:CREATE CONSTRAINT TRIGGER list_shares_keep_owner AFTER DELETE ON public.list_shares DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (((old.role = 'owner'::text) AND (CURRENT_USER = ANY (ARRAY['anon'::name, 'authenticated'::name])))) EXECUTE FUNCTION list_shares_keep_owner()",
      "list_shares:list_shares_write_guard:CREATE TRIGGER list_shares_write_guard BEFORE UPDATE OF role, list_id, user_id ON public.list_shares FOR EACH ROW EXECUTE FUNCTION list_shares_write_guard()",
    ].sort());
    // Every new function has an empty search_path; all but the write guard (it reads current_user) are SECURITY DEFINER.
    assert.deepEqual(kinds("fn:"), [...RPCS, ...INTERNAL, ...TRIGGER_FUNCTIONS]
      .map(fn => `${fn}:${fn !== "list_shares_write_guard()"}:search_path=""`).sort());
    assert.deepEqual(kinds("exec:"), [...RPCS.map(fn => `${fn}:authenticated`), ...[...INTERNAL, ...TRIGGER_FUNCTIONS].map(fn => `${fn}:service_role`)].sort());
    // No table, index, policy, grant or publication changes.
    assert.deepEqual(added.filter(k => !/^(con|trg|fn|exec):/.test(k)), []);
    // Five bodies replaced in place: same signature, security, search_path and grants; a different body.
    for (const fn of REPLACED) {
      const now = await body(fn);
      assert.notEqual(now.d, old[fn].d, fn);
      assert.deepEqual(now.acl, old[fn].acl, fn);
    }
    // Re-runnable: applying the file again changes nothing.
    await db.exec(sqlForPglite(patch(MEMBERS)));
    assert.deepEqual([...await catalog(db)].sort(), [...after].sort());
  } finally { await db.close(); }
});

test("the RPCs are refused to anon and the service role, the internal functions to every client role, and none takes a caller id", async () => {
  const f = await membersFixture();
  try {
    const noExecute = fn => new RegExp(`permission denied for function ${fn}`);
    for (const fn of [...RPCS, ...INTERNAL]) {
      const name = fn.slice(0, fn.indexOf("("));
      const sql = `SELECT public.${name}(${fn.slice(fn.indexOf("(") + 1, -1).split(",").map(t => t === "text" ? "'editor'::text" : `NULL::${t}`).join(",")})`;
      const roles = RPCS.includes(fn) ? [[null, "anon"], [null, "service_role"]] : [[null, "anon"], [owner, "authenticated"]];
      for (const [uid, role] of roles) {
        await f.asUser(uid, role);
        try { await assert.rejects(f.db.query(sql), f.refusal("42501", noExecute(name)), `${role} ${fn}`); } finally { await f.admin(); }
      }
    }
    for (const fn of RPCS) {
      const args = (await f.db.query("SELECT pg_get_function_arguments($1::regprocedure) AS a", [`public.${fn}`])).rows[0].a;
      assert.doesNotMatch(args, /p_(user|actor|caller)\b/, fn);
    }
  } finally { await f.db.close(); }
});

// The refusals every RPC shares, by caller (the owner and the admin pass them on R).
const COMMON = {
  stranger: ["42501", NOT_ON_LIST, "forbidden"], other: ["42501", NOT_ON_LIST, "forbidden"], removed: ["42501", NOT_ON_LIST, "forbidden"],
  deleting: ["42501", NOT_ON_LIST, "account_unavailable"], anon: ["42501", /permission denied for function/, undefined],
};
const TARGETS = [["owner", owner], ["admin", tripAdmin], ["editor", editor], ["viewer", viewer], ["deleting", pending],
  ["stranger", stranger], ["removed", removed]];

test("role matrix: any admin changes editors and viewers; only the owner changes an admin; nobody changes the owner", async () => {
  const f = await membersFixture();
  try {
    const initial = await f.world();
    let cases = 0;
    for (const [name, uid] of CALLERS) {
      for (const [targetName, target] of TARGETS) {
        for (const role of ["editor", "viewer"]) {
          const label = `${name} makes ${targetName} ${role}`;
          await f.tx(async () => {
            const r = await f.setRole(uid, target, role);
            cases++;
            const expected = COMMON[name] ?? (["editor", "viewer"].includes(name) ? ["42501", ADMINS_ONLY_MEMBERS, "not_admin"]
              : targetName === "owner" ? ["23514", "clearlist_members: the owner's role doesn't change", "owner"]
              : ["deleting", "stranger", "removed"].includes(targetName) ? ["23514", "clearlist_members: not a member of this list", "not_member"]
              : targetName === "admin" && name === "admin" ? ["42501", OWNER_ONLY, "owner_only"] : null);
            if (expected) {
              refused(assert, r, ...expected);
              assert.deepEqual(await f.world(), initial, label);
              return;
            }
            assert.equal(r.ok, true, `${label} ${JSON.stringify(r)}`);
            assert.equal(r.data.members.find(m => m.userId === target).role, role, label);
            assert.equal((await f.roles())[target], role, label);
            // An admin made a viewer loses the grant; an editor keeps it.
            if (target === tripAdmin) assert.equal(await f.manager(R, tripAdmin), role === "editor", label);
          });
        }
      }
    }
    assert.equal(cases, CALLERS.length * TARGETS.length * 2);
    // Malformed requests, from anyone signed in.
    for (const args of [{ p_list: null, p_member: editor, p_role: "viewer" }, { p_list: R, p_member: null, p_role: "viewer" },
      { p_list: R, p_member: editor, p_role: null }, { p_list: R, p_member: editor, p_role: "owner" }, { p_list: R, p_member: editor, p_role: "Viewer" }]) {
      for (const uid of [owner, stranger]) refused(assert, await f.call(uid, "clearlist_set_member_role", args), "22023", INVALID_MEMBERS, "invalid_request");
    }
    assert.deepEqual(await f.world(), initial);
  } finally { await f.db.close(); }
});

test("removal matrix: any admin removes editors and viewers; only the owner removes an admin; nobody removes the owner or themselves", async () => {
  const f = await membersFixture();
  try {
    const initial = await f.world();
    let cases = 0;
    for (const [name, uid] of CALLERS) {
      for (const [targetName, target] of TARGETS) {
        const label = `${name} removes ${targetName}`;
        await f.tx(async () => {
          const r = await f.remove(uid, target);
          cases++;
          const self = uid === target;
          const expected = COMMON[name] ?? (["editor", "viewer"].includes(name) ? ["42501", ADMINS_ONLY_MEMBERS, "not_admin"]
            : self ? ["23514", "clearlist_members: leave the list instead", "self"]
            : targetName === "owner" ? ["23514", "clearlist_members: the owner can't be removed", "owner"]
            // Pat's account is being deleted, but he is still an admin: only the owner removes him.
            : name === "admin" && targetName === "deleting" ? ["42501", OWNER_ONLY, "owner_only"] : null);
          if (expected) {
            refused(assert, r, ...expected);
            assert.deepEqual(await f.world(), initial, label);
            return;
          }
          assert.equal(r.ok, true, `${label} ${JSON.stringify(r)}`);
          assert.equal(r.data.members.some(m => m.userId === target), false, label);
          assert.equal((await f.roles())[target], undefined, label);
          // Removing someone who isn't on the list changes nothing (a retried removal).
          if (["stranger", "removed"].includes(targetName)) assert.deepEqual(await f.world(), initial, label);
          else assert.equal((await f.grants()).some(g => g.startsWith(target)), false, label);
        });
      }
    }
    assert.equal(cases, CALLERS.length * TARGETS.length);
    // The owner removes Ada; then Ada's removal again is a no-op that still answers.
    assert.equal((await f.remove(owner, tripAdmin)).ok, true);
    const again = await f.remove(owner, tripAdmin);
    assert.equal(again.ok, true);
    assert.deepEqual(again.data.members.map(m => m.userId), [owner, editor, viewer, pending]);
    // Removing writes no feed row (as the owner's DELETE never did).
    assert.deepEqual(await f.feed(), []);
  } finally { await f.db.close(); }
});

test("transfer matrix: only the owner transfers, to a current member with an active account; repeating it changes nothing", async () => {
  const f = await membersFixture();
  try {
    const initial = await f.world();
    let cases = 0;
    for (const [name, uid] of CALLERS) {
      for (const [targetName, target] of TARGETS) {
        const label = `${name} transfers to ${targetName}`;
        await f.tx(async () => {
          const r = await f.transfer(uid, target);
          cases++;
          // Naming the owner who already is one changes nothing, for any member (a retried transfer).
          const expected = COMMON[name] ?? (targetName === "owner" ? null
            : name !== "owner" ? ["42501", OWNER_ONLY, "owner_only"]
            : ["deleting", "stranger", "removed"].includes(targetName) ? ["23514", "clearlist_members: not a member of this list", "not_member"] : null);
          if (expected) {
            refused(assert, r, ...expected);
            assert.deepEqual(await f.world(), initial, label);
            return;
          }
          assert.equal(r.ok, true, `${label} ${JSON.stringify(r)}`);
          assert.equal(r.data.ownerId, target, label);
          if (targetName === "owner") { assert.deepEqual(await f.world(), initial, label); return; }
          assert.deepEqual(Object.values(await f.owners()), [target, target, target, target], label);
          assert.equal((await f.roles())[target], "owner", label);
          assert.equal((await f.roles())[owner], "editor", label);
        });
      }
    }
    assert.equal(cases, CALLERS.length * TARGETS.length);
    for (const args of [{ p_list: null, p_new_owner: editor }, { p_list: R, p_new_owner: null }]) {
      refused(assert, await f.call(owner, "clearlist_transfer_ownership", args), "22023", INVALID_MEMBERS, "invalid_request");
    }
    // Twice: the second call finds Eddie already the owner, and writes nothing more.
    assert.equal((await f.transfer(owner, editor)).ok, true);
    const once = await f.world();
    const twice = await f.transfer(owner, editor);
    assert.equal(twice.ok, true);
    assert.equal(twice.data.ownerId, editor);
    assert.deepEqual(await f.world(), once);
    assert.deepEqual(await f.feed(), [["owner_changed", owner, "Eddie"]]);
  } finally { await f.db.close(); }
});

test("trip admins: only the owner appoints or removes them; an admin can still step down", async () => {
  const f = await membersFixture();
  try {
    const initial = await f.world();
    // Ada appoints nobody and removes nobody (Pat included); the owner and not_member checks still come first.
    for (const [target, enabled] of [[editor, true], [viewer, true], [editor, false]]) {
      refused(assert, await f.setAdmin(tripAdmin, target, enabled), "42501", OWNER_ONLY, "owner_only");
    }
    refused(assert, await f.setAdmin(tripAdmin, pending, false), "23514", undefined, "not_member");
    refused(assert, await f.setAdmin(tripAdmin, owner, false), "23514", undefined, "owner");
    refused(assert, await f.setAdmin(tripAdmin, stranger, true), "23514", undefined, "not_member");
    refused(assert, await f.setAdmin(editor, viewer, true), "42501", ADMINS_ONLY, "forbidden");
    assert.deepEqual(await f.world(), initial);
    // "Making" herself an admin again changes nothing.
    assert.deepEqual((await f.setAdmin(tripAdmin, tripAdmin, true)).data, { tripId: R, adminIds: [tripAdmin], memberRole: "editor" });
    assert.deepEqual(await f.world(), initial);
    // The owner appoints Vera (a viewer: she becomes an editor) and Eddie, and removes Eddie.
    assert.deepEqual((await f.setAdmin(owner, viewer, true)).data, { tripId: R, adminIds: [tripAdmin, viewer].sort(), memberRole: "editor" });
    assert.equal((await f.setAdmin(owner, editor, true)).ok, true);
    assert.equal((await f.setAdmin(owner, editor, false)).ok, true);
    // Ada steps down; Vera can't remove Ada's admin before that, or Eddie's role after.
    refused(assert, await f.setAdmin(viewer, tripAdmin, false), "42501", OWNER_ONLY, "owner_only");
    assert.deepEqual((await f.setAdmin(tripAdmin, tripAdmin, false)).data, { tripId: R, adminIds: [viewer], memberRole: "editor" });
    assert.deepEqual(await f.feed(), [["admin_added", owner, "Vera"], ["admin_added", owner, "Eddie"], ["admin_removed", owner, "Eddie"],
      ["admin_removed", tripAdmin, "Ada"]]);
  } finally { await f.db.close(); }
});

test("making a viewer an admin makes them an editor for good: removing admin leaves an editor any admin can then manage", async () => {
  const f = await membersFixture();
  try {
    assert.equal((await f.setAdmin(owner, viewer, true)).data.memberRole, "editor");
    // While she is an admin, Ada can't change her role; the owner can.
    refused(assert, await f.setRole(tripAdmin, viewer, "viewer"), "42501", OWNER_ONLY, "owner_only");
    refused(assert, await f.remove(tripAdmin, viewer), "42501", OWNER_ONLY, "owner_only");
    assert.equal((await f.setAdmin(owner, viewer, false)).data.memberRole, "editor");
    assert.equal((await f.roles())[viewer], "editor");
    assert.equal(await f.manager(R, viewer), false);
    // Now an ordinary editor: Ada may make her a viewer, and that takes no admin with it (she has none).
    assert.equal((await f.setRole(tripAdmin, viewer, "viewer")).ok, true);
    assert.equal((await f.roles())[viewer], "viewer");
    // The owner making an admin a viewer takes the grant, and making them an editor again doesn't bring it back.
    assert.equal((await f.setRole(owner, tripAdmin, "viewer")).ok, true);
    assert.equal((await f.setRole(owner, tripAdmin, "editor")).ok, true);
    assert.equal(await f.manager(R, tripAdmin), false);
    assert.deepEqual(await f.consents(), [owner]);
  } finally { await f.db.close(); }
});

test("members state: every member reads it; the flags say who may do what and who would take over", async () => {
  const f = await membersFixture();
  try {
    const flags = async uid => {
      const r = await f.members(uid);
      assert.equal(r.ok, true, `${uid} ${JSON.stringify(r)}`);
      const { myRole, canManageMembers, canManageAdmins, canTransfer, successorId, ownerId, isTrip, listId } = r.data;
      return { myRole, canManageMembers, canManageAdmins, canTransfer, successorId, ownerId, isTrip, listId };
    };
    const base = { successorId: tripAdmin, ownerId: owner, isTrip: true, listId: R };
    assert.deepEqual(await flags(owner), { ...base, myRole: "owner", canManageMembers: true, canManageAdmins: true, canTransfer: true });
    assert.deepEqual(await flags(tripAdmin), { ...base, myRole: "editor", canManageMembers: true, canManageAdmins: false, canTransfer: false });
    assert.deepEqual(await flags(editor), { ...base, myRole: "editor", canManageMembers: false, canManageAdmins: false, canTransfer: false });
    assert.deepEqual(await flags(viewer), { ...base, myRole: "viewer", canManageMembers: false, canManageAdmins: false, canTransfer: false });
    // Members in join order, with names, join times and admin flags (Pat's account is being deleted: not an admin now).
    assert.deepEqual((await f.members(viewer)).data.members, [
      { userId: owner, role: "owner", displayName: "Olive", joinedAt: "2026-01-01T00:00:00Z", isAdmin: false },
      { userId: editor, role: "editor", displayName: "Eddie", joinedAt: "2026-01-02T00:00:00Z", isAdmin: false },
      { userId: viewer, role: "viewer", displayName: "Vera", joinedAt: "2026-01-03T00:00:00Z", isAdmin: false },
      { userId: pending, role: "editor", displayName: "Pat", joinedAt: "2026-01-04T00:00:00Z", isAdmin: false },
      { userId: tripAdmin, role: "editor", displayName: "Ada", joinedAt: "2026-01-05T00:00:00Z", isAdmin: true }]);
    // A stop answers for its trip.
    assert.deepEqual((await f.members(viewer, T1)).data, (await f.members(viewer, R)).data);
    // Off the list, any id gets the same refusal; a plain list has no admins but its owner.
    for (const uid of [stranger, other, removed]) {
      for (const list of [R, S1, L, P, randomUUID()]) refused(assert, await f.members(uid, list), "42501", NOT_ON_LIST, "forbidden");
    }
    refused(assert, await f.members(pending), "42501", NOT_ON_LIST, "account_unavailable");
    refused(assert, await f.members(null), "42501", /permission denied/);
    refused(assert, await f.members(owner, null), "22023", INVALID_MEMBERS, "invalid_request");
    const plain = (await f.members(editor, L)).data;
    assert.deepEqual([plain.isTrip, plain.canManageMembers, plain.canManageAdmins, plain.successorId], [false, false, false, editor]);
    assert.deepEqual((await f.members(owner, P)).data.members, []);
    assert.equal((await f.members(owner, P)).data.successorId, null);
    // A deleted list: nobody is a member any more.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [L]);
    refused(assert, await f.members(owner, L), "42501", NOT_ON_LIST, "forbidden");
  } finally { await f.db.close(); }
});

test("a plain list's delegated admins (lead decision P2): only the owner appoints them; they manage non-admins", async () => {
  const f = await membersFixture();
  try {
    refused(assert, await f.setRole(editor, viewer, "editor", L), "42501", ADMINS_ONLY_MEMBERS, "not_admin");
    refused(assert, await f.remove(editor, viewer, L), "42501", ADMINS_ONLY_MEMBERS, "not_admin");
    // Ada administers the trip, not this list (she isn't on it).
    refused(assert, await f.setRole(tripAdmin, viewer, "editor", L), "42501", NOT_ON_LIST, "forbidden");
    // Before 20261219100000 a plain list had no delegated admins; the owner now appoints them, as on a trip.
    refused(assert, await f.setAdmin(editor, viewer, true, L), "42501", "Only trip admins can do this", "forbidden");
    assert.equal((await f.setAdmin(owner, editor, true, L)).ok, true);
    const state = (await f.members(editor, L)).data;
    assert.deepEqual([state.canManageMembers, state.canManageAdmins, state.canTransfer, state.successorId], [true, false, false, editor]);
    assert.deepEqual(state.members.map(m => [m.userId, m.isAdmin]), [[owner, false], [editor, true], [viewer, false]]);
    assert.equal((await f.members(owner, L)).data.canManageAdmins, true);
    // Eddie, an admin now, manages Vera; only Olive changes or removes Eddie.
    assert.equal((await f.setRole(editor, viewer, "editor", L)).ok, true);
    assert.equal((await f.setRole(editor, viewer, "viewer", L)).ok, true);
    refused(assert, await f.setAdmin(editor, viewer, true, L), "42501", OWNER_ONLY, "owner_only");
    assert.equal((await f.remove(editor, viewer, L)).ok, true);
    assert.deepEqual(Object.keys(await f.roles(L)).sort(), [owner, editor].sort());
    // Made a viewer, he loses the grant (list_shares_demote_trip_admin), and with it the rights.
    assert.equal((await f.setRole(owner, editor, "viewer", L)).ok, true);
    assert.deepEqual((await f.db.query("SELECT user_id FROM trip_admins WHERE trip_id=$1", [L])).rows, []);
    refused(assert, await f.setRole(editor, owner, "editor", L), "42501", ADMINS_ONLY_MEMBERS, "not_admin");
  } finally { await f.db.close(); }
});

test("older apps' direct writes: the owner still PATCHes roles and DELETEs members; nobody makes or unmakes an owner row or moves a membership", async () => {
  const f = await membersFixture();
  try {
    // What an older owner app does (API_CONTRACT §5.12) still works.
    assert.equal((await f.as(owner, "UPDATE list_shares SET role='editor' WHERE list_id=$1 AND user_id=$2 RETURNING user_id", [R, viewer])).length, 1);
    assert.equal((await f.as(owner, "UPDATE list_shares SET display_name='Olive' WHERE list_id=$1 AND user_id=$2 RETURNING user_id", [R, owner])).length, 1);
    assert.equal((await f.as(owner, "UPDATE list_shares SET role='owner' WHERE list_id=$1 AND user_id=$2 RETURNING user_id", [R, owner])).length, 1);
    assert.equal((await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2 RETURNING user_id", [R, viewer])).length, 1);
    const before = await f.world();
    // No app sends these; they are refused, whoever's row it is.
    const ownerRole = f.refusal("42501", "Only a transfer changes the owner", "owner_role");
    await assert.rejects(f.as(owner, "UPDATE list_shares SET role='owner' WHERE list_id=$1 AND user_id=$2", [R, editor]), ownerRole);
    await assert.rejects(f.as(owner, "UPDATE list_shares SET role='editor' WHERE list_id=$1 AND user_id=$2", [R, owner]), ownerRole);
    await assert.rejects(f.as(owner, "UPDATE list_shares SET role='viewer' WHERE list_id=$1", [R]), ownerRole);
    const fixed = f.refusal("42501", "A membership can't move", "membership_fixed");
    await assert.rejects(f.as(owner, "UPDATE list_shares SET user_id=$3 WHERE list_id=$1 AND user_id=$2", [R, editor, stranger]), fixed);
    await assert.rejects(f.as(owner, "UPDATE list_shares SET list_id=$3 WHERE list_id=$1 AND user_id=$2", [R, editor, L]), fixed);
    // A stop's membership still gets the tree's own refusal first.
    await assert.rejects(f.as(owner, "UPDATE list_shares SET list_id=$3 WHERE list_id=$1 AND user_id=$2", [R, editor, S1]),
      f.refusal("42501", "Share the whole trip instead.", "share_root"));
    // The owner's own row alone, while others remain: refused at commit (nobody could manage the list after).
    await assert.rejects(f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, owner]),
      f.refusal("42501", "The owner can't leave this way", "owner_leave"));
    // A delegated admin's direct writes reach nothing (RLS reads the owner role); a member's own leave still works.
    assert.deepEqual(await f.as(tripAdmin, "UPDATE list_shares SET role='viewer' WHERE list_id=$1 AND user_id=$2 RETURNING user_id", [R, editor]), []);
    assert.deepEqual(await f.as(tripAdmin, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2 RETURNING user_id", [R, editor]), []);
    assert.deepEqual(await f.world(), before);
    assert.equal((await f.as(editor, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2 RETURNING user_id", [R, editor])).length, 1);
    // Server code still writes as before: display names, the service role, and Stop Sharing (every row at once).
    await f.as(viewer, "SELECT set_display_name('Vee')");
    assert.equal((await f.service("UPDATE list_shares SET role='viewer' WHERE list_id=$1 AND user_id=$2 RETURNING user_id", [L, editor])).length, 1);
    assert.equal((await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 RETURNING user_id", [R])).length, 3);
    assert.deepEqual(await f.roles(), {});
    // The owner's row alone on a list nobody else is on: that is Stop Sharing too.
    await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 AND user_id <> $2", [L, owner]);
    assert.equal((await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 RETURNING user_id", [L])).length, 1);
  } finally { await f.db.close(); }
});
