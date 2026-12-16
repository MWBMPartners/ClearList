import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { baseDb, patch, pendingPatches, sqlForPglite } from "./schema-fixture.mjs";
import {
  ACTORS, ADMINS_ONLY, catalog, editor, id, INVALID, L, NOT_MEMBER, other, owner, P, pending, PS, R, removed, S1, stranger, T1,
  TRIP_AI, tripAdmin, tripAiFixture, viewer, XR,
} from "./trip-ai-fixture.mjs";

// Trip admins and the AI planning switch (20261216150000_trip_ai, part 1;
// the AI trips plan's batch B1a; contract android/docs/API_CONTRACT.md §2.14,
// §3.28). Olive owns trip R, shared with Eddie (editor), Vera (viewer), Ada
// (editor, admin) and Pat (editor, admin, account being deleted); Remy was an
// admin and was removed; Sam is on nothing; Xavi owns trip XR.

// The schema just before this file, then this file (later AI trip batches append to it).
const BEFORE = pendingPatches.filter(p => p.version >= TRIP_AI).map(p => p.version);
const RPC = "clearlist_set_trip_admin";
const TABLES = ["clearlist_trip_ai_beta_users", "clearlist_trip_ai_settings", "trip_admins"];
const FUNCTIONS = ["clearlist_set_trip_admin(uuid,uuid,boolean)", "clearlist_trip_ai_generation_allowed(uuid)",
  "clearlist_trip_ai_manager(uuid,uuid)", "grocery_lists_release_trip_admins()", "list_activity_admin_actions()",
  "list_shares_demote_trip_admin()", "list_shares_release_trip_admin()"];
const OLD_ACTIONS = "CHECK ((action = ANY (ARRAY['added'::text, 'checked'::text, 'unchecked'::text, 'deleted'::text, 'joined'::text, 'left'::text, 'claimed'::text, 'assigned'::text, 'unassigned'::text])))";
const NEW_ACTIONS = "CHECK ((action = ANY (ARRAY['added'::text, 'checked'::text, 'unchecked'::text, 'deleted'::text, 'joined'::text, 'left'::text, 'claimed'::text, 'assigned'::text, 'unassigned'::text, 'admin_added'::text, 'admin_removed'::text])))";

const setAdmin = (f, uid, member, enabled, trip = R) => f.call(uid, RPC, { p_trip: trip, p_member: member, p_enabled: enabled });
const refused = (r, code, message, hint) => {
  assert.equal(r.ok, false, JSON.stringify(r));
  assert.equal(r.code, code, JSON.stringify(r));
  if (message instanceof RegExp) assert.match(r.message, message); else if (message !== undefined) assert.equal(r.message, message);
  if (hint !== undefined) assert.equal(r.hint, hint, JSON.stringify(r));
};
/** The state a refused call must leave alone: grants, memberships and admin feed rows of every trip. */
const snapshot = async f => ({
  grants: (await f.db.query("SELECT trip_id || '|' || user_id || '|' || COALESCE(granted_by::text, '-') AS k FROM trip_admins ORDER BY 1")).rows.map(r => r.k),
  shares: (await f.db.query("SELECT list_id || '|' || user_id || '|' || role AS k FROM list_shares ORDER BY 1")).rows.map(r => r.k),
  feed: (await f.adminActivity()).length,
});
const g = (user, by = owner) => `${user}|${by ?? "-"}`;

