// The AI trip tests' world (20261216150000_trip_ai, the AI trips plan's B1a
// onwards), on trips-fixture.mjs's people and trip. Not a test file itself.
//
// Olive owns trip R (stops S1 Rome and S2 Florence, S1's sub-stop T1
// Trastevere), shared with Eddie (editor), Vera (viewer), Ada (editor and
// delegated trip admin) and Pat (editor and admin whose account is being
// deleted). Remy was an admin and was removed from the trip. Sam is on
// nothing; Xavi owns trip XR. Olive also has a personal trip P (stop PS),
// shared with nobody, and a plain shared list L (Eddie editor, Vera viewer).
import { editor, id, other, owner, pending, R, S1, S2, stranger, T1, tripFixture, viewer } from "./trips-fixture.mjs";

export * from "./trips-fixture.mjs";
export const TRIP_AI = "20261216150000";
export const tripAdmin = id(7), removed = id(8);
export const P = id(60), PS = id(61), L = id(70);
// Every caller the authorisation matrices try, by name (null: anon). "other" is Xavi, XR's owner.
export const ACTORS = [["owner", owner], ["admin", tripAdmin], ["editor", editor], ["viewer", viewer], ["stranger", stranger],
  ["other", other], ["removed", removed], ["deleting", pending], ["anon", null]];
export const NOT_MEMBER = "Not a member of this trip";
export const ADMINS_ONLY = "Only trip admins can do this";
export const INVALID = "Invalid trip AI request";

/** Every public relation, function, index, constraint, policy, trigger, publication member and privilege of the client roles (as plan-votes-schema.test.mjs). */
export async function catalog(db) {
  return new Set((await db.query(`
    SELECT 'rel:' || c.relkind::text || ':' || c.relname AS k FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'v', 'm', 'S', 'f')
    UNION ALL SELECT 'fn:' || p.oid::regprocedure::text || ':' || p.prosecdef::text || ':' || COALESCE(array_to_string(p.proconfig, ','), '')
      FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace WHERE n.nspname = 'public'
    UNION ALL SELECT 'idx:' || tablename || ':' || indexname || ':' || indexdef FROM pg_indexes WHERE schemaname = 'public'
    UNION ALL SELECT 'con:' || conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint
      WHERE connamespace = 'public'::regnamespace AND conrelid <> 0
    UNION ALL SELECT 'pol:' || tablename || ':' || policyname || ':' || permissive || ':' || roles::text || ':' || cmd || ':' || COALESCE(qual, '') || ':' || COALESCE(with_check, '')
      FROM pg_policies WHERE schemaname IN ('public', 'storage')
    UNION ALL SELECT 'trg:' || tgrelid::regclass::text || ':' || tgname || ':' || pg_get_triggerdef(oid) FROM pg_trigger WHERE NOT tgisinternal
    UNION ALL SELECT 'pub:' || pubname || ':' || tablename FROM pg_publication_tables
    UNION ALL SELECT 'grant:' || c.relname || ':' || r.role || ':' || p.priv FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
      CROSS JOIN (VALUES ('anon'), ('authenticated'), ('service_role')) r(role)
      CROSS JOIN (VALUES ('SELECT'), ('INSERT'), ('UPDATE'), ('DELETE'), ('TRUNCATE'), ('REFERENCES'), ('TRIGGER')) p(priv)
      WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'v', 'm') AND has_table_privilege(r.role, c.oid, p.priv)
    UNION ALL SELECT 'exec:' || p.oid::regprocedure::text || ':' || r.role FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
      CROSS JOIN (VALUES ('anon'), ('authenticated'), ('service_role')) r(role)
      WHERE n.nspname = 'public' AND has_function_privilege(r.role, p.oid, 'EXECUTE')`)).rows.map(r => r.k));
}

