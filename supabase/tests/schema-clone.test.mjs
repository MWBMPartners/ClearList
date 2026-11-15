import assert from "node:assert/strict";
import test from "node:test";
import { baseDb, buildDb, pendingPatches } from "./schema-fixture.mjs";

// The SQL suites run on clones of one migrated database (schema-fixture.mjs). This is the proof that a clone is
// the same database as a fresh build: every catalog a test can observe, compared as text.
const CATALOGS = {
  roles: "SELECT rolname, rolsuper, rolinherit, rolcreaterole, rolcreatedb, rolcanlogin, rolbypassrls FROM pg_roles WHERE rolname !~ '^pg_' ORDER BY 1",
  memberships: "SELECT r.rolname AS role, m.rolname AS member FROM pg_auth_members a JOIN pg_roles r ON r.oid = a.roleid JOIN pg_roles m ON m.oid = a.member WHERE r.rolname !~ '^pg_' ORDER BY 1, 2",
  schemas: "SELECT nspname, nspacl::text FROM pg_namespace WHERE nspname !~ '^pg_' AND nspname <> 'information_schema' ORDER BY 1",
  extensions: "SELECT extname, extversion FROM pg_extension ORDER BY 1",
  relations: `SELECT n.nspname, c.relname, c.relkind, c.relrowsecurity, c.relforcerowsecurity, c.relacl::text, pg_get_userbyid(c.relowner) AS owner,
      coalesce(pg_get_viewdef(c.oid), '') AS viewdef FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname IN ('public', 'auth', 'storage', 'extensions') AND c.relkind IN ('r', 'v', 'm', 'S', 'i', 'p') ORDER BY 1, 2`,
  columns: `SELECT table_schema, table_name, column_name, ordinal_position, column_default, is_nullable, data_type, udt_name FROM information_schema.columns
    WHERE table_schema IN ('public', 'auth', 'storage') ORDER BY 1, 2, 4`,
  columnGrants: "SELECT grantee, table_schema, table_name, column_name, privilege_type FROM information_schema.column_privileges WHERE table_schema IN ('public', 'auth', 'storage') AND grantee IN ('anon', 'authenticated', 'service_role') ORDER BY 1, 2, 3, 4, 5",
  constraints: "SELECT conrelid::regclass::text AS tbl, conname, pg_get_constraintdef(oid) AS def FROM pg_constraint WHERE connamespace IN ('public'::regnamespace, 'auth'::regnamespace, 'storage'::regnamespace) ORDER BY 1, 2",
  indexes: "SELECT schemaname, tablename, indexname, indexdef FROM pg_indexes WHERE schemaname IN ('public', 'auth', 'storage') ORDER BY 1, 3",
  functions: `SELECT n.nspname, p.proname, pg_get_function_identity_arguments(p.oid) AS args, pg_get_functiondef(p.oid) AS def, p.proacl::text, p.prosecdef, p.provolatile, p.proconfig::text
    FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace WHERE n.nspname IN ('public', 'auth', 'storage') ORDER BY 1, 2, 3`,
  policies: "SELECT schemaname, tablename, policyname, permissive, roles::text, cmd, qual, with_check FROM pg_policies ORDER BY 1, 2, 3",
  triggers: "SELECT tgrelid::regclass::text AS tbl, tgname, tgenabled, pg_get_triggerdef(oid) AS def FROM pg_trigger WHERE NOT tgisinternal ORDER BY 1, 2",
  types: "SELECT n.nspname, t.typname, t.typtype FROM pg_type t JOIN pg_namespace n ON n.oid = t.typnamespace WHERE n.nspname IN ('public', 'auth', 'storage') AND t.typtype IN ('e', 'd', 'c') ORDER BY 1, 2",
  publications: "SELECT p.pubname, pt.schemaname, pt.tablename FROM pg_publication p LEFT JOIN pg_publication_tables pt ON pt.pubname = p.pubname ORDER BY 1, 2, 3",
  sequences: "SELECT schemaname, sequencename, last_value FROM pg_sequences ORDER BY 1, 2",
  rows: `SELECT 'auth.users' AS tbl, count(*) FROM auth.users UNION ALL SELECT 'public.clearlist_profiles', count(*) FROM clearlist_profiles
    UNION ALL SELECT 'public.grocery_lists', count(*) FROM grocery_lists ORDER BY 1`,
  session: "SELECT current_setting('search_path') AS search_path, current_setting('row_security') AS row_security, current_user AS who",
};

const snapshotOf = async db => Object.fromEntries(await Promise.all(Object.entries(CATALOGS).map(async ([name, sql]) => [name, (await db.query(sql)).rows])));

for (const [label, skip] of [["every migration", []], ["a build that stops before the last pending migration", pendingPatches.slice(-1).map(p => p.version)]]) {
  test(`a cloned database is the same database as a fresh build: ${label}`, async () => {
    const fresh = await buildDb({ skip });
    const clone = await baseDb({ skip });
    try {
      const [a, b] = [await snapshotOf(fresh), await snapshotOf(clone.db)];
      // The comparison has to see a schema, or an empty catalog would match anything.
      assert.ok(a.relations.length > 40 && a.functions.length > 40 && a.policies.length > 40 && a.roles.length >= 3, "the catalogs are populated");
      for (const name of Object.keys(CATALOGS)) assert.deepEqual(b[name], a[name], `${name} differ`);
      // Writes to one clone are invisible to the next.
      await clone.db.exec("INSERT INTO auth.users(id,email) VALUES ('00000000-0000-4000-8000-0000000000aa','x@example.test')");
      const next = await baseDb({ skip });
      try { assert.equal((await next.db.query("SELECT count(*)::int AS n FROM auth.users")).rows[0].n, 0); } finally { await next.db.close(); }
    } finally {
      await fresh.close();
      await clone.db.close();
    }
  });
}