test("the file adds only its tables, functions, triggers, the widened action check and their grants", async () => {
  const { db } = await baseDb({ skip: BEFORE });
  try {
    const before = await catalog(db);
    await db.exec(sqlForPglite(patch(TRIP_AI)));
    const after = await catalog(db);
    // The one thing replaced: the activity action check, by name, with two more actions.
    assert.deepEqual([...before].filter(k => !after.has(k)), [`con:list_activity:list_activity_action_check:${OLD_ACTIONS}`]);
    const added = [...after].filter(k => !before.has(k));
    const kinds = prefix => added.filter(k => k.startsWith(prefix)).sort();
    assert.deepEqual(kinds("rel:"), TABLES.map(t => `rel:r:${t}`));
    assert.deepEqual(kinds("con:"), [
      "con:clearlist_trip_ai_beta_users:clearlist_trip_ai_beta_users_pkey:PRIMARY KEY (user_id)",
      "con:clearlist_trip_ai_beta_users:clearlist_trip_ai_beta_users_user_id_fkey:FOREIGN KEY (user_id) REFERENCES auth.users(id) ON DELETE CASCADE",
      "con:clearlist_trip_ai_settings:clearlist_trip_ai_settings_generation_values:CHECK ((generation = ANY (ARRAY['off'::text, 'beta'::text, 'on'::text])))",
      "con:clearlist_trip_ai_settings:clearlist_trip_ai_settings_one_row:CHECK (id)",
      "con:clearlist_trip_ai_settings:clearlist_trip_ai_settings_pkey:PRIMARY KEY (id)",
      "con:clearlist_trip_ai_settings:clearlist_trip_ai_settings_policy_version_range:CHECK ((policy_version >= 1))",
      `con:list_activity:list_activity_action_check:${NEW_ACTIONS}`,
      "con:trip_admins:trip_admins_granted_by_fkey:FOREIGN KEY (granted_by) REFERENCES auth.users(id) ON DELETE SET NULL",
      "con:trip_admins:trip_admins_pkey:PRIMARY KEY (trip_id, user_id)",
      "con:trip_admins:trip_admins_trip_id_fkey:FOREIGN KEY (trip_id) REFERENCES grocery_lists(id) ON DELETE CASCADE",
      "con:trip_admins:trip_admins_user_id_fkey:FOREIGN KEY (user_id) REFERENCES auth.users(id) ON DELETE CASCADE",
    ]);
    assert.deepEqual(kinds("idx:"), [
      "idx:clearlist_trip_ai_beta_users:clearlist_trip_ai_beta_users_pkey:CREATE UNIQUE INDEX clearlist_trip_ai_beta_users_pkey ON public.clearlist_trip_ai_beta_users USING btree (user_id)",
      "idx:clearlist_trip_ai_settings:clearlist_trip_ai_settings_pkey:CREATE UNIQUE INDEX clearlist_trip_ai_settings_pkey ON public.clearlist_trip_ai_settings USING btree (id)",
      "idx:trip_admins:trip_admins_granted_by:CREATE INDEX trip_admins_granted_by ON public.trip_admins USING btree (granted_by) WHERE (granted_by IS NOT NULL)",
      "idx:trip_admins:trip_admins_pkey:CREATE UNIQUE INDEX trip_admins_pkey ON public.trip_admins USING btree (trip_id, user_id)",
      "idx:trip_admins:trip_admins_user:CREATE INDEX trip_admins_user ON public.trip_admins USING btree (user_id)",
    ]);
    // Only the restrictive active-account policy every public table carries; no permissive policy, so no client row.
    const active = "( SELECT clearlist_account_active() AS clearlist_account_active)";
    assert.deepEqual(kinds("pol:"), TABLES.map(t => `pol:${t}:clearlist: active account:RESTRICTIVE:{authenticated}:ALL:${active}:${active}`));
    // Clean-ups on membership and trip-shape changes only, and the feed guard on the two new actions only.
    assert.deepEqual(kinds("trg:"), [
      "trg:grocery_lists:grocery_lists_release_trip_admins:CREATE TRIGGER grocery_lists_release_trip_admins AFTER UPDATE OF parent_list_id, user_id, layout ON public.grocery_lists FOR EACH ROW WHEN (((old.parent_list_id IS NULL) AND (old.layout = 'itinerary'::text) AND ((new.parent_list_id IS NOT NULL) OR (new.layout IS DISTINCT FROM 'itinerary'::text) OR (new.user_id IS DISTINCT FROM old.user_id)))) EXECUTE FUNCTION grocery_lists_release_trip_admins()",
      "trg:list_activity:list_activity_admin_actions:CREATE TRIGGER list_activity_admin_actions BEFORE INSERT ON public.list_activity FOR EACH ROW WHEN ((new.action = ANY (ARRAY['admin_added'::text, 'admin_removed'::text]))) EXECUTE FUNCTION list_activity_admin_actions()",
      "trg:list_shares:list_shares_demote_trip_admin:CREATE TRIGGER list_shares_demote_trip_admin AFTER UPDATE OF role, user_id, list_id ON public.list_shares FOR EACH ROW WHEN (((new.role IS DISTINCT FROM 'editor'::text) OR (new.user_id IS DISTINCT FROM old.user_id) OR (new.list_id IS DISTINCT FROM old.list_id))) EXECUTE FUNCTION list_shares_demote_trip_admin()",
      "trg:list_shares:list_shares_release_trip_admin:CREATE TRIGGER list_shares_release_trip_admin AFTER DELETE ON public.list_shares FOR EACH ROW EXECUTE FUNCTION list_shares_release_trip_admin()",
    ]);
    // Every function has an empty search_path; all but the feed guard (which reads current_user) are SECURITY DEFINER.
    assert.deepEqual(kinds("fn:"), FUNCTIONS.map(fn => `fn:${fn}:${fn !== "list_activity_admin_actions()"}:search_path=""`).sort());
    // The RPC for signed-in users only; the helpers for the service role only; the trigger functions keep the
    // service role's EXECUTE from the snapshot's default privileges (as plan_votes' do); anon nothing.
    assert.deepEqual(kinds("exec:"), [
      "exec:clearlist_set_trip_admin(uuid,uuid,boolean):authenticated",
      "exec:clearlist_trip_ai_generation_allowed(uuid):service_role",
      "exec:clearlist_trip_ai_manager(uuid,uuid):service_role",
      "exec:grocery_lists_release_trip_admins():service_role",
      "exec:list_activity_admin_actions():service_role",
      "exec:list_shares_demote_trip_admin():service_role",
      "exec:list_shares_release_trip_admin():service_role",
    ]);
    // No client privilege on the tables; the service role has plain DML only.
    assert.deepEqual(kinds("grant:"), TABLES.flatMap(t => ["DELETE", "INSERT", "SELECT", "UPDATE"].map(p => `grant:${t}:service_role:${p}`)).sort());
    for (const table of TABLES) assert.equal((await db.query("SELECT relrowsecurity FROM pg_class WHERE oid = $1::regclass", [`public.${table}`])).rows[0].relrowsecurity, true, table);
    assert.deepEqual(kinds("pub:"), []);
    assert.deepEqual(added.filter(k => !/^(rel|con|idx|pol|trg|fn|exec|grant|pub):/.test(k)), []);
    // The switch starts off, with one row.
    assert.deepEqual((await db.query("SELECT id, generation, policy_version FROM clearlist_trip_ai_settings")).rows, [{ id: true, generation: "off", policy_version: 1 }]);
    assert.deepEqual([...await catalog(db)].sort(), [...after].sort());
  } finally { await db.close(); }
});

