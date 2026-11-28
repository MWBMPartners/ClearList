import assert from "node:assert/strict";
import test from "node:test";
import { baseDb, patch, pendingPatches } from "./schema-fixture.mjs";
import { BALANCES } from "./balances-fixture.mjs";

// What 20261107170000_balances adds to the schema, and nothing else (design
// §3.1, §3.5): one table with its indexes, constraints, trigger, policies and
// grants; new columns and CHECKs on bills, bill_settlements and
// clearlist_profiles (the settlement status columns, an FK and an index);
// a widened source CHECK; four triggers (one a deferred constraint trigger);
// twenty functions; one replaced policy; two replaced function bodies; the
// publication.

// The schema just before this file (later files may replace its functions).
const BEFORE = pendingPatches.filter(p => p.version >= BALANCES).map(p => p.version);
const NEW_FUNCTIONS = ["clearlist_recurrence_date(date,text,integer)", "clearlist_settlement_lists(uuid)", "clearlist_settlement_member(uuid,uuid,uuid)",
  "clearlist_settlement_guest(uuid,text)", "bill_settlements_group_whole()", "grocery_lists_restore_recurrences()",
  "clearlist_settlement_party(uuid,text)", "clearlist_settlement_authority(bigint,uuid,uuid,uuid)", "clearlist_settlement_counterpart(bigint,uuid,uuid,uuid)",
  "clearlist_manages_recurrence(uuid)", "bills_limits()", "bill_lines_limits()", "bill_recurrences_guard()", "clearlist_add_recurring_bill(uuid,integer)",
  "clearlist_payment_links(uuid)", "clearlist_answer_settlement(uuid,boolean)", "clearlist_confirm_settlement(uuid)", "clearlist_decline_settlement(uuid)",
  "clearlist_prepare_settlement_notification(uuid,uuid,uuid)", "clearlist_reserve_fx_call(uuid)"];
// Plain immutable SQL helpers (no definer rights needed: they read nothing).
const PLAIN = ["clearlist_recurrence_date(date,text,integer)", "clearlist_settlement_party(uuid,text)",
  "clearlist_settlement_authority(bigint,uuid,uuid,uuid)", "clearlist_settlement_counterpart(bigint,uuid,uuid,uuid)"];

