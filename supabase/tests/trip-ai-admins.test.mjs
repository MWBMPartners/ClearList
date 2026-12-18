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

// Everything 20261216150000 adds, by kind. Each AI trips batch that rewrites the file extends these lists.
const TABLES = ["clearlist_trip_ai_beta_users", "clearlist_trip_ai_settings", "trip_admins",
  "trip_ai_consents", "trip_ai_runs", "trip_ai_suggestions", "trip_ai_votes"];
// Client RPCs: SECURITY DEFINER, EXECUTE for authenticated only.
const RPCS = ["clearlist_set_trip_admin(uuid,uuid,boolean)",
  "clearlist_trip_ai_discard(jsonb)", "clearlist_trip_ai_poll(uuid,integer,boolean)", "clearlist_trip_ai_restore(uuid,integer)",
  "clearlist_trip_ai_revoke_consent(uuid)", "clearlist_trip_ai_state(uuid)", "clearlist_trip_ai_vote(uuid,integer,text)"];
// Everything else: EXECUTE for the service role only (internal helpers keep it from the default privileges).
const INTERNAL = ["clearlist_trip_ai_generation_allowed(uuid)", "clearlist_trip_ai_manager(uuid,uuid)",
  "grocery_lists_release_trip_admins()", "list_activity_admin_actions()", "list_shares_demote_trip_admin()", "list_shares_release_trip_admin()",
  "clearlist_trip_ai_access(uuid,uuid,boolean)", "clearlist_trip_ai_draft_access(uuid,uuid,boolean)", "clearlist_trip_ai_members(uuid)",
  "clearlist_trip_ai_mode(uuid)", "clearlist_trip_ai_run_json(uuid,uuid)", "clearlist_trip_ai_state_for(uuid,uuid)",
  "clearlist_trip_ai_suggestion_json(uuid,uuid)", "clearlist_utc_z(timestamp with time zone)", "list_shares_release_trip_ai()",
  "clearlist_trip_ai_begin(uuid,uuid,uuid,jsonb,uuid[],text)", "clearlist_trip_ai_cancel(uuid,uuid,uuid)", "clearlist_trip_ai_checkpoint(uuid,text)",
  "clearlist_trip_ai_cleanup()", "clearlist_trip_ai_consent_ok(uuid)", "clearlist_trip_ai_count(jsonb)",
  "clearlist_trip_ai_always(uuid,uuid,text)", "clearlist_trip_ai_consent_live(uuid,uuid,text)",
  "clearlist_trip_ai_end_run(uuid,text,text,jsonb)", "clearlist_trip_ai_fail(uuid,text,jsonb)", "clearlist_trip_ai_free_stale(uuid,text,uuid)",
  "clearlist_trip_ai_hash(jsonb)", "clearlist_trip_ai_is_day(text)", "clearlist_trip_ai_open_run(uuid,uuid,text)",
  "clearlist_trip_ai_own_run(uuid,uuid,text,uuid)", "clearlist_trip_ai_prepare(uuid,uuid,jsonb)",
  "clearlist_trip_ai_publish(uuid,text,jsonb,jsonb)", "clearlist_trip_ai_set_scope(uuid,uuid,uuid,jsonb,jsonb)",
  "clearlist_trip_ai_snapshot(uuid)",
  "clearlist_trip_ai_accept(uuid,uuid,jsonb,text,jsonb)", "clearlist_trip_ai_edit(uuid,uuid,uuid,integer,jsonb,jsonb,text,jsonb)",
  "clearlist_trip_ai_lock_trip(uuid)", "clearlist_trip_ai_decision_snapshot(text,uuid,jsonb)",
  "clearlist_trip_ai_lock_actor(uuid,uuid)", "clearlist_trip_ai_recheck(uuid,uuid,text)",
  "clearlist_trip_ai_own_drafts(uuid,uuid,text,uuid[])", "clearlist_trip_ai_drafts(uuid,uuid,uuid[])",
  "clearlist_trip_ai_conflict(jsonb,uuid,date,timestamp with time zone,timestamp with time zone,tstzrange[])"];