test("no client role can read or write the new tables directly", async () => {
  const f = await tripAiFixture();
  try {
    await f.db.query("INSERT INTO clearlist_trip_ai_beta_users(user_id) VALUES ($1)", [owner]);
    const before = await snapshot(f);
    const writes = {
      clearlist_trip_ai_settings: ["INSERT INTO clearlist_trip_ai_settings(id) VALUES (true)", "UPDATE clearlist_trip_ai_settings SET generation='on'", "DELETE FROM clearlist_trip_ai_settings"],
      clearlist_trip_ai_beta_users: ["INSERT INTO clearlist_trip_ai_beta_users(user_id) VALUES ($1)", "UPDATE clearlist_trip_ai_beta_users SET added_at=now()", "DELETE FROM clearlist_trip_ai_beta_users"],
      trip_admins: ["INSERT INTO trip_admins(trip_id,user_id) VALUES ('" + R + "', $1)", "UPDATE trip_admins SET granted_by=$1", "DELETE FROM trip_admins"],
    };
    for (const [name, uid] of ACTORS) {
      for (const table of TABLES) {
        const denied = f.refusal("42501", new RegExp(`permission denied for table ${table}`));
        await assert.rejects(f.as(uid, `SELECT * FROM ${table}`), denied, `${name} select ${table}`);
        for (const sql of writes[table]) {
          await assert.rejects(f.as(uid, sql, sql.includes("$1") ? [uid ?? owner] : []), denied, `${name} ${sql}`);
        }
      }
    }
    assert.deepEqual(await snapshot(f), before);
    assert.deepEqual((await f.db.query("SELECT generation FROM clearlist_trip_ai_settings")).rows, [{ generation: "off" }]);
    // The service role reads them (the Edge function's helpers run as definer, but operators use it).
    assert.equal((await f.service("SELECT * FROM trip_admins")).length, 2);
  } finally { await f.db.close(); }
});

test("every new definer function has search_path '' and only its documented EXECUTE grants", async () => {
  const f = await tripAiFixture();
  try {
    const rows = (await f.db.query(`SELECT p.oid::regprocedure::text AS fn, p.prosecdef, p.proconfig,
        COALESCE((SELECT array_agg(g.role ORDER BY g.role) FROM (
                    SELECT CASE WHEN a.grantee = 0 THEN 'PUBLIC' ELSE a.grantee::regrole::text END AS role
                    FROM aclexplode(p.proacl) a WHERE a.privilege_type = 'EXECUTE' AND a.grantee <> p.proowner) g), '{}') AS execute
      FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace AND p.oid::regprocedure::text = ANY($1) ORDER BY 1`, [FUNCTIONS])).rows;
    assert.deepEqual(rows.map(r => r.fn), [...FUNCTIONS].sort());
    for (const r of rows) {
      assert.deepEqual(r.proconfig, ['search_path=""'], r.fn);
      assert.equal(r.prosecdef, r.fn !== "list_activity_admin_actions()", r.fn);
      // Never PUBLIC or anon.
      assert.ok(!r.execute.includes("PUBLIC") && !r.execute.includes("anon"), `${r.fn} ${r.execute}`);
    }
    const execute = Object.fromEntries(rows.map(r => [r.fn, r.execute]));
    assert.deepEqual(execute["clearlist_set_trip_admin(uuid,uuid,boolean)"], ["authenticated"]);
    assert.deepEqual(execute["clearlist_trip_ai_manager(uuid,uuid)"], ["service_role"]);
    assert.deepEqual(execute["clearlist_trip_ai_generation_allowed(uuid)"], ["service_role"]);
    // Calls: the RPC is refused to anon and the service role, the helpers to every client.
    const noExecute = fn => new RegExp(`permission denied for function ${fn}`);
    refused(await setAdmin(f, null, editor, true), "42501", noExecute(RPC));
    await assert.rejects(f.service(`SELECT ${RPC}($1,$2,true)`, [R, editor]), f.refusal("42501", noExecute(RPC)));
    for (const uid of [owner, tripAdmin, null]) {
      refused(await f.call(uid, "clearlist_trip_ai_manager", { p_trip: R, p_user: uid ?? owner }), "42501", noExecute("clearlist_trip_ai_manager"));
      refused(await f.call(uid, "clearlist_trip_ai_generation_allowed", { p_user: uid ?? owner }), "42501", noExecute("clearlist_trip_ai_generation_allowed"));
    }
    // No parameter names the caller: a forged id can't be sent.
    assert.equal((await f.db.query("SELECT pg_get_function_arguments($1::regprocedure) AS a", [`public.${FUNCTIONS[0]}`])).rows[0].a,
      "p_trip uuid, p_member uuid, p_enabled boolean");
  } finally { await f.db.close(); }
});

