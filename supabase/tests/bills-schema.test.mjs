import assert from "node:assert/strict";
import test from "node:test";
import { baseDb, patch, pendingPatches } from "./schema-fixture.mjs";
import { BILLS } from "./bills-fixture.mjs";

// The schema just before this file: later files (20261107160100) replace its functions.
const BEFORE_BILLS = pendingPatches.filter(p => p.version >= BILLS).map(p => p.version);

// What 20261107160000_bills adds to the schema, and nothing else: its five
// tables with their indexes, constraints, triggers, policies, grants and
// functions, one widened CHECK, and the realtime publication.

const TABLES = ["bills", "bill_lines", "bill_participants", "bill_claims", "bill_settlements"];
const FUNCTIONS = ["clearlist_bill_list_role(uuid,uuid)", "clearlist_bill_manager(uuid,uuid)", "clearlist_bill_role(uuid)", "clearlist_manages_bill(uuid)",
  "clearlist_edits_bill(uuid)", "clearlist_can_join_bill(uuid)", "clearlist_can_claim(uuid)", "clearlist_prepare_bill_notification(uuid,uuid,uuid)",
  "clearlist_release_bills(uuid)", ...TABLES.map(t => `${t}_guard()`)];

// Every public relation, function, index, constraint, policy (with its
// expressions), trigger, publication member, and every privilege anon,
// authenticated and service_role hold on them.
async function catalog(db) {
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

test("the file adds only its five tables, their functions, triggers, policies and grants, and widens the notification kinds", async () => {
  const { db } = await baseDb({ skip: BEFORE_BILLS });
  try {
    // Postgres's own name for 20261018120000's inline CHECK, which the file drops by name.
    assert.deepEqual((await db.query(`SELECT conname, pg_get_constraintdef(oid) AS def FROM pg_constraint
      WHERE conrelid = 'public.clearlist_list_notifications'::regclass AND contype = 'c'`)).rows,
    [{ conname: "clearlist_list_notifications_kind_check", def: "CHECK ((kind = ANY (ARRAY['collected'::text, 'given'::text, 'shopping'::text, 'noted'::text])))" }]);
    const before = await catalog(db);
    await db.exec(patch(BILLS));
    const after = await catalog(db);
    const removed = [...before].filter(k => !after.has(k));
    const added = [...after].filter(k => !before.has(k));
    // The one object changed in place: the kind CHECK, which now also allows 'bill'.
    assert.deepEqual(removed, ["con:clearlist_list_notifications:clearlist_list_notifications_kind_check:CHECK ((kind = ANY (ARRAY['collected'::text, 'given'::text, 'shopping'::text, 'noted'::text])))"]);
    const ofTable = k => TABLES.includes(k.split(":")[1]);
    const kinds = prefix => added.filter(k => k.startsWith(prefix)).sort();
    assert.deepEqual(kinds("rel:"), TABLES.map(t => `rel:r:${t}`).sort());
    assert.deepEqual(kinds("con:").filter(k => !ofTable(k)),
      ["con:clearlist_list_notifications:clearlist_list_notifications_kind_check:CHECK ((kind = ANY (ARRAY['collected'::text, 'given'::text, 'shopping'::text, 'noted'::text, 'bill'::text])))"]);
    for (const prefix of ["idx:", "pol:", "trg:", "grant:"]) assert.deepEqual(kinds(prefix).filter(k => !ofTable(k)), [], prefix);
    // Every new function is SECURITY DEFINER with an empty search_path.
    assert.deepEqual(kinds("fn:"), FUNCTIONS.map(fn => `fn:${fn}:true:search_path=""`).sort());
    // EXECUTE: the caller-only helpers for authenticated and the service role; everything else the service role only.
    const callerOnly = ["clearlist_bill_role(uuid)", "clearlist_manages_bill(uuid)", "clearlist_edits_bill(uuid)", "clearlist_can_join_bill(uuid)", "clearlist_can_claim(uuid)"];
    assert.deepEqual(kinds("exec:"), FUNCTIONS.flatMap(fn => (callerOnly.includes(fn) ? ["authenticated", "service_role"] : ["service_role"]).map(r => `exec:${fn}:${r}`)).sort());
    // One trigger per table, before insert or update, row level.
    assert.deepEqual(kinds("trg:"), TABLES.map(t => `trg:${t}:${t}_guard:CREATE TRIGGER ${t}_guard BEFORE INSERT OR UPDATE ON public.${t} FOR EACH ROW EXECUTE FUNCTION ${t}_guard()`).sort());
    // Every policy, with its expressions (design §1.3): the restrictive active-account one, member read, and each table's insert and update.
    const active = "( SELECT clearlist_account_active() AS clearlist_account_active)";
    const uid = "( SELECT auth.uid() AS uid)";
    const policy = (table, name, cmd, qual, check, permissive = "PERMISSIVE") =>
      `pol:${table}:${name}:${permissive}:{authenticated}:${cmd}:${qual ?? ""}:${check ?? ""}`;
    const joins = `(clearlist_edits_bill(bill_id) OR ((user_id = ${uid}) AND clearlist_can_join_bill(bill_id)))`;
    assert.deepEqual(kinds("pol:"), [
      ...TABLES.flatMap(t => [policy(t, "clearlist: active account", "ALL", active, active, "RESTRICTIVE"),
        policy(t, `${t}: member read`, "SELECT", "(clearlist_bill_role(list_id) IS NOT NULL)")]),
      policy("bills", "bills: owner or editor create", "INSERT", null,
        `((created_by = ${uid}) AND (clearlist_bill_role(list_id) = ANY (ARRAY['owner'::text, 'editor'::text])))`),
      policy("bills", "bills: manager update", "UPDATE", "clearlist_manages_bill(id)", "(clearlist_bill_role(list_id) IS NOT NULL)"),
      policy("bill_lines", "bill_lines: manager insert", "INSERT", null, "clearlist_edits_bill(bill_id)"),
      policy("bill_lines", "bill_lines: manager update", "UPDATE", "clearlist_edits_bill(bill_id)", "clearlist_edits_bill(bill_id)"),
      policy("bill_participants", "bill_participants: manager adds, members join", "INSERT", null, joins),
      policy("bill_participants", "bill_participants: manager or self update", "UPDATE", joins, joins),
      policy("bill_claims", "bill_claims: claimer or manager insert", "INSERT", null, "clearlist_can_claim(participant_id)"),
      policy("bill_claims", "bill_claims: claimer or manager update", "UPDATE", "clearlist_can_claim(participant_id)", "clearlist_can_claim(participant_id)"),
      policy("bill_settlements", "bill_settlements: party or owner record", "INSERT", null,
        `((created_by = ${uid}) AND (clearlist_bill_role(list_id) IS NOT NULL) AND ((from_user_id = ${uid}) OR (to_user_id = ${uid}) OR (clearlist_bill_role(list_id) = 'owner'::text) OR ((bill_id IS NOT NULL) AND clearlist_manages_bill(bill_id))))`),
      policy("bill_settlements", "bill_settlements: party or owner update", "UPDATE",
        `((clearlist_bill_role(list_id) IS NOT NULL) AND ((created_by = ${uid}) OR (from_user_id = ${uid}) OR (to_user_id = ${uid}) OR (clearlist_bill_role(list_id) = 'owner'::text)))`,
        "(clearlist_bill_role(list_id) IS NOT NULL)"),
    ].sort());
    // Table privileges: clients SELECT, INSERT and UPDATE (no DELETE, TRUNCATE, TRIGGER or REFERENCES); anon nothing.
    for (const table of TABLES) {
      const grants = kinds(`grant:${table}:`);
      assert.deepEqual(grants.filter(g => !g.includes(":service_role:")), ["INSERT", "SELECT", "UPDATE"].map(p => `grant:${table}:authenticated:${p}`), table);
      for (const priv of ["SELECT", "INSERT", "UPDATE", "DELETE"]) assert.ok(grants.includes(`grant:${table}:service_role:${priv}`), `${table} ${priv}`);
    }
    // No other existing object's grants, policies or functions changed, and re-reading the catalog is stable.
    assert.deepEqual([...await catalog(db)].sort(), [...after].sort());
    // The schema without a realtime publication (the test databases') is left without one.
    assert.deepEqual(kinds("pub:"), []);
  } finally { await db.close(); }
});

test("realtime publishes the five tables, every column, when the publication exists", async () => {
  const { db } = await baseDb({ skip: BEFORE_BILLS });
  try {
    // As production has it (20260611111837_cooperative_lists_hardening.sql:437-451): the four tables, no column list.
    await db.exec("CREATE PUBLICATION supabase_realtime FOR TABLE public.list_items, public.grocery_lists, public.list_activity, public.list_shares");
    await db.exec(patch(BILLS));
    const published = async () => (await db.query("SELECT tablename, attnames FROM pg_publication_tables WHERE pubname='supabase_realtime' ORDER BY tablename")).rows;
    const rows = await published();
    assert.deepEqual(rows.map(r => r.tablename), [...TABLES, "grocery_lists", "list_activity", "list_items", "list_shares"].sort());
    for (const table of TABLES) {
      const columns = (await db.query("SELECT attname FROM pg_attribute WHERE attrelid = $1::regclass AND attnum > 0 AND NOT attisdropped ORDER BY attnum", [`public.${table}`])).rows.map(r => r.attname);
      // Every column (the bindings filter on list_id; apps read deleted_at, parts and last_modified_by for echoes).
      assert.deepEqual([...rows.find(r => r.tablename === table).attnames].sort(), [...columns].sort(), table);
      assert.ok(columns.includes("list_id") && columns.includes("last_modified_by"), table);
    }
    // Default replica identity: a hard delete (service role only) carries the key.
    assert.deepEqual((await db.query("SELECT relname, relreplident FROM pg_class WHERE relname = ANY($1) ORDER BY relname", [TABLES])).rows.map(r => r.relreplident),
      TABLES.map(() => "d"));
    // Re-running the publication step is harmless (already a member).
    const step = patch(BILLS).match(/DO \$\$ DECLARE tab text; BEGIN\n  IF EXISTS \(SELECT 1 FROM pg_publication[\s\S]*?END \$\$;/)[0];
    await db.exec(step);
    assert.deepEqual(await published(), rows);
  } finally { await db.close(); }
});