/** The world above, on every pending migration not in [skip]. */
export async function tripAiFixture({ skip = [] } = {}) {
  const f = await tripFixture({ skip });
  const people = [[tripAdmin, "Ada"], [removed, "Remy"]];
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ${people.map(([u]) => `('${u}','${u}@example.test')`).join(",")};
    INSERT INTO clearlist_profiles(id,display_name,email) VALUES ${people.map(([u, n]) => `('${u}','${n}','${u}@example.test')`).join(",")};
    -- Dates and places (event_place names the place, as the apps send it): Rome and Florence have their own
    -- place and zone; Trastevere has a place without one; Italy, the root, has dates but no place.
    UPDATE grocery_lists SET event_at='2027-03-01T08:00:00Z', event_end_at='2027-03-07T18:00:00Z' WHERE id='${R}';
    UPDATE grocery_lists SET event_at='2027-03-01T08:00:00Z', event_end_at='2027-03-04T09:00:00Z',
      event_place='Rome', place_name='Rome', place_lat=41.9028, place_lng=12.4964, place_tz='Europe/Rome' WHERE id='${S1}';
    UPDATE grocery_lists SET event_at='2027-03-04T09:00:00Z', event_end_at='2027-03-07T18:00:00Z',
      event_place='Florence', place_name='Florence', place_lat=43.7696, place_lng=11.2558, place_tz='Europe/Rome' WHERE id='${S2}';
    UPDATE grocery_lists SET event_at='2027-03-02T09:00:00Z', event_end_at='2027-03-03T21:00:00Z',
      event_place='Trastevere', place_name='Trastevere', place_lat=41.8896, place_lng=12.4695 WHERE id='${T1}';
    INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES
      ('${R}','${tripAdmin}','editor','Ada'),('${R}','${removed}','editor','Remy');
    -- Grants as clearlist_set_trip_admin leaves them (Pat's from before his deletion started).
    INSERT INTO trip_admins(trip_id,user_id,granted_by) VALUES
      ('${R}','${tripAdmin}','${owner}'),('${R}','${pending}','${owner}'),('${R}','${removed}','${owner}');
    INSERT INTO grocery_lists(id,user_id,name,layout,parent_list_id,sort_order_in_parent,is_archived,archive_reason) VALUES
      ('${P}','${owner}','Lisbon','itinerary',NULL,NULL,false,NULL),
      ('${PS}','${owner}','Alfama','itinerary','${P}',0,true,'In a trip'),
      ('${L}','${owner}','Groceries',NULL,NULL,NULL,false,NULL);
    INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES
      ('${L}','${owner}','owner','Olive'),('${L}','${editor}','editor','Eddie'),('${L}','${viewer}','viewer','Vera');`);
  // Olive removes Remy from the trip, as the apps do: his grant goes with his membership.
  await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, removed]);

  /**
   * Calls public.[fn] as [uid] (null: anon) with named arguments, as PostgREST does:
   * {ok: true, data} or {ok: false, code, message, hint}.
   */
  const call = async (uid, fn, args = {}) => {
    const names = Object.keys(args);
    const sql = `SELECT public.${fn}(${names.map((n, i) => `${n} => $${i + 1}`).join(", ")}) AS r`;
    try {
      return { ok: true, data: (await f.as(uid, sql, Object.values(args)))[0].r };
    } catch (e) {
      return { ok: false, code: e.code, message: e.message, hint: e.hint ?? null };
    }
  };
  /** The same as the service role (the Edge function). */
  const serviceCall = async (fn, args = {}) => {
    const names = Object.keys(args);
    const sql = `SELECT public.${fn}(${names.map((n, i) => `${n} => $${i + 1}`).join(", ")}) AS r`;
    return (await f.service(sql, Object.values(args)))[0].r;
  };
  /** Trip [trip]'s grants, as "<user>|<granted_by>", sorted. */
  const grants = async (trip = R) => (await f.db.query("SELECT user_id || '|' || COALESCE(granted_by::text, '-') AS k FROM trip_admins WHERE trip_id=$1 ORDER BY 1", [trip])).rows.map(r => r.k);
  /** Trip [trip]'s memberships, as {user: role}. */
  const roles = async (trip = R) => Object.fromEntries((await f.db.query("SELECT user_id, role FROM list_shares WHERE list_id=$1", [trip])).rows.map(r => [r.user_id, r.role]));
  /** The admin feed rows, oldest first. */
  const adminActivity = async () => (await f.db.query(`SELECT list_id, user_id, user_name, action, item_name, target_name FROM list_activity
    WHERE action IN ('admin_added', 'admin_removed') ORDER BY created_at, id`)).rows;
  /** clearlist_trip_ai_manager's answer, as the Edge function would ask it. */
  const manager = (trip, user) => serviceCall("clearlist_trip_ai_manager", { p_trip: trip, p_user: user });
  /** Inserts rows of [table] as the service role, each [defaults] overlaid with a row; their ids. */
  const insertAs = async (table, defaults, rows) => {
    const ids = [];
    for (const row of rows) {
      const r = { ...defaults, ...row };
      const cols = Object.keys(r);
      const sql = `INSERT INTO ${table}(${cols.join(",")}) VALUES (${cols.map((c, i) => "$" + (i + 1)).join(",")}) RETURNING id`;
      ids.push((await f.service(sql, Object.values(r)))[0].id);
    }
    return ids;
  };
  /** Drafts as the Edge function publishes them (shared, on R's stop S1, an untimed Idea, unless a row says otherwise). */
  const seedDrafts = (...rows) => insertAs("trip_ai_suggestions", { trip_id: R, mode: "shared", list_id: S1, name: "Pantheon",
    reason: "A short walk from your stop", category: "history", zone: "Europe/Rome", travel_mode: "walk", transport: "walk" }, rows);
  /** Runs (Olive's "once" session on R, in its questionnaire, unless a row says otherwise). */
  const seedRuns = (...rows) => insertAs("trip_ai_runs", { trip_id: R, user_id: owner, mode: "shared", consent: "once", policy_version: 1,
    consent_expires_at: new Date(Date.now() + 30 * 60000).toISOString() }, rows);
  /** The trip AI state as [uid] sees [trip]: {ok, data} or the refusal. */
  const state = (uid, trip = R) => call(uid, "clearlist_trip_ai_state", { p_trip: trip });
  return { ...f, call, serviceCall, grants, roles, adminActivity, manager, seedDrafts, seedRuns, state };
}