test("admin matrix: owner and admins appoint and remove delegated admins; editors, viewers, strangers, anon, removed members and accounts being deleted cannot", async () => {
  const f = await tripAiFixture();
  try {
    const initial = await snapshot(f);
    const reset = () => f.db.exec(`DELETE FROM list_activity WHERE action IN ('admin_added','admin_removed');
      DELETE FROM trip_admins; INSERT INTO trip_admins(trip_id,user_id,granted_by) VALUES ('${R}','${tripAdmin}','${owner}'),('${R}','${pending}','${owner}');
      UPDATE list_shares SET role='editor' WHERE list_id='${R}' AND user_id='${editor}';
      UPDATE list_shares SET role='viewer' WHERE list_id='${R}' AND user_id='${viewer}';`);
    const TARGETS = [["editor", editor], ["viewer", viewer], ["admin", tripAdmin], ["owner", owner], ["stranger", stranger],
      ["removed", removed], ["deleting", pending]];
    const refusals = {
      editor: ["42501", ADMINS_ONLY], viewer: ["42501", ADMINS_ONLY],
      stranger: ["42501", NOT_MEMBER], other: ["42501", NOT_MEMBER], removed: ["42501", NOT_MEMBER], deleting: ["42501", NOT_MEMBER],
      anon: ["42501", /permission denied for function clearlist_set_trip_admin/],
    };
    let cases = 0;
    for (const [name, uid] of ACTORS) {
      for (const [targetName, target] of TARGETS) {
        for (const enabled of [true, false]) {
          await reset();
          assert.deepEqual(await snapshot(f), initial);
          const label = `${name} ${enabled ? "enables" : "disables"} ${targetName}`;
          const r = await setAdmin(f, uid, target, enabled);
          cases++;
          if (refusals[name]) {
            refused(r, ...refusals[name]);
            assert.deepEqual(await snapshot(f), initial, label);
            continue;
          }
          // The owner or an admin.
          if (targetName === "owner") { refused(r, "23514", "clearlist_trip_ai: the owner is always a trip admin", "owner"); continue; }
          if (["stranger", "removed", "deleting"].includes(targetName)) {
            refused(r, "23514", "clearlist_trip_ai: not a member of this trip", "not_member");
            assert.deepEqual(await snapshot(f), initial, label);
            continue;
          }
          assert.equal(r.ok, true, `${label} ${JSON.stringify(r)}`);
          const wasAdmin = target === tripAdmin;
          const isAdmin = enabled;
          const expectedAdmins = [tripAdmin, editor, viewer].filter(u => u === target ? isAdmin : u === tripAdmin).sort();
          assert.deepEqual(r.data, { tripId: R, adminIds: expectedAdmins, memberRole: target === viewer && !enabled ? "viewer" : "editor" }, label);
          const changed = wasAdmin !== isAdmin;
          const feed = await f.adminActivity();
          assert.deepEqual(feed.map(a => [a.action, a.user_id, a.target_name]),
            changed ? [[enabled ? "admin_added" : "admin_removed", uid, { [editor]: "Eddie", [viewer]: "Vera", [tripAdmin]: "Ada" }[target]]] : [], label);
          if (changed && enabled) assert.ok((await f.grants()).includes(g(target, uid)), label);
          assert.equal(await f.manager(R, target), isAdmin, label);
        }
      }
    }
    assert.equal(cases, ACTORS.length * 7 * 2);
  } finally { await f.db.close(); }
});

test("nobody can make the owner an admin or remove them", async () => {
  const f = await tripAiFixture();
  try {
    const before = await snapshot(f);
    for (const uid of [owner, tripAdmin]) {
      for (const enabled of [true, false]) {
        refused(await setAdmin(f, uid, owner, enabled), "23514", "clearlist_trip_ai: the owner is always a trip admin", "owner");
      }
    }
    assert.deepEqual(await snapshot(f), before);
    assert.equal((await f.roles())[owner], "owner");
    assert.equal(await f.manager(R, owner), true);
    // A member row with the owner's role (only the owner can write roles) is treated as the owner too.
    await f.db.query("UPDATE list_shares SET role='owner' WHERE list_id=$1 AND user_id=$2", [R, editor]);
    refused(await setAdmin(f, tripAdmin, editor, true), "23514", undefined, "owner");
    assert.deepEqual(await f.grants(), [g(tripAdmin), g(pending)].sort());
  } finally { await f.db.close(); }
});

