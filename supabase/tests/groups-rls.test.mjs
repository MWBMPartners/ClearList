import assert from "node:assert/strict";
import test from "node:test";
import { ACTORS, existingLists, observe } from "./existing-lists-fixture.mjs";
import {
  a1, a2, a3, a4, A, B, B2, b1, b2, BILL, D, G, g1, GA, GE, groupsFixture, GV, INV_A, INV_G, LE, LV, M, NEW, O, P, Q, R, refused, S, s1, s2, X,
} from "./groups-fixture.mjs";

// List groups: the RLS matrix (docs/groups/DESIGN.md §6.1; 20261219100000_list_groups). A person's role on a list is
// the higher of their role on its root and on its group; someone on one list of a group alone never reaches the
// group, its other lists or its memberships; and every list outside a group answers exactly as before.

const ACTOR = { O, GA, GE, GV, LE, LV, B2, X, D };
const everyone = ["O", "GA", "GE", "GV", "LE", "LV", "B2", "X", "D"];
// Who reads each object, and who may change it (owner or editor through the root or the group). D's account is
// being deleted: the restrictive policy hides everything from her.
const GROUP_READ = ["O", "GA", "GE", "GV", "B2"], A_READ = ["O", "GA", "GE", "GV", "LE", "LV", "B2"];
const GROUP_WRITE = ["O", "GA", "GE"], A_WRITE = ["O", "GA", "GE", "LE", "B2"];
const READS = [
  ["grocery_lists", G, GROUP_READ], ["grocery_lists", A, A_READ], ["grocery_lists", B, GROUP_READ],
  ["list_items", g1, GROUP_READ], ...[a1, a2, a3, a4].map(i => ["list_items", i, A_READ]), ...[b1, b2].map(i => ["list_items", i, GROUP_READ]),
  ["bills", BILL, A_READ], ["share_invites", INV_G, ["O"]], ["share_invites", INV_A, ["O"]],
  // The plain list P, the personal list Q, Gail's own list M and the trip R with its stop S: unchanged by groups.
  ["grocery_lists", P, ["O", "GE", "LE"]], ["grocery_lists", Q, ["O"]], ["grocery_lists", M, ["GA", "LE"]],
  ["grocery_lists", R, ["O", "GE", "GA"]], ["grocery_lists", S, ["O", "GE", "GA"]], ["list_items", s1, ["O", "GE", "GA"]], ["list_items", s2, ["O", "GE", "GA"]],
];
const WRITES = [
  ["grocery_lists", G, GROUP_WRITE], ["grocery_lists", A, A_WRITE], ["grocery_lists", B, GROUP_WRITE],
  ["list_items", g1, GROUP_WRITE], ...[a1, a2, a3, a4].map(i => ["list_items", i, A_WRITE]), ...[b1, b2].map(i => ["list_items", i, GROUP_WRITE]),
  ["grocery_lists", P, ["O", "GE"]], ["grocery_lists", R, ["O", "GE", "GA"]], ["list_items", s2, ["O", "GE", "GA"]],
];