// SECURITY INVOKER: the feed guard reads current_user; the formatters and checks read no table of the app.
const INVOKER = ["clearlist_utc_z(timestamp with time zone)", "list_activity_admin_actions()", "clearlist_trip_ai_count(jsonb)",
  "clearlist_trip_ai_hash(jsonb)", "clearlist_trip_ai_is_day(text)",
  "clearlist_trip_ai_conflict(jsonb,uuid,date,timestamp with time zone,timestamp with time zone,tstzrange[])"];
const FUNCTIONS = [...RPCS, ...INTERNAL].sort();
// Constraint names by table (the CHECKs' bounds are exercised in trip-ai-drafts.test.mjs).
const CONSTRAINTS = {
  clearlist_trip_ai_beta_users: ["pkey", "user_id_fkey"],
  clearlist_trip_ai_settings: ["generation_values", "one_row", "pkey", "policy_version_range"],
  list_activity: [],
  trip_admins: ["granted_by_fkey", "pkey", "trip_id_fkey", "user_id_fkey"],
  trip_ai_consents: ["mode_values", "pkey", "policy_version_range", "user_id_fkey"],
  trip_ai_runs: ["apple_calls_range", "attempts_range", "consent_values", "error_code_format", "input_tokens_range", "mode_values",
    "model_length", "output_tokens_range", "pkey", "policy_version_range", "preferences_object", "replace_ids_count", "scope_object",
    "snapshot_hash_format", "stage_values", "status_values", "user_id_fkey"],
  trip_ai_suggestions: ["accepted_item", "category_values", "day_date_range", "decided_by_fkey", "end_at_finite", "local_owner",
    "mode_values", "name_text", "owner_user_id_fkey", "pkey", "place_address_length", "place_complete", "place_lat_range",
    "place_lng_range", "place_maps_id_format", "place_name_length", "place_tz_format", "poll_open", "reason_text", "revision_range",
    "route_checked_at_finite", "route_source_values", "run_id_fkey", "start_at_finite", "status_values", "times",
    "transport_values", "travel_minutes_range", "travel_mode_values", "validation_values", "zone_format"],
  trip_ai_votes: ["pkey", "revision_range", "suggestion_id_fkey", "user_id_fkey", "value_values"],
};
// Who goes with whom: no foreign key reaches a trip (local trips aren't on the server) except the admin grants'.
const FOREIGN_KEYS = [
  "clearlist_trip_ai_beta_users:clearlist_trip_ai_beta_users_user_id_fkey:FOREIGN KEY (user_id) REFERENCES auth.users(id) ON DELETE CASCADE",
  "trip_admins:trip_admins_granted_by_fkey:FOREIGN KEY (granted_by) REFERENCES auth.users(id) ON DELETE SET NULL",
  "trip_admins:trip_admins_trip_id_fkey:FOREIGN KEY (trip_id) REFERENCES grocery_lists(id) ON DELETE CASCADE",
  "trip_admins:trip_admins_user_id_fkey:FOREIGN KEY (user_id) REFERENCES auth.users(id) ON DELETE CASCADE",
  "trip_ai_consents:trip_ai_consents_user_id_fkey:FOREIGN KEY (user_id) REFERENCES auth.users(id) ON DELETE CASCADE",
  "trip_ai_runs:trip_ai_runs_user_id_fkey:FOREIGN KEY (user_id) REFERENCES auth.users(id) ON DELETE CASCADE",
  "trip_ai_suggestions:trip_ai_suggestions_decided_by_fkey:FOREIGN KEY (decided_by) REFERENCES auth.users(id) ON DELETE SET NULL",
  "trip_ai_suggestions:trip_ai_suggestions_owner_user_id_fkey:FOREIGN KEY (owner_user_id) REFERENCES auth.users(id) ON DELETE CASCADE",
  "trip_ai_suggestions:trip_ai_suggestions_run_id_fkey:FOREIGN KEY (run_id) REFERENCES trip_ai_runs(id) ON DELETE SET NULL",
  "trip_ai_votes:trip_ai_votes_suggestion_id_fkey:FOREIGN KEY (suggestion_id) REFERENCES trip_ai_suggestions(id) ON DELETE CASCADE",
  "trip_ai_votes:trip_ai_votes_user_id_fkey:FOREIGN KEY (user_id) REFERENCES auth.users(id) ON DELETE CASCADE",
];
const INDEXES = [
  "clearlist_trip_ai_beta_users:clearlist_trip_ai_beta_users_pkey:CREATE UNIQUE INDEX clearlist_trip_ai_beta_users_pkey ON public.clearlist_trip_ai_beta_users USING btree (user_id)",
  "clearlist_trip_ai_settings:clearlist_trip_ai_settings_pkey:CREATE UNIQUE INDEX clearlist_trip_ai_settings_pkey ON public.clearlist_trip_ai_settings USING btree (id)",
  "trip_admins:trip_admins_granted_by:CREATE INDEX trip_admins_granted_by ON public.trip_admins USING btree (granted_by) WHERE (granted_by IS NOT NULL)",
  "trip_admins:trip_admins_pkey:CREATE UNIQUE INDEX trip_admins_pkey ON public.trip_admins USING btree (trip_id, user_id)",
  "trip_admins:trip_admins_user:CREATE INDEX trip_admins_user ON public.trip_admins USING btree (user_id)",
  "trip_ai_consents:trip_ai_consents_pkey:CREATE UNIQUE INDEX trip_ai_consents_pkey ON public.trip_ai_consents USING btree (trip_id, user_id, mode)",
  "trip_ai_consents:trip_ai_consents_user:CREATE INDEX trip_ai_consents_user ON public.trip_ai_consents USING btree (user_id)",
  "trip_ai_runs:trip_ai_runs_one_live_local:CREATE UNIQUE INDEX trip_ai_runs_one_live_local ON public.trip_ai_runs USING btree (trip_id, user_id) WHERE ((status = 'generating'::text) AND (mode = 'local'::text))",
  "trip_ai_runs:trip_ai_runs_one_live_shared:CREATE UNIQUE INDEX trip_ai_runs_one_live_shared ON public.trip_ai_runs USING btree (trip_id) WHERE ((status = 'generating'::text) AND (mode = 'shared'::text))",
  "trip_ai_runs:trip_ai_runs_pkey:CREATE UNIQUE INDEX trip_ai_runs_pkey ON public.trip_ai_runs USING btree (id)",
  "trip_ai_runs:trip_ai_runs_trip:CREATE INDEX trip_ai_runs_trip ON public.trip_ai_runs USING btree (trip_id, created_at DESC)",
  "trip_ai_runs:trip_ai_runs_user:CREATE INDEX trip_ai_runs_user ON public.trip_ai_runs USING btree (user_id, created_at DESC)",
  "trip_ai_suggestions:trip_ai_suggestions_decided_by:CREATE INDEX trip_ai_suggestions_decided_by ON public.trip_ai_suggestions USING btree (decided_by) WHERE (decided_by IS NOT NULL)",
  "trip_ai_suggestions:trip_ai_suggestions_owner:CREATE INDEX trip_ai_suggestions_owner ON public.trip_ai_suggestions USING btree (owner_user_id) WHERE (owner_user_id IS NOT NULL)",
  "trip_ai_suggestions:trip_ai_suggestions_pkey:CREATE UNIQUE INDEX trip_ai_suggestions_pkey ON public.trip_ai_suggestions USING btree (id)",
  "trip_ai_suggestions:trip_ai_suggestions_run:CREATE INDEX trip_ai_suggestions_run ON public.trip_ai_suggestions USING btree (run_id)",
  "trip_ai_suggestions:trip_ai_suggestions_trip:CREATE INDEX trip_ai_suggestions_trip ON public.trip_ai_suggestions USING btree (trip_id, status)",
  "trip_ai_votes:trip_ai_votes_pkey:CREATE UNIQUE INDEX trip_ai_votes_pkey ON public.trip_ai_votes USING btree (suggestion_id, user_id)",
  "trip_ai_votes:trip_ai_votes_user:CREATE INDEX trip_ai_votes_user ON public.trip_ai_votes USING btree (user_id)",
];
// Clean-ups on membership and trip-shape changes only, and the feed guard on the two new actions only.
const TRIGGERS = [
  "grocery_lists:grocery_lists_release_trip_admins:CREATE TRIGGER grocery_lists_release_trip_admins AFTER UPDATE OF parent_list_id, user_id, layout ON public.grocery_lists FOR EACH ROW WHEN (((old.parent_list_id IS NULL) AND (old.layout = 'itinerary'::text) AND ((new.parent_list_id IS NOT NULL) OR (new.layout IS DISTINCT FROM 'itinerary'::text) OR (new.user_id IS DISTINCT FROM old.user_id)))) EXECUTE FUNCTION grocery_lists_release_trip_admins()",
  "list_activity:list_activity_admin_actions:CREATE TRIGGER list_activity_admin_actions BEFORE INSERT ON public.list_activity FOR EACH ROW WHEN ((new.action = ANY (ARRAY['admin_added'::text, 'admin_removed'::text]))) EXECUTE FUNCTION list_activity_admin_actions()",
  "list_shares:list_shares_demote_trip_admin:CREATE TRIGGER list_shares_demote_trip_admin AFTER UPDATE OF role, user_id, list_id ON public.list_shares FOR EACH ROW WHEN (((new.role IS DISTINCT FROM 'editor'::text) OR (new.user_id IS DISTINCT FROM old.user_id) OR (new.list_id IS DISTINCT FROM old.list_id))) EXECUTE FUNCTION list_shares_demote_trip_admin()",
  "list_shares:list_shares_release_trip_admin:CREATE TRIGGER list_shares_release_trip_admin AFTER DELETE ON public.list_shares FOR EACH ROW EXECUTE FUNCTION list_shares_release_trip_admin()",
  "list_shares:list_shares_release_trip_ai:CREATE TRIGGER list_shares_release_trip_ai AFTER DELETE ON public.list_shares FOR EACH ROW EXECUTE FUNCTION list_shares_release_trip_ai()",
];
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
    // The one catalog entry replaced: the activity action check, by name, with two more actions. (The file also
    // replaces clearlist_reserve_apple_call's body in place, same signature, security and grants: trip-ai-runs.test.mjs.)
    assert.deepEqual([...before].filter(k => !after.has(k)), [`con:list_activity:list_activity_action_check:${OLD_ACTIONS}`]);
    const added = [...after].filter(k => !before.has(k));
    const kinds = prefix => added.filter(k => k.startsWith(prefix)).map(k => k.slice(prefix.length)).sort();
    assert.deepEqual(kinds("rel:"), TABLES.map(t => `r:${t}`).sort());
    const constraints = kinds("con:");
    assert.deepEqual(constraints.map(k => k.split(":").slice(0, 2).join(":")),
      [...Object.entries(CONSTRAINTS).flatMap(([t, names]) => names.map(n => `${t}:${t}_${n}`)), "list_activity:list_activity_action_check"].sort());
    assert.deepEqual(constraints.filter(k => k.includes(":FOREIGN KEY ")), [...FOREIGN_KEYS].sort());
    assert.ok(constraints.includes(`list_activity:list_activity_action_check:${NEW_ACTIONS}`));
    assert.deepEqual(kinds("idx:"), [...INDEXES].sort());
    // Only the restrictive active-account policy every public table carries; no permissive policy, so no client row.
    const active = "( SELECT clearlist_account_active() AS clearlist_account_active)";
    assert.deepEqual(kinds("pol:"), TABLES.map(t => `${t}:clearlist: active account:RESTRICTIVE:{authenticated}:ALL:${active}:${active}`).sort());
    assert.deepEqual(kinds("trg:"), [...TRIGGERS].sort());
    // Every function has an empty search_path; all but the two invokers are SECURITY DEFINER.
    assert.deepEqual(kinds("fn:"), FUNCTIONS.map(fn => `${fn}:${!INVOKER.includes(fn)}:search_path=""`).sort());
    // RPCs for signed-in users only; everything else for the service role only; anon nothing.
    assert.deepEqual(kinds("exec:"), FUNCTIONS.map(fn => `${fn}:${RPCS.includes(fn) ? "authenticated" : "service_role"}`).sort());
    // No client privilege on the tables; the service role has plain DML only.
    assert.deepEqual(kinds("grant:"), TABLES.flatMap(t => ["DELETE", "INSERT", "SELECT", "UPDATE"].map(p => `${t}:service_role:${p}`)).sort());
    for (const table of TABLES) assert.equal((await db.query("SELECT relrowsecurity FROM pg_class WHERE oid = $1::regclass", [`public.${table}`])).rows[0].relrowsecurity, true, table);
    // Nothing is published for realtime (the test database has no publication; the file adds none).
    assert.deepEqual(kinds("pub:"), []);
    assert.doesNotMatch(patch(TRIP_AI), /(ALTER|CREATE) PUBLICATION/i);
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
    const column = { clearlist_trip_ai_settings: "generation", clearlist_trip_ai_beta_users: "added_at", trip_admins: "granted_by",
      trip_ai_consents: "revoked_at", trip_ai_runs: "status", trip_ai_suggestions: "status", trip_ai_votes: "value" };
    await f.seedDrafts({ poll_open: true });
    await f.seedRuns({});
    for (const [name, uid] of ACTORS) {
      for (const table of TABLES) {
        const denied = f.refusal("42501", new RegExp(`permission denied for table ${table}`));
        for (const sql of [`SELECT * FROM ${table}`, `INSERT INTO ${table} DEFAULT VALUES`, `UPDATE ${table} SET ${column[table]} = ${column[table]}`,
          `DELETE FROM ${table}`]) {
          await assert.rejects(f.as(uid, sql), denied, `${name} ${sql}`);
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
      assert.equal(r.prosecdef, !INVOKER.includes(r.fn), r.fn);
      // Never PUBLIC or anon.
      assert.ok(!r.execute.includes("PUBLIC") && !r.execute.includes("anon"), `${r.fn} ${r.execute}`);
    }
    for (const r of rows) assert.deepEqual(r.execute, [RPCS.includes(r.fn) ? "authenticated" : "service_role"], r.fn);
    // Calls: each RPC is refused to anon and the service role; each internal function to every client role. (A STRICT
    // function called with a constant NULL is folded away unchecked, so those get values.)
    const SAMPLE = { "timestamp with time zone": "now()", jsonb: "'{}'::jsonb", text: "'x'::text" };
    const noExecute = fn => new RegExp(`permission denied for function ${fn}`);
    for (const fn of FUNCTIONS.filter(fn => !fn.endsWith("()"))) {
      const name = fn.slice(0, fn.indexOf("("));
      const sql = `SELECT public.${name}(${fn.slice(fn.indexOf("(") + 1, -1).split(",").map(t => SAMPLE[t] ?? `NULL::${t}`).join(",")})`;
      const roles = RPCS.includes(fn) ? [[null, "anon"], [null, "service_role"]] : [[null, "anon"], [owner, "authenticated"]];
      for (const [uid, role] of roles) {
        await f.asUser(uid, role);
        try { await assert.rejects(f.db.query(sql), f.refusal("42501", noExecute(name)), `${role} ${fn}`); } finally { await f.admin(); }
      }
    }
    // No client RPC has a parameter naming the caller: a forged id can't be sent.
    for (const fn of RPCS) {
      const args = (await f.db.query("SELECT pg_get_function_arguments($1::regprocedure) AS a", [`public.${fn}`])).rows[0].a;
      assert.doesNotMatch(args, /p_(user|actor|caller)\b/, fn);
    }
    assert.equal((await f.db.query("SELECT pg_get_function_arguments($1::regprocedure) AS a", [`public.${RPCS[0]}`])).rows[0].a,
      "p_trip uuid, p_member uuid, p_enabled boolean");
  } finally { await f.db.close(); }
});