test("making a viewer an admin makes them an editor in the same call; removing admin keeps editor", async () => {
  const f = await tripAiFixture();
  try {
    // All or nothing: a grant that can't be written leaves the viewer a viewer.
    await f.db.exec(`ALTER TABLE trip_admins ADD CONSTRAINT not_vera CHECK (user_id <> '${viewer}')`);
    refused(await setAdmin(f, owner, viewer, true), "23514", /not_vera/);
    assert.equal((await f.roles())[viewer], "viewer");
    await f.db.exec("ALTER TABLE trip_admins DROP CONSTRAINT not_vera");

    const on = await setAdmin(f, owner, viewer, true);
    assert.deepEqual(on.data, { tripId: R, adminIds: [tripAdmin, viewer].sort(), memberRole: "editor" });
    assert.equal((await f.roles())[viewer], "editor");
    assert.equal(await f.manager(R, viewer), true);
    // Now an admin herself, Vera appoints Eddie.
    assert.equal((await setAdmin(f, viewer, editor, true)).ok, true);
    assert.deepEqual(await f.grants(), [g(tripAdmin), g(pending), g(viewer), g(editor, viewer)].sort());

    const off = await setAdmin(f, owner, viewer, false);
    assert.deepEqual(off.data, { tripId: R, adminIds: [tripAdmin, editor].sort(), memberRole: "editor" });
    assert.equal((await f.roles())[viewer], "editor");
    assert.equal(await f.manager(R, viewer), false);
    // Eddie's grant came from Vera and outlives her admin rights.
    assert.equal(await f.manager(R, editor), true);
  } finally { await f.db.close(); }
});

test("changes to one trip's admins queue on a lock and read the caller's rights again under it", async () => {
  // One connection can't race two calls (the F1 staging scripts do), so this pins the order the race safety
  // rests on: refuse without locks, take the trip's lock, lock both memberships in id order, then check again.
  const f = await tripAiFixture();
  try {
    const body = (await f.db.query("SELECT pg_get_functiondef('public.clearlist_set_trip_admin(uuid,uuid,boolean)'::regprocedure) AS d")).rows[0].d;
    const at = pattern => { const m = pattern.exec(body); assert.ok(m, `${pattern}`); return m.index; };
    const firstCheck = at(/clearlist_trip_ai_manager\(p_trip, v_uid\)/);
    const tripLock = at(/pg_advisory_xact_lock\(hashtextextended\('trip-admins:' \|\| p_trip::text, 0\)\)/);
    const rowLocks = at(/s\.user_id IN \(v_uid, p_member\) ORDER BY s\.id FOR UPDATE/);
    const recheck = body.indexOf("clearlist_trip_ai_manager(p_trip, v_uid)", firstCheck + 1);
    const write = at(/INSERT INTO public\.trip_admins/);
    assert.ok(firstCheck < tripLock && tripLock < rowLocks && rowLocks < recheck && recheck < write, JSON.stringify({ firstCheck, tripLock, rowLocks, recheck, write }));
    // A call holds the trip's lock until its transaction ends.
    const advisory = async () => (await f.db.query("SELECT count(*)::int AS n FROM pg_locks WHERE locktype = 'advisory'")).rows[0].n;
    await f.db.exec("BEGIN");
    try {
      await f.asUser(owner);
      await f.db.query(`SELECT ${RPC}($1,$2,true)`, [R, editor]);
      assert.equal(await advisory(), 1);
    } finally { await f.db.exec("ROLLBACK"); await f.admin(); }
    assert.equal(await advisory(), 0);
    assert.deepEqual(await f.grants(), [g(tripAdmin), g(pending)].sort());
  } finally { await f.db.close(); }
});

test("an admin can step down; repeating a change writes no second activity row", async () => {
  const f = await tripAiFixture();
  try {
    const down = await setAdmin(f, tripAdmin, tripAdmin, false);
    assert.deepEqual(down.data, { tripId: R, adminIds: [], memberRole: "editor" });
    assert.equal(await f.manager(R, tripAdmin), false);
    assert.deepEqual((await f.adminActivity()).map(a => [a.action, a.user_id, a.target_name]), [["admin_removed", tripAdmin, "Ada"]]);
    // She's an editor now: no second step down.
    refused(await setAdmin(f, tripAdmin, tripAdmin, false), "42501", ADMINS_ONLY);

    for (let i = 0; i < 2; i++) assert.deepEqual((await setAdmin(f, owner, editor, true)).data.adminIds, [editor]);
    for (let i = 0; i < 2; i++) assert.deepEqual((await setAdmin(f, owner, editor, false)).data.adminIds, []);
    // Removing someone who isn't an admin changes nothing and records nothing.
    assert.equal((await setAdmin(f, owner, viewer, false)).ok, true);
    assert.deepEqual((await f.adminActivity()).map(a => [a.action, a.user_id, a.target_name]),
      [["admin_removed", tripAdmin, "Ada"], ["admin_added", owner, "Eddie"], ["admin_removed", owner, "Eddie"]]);
  } finally { await f.db.close(); }
});