test("reads and writes: the higher of the group role and the list role, per actor and object", async () => {
  const f = await groupsFixture();
  try {
    for (const [table, rowID, allowed] of READS) {
      const seen = [];
      for (const name of everyone) if ((await f.attempt(ACTOR[name], `SELECT id FROM ${table} WHERE id=$1`, [rowID])).rows?.length) seen.push(name);
      assert.deepEqual(seen.sort(), [...allowed].sort(), `read ${table} ${rowID}`);
    }
    for (const [table, rowID, allowed] of WRITES) {
      const changed = [];
      for (const name of everyone) {
        await f.tx(async () => {
          const r = await f.attempt(ACTOR[name], `UPDATE ${table} SET name = name WHERE id=$1 RETURNING id`, [rowID]);
          if (r.rows?.length) changed.push(name);
        });
      }
      assert.deepEqual(changed.sort(), [...allowed].sort(), `update ${table} ${rowID}`);
    }
    // The feed and the RSVPs follow the list.
    const feedOf = async (uid, list) => (await f.attempt(uid, "SELECT count(*)::int AS n FROM list_activity WHERE list_id=$1", [list])).rows?.[0].n ?? 0;
    const rsvpsOf = async (uid, list) => (await f.attempt(uid, "SELECT count(*)::int AS n FROM list_rsvps WHERE list_id=$1", [list])).rows?.[0].n ?? 0;
    for (const name of everyone) {
      const uid = ACTOR[name];
      assert.equal(await feedOf(uid, G) > 0, GROUP_READ.includes(name), `feed G ${name}`);
      assert.equal(await feedOf(uid, A) > 0, A_READ.includes(name), `feed A ${name}`);
      assert.equal(await feedOf(uid, B) > 0, GROUP_READ.includes(name), `feed B ${name}`);
      assert.equal(await rsvpsOf(uid, A), A_READ.includes(name) ? 2 : 0, `rsvps A ${name}`);
      assert.equal(await rsvpsOf(uid, B), GROUP_READ.includes(name) ? 1 : 0, `rsvps B ${name}`);
    }
    // Memberships stay per row: the group's are read by the group's members, a list's own by that list's.
    const sharesOf = async (uid, list) => (await f.attempt(uid, "SELECT user_id FROM list_shares WHERE list_id=$1", [list])).rows?.length ?? 0;
    for (const name of everyone) {
      assert.equal(await sharesOf(ACTOR[name], G) > 0, GROUP_READ.includes(name), `shares G ${name}`);
      assert.equal(await sharesOf(ACTOR[name], A) > 0, ["O", "LE", "LV", "B2"].includes(name), `shares A ${name}`);
    }
    // The effective role, as every policy reads it.
    const role = async (uid, list) => (await f.attempt(uid, "SELECT public.clearlist_tree_role($1) AS r", [list])).rows[0].r;
    assert.deepEqual([await role(B2, A), await role(B2, B), await role(B2, G)], ["editor", "viewer", "viewer"]);
    assert.deepEqual([await role(GV, A), await role(LE, A), await role(LE, B), await role(LE, G)], ["viewer", "editor", null, null]);
    assert.deepEqual([await role(GA, A), await role(O, A), await role(X, A)], ["editor", "owner", null]);
  } finally { await f.db.close(); }
});

test("Bea (group viewer, list editor) writes A and only reads B; viewers add nothing anywhere", async () => {
  const f = await groupsFixture();
  try {
    assert.equal((await f.attempt(B2, "INSERT INTO list_items(list_id,user_id,name) VALUES ($1,$2,'Jam') RETURNING id", [A, B2])).ok, true);
    refused(assert, await f.attempt(B2, "INSERT INTO list_items(list_id,user_id,name) VALUES ($1,$2,'Jam') RETURNING id", [B, B2]), "42501");
    assert.equal((await f.attempt(B2, "UPDATE list_items SET name='Wholemeal' WHERE id=$1 RETURNING id", [a2])).rows.length, 1);
    assert.equal((await f.attempt(B2, "UPDATE list_items SET name='Recycling' WHERE id=$1 RETURNING id", [b1])).rows.length, 0);
    for (const [uid, list] of [[GV, A], [GV, B], [LV, A]]) {
      refused(assert, await f.attempt(uid, "INSERT INTO list_items(list_id,user_id,name) VALUES ($1,$2,'x') RETURNING id", [list, uid]), "42501");
    }
    // A list-only editor adds to A, never to B or G.
    assert.equal((await f.attempt(LE, "INSERT INTO list_items(list_id,user_id,name) VALUES ($1,$2,'Ham') RETURNING id", [A, LE])).ok, true);
    for (const list of [B, G]) {
      refused(assert, await f.attempt(LE, "INSERT INTO list_items(list_id,user_id,name) VALUES ($1,$2,'x') RETURNING id", [list, LE]), "42501");
    }
    // RSVPs: anyone with a role on the list, through the group too.
    for (const [uid, list, ok] of [[GE, B, true], [GV, A, true], [LE, A, true], [LE, B, false], [X, A, false]]) {
      const r = await f.call(uid, "clearlist_set_rsvp", { p_list: list, p_status: "going" });
      assert.equal(r.ok, ok, `${uid} ${list} ${JSON.stringify(r)}`);
    }
  } finally { await f.db.close(); }
});