// Every public relation, column, function (with its security, volatility, settings and body), index, constraint,
// policy (with its expressions), trigger, publication member, and every privilege anon, authenticated and
// service_role hold on them.
async function catalog(db) {
  return new Set((await db.query(`
    SELECT 'rel:' || c.relkind::text || ':' || c.relname AS k FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'v', 'm', 'S', 'f')
    UNION ALL SELECT 'col:' || table_name || ':' || column_name || ':' || data_type || ':' || is_nullable || ':' || COALESCE(column_default, '')
      FROM information_schema.columns WHERE table_schema = 'public'
    UNION ALL SELECT 'fn:' || p.oid::regprocedure::text || ':' || p.prosecdef::text || ':' || p.provolatile::text || ':' || COALESCE(array_to_string(p.proconfig, ','), '')
      FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace WHERE n.nspname = 'public'
    UNION ALL SELECT 'body:' || p.oid::regprocedure::text || ':' || md5(p.prosrc) FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace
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

test("the file adds only the objects of design §3.1, replaces one policy and two bodies, and widens the source CHECK", async () => {
  const { db } = await baseDb({ skip: BEFORE });
  try {
    // Postgres's own name for 20261107160000's inline CHECK, which the file drops by name.
    assert.deepEqual((await db.query(`SELECT conname, pg_get_constraintdef(oid) AS def FROM pg_constraint
      WHERE conrelid = 'public.bills'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%source%'`)).rows,
    [{ conname: "bills_source_check", def: "CHECK ((source = ANY (ARRAY['scan'::text, 'manual'::text])))" }]);
    const before = await catalog(db);
    // Production checks function bodies at creation.
    await db.exec("SET check_function_bodies = on");
    await db.exec(patch(BALANCES));
    const after = await catalog(db);
    const removed = [...before].filter(k => !after.has(k)).sort();
    const added = [...after].filter(k => !before.has(k));
    const kinds = prefix => added.filter(k => k.startsWith(prefix)).sort();
    const body = fn => [...before].find(k => k.startsWith(`body:${fn}:`));
    // Changed in place: the source CHECK, the settlement UPDATE policy, and the two replaced bodies.
    const oldPolicy = "pol:bill_settlements:bill_settlements: party or owner update:PERMISSIVE:{authenticated}:UPDATE:((clearlist_bill_role(list_id) IS NOT NULL) AND ((created_by = ( SELECT auth.uid() AS uid)) OR (from_user_id = ( SELECT auth.uid() AS uid)) OR (to_user_id = ( SELECT auth.uid() AS uid)) OR (clearlist_bill_role(list_id) = 'owner'::text))):(clearlist_bill_role(list_id) IS NOT NULL)";
    assert.deepEqual(removed, [body("bill_settlements_guard()"), body("clearlist_release_bills(uuid)"),
      "con:bills:bills_source_check:CHECK ((source = ANY (ARRAY['scan'::text, 'manual'::text])))", oldPolicy].sort());
    // One new relation.
    assert.deepEqual(kinds("rel:"), ["rel:r:bill_recurrences"]);
    // Columns: the new table's, and the nullable additions.
    const columns = kinds("col:").filter(k => !k.startsWith("col:bill_recurrences:"));
    assert.deepEqual(columns, ["col:bill_settlements:answer_notified_at:timestamp with time zone:YES:", "col:bill_settlements:confirmed_at:timestamp with time zone:YES:",
      "col:bill_settlements:confirmed_by:uuid:YES:", "col:bill_settlements:declined_at:timestamp with time zone:YES:",
      "col:bill_settlements:fx_date:date:YES:", "col:bill_settlements:group_id:uuid:YES:", "col:bill_settlements:notified_at:timestamp with time zone:YES:",
      "col:bill_settlements:paid_currency:text:YES:", "col:bill_settlements:paid_minor:bigint:YES:",
      // NOT NULL with a constant default: a catalog-only change, so a row from before reads as confirmed.
      "col:bill_settlements:status:text:NO:'confirmed'::text", "col:bills:recurrence_id:uuid:YES:", "col:bills:recurrence_index:integer:YES:",
      "col:clearlist_profiles:pay_monzo:text:YES:", "col:clearlist_profiles:pay_paypal:text:YES:", "col:clearlist_profiles:pay_revolut:text:YES:"]);
    assert.deepEqual(kinds("col:bill_recurrences:").map(k => k.split(":").slice(2).join(":")), [
      "amount_minor:bigint:NO:", "anchor_date:date:NO:", "created_at:timestamp with time zone:NO:now()", "created_by:uuid:YES:", "currency:text:NO:",
      "deleted_at:timestamp with time zone:YES:", "id:uuid:NO:", "last_bill_id:uuid:YES:", "last_modified_by:uuid:YES:", "list_id:uuid:NO:", "name:text:NO:",
      "next_due:date:NO:'2000-01-01'::date", "next_index:integer:NO:0", "paused:boolean:NO:false", "payer_guest:text:YES:", "payer_user_id:uuid:YES:",
      "repeats:text:NO:", "shares:jsonb:NO:", "updated_at:timestamp with time zone:NO:now()"]);
    // Constraints.
    assert.deepEqual(kinds("con:"), [
      "con:bill_recurrences:bill_recurrences_amount_range:CHECK (((amount_minor >= 1) AND (amount_minor <= 1000000000)))",
      "con:bill_recurrences:bill_recurrences_anchor_range:CHECK (((anchor_date >= '2000-01-01'::date) AND (anchor_date <= '2999-12-31'::date)))",
      "con:bill_recurrences:bill_recurrences_created_by_fkey:FOREIGN KEY (created_by) REFERENCES auth.users(id) ON DELETE SET NULL",
      "con:bill_recurrences:bill_recurrences_currency_format:CHECK ((currency ~ '^[A-Z]{3}$'::text))",
      "con:bill_recurrences:bill_recurrences_list_id_fkey:FOREIGN KEY (list_id) REFERENCES grocery_lists(id) ON DELETE CASCADE",
      "con:bill_recurrences:bill_recurrences_name_length:CHECK (((char_length(name) >= 1) AND (char_length(name) <= 200)))",
      "con:bill_recurrences:bill_recurrences_next_index_range:CHECK (((next_index >= 0) AND (next_index <= 100000)))",
      "con:bill_recurrences:bill_recurrences_payer_guest_length:CHECK (((char_length(payer_guest) >= 1) AND (char_length(payer_guest) <= 60)))",
      "con:bill_recurrences:bill_recurrences_payer_one:CHECK (((payer_user_id IS NULL) OR (payer_guest IS NULL)))",
      "con:bill_recurrences:bill_recurrences_payer_user_id_fkey:FOREIGN KEY (payer_user_id) REFERENCES auth.users(id) ON DELETE SET NULL",
      "con:bill_recurrences:bill_recurrences_pkey:PRIMARY KEY (id)",
      "con:bill_recurrences:bill_recurrences_repeats_values:CHECK ((repeats = ANY (ARRAY['weekly'::text, 'biweekly'::text, 'monthly'::text])))",
      "con:bill_recurrences:bill_recurrences_shares_size:CHECK (((jsonb_typeof(shares) = 'array'::text) AND (octet_length((shares)::text) <= 16384)))",
      "con:bill_settlements:bill_settlements_confirmed_by_fkey:FOREIGN KEY (confirmed_by) REFERENCES auth.users(id) ON DELETE SET NULL",
      "con:bill_settlements:bill_settlements_fx_date_range:CHECK (((fx_date >= '1999-01-04'::date) AND (fx_date <= '9999-12-31'::date)))",
      // The constraint trigger keeping a group's rows deleted or live together (review B1).
      "con:bill_settlements:bill_settlements_group_whole:TRIGGER DEFERRABLE INITIALLY DEFERRED",
      "con:bill_settlements:bill_settlements_paid_currency_format:CHECK ((paid_currency ~ '^[A-Z]{3}$'::text))",
      "con:bill_settlements:bill_settlements_paid_range:CHECK (((paid_minor >= 0) AND (paid_minor <= 1000000000)))",
      "con:bill_settlements:bill_settlements_paid_shape:CHECK ((((paid_minor IS NULL) = (paid_currency IS NULL)) AND ((paid_currency IS NULL) = (fx_date IS NULL)) AND ((paid_minor IS NULL) OR (group_id IS NOT NULL))))",
      "con:bill_settlements:bill_settlements_status_shape:CHECK ((((status = 'confirmed'::text) OR ((confirmed_at IS NULL) AND (confirmed_by IS NULL))) AND ((declined_at IS NULL) OR ((status = 'pending'::text) AND (deleted_at IS NOT NULL)))))",
      "con:bill_settlements:bill_settlements_status_values:CHECK ((status = ANY (ARRAY['pending'::text, 'confirmed'::text])))",
      "con:bills:bills_recurrence_id_fkey:FOREIGN KEY (recurrence_id) REFERENCES bill_recurrences(id) ON DELETE SET NULL",
      "con:bills:bills_recurrence_index_range:CHECK (((recurrence_index >= 0) AND (recurrence_index <= 100000)))",
      "con:bills:bills_source_check:CHECK ((source = ANY (ARRAY['scan'::text, 'manual'::text, 'expense'::text, 'recurring'::text])))",
      "con:clearlist_profiles:clearlist_profiles_pay_monzo_format:CHECK ((pay_monzo ~ '^[a-z0-9][a-z0-9-]{0,38}[a-z0-9]$'::text))",
      "con:clearlist_profiles:clearlist_profiles_pay_paypal_format:CHECK ((pay_paypal ~ '^[a-z0-9]{1,20}$'::text))",
      "con:clearlist_profiles:clearlist_profiles_pay_revolut_format:CHECK ((pay_revolut ~ '^[a-z0-9]{3,32}$'::text))"]);
    // Indexes: the table's, one occurrence per template, the settlement groups, and confirmed_by's (the Auth delete's SET NULL).
    assert.deepEqual(kinds("idx:"), [
      "idx:bill_recurrences:bill_recurrences_created_by:CREATE INDEX bill_recurrences_created_by ON public.bill_recurrences USING btree (created_by)",
      "idx:bill_recurrences:bill_recurrences_list:CREATE INDEX bill_recurrences_list ON public.bill_recurrences USING btree (list_id)",
      "idx:bill_recurrences:bill_recurrences_payer:CREATE INDEX bill_recurrences_payer ON public.bill_recurrences USING btree (payer_user_id)",
      "idx:bill_recurrences:bill_recurrences_pkey:CREATE UNIQUE INDEX bill_recurrences_pkey ON public.bill_recurrences USING btree (id)",
      "idx:bill_settlements:bill_settlements_confirmed_by:CREATE INDEX bill_settlements_confirmed_by ON public.bill_settlements USING btree (confirmed_by)",
      "idx:bill_settlements:bill_settlements_group:CREATE INDEX bill_settlements_group ON public.bill_settlements USING btree (group_id) WHERE (group_id IS NOT NULL)",
      "idx:bills:bills_recurrence_occurrence:CREATE UNIQUE INDEX bills_recurrence_occurrence ON public.bills USING btree (recurrence_id, recurrence_index) WHERE (recurrence_id IS NOT NULL)"]);
    // Twenty functions: SECURITY DEFINER with an empty search_path (the date and settlement-party helpers are plain
    // immutable SQL functions).
    const volatility = { "clearlist_settlement_lists(uuid)": "s", "clearlist_settlement_member(uuid,uuid,uuid)": "s", "clearlist_settlement_guest(uuid,text)": "s",
      "clearlist_manages_recurrence(uuid)": "s", "clearlist_payment_links(uuid)": "s", ...Object.fromEntries(PLAIN.map(fn => [fn, "i"])) };
    assert.deepEqual(kinds("fn:"), NEW_FUNCTIONS.map(fn => `fn:${fn}:${PLAIN.includes(fn) ? "false" : "true"}:${volatility[fn] ?? "v"}:search_path=""`).sort());
    assert.deepEqual(kinds("body:").map(k => k.split(":")[1]).sort(), [...NEW_FUNCTIONS, "bill_settlements_guard()", "clearlist_release_bills(uuid)"].sort());
    // EXECUTE: the caller-only helper and the four client RPCs for authenticated and the service role; the rest (the
    // internal answer behind confirm and decline, the helpers, list-notify's and fx's RPCs) the service role only.
    const clients = ["clearlist_manages_recurrence(uuid)", "clearlist_add_recurring_bill(uuid,integer)", "clearlist_payment_links(uuid)",
      "clearlist_confirm_settlement(uuid)", "clearlist_decline_settlement(uuid)"];
    assert.deepEqual(kinds("exec:"), NEW_FUNCTIONS.flatMap(fn => (clients.includes(fn) ? ["authenticated", "service_role"] : ["service_role"]).map(r => `exec:${fn}:${r}`)).sort());
    // Three guards, each BEFORE INSERT OR UPDATE, row level, and named to fire after the M7 guards; the settlement groups'
    // deferred constraint trigger (review B1); and the list restore's template catch-up cap (review N4).
    assert.deepEqual(kinds("trg:"), [
      "trg:bill_lines:bill_lines_limits:CREATE TRIGGER bill_lines_limits BEFORE INSERT OR UPDATE ON public.bill_lines FOR EACH ROW EXECUTE FUNCTION bill_lines_limits()",
      "trg:bill_recurrences:bill_recurrences_guard:CREATE TRIGGER bill_recurrences_guard BEFORE INSERT OR UPDATE ON public.bill_recurrences FOR EACH ROW EXECUTE FUNCTION bill_recurrences_guard()",
      "trg:bill_settlements:bill_settlements_group_whole:CREATE CONSTRAINT TRIGGER bill_settlements_group_whole AFTER INSERT OR UPDATE OF deleted_at ON public.bill_settlements DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN ((new.group_id IS NOT NULL)) EXECUTE FUNCTION bill_settlements_group_whole()",
      "trg:bills:bills_limits:CREATE TRIGGER bills_limits BEFORE INSERT OR UPDATE ON public.bills FOR EACH ROW EXECUTE FUNCTION bills_limits()",
      "trg:grocery_lists:grocery_lists_restore_recurrences:CREATE TRIGGER grocery_lists_restore_recurrences AFTER UPDATE OF deleted_at ON public.grocery_lists FOR EACH ROW WHEN (((old.deleted_at IS NOT NULL) AND (new.deleted_at IS NULL))) EXECUTE FUNCTION grocery_lists_restore_recurrences()"]);
    const order = async table => (await db.query("SELECT tgname FROM pg_trigger WHERE tgrelid = $1::regclass AND NOT tgisinternal ORDER BY tgname", [`public.${table}`])).rows.map(r => r.tgname);
    assert.deepEqual(await order("bills"), ["bills_guard", "bills_limits"]);
    assert.deepEqual(await order("bill_lines"), ["bill_lines_guard", "bill_lines_limits"]);
    // Policies, with their expressions (design §3.4).
    const active = "( SELECT clearlist_account_active() AS clearlist_account_active)";
    const uid = "( SELECT auth.uid() AS uid)";
    const policy = (table, name, cmd, qual, check, permissive = "PERMISSIVE") => `pol:${table}:${name}:${permissive}:{authenticated}:${cmd}:${qual ?? ""}:${check ?? ""}`;
    assert.deepEqual(kinds("pol:"), [
      policy("bill_recurrences", "clearlist: active account", "ALL", active, active, "RESTRICTIVE"),
      policy("bill_recurrences", "bill_recurrences: member read", "SELECT", "(clearlist_bill_role(list_id) IS NOT NULL)"),
      policy("bill_recurrences", "bill_recurrences: owner or editor create", "INSERT", null,
        `((created_by = ${uid}) AND (clearlist_bill_role(list_id) = ANY (ARRAY['owner'::text, 'editor'::text])))`),
      policy("bill_recurrences", "bill_recurrences: manager update", "UPDATE", "clearlist_manages_recurrence(id)", "(clearlist_bill_role(list_id) IS NOT NULL)"),
      policy("bill_settlements", "bill_settlements: cancel, undo or restore", "UPDATE",
        `((clearlist_bill_role(list_id) IS NOT NULL) AND (declined_at IS NULL) AND (((status = 'pending'::text) AND (created_by = ${uid})) OR ((status = 'confirmed'::text) AND ((to_user_id = ${uid}) OR (confirmed_by = ${uid}) OR ((deleted_at IS NULL) AND (clearlist_bill_role(list_id) = 'owner'::text))))))`,
        "(clearlist_bill_role(list_id) IS NOT NULL)"),
    ].sort());
    // Grants: clients SELECT, INSERT and UPDATE on the new table, anon nothing; no other table's grants change.
    assert.deepEqual(kinds("grant:").filter(g => !g.includes(":service_role:")), ["INSERT", "SELECT", "UPDATE"].map(p => `grant:bill_recurrences:authenticated:${p}`));
    for (const priv of ["SELECT", "INSERT", "UPDATE", "DELETE"]) assert.ok(added.includes(`grant:bill_recurrences:service_role:${priv}`), priv);
    assert.deepEqual(kinds("grant:").filter(g => !g.startsWith("grant:bill_recurrences:")), []);
    assert.deepEqual((await db.query("SELECT relrowsecurity FROM pg_class WHERE oid = 'public.bill_recurrences'::regclass")).rows, [{ relrowsecurity: true }]);
    // Nothing else: every added key is one of the kinds above.
    assert.deepEqual(added.filter(k => !/^(rel|col|fn|body|idx|con|pol|trg|grant|exec):/.test(k)), []);
    // Without a publication (the test databases), none is created.
    assert.deepEqual(kinds("pub:"), []);
    // Re-reading the catalog is stable.
    assert.deepEqual([...await catalog(db)].sort(), [...after].sort());
  } finally { await db.close(); }
});