test("downgrade to viewer, leaving, removal and stop sharing take admin away, and rejoining or re-promotion doesn't bring it back", async () => {
  const f = await tripAiFixture();
  try {
    for (const member of [editor, viewer]) assert.equal((await setAdmin(f, owner, member, true)).ok, true);
    // Eddie is also an admin of Xavi's trip, which nothing below touches.
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'editor','Eddie')", [XR, editor]);
    assert.equal((await setAdmin(f, other, editor, true, XR)).ok, true);
    assert.deepEqual(await f.grants(), [g(tripAdmin), g(pending), g(editor), g(viewer)].sort());
    const invite = async (token, role) => {
      await f.as(owner, "INSERT INTO share_invites(list_id,invited_by,role,token) VALUES ($1,$2,$3,$4)", [R, owner, role, token]);
    };

    // Downgrade by the owner (the apps PATCH list_shares.role), then re-promotion.
    await f.as(owner, "UPDATE list_shares SET role='viewer' WHERE list_id=$1 AND user_id=$2", [R, editor]);
    assert.ok(!(await f.grants()).includes(g(editor)));
    await f.as(owner, "UPDATE list_shares SET role='editor' WHERE list_id=$1 AND user_id=$2", [R, editor]);
    assert.equal(await f.manager(R, editor), false);
    refused(await setAdmin(f, editor, stranger, true), "42501", ADMINS_ONLY);
    // Re-sending an unchanged editor role keeps the grant.
    await f.as(owner, "UPDATE list_shares SET role='editor', display_name='Vera' WHERE list_id=$1 AND user_id=$2", [R, viewer]);
    assert.equal(await f.manager(R, viewer), true);

    // Leaving, then rejoining through an invite.
    await f.as(tripAdmin, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, tripAdmin]);
    assert.ok(!(await f.grants()).includes(g(tripAdmin)));
    await invite("ada-again", "editor");
    await f.as(tripAdmin, "SELECT accept_invite('ada-again')");
    assert.equal((await f.roles())[tripAdmin], "editor");
    assert.equal(await f.manager(R, tripAdmin), false);

    // Removal by the owner, then rejoining as a viewer and being made an editor.
    await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, viewer]);
    assert.ok(!(await f.grants()).includes(g(viewer)));
    await invite("vera-again", "viewer");
    await f.as(viewer, "SELECT accept_invite('vera-again')");
    await f.as(owner, "UPDATE list_shares SET role='editor' WHERE list_id=$1 AND user_id=$2", [R, viewer]);
    assert.equal(await f.manager(R, viewer), false);

    // Stop Sharing deletes every membership: every grant of the trip goes, Pat's included.
    assert.equal((await setAdmin(f, owner, editor, true)).ok, true);
    await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1", [R]);
    assert.deepEqual(await f.grants(), []);
    // Sharing again: the owner's row, then members through invites. Nobody is an admin.
    await f.as(owner, "INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'owner','Olive')", [R, owner]);
    await invite("eddie-again", "editor");
    await f.as(editor, "SELECT accept_invite('eddie-again')");
    assert.deepEqual(await f.grants(), []);
    for (const uid of [editor, viewer, tripAdmin, pending]) assert.equal(await f.manager(R, uid), false, uid);
    assert.equal(await f.manager(R, owner), true);
    // Xavi's trip kept its admin.
    assert.deepEqual(await f.grants(XR), [g(editor, other)]);
  } finally { await f.db.close(); }
});

test("a trip root that stops being a trip root or changes owner drops its grants; a deleted trip hides them until it is restored", async () => {
  const f = await tripAiFixture();
  try {
    // Writes that leave the root as it was keep the grants: a member's shape change (M5's guard keeps it),
    // the owner's full row re-sending the same shape, and a layout change on a trip with live stops.
    await f.as(editor, "UPDATE grocery_lists SET layout='checklist', parent_list_id=NULL, name='Italia' WHERE id=$1", [R]);
    await f.as(owner, "UPDATE grocery_lists SET layout='itinerary', parent_list_id=NULL, user_id=$2 WHERE id=$1", [R, owner]);
    await f.as(owner, "UPDATE grocery_lists SET layout=NULL WHERE id=$1", [R]);
    assert.equal((await f.row("grocery_lists", R, "layout")).layout, "itinerary");
    assert.deepEqual(await f.grants(), [g(tripAdmin), g(pending)].sort());

    // Deleting the trip hides the grants (and the trip) from everyone; restoring it brings them back with the memberships.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [R]);
    assert.equal(await f.manager(R, tripAdmin), false);
    assert.equal(await f.manager(R, owner), false);
    refused(await setAdmin(f, owner, editor, true), "42501", NOT_MEMBER);
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=NULL WHERE id=$1", [R]);
    assert.equal(await f.manager(R, tripAdmin), true);

    // An owner change (only the service role can write user_id) drops them.
    await f.db.query("UPDATE grocery_lists SET user_id=$2 WHERE id=$1", [R, editor]);
    assert.deepEqual(await f.grants(), []);

    // A shared trip without stops whose layout changes drops them.
    const TR = id(80), TS = id(81);
    await f.db.exec(`INSERT INTO grocery_lists(id,user_id,name,layout) VALUES ('${TR}','${owner}','Paris','itinerary');
      INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ('${TR}','${owner}','owner','Olive'),('${TR}','${editor}','editor','Eddie');`);
    assert.equal((await setAdmin(f, owner, editor, true, TR)).ok, true);
    await f.as(owner, "UPDATE grocery_lists SET layout=NULL WHERE id=$1", [TR]);
    assert.deepEqual(await f.grants(TR), []);

    // A trip root moved into another trip drops them (a shared list can't move, so this is an unshared root
    // holding a grant written outside the RPC).
    await f.db.exec(`INSERT INTO grocery_lists(id,user_id,name,layout) VALUES ('${TS}','${owner}','Sintra','itinerary');
      INSERT INTO trip_admins(trip_id,user_id) VALUES ('${TS}','${editor}');`);
    await f.as(owner, "UPDATE grocery_lists SET parent_list_id=$2 WHERE id=$1", [TS, P]);
    assert.equal((await f.row("grocery_lists", TS, "root_list_id")).root_list_id, P);
    assert.deepEqual(await f.grants(TS), []);
  } finally { await f.db.close(); }
});