test("a list-only member can't reach the group, its other lists or its memberships, and the members reply hides the group", async () => {
  const f = await groupsFixture();
  try {
    for (const uid of [LE, LV]) {
      assert.deepEqual((await f.attempt(uid, "SELECT id FROM grocery_lists WHERE id = ANY($1)", [[G, B]])).rows, []);
      assert.deepEqual((await f.attempt(uid, "SELECT id FROM list_shares WHERE list_id=$1", [G])).rows, []);
      assert.deepEqual((await f.attempt(uid, "SELECT id FROM list_items WHERE list_id = ANY($1)", [[G, B]])).rows, []);
      assert.deepEqual((await f.attempt(uid, "SELECT id FROM list_activity WHERE list_id = ANY($1)", [[G, B]])).rows, []);
      // Their list row names a group id they can't resolve.
      assert.equal((await f.attempt(uid, "SELECT group_id FROM grocery_lists WHERE id=$1", [A])).rows[0].group_id, G);
      const state = (await f.call(uid, "clearlist_list_members", { p_list: A })).data;
      assert.equal(state.groupId, null);
      assert.equal(state.isGroup, false);
      // The people who reach A through the group, by name and role; nothing about the group itself.
      assert.deepEqual(state.groupMembers.map(m => [m.displayName, m.role, m.isAdmin]),
        [["Olive", "owner", false], ["Gail", "editor", true], ["Gene", "editor", false], ["Gwen", "viewer", false], ["Bea", "viewer", false], ["Dora", "editor", false]]);
      assert.deepEqual(Object.keys(state.groupMembers[0]).sort(), ["displayName", "isAdmin", "joinedAt", "role", "userId"]);
      assert.doesNotMatch(JSON.stringify(state), new RegExp(`${G}|Family`));
      // The group's own replies are refused as for any list they aren't on.
      refused(assert, await f.call(uid, "clearlist_list_members", { p_list: G }), "42501", "Not a member of this list", "forbidden");
      refused(assert, await f.call(uid, "clearlist_list_members", { p_list: B }), "42501", "Not a member of this list", "forbidden");
    }
    // Someone on the group sees the group id on A.
    assert.equal((await f.call(GV, "clearlist_list_members", { p_list: A })).data.groupId, G);
    const g = (await f.call(GE, "clearlist_list_members", { p_list: G })).data;
    assert.deepEqual([g.isGroup, g.groupId, g.groupMembers, g.myRole], [true, null, [], "editor"]);
  } finally { await f.db.close(); }
});

test("existing lists: every answer is as before, except that a shared list's items are no longer hard-deleted by clients (D26)", async () => {
  // 20261226100000 (recipes and meals) and 20261228100000 (the trip hub) edit clearlist_scrub_items, so they are left out with the file that makes it.
  const before = await existingLists({ skip: [...NEW, "20261226100000", "20261228100000", "20270101100000"] });
  let old;
  try { old = await observe(before); } finally { await before.db.close(); }
  const after = await existingLists();
  try {
    const now = await observe(after);
    for (const [name] of ACTORS) {
      const { ["delete list_items"]: oldDelete, ...oldRest } = old[name];
      const { ["delete list_items"]: newDelete, ...newRest } = now[name];
      assert.deepEqual(newRest, oldRest, name);
      // Hard deletes: only the owner's, on a list nobody else is on (Personal, and Vera's own list); service as before.
      const personal = { owner: ["00000000-0000-4000-8000-000000000221"], viewer: ["00000000-0000-4000-8000-000000000261"] };
      if (name === "service" || typeof oldDelete === "string") assert.deepEqual(newDelete, oldDelete, name);
      else assert.deepEqual(newDelete, personal[name] ?? [], name);
    }
    // Before, an editor could hard-delete any item of a list they edit.
    assert.equal(old.editor["delete list_items"].length > 0, true);
  } finally { await after.db.close(); }
});
