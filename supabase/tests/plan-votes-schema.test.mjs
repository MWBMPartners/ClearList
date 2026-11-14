import assert from "node:assert/strict";
import test from "node:test";
import { baseDb, patch, pendingPatches } from "./schema-fixture.mjs";

// What 20261107190000_plan_votes adds to the schema, and nothing else: one
// table with its constraints, indexes, two policies and grants, one RPC, two
// clean-up triggers, and the realtime publication where it exists
// (docs/plans/designs/M9c-votes-web-trip.md §A2, tests §A8.1).

const VOTES = "20261107190000";
// The schema just before this file (as bills-schema.test.mjs), then this file.
const BEFORE_VOTES = pendingPatches.filter(p => p.version >= VOTES).map(p => p.version);

// Every public relation, function, index, constraint, policy (with its
// expressions), trigger, publication member, and every privilege anon,
// authenticated and service_role hold on them (as bills-schema.test.mjs).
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

test("the file adds only its table, RPC, triggers, policies and grants", async () => {
  const { db } = await baseDb({ skip: BEFORE_VOTES });
  try {
    const before = await catalog(db);
    await db.exec(patch(VOTES));
    const after = await catalog(db);
    // Nothing removed or changed in place.
    assert.deepEqual([...before].filter(k => !after.has(k)), []);
    const added = [...after].filter(k => !before.has(k));
    const kinds = prefix => added.filter(k => k.startsWith(prefix)).sort();
    assert.deepEqual(kinds("rel:"), ["rel:r:plan_votes"]);
    // A surrogate random key (a clean-up's DELETE event names neither the plan nor the person), three foreign keys
    // that cascade, one vote per (plan, member).
    assert.deepEqual(kinds("con:"), [
      "con:plan_votes:plan_votes_item_id_fkey:FOREIGN KEY (item_id) REFERENCES list_items(id) ON DELETE CASCADE",
      "con:plan_votes:plan_votes_list_id_fkey:FOREIGN KEY (list_id) REFERENCES grocery_lists(id) ON DELETE CASCADE",
      "con:plan_votes:plan_votes_one_per_member:UNIQUE (item_id, user_id)",
      "con:plan_votes:plan_votes_pkey:PRIMARY KEY (id)",
      "con:plan_votes:plan_votes_user_id_fkey:FOREIGN KEY (user_id) REFERENCES auth.users(id) ON DELETE CASCADE",
    ]);
    assert.deepEqual(kinds("idx:"), [
      "idx:plan_votes:plan_votes_list:CREATE INDEX plan_votes_list ON public.plan_votes USING btree (list_id)",
      "idx:plan_votes:plan_votes_one_per_member:CREATE UNIQUE INDEX plan_votes_one_per_member ON public.plan_votes USING btree (item_id, user_id)",
      "idx:plan_votes:plan_votes_pkey:CREATE UNIQUE INDEX plan_votes_pkey ON public.plan_votes USING btree (id)",
      "idx:plan_votes:plan_votes_user:CREATE INDEX plan_votes_user ON public.plan_votes USING btree (user_id)",
    ]);
    const active = "( SELECT clearlist_account_active() AS clearlist_account_active)";
    assert.deepEqual(kinds("pol:"), [
      `pol:plan_votes:clearlist: active account:RESTRICTIVE:{authenticated}:ALL:${active}:${active}`,
      "pol:plan_votes:plan_votes: member read:PERMISSIVE:{authenticated}:SELECT:(clearlist_bill_role(list_id) IS NOT NULL):",
    ]);
    assert.deepEqual(kinds("trg:"), [
      "trg:grocery_lists:grocery_lists_release_votes:CREATE TRIGGER grocery_lists_release_votes AFTER UPDATE OF parent_list_id, root_list_id ON public.grocery_lists FOR EACH ROW WHEN ((old.root_list_id IS DISTINCT FROM new.root_list_id)) EXECUTE FUNCTION grocery_lists_release_votes()",
      "trg:list_shares:list_shares_release_votes:CREATE TRIGGER list_shares_release_votes AFTER DELETE ON public.list_shares FOR EACH ROW EXECUTE FUNCTION list_shares_release_votes()",
    ]);
    // Three functions, each SECURITY DEFINER with an empty search_path.
    const FUNCTIONS = ["clearlist_set_plan_vote(uuid,uuid,boolean)", "grocery_lists_release_votes()", "list_shares_release_votes()"];
    assert.deepEqual(kinds("fn:"), FUNCTIONS.map(fn => `fn:${fn}:true:search_path=""`).sort());
    // The RPC for signed-in users only (not the service role: it doesn't vote); the trigger functions keep the
    // service role's EXECUTE from the snapshot's default privileges, as the bill guards do; nobody else.
    assert.deepEqual(kinds("exec:"), ["exec:clearlist_set_plan_vote(uuid,uuid,boolean):authenticated",
      "exec:grocery_lists_release_votes():service_role", "exec:list_shares_release_votes():service_role"]);
    // Clients read only (writes go through the RPC); anon nothing; the service role reads and writes.
    const grants = kinds("grant:");
    assert.deepEqual(grants.filter(g => !g.includes(":service_role:")), ["grant:plan_votes:authenticated:SELECT"]);
    for (const priv of ["SELECT", "INSERT", "UPDATE", "DELETE"]) assert.ok(grants.includes(`grant:plan_votes:service_role:${priv}`), priv);
    assert.ok(grants.every(g => g.startsWith("grant:plan_votes:")), grants.join("\n"));
    // RLS is on; no publication here (the test databases have none).
    assert.equal((await db.query("SELECT relrowsecurity FROM pg_class WHERE oid = 'public.plan_votes'::regclass")).rows[0].relrowsecurity, true);
    assert.deepEqual(kinds("pub:"), []);
    // Nothing else changed: every addition is one of the kinds above, and re-reading the catalog is stable.
    assert.deepEqual(added.filter(k => !/^(rel|con|idx|pol|trg|fn|exec|grant|pub):/.test(k)), []);
    assert.deepEqual([...await catalog(db)].sort(), [...after].sort());
  } finally { await db.close(); }
});