test("deleting an account removes its grants and keeps others' grants (grantor set null)", async () => {
  const f = await tripAiFixture();
  try {
    assert.equal((await setAdmin(f, tripAdmin, editor, true)).ok, true);
    assert.equal((await setAdmin(f, tripAdmin, viewer, true)).ok, true);
    assert.deepEqual(await f.grants(), [g(tripAdmin), g(pending), g(editor, tripAdmin), g(viewer, tripAdmin)].sort());
    // Ada's account goes (the Auth delete at the end of delete-account): her membership and grant cascade.
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [tripAdmin]);
    assert.deepEqual(await f.grants(), [g(pending), g(editor, null), g(viewer, null)].sort());
    assert.equal(await f.manager(R, editor), true);
    // Pat's deletion finishes: his grant goes; the others stay.
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [pending]);
    assert.deepEqual(await f.grants(), [g(editor, null), g(viewer, null)].sort());
    assert.deepEqual((await setAdmin(f, owner, viewer, false)).data.adminIds, [editor]);
  } finally { await f.db.close(); }
});

test("a stop id, a non-trip list and a deleted trip are refused", async () => {
  const f = await tripAiFixture();
  try {
    const before = await snapshot(f);
    // Members of the tree: a stop or sub-stop isn't a trip root.
    for (const uid of [owner, tripAdmin, editor, viewer]) {
      for (const list of [S1, T1]) refused(await setAdmin(f, uid, editor, true, list), "22023", INVALID, undefined);
    }
    // A plain shared list, for its members; Ada isn't on it.
    for (const uid of [owner, editor, viewer]) refused(await setAdmin(f, uid, editor, true, L), "22023", INVALID);
    refused(await setAdmin(f, tripAdmin, editor, true, L), "42501", NOT_MEMBER);
    // Olive's personal trip: its stop is no root; the root has no member to appoint.
    refused(await setAdmin(f, owner, editor, true, PS), "22023", INVALID);
    refused(await setAdmin(f, owner, editor, true, P), "23514", undefined, "not_member");
    // Off the trip, every id gets the same answer, real or not.
    for (const uid of [stranger, other, removed]) {
      for (const list of [R, S1, T1, L, P, PS, randomUUID()]) refused(await setAdmin(f, uid, editor, true, list), "42501", NOT_MEMBER);
    }
    for (const uid of [owner, tripAdmin]) refused(await setAdmin(f, uid, editor, true, randomUUID()), "42501", NOT_MEMBER);
    // Missing arguments.
    for (const uid of [owner, stranger]) {
      for (const args of [{ p_trip: null, p_member: editor, p_enabled: true }, { p_trip: R, p_member: null, p_enabled: true },
        { p_trip: R, p_member: editor, p_enabled: null }]) refused(await f.call(uid, RPC, args), "22023", INVALID);
    }
    // A deleted stop, and a deleted trip: nobody is a member of a deleted list.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [S1]);
    refused(await setAdmin(f, owner, editor, true, S1), "42501", NOT_MEMBER);
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [R]);
    for (const uid of [owner, tripAdmin, editor]) refused(await setAdmin(f, uid, editor, true), "42501", NOT_MEMBER);
    assert.deepEqual(await snapshot(f), before);
  } finally { await f.db.close(); }
});

test("manager answers for owner and admin-editor, not admin-viewer, stranger, deleted trip or account being deleted", async () => {
  const f = await tripAiFixture();
  try {
    // A grant on a viewer can't come from the RPC or survive a downgrade; written by hand, it still counts for nothing.
    await f.db.query("INSERT INTO trip_admins(trip_id,user_id) VALUES ($1,$2)", [R, viewer]);
    const answers = {};
    for (const [name, uid] of ACTORS) answers[name] = await f.manager(R, uid);
    assert.deepEqual(answers, { owner: true, admin: true, editor: false, viewer: false, stranger: false, other: false, removed: false, deleting: false, anon: false });
    // Only on a live trip root.
    for (const list of [S1, T1, L, PS, randomUUID(), null]) assert.equal(await f.manager(list, owner), false, `${list}`);
    assert.equal(await f.manager(P, owner), true);
    assert.equal(await f.manager(XR, other), true);
    assert.equal(await f.manager(XR, tripAdmin), false);
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [R]);
    for (const uid of [owner, tripAdmin]) assert.equal(await f.manager(R, uid), false, uid);
  } finally { await f.db.close(); }
});