test("admin matrix: the owner appoints and removes delegated admins, an admin only steps down; editors, viewers, strangers, anon, removed members and accounts being deleted cannot", async () => {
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
          // Since 20261217120000 only the owner appoints or removes anyone else; an admin acts only on their own grant.
          if (name === "admin" && target !== uid) {
            refused(r, "42501", "Only the owner can do this", "owner_only");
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
    // Now an admin herself, Vera still can't appoint Eddie (only the owner appoints, since 20261217120000); Olive does.
    refused(await setAdmin(f, viewer, editor, true), "42501", "Only the owner can do this", "owner_only");
    assert.equal((await setAdmin(f, owner, editor, true)).ok, true);
    assert.deepEqual(await f.grants(), [g(tripAdmin), g(pending), g(viewer), g(editor)].sort());

    const off = await setAdmin(f, owner, viewer, false);
    assert.deepEqual(off.data, { tripId: R, adminIds: [tripAdmin, editor].sort(), memberRole: "editor" });
    assert.equal((await f.roles())[viewer], "editor");
    assert.equal(await f.manager(R, viewer), false);
    // Eddie's grant doesn't depend on Vera's.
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
    // 20261219100000 (list groups, P2) reads the caller's rights as clearlist_member_admin: on a trip, the same answer.
    const firstCheck = at(/clearlist_member_admin\(p_trip, v_uid\)/);
    const tripLock = at(/pg_advisory_xact_lock\(hashtextextended\('trip-admins:' \|\| p_trip::text, 0\)\)/);
    const rowLocks = at(/s\.user_id IN \(v_uid, p_member\) ORDER BY s\.id FOR UPDATE/);
    const recheck = body.indexOf("clearlist_member_admin(p_trip, v_uid)", firstCheck + 1);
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
    // Grants Ada wrote while admins could still appoint (before 20261217120000), as clearlist_set_trip_admin left them.
    await f.db.exec(`UPDATE list_shares SET role='editor' WHERE list_id='${R}' AND user_id='${viewer}';
      INSERT INTO trip_admins(trip_id,user_id,granted_by) VALUES ('${R}','${editor}','${tripAdmin}'),('${R}','${viewer}','${tripAdmin}');`);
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

test("a stop id and a deleted trip are refused; a plain shared list takes admins too (lead decision P2)", async () => {
  const f = await tripAiFixture();
  try {
    const before = await snapshot(f);
    // Members of the tree: a stop or sub-stop isn't a trip root.
    for (const uid of [owner, tripAdmin, editor, viewer]) {
      for (const list of [S1, T1]) refused(await setAdmin(f, uid, editor, true, list), "22023", INVALID, undefined);
    }
    // A plain shared list (20261219100000, P2): only its owner appoints; its members aren't admins; Ada isn't on it.
    for (const uid of [editor, viewer]) refused(await setAdmin(f, uid, editor, true, L), "42501", ADMINS_ONLY, "forbidden");
    refused(await setAdmin(f, tripAdmin, editor, true, L), "42501", NOT_MEMBER);
    // Olive's personal trip: its stop is no root; the root has no member to appoint.
    refused(await setAdmin(f, owner, editor, true, PS), "22023", INVALID);
    refused(await setAdmin(f, owner, editor, true, P), "23514", undefined, "not_member");
    // Off the trip, every id gets the same answer, real or not.
    for (const uid of [stranger, other, removed]) {
      for (const list of [R, S1, T1, L, P, PS, randomUUID()]) refused(await setAdmin(f, uid, editor, true, list), "42501", NOT_MEMBER);
    }
    for (const uid of [owner, tripAdmin]) refused(await setAdmin(f, uid, editor, true, randomUUID()), "42501", NOT_MEMBER);
    assert.deepEqual(await snapshot(f), before);
    // The owner of the plain list appoints Eddie (P2), and removes him again.
    const made = await setAdmin(f, owner, editor, true, L);
    assert.deepEqual(made, { ok: true, data: { tripId: L, adminIds: [editor], memberRole: "editor" } });
    assert.deepEqual((await setAdmin(f, owner, editor, false, L)).data, { tripId: L, adminIds: [], memberRole: "editor" });
    await f.db.query("DELETE FROM list_activity WHERE list_id=$1 AND action IN ('admin_added', 'admin_removed')", [L]);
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
    // Eddie steps down (since 20261217120000 an admin removes no one else).
    await setAdmin(f, editor, editor, false);
    assert.deepEqual(await f.adminActivity(), [
      // The membership's name first; the profile's when the membership has none.
      { list_id: R, user_id: owner, user_name: "Olive B.", action: "admin_added", item_name: null, target_name: "Vera V" },
      { list_id: R, user_id: owner, user_name: "Olive B.", action: "admin_added", item_name: null, target_name: "Eddie" },
      { list_id: R, user_id: editor, user_name: "Eddie", action: "admin_removed", item_name: null, target_name: "Eddie" },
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