test("realtime publishes plan_votes with every column when the publication exists", async () => {
  const { db } = await baseDb({ skip: BEFORE_VOTES });
  try {
    // As production has it: the recovered four tables, plus the five bill tables the earlier pending file added
    // where the publication exists (it doesn't here, so they're added by hand).
    await db.exec(`CREATE PUBLICATION supabase_realtime FOR TABLE public.list_items, public.grocery_lists, public.list_activity, public.list_shares,
      public.bills, public.bill_lines, public.bill_participants, public.bill_claims, public.bill_settlements`);
    await db.exec(patch(VOTES));
    const published = async () => (await db.query("SELECT tablename, attnames FROM pg_publication_tables WHERE pubname='supabase_realtime' ORDER BY tablename")).rows;
    const rows = await published();
    assert.deepEqual(rows.map(r => r.tablename), ["bill_claims", "bill_lines", "bill_participants", "bill_settlements", "bills",
      "grocery_lists", "list_activity", "list_items", "list_shares", "plan_votes"]);
    const columns = (await db.query("SELECT attname FROM pg_attribute WHERE attrelid = 'public.plan_votes'::regclass AND attnum > 0 AND NOT attisdropped ORDER BY attnum")).rows.map(r => r.attname);
    // Every column: the binding filters on list_id; the apps read voted and updated_at.
    assert.deepEqual(columns, ["id", "item_id", "list_id", "user_id", "voted", "updated_at"]);
    assert.deepEqual([...rows.find(r => r.tablename === "plan_votes").attnames].sort(), [...columns].sort());
    // Default replica identity: a clean-up's DELETE event carries only the random id.
    assert.equal((await db.query("SELECT relreplident FROM pg_class WHERE oid = 'public.plan_votes'::regclass")).rows[0].relreplident, "d");
    // Re-running the publication step is harmless (already a member).
    const step = patch(VOTES).match(/DO \$\$ BEGIN\n  IF EXISTS \(SELECT 1 FROM pg_publication[\s\S]*?END \$\$;/)[0];
    await db.exec(step);
    assert.deepEqual(await published(), rows);
  } finally { await db.close(); }
});