test("generation is allowed when on, for listed users in beta, and never when off", async () => {
  const f = await tripAiFixture();
  try {
    const allowed = async () => {
      const out = {};
      for (const [name, uid] of [["owner", owner], ["listed", tripAdmin], ["editor", editor], ["nobody", null]]) {
        out[name] = await f.serviceCall("clearlist_trip_ai_generation_allowed", { p_user: uid });
      }
      return out;
    };
    await f.db.query("INSERT INTO clearlist_trip_ai_beta_users(user_id) VALUES ($1)", [tripAdmin]);
    assert.deepEqual(await allowed(), { owner: false, listed: false, editor: false, nobody: false });
    await f.db.exec("UPDATE clearlist_trip_ai_settings SET generation='beta'");
    assert.deepEqual(await allowed(), { owner: false, listed: true, editor: false, nobody: false });
    await f.db.exec("UPDATE clearlist_trip_ai_settings SET generation='on'");
    assert.deepEqual(await allowed(), { owner: true, listed: true, editor: true, nobody: false });
    // A listed account that's deleted leaves the list.
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [tripAdmin]);
    assert.deepEqual((await f.db.query("SELECT user_id FROM clearlist_trip_ai_beta_users")).rows, []);
    // Without its row the switch reads as off.
    await f.db.exec("DELETE FROM clearlist_trip_ai_settings");
    assert.deepEqual(await allowed(), { owner: false, listed: false, editor: false, nobody: false });
    // One row only, three values, a policy version from 1.
    await f.db.exec("INSERT INTO clearlist_trip_ai_settings DEFAULT VALUES");
    for (const [sql, constraint] of [
      ["INSERT INTO clearlist_trip_ai_settings(id) VALUES (false)", "clearlist_trip_ai_settings_one_row"],
      ["INSERT INTO clearlist_trip_ai_settings(id) VALUES (true)", "clearlist_trip_ai_settings_pkey"],
      ["UPDATE clearlist_trip_ai_settings SET generation='maybe'", "clearlist_trip_ai_settings_generation_values"],
      ["UPDATE clearlist_trip_ai_settings SET generation=NULL", "null value in column \"generation\""],
      ["UPDATE clearlist_trip_ai_settings SET policy_version=0", "clearlist_trip_ai_settings_policy_version_range"],
    ]) await assert.rejects(f.db.query(sql), new RegExp(constraint), sql);
  } finally { await f.db.close(); }
});

test("the activity rows name the member and their author comes from the profile", async () => {
  const f = await tripAiFixture();
  try {
    await f.db.query("UPDATE clearlist_profiles SET display_name='Olive B.' WHERE id=$1", [owner]);
    await f.db.query("UPDATE list_shares SET display_name='Vera V' WHERE list_id=$1 AND user_id=$2", [R, viewer]);
    await f.db.query("UPDATE list_shares SET display_name=NULL WHERE list_id=$1 AND user_id=$2", [R, editor]);
    await setAdmin(f, owner, viewer, true);
    await setAdmin(f, owner, editor, true);
    await setAdmin(f, editor, viewer, false);
    assert.deepEqual(await f.adminActivity(), [
      // The membership's name first; the profile's when the membership has none.
      { list_id: R, user_id: owner, user_name: "Olive B.", action: "admin_added", item_name: null, target_name: "Vera V" },
      { list_id: R, user_id: owner, user_name: "Olive B.", action: "admin_added", item_name: null, target_name: "Eddie" },
      { list_id: R, user_id: editor, user_name: "Eddie", action: "admin_removed", item_name: null, target_name: "Vera V" },
    ]);
    // Every member reads them in the trip's feed, viewers included; nobody else does.
    const feed = async uid => (await f.as(uid, "SELECT action FROM list_activity WHERE action LIKE 'admin_%'")).length;
    for (const uid of [owner, editor, viewer, tripAdmin]) assert.equal(await feed(uid), 3, uid);
    for (const uid of [stranger, other]) assert.equal(await feed(uid), 0, uid);
    // Members can't post the two actions themselves, whatever their role; the service role can.
    for (const uid of [owner, tripAdmin, editor, viewer]) {
      for (const action of ["admin_added", "admin_removed"]) {
        await assert.rejects(f.as(uid, "INSERT INTO list_activity(list_id,user_id,user_name,action,target_name) VALUES ($1,$2,'x',$3,'Sam')", [R, uid, action]),
          f.refusal("42501", "Only the server records admin changes"), `${uid} ${action}`);
      }
    }
    // Every other action still posts as before.
    await f.as(viewer, "INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES ($1,$2,'x','added','Gelato')", [S1, viewer]);
    await f.service("INSERT INTO list_activity(list_id,user_id,user_name,action,target_name) VALUES ($1,$2,'Server','admin_added','Sam')", [R, owner]);
    assert.equal((await f.adminActivity()).length, 4);
  } finally { await f.db.close(); }
});