test("realtime publishes bill_recurrences, every column, when the publication exists", async () => {
  const { db } = await baseDb({ skip: BEFORE });
  try {
    // As production has it after 20261107160000: the four list tables and the five bill tables, no column list.
    const tables = ["list_items", "grocery_lists", "list_activity", "list_shares", "bills", "bill_lines", "bill_participants", "bill_claims", "bill_settlements"];
    await db.exec(`CREATE PUBLICATION supabase_realtime FOR TABLE ${tables.map(t => `public.${t}`).join(", ")}`);
    await db.exec(patch(BALANCES));
    const published = async () => (await db.query("SELECT tablename, attnames FROM pg_publication_tables WHERE pubname='supabase_realtime' ORDER BY tablename")).rows;
    const rows = await published();
    assert.deepEqual(rows.map(r => r.tablename), [...tables, "bill_recurrences"].sort());
    const columns = (await db.query("SELECT attname FROM pg_attribute WHERE attrelid = 'public.bill_recurrences'::regclass AND attnum > 0 AND NOT attisdropped")).rows.map(r => r.attname);
    assert.deepEqual([...rows.find(r => r.tablename === "bill_recurrences").attnames].sort(), [...columns].sort());
    // The new columns of published tables ride along with no publication change.
    for (const [table, column] of [["bills", "recurrence_id"], ["bill_settlements", "group_id"], ["bill_settlements", "paid_minor"]]) {
      assert.ok(rows.find(r => r.tablename === table).attnames.includes(column), `${table}.${column}`);
    }
    assert.deepEqual((await db.query("SELECT relreplident FROM pg_class WHERE oid = 'public.bill_recurrences'::regclass")).rows, [{ relreplident: "d" }]);
    // Re-running the publication step is harmless (already a member).
    const step = patch(BALANCES).match(/DO \$\$ BEGIN\n  IF EXISTS \(SELECT 1 FROM pg_publication[\s\S]*?END \$\$;/)[0];
    await db.exec(step);
    assert.deepEqual(await published(), rows);
  } finally { await db.close(); }
});

test("the apps' second availability probe is one primary-key lookup that finds nothing, for anyone", async () => {
  const { db, asUser, admin } = await baseDb();
  try {
    // GET /rest/v1/bill_recurrences?select=id&id=eq.00000000-0000-0000-0000-000000000000 (design §8.1): 200 [] on an M8
    // server, whoever asks, answered from the primary key without calling the policy's helper per row.
    await db.exec(`INSERT INTO auth.users(id) VALUES ('00000000-0000-4000-8000-000000000001');
      INSERT INTO grocery_lists(id,user_id,name) VALUES ('00000000-0000-4000-8000-000000000010','00000000-0000-4000-8000-000000000001','L');
      INSERT INTO bill_recurrences(id,list_id,name,currency,amount_minor,repeats,anchor_date,shares)
      SELECT gen_random_uuid(), '00000000-0000-4000-8000-000000000010', 'Rent', 'GBP', 1, 'monthly', DATE '2026-11-13', '[]' FROM generate_series(1, 2000);
      ANALYZE bill_recurrences;`);
    const probe = "SELECT id FROM bill_recurrences WHERE id = '00000000-0000-0000-0000-000000000000'";
    for (const uid of ["00000000-0000-4000-8000-000000000001", "00000000-0000-4000-8000-000000000004"]) {
      await asUser(uid);
      assert.deepEqual((await db.query(probe)).rows, [], uid);
      const plan = (await db.query(`EXPLAIN ${probe}`)).rows.map(r => r["QUERY PLAN"]).join("\n");
      assert.match(plan, /Index (Only )?Scan using bill_recurrences_pkey on bill_recurrences/, plan);
      assert.doesNotMatch(plan, /Seq Scan/, plan);
    }
    // Before the file the table doesn't exist: PostgREST answers 404 PGRST205 (here: 42P01), and the apps hide M8's server features.
    await admin();
    await db.exec("DROP TABLE bill_recurrences CASCADE");
    await asUser("00000000-0000-4000-8000-000000000001");
    await assert.rejects(db.query(probe), e => e.code === "42P01");
  } finally { await admin(); await db.close(); }
});
