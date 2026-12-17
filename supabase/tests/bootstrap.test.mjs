import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import test from "node:test";
import { PGlite } from "@electric-sql/pglite";
import { pgcrypto } from "@electric-sql/pglite/contrib/pgcrypto";
import { pg_trgm } from "@electric-sql/pglite/contrib/pg_trgm";
import { uuid_ossp } from "@electric-sql/pglite/contrib/uuid_ossp";
import { DROP_UNUSED_SCHEMA, droppedFunctions, droppedTables, droppedViews, keptTables } from "./dropped-schema.mjs";
import { sqlForPglite } from "./schema-fixture.mjs";

test("guarded bootstrap restores snapshot, exact history, auth trigger, publications and pending patches (incl. the legacy-schema drop) atomically", async () => {
  const directory = await mkdtemp(join(tmpdir(), "clearlist-bootstrap-test-"));
  const db = new PGlite({ extensions: { pgcrypto, pg_trgm, uuid_ossp } });
  try {
    const sqlFile = join(directory, "bootstrap.sql");
    execFileSync("python3", [fileURLToPath(new URL("../bootstrap/bootstrap.py", import.meta.url)), "--emit-sql", sqlFile]);
    // PGlite cannot load pg_cron. The emitted SQL still contains the real
    // `create extension if not exists pg_cron`; only this test swaps that
    // statement for the stand-in before executing it.
    const sql = sqlForPglite(await readFile(sqlFile, "utf8"));
    await db.exec(`CREATE ROLE anon; CREATE ROLE authenticated; CREATE ROLE service_role BYPASSRLS;
      CREATE SCHEMA auth; CREATE SCHEMA storage;
      CREATE TABLE auth.users(id uuid PRIMARY KEY,email text);
      CREATE FUNCTION auth.uid() RETURNS uuid LANGUAGE sql STABLE AS $$ SELECT nullif(current_setting('request.jwt.claim.sub',true),'')::uuid $$;
      CREATE FUNCTION auth.role() RETURNS text LANGUAGE sql STABLE AS $$ SELECT nullif(current_setting('request.jwt.claim.role',true),'') $$;
      CREATE TABLE storage.objects(id uuid PRIMARY KEY,bucket_id text,name text,owner uuid,owner_id text);
      ALTER TABLE storage.objects ENABLE ROW LEVEL SECURITY;
      CREATE TABLE storage.buckets(id text PRIMARY KEY,name text NOT NULL UNIQUE,owner uuid,owner_id text,public boolean DEFAULT false,
        file_size_limit bigint,allowed_mime_types text[],created_at timestamptz DEFAULT now(),updated_at timestamptz DEFAULT now());
      ALTER TABLE storage.buckets ENABLE ROW LEVEL SECURITY;
      GRANT USAGE ON SCHEMA auth TO anon,authenticated,service_role;
    `);
    await db.exec("BEGIN;" + sql + "COMMIT;");
    const expectedHistory = JSON.parse(await readFile(new URL("../bootstrap/migration-history.json", import.meta.url), "utf8"));
    const history = (await db.query("SELECT version,name,statements FROM supabase_migrations.schema_migrations ORDER BY version")).rows;
    for (const row of expectedHistory) assert.deepEqual(history.find(h => h.version === row.version), row);
    assert.ok(history.length >= expectedHistory.length + 3);
    // The recovered four (grocery_lists, list_items, list_shares, list_activity), plus the five bill
    // tables 20261107160000 adds (bills, bill_lines, bill_participants, bill_claims, bill_settlements),
    // the recurring templates 20261107170000 adds (bill_recurrences) and plan_votes (20261107190000).
    assert.equal((await db.query("SELECT count(*)::int AS count FROM pg_publication_tables WHERE pubname='supabase_realtime'")).rows[0].count, 11);
    // The recovered snapshot still has the legacy schema; the pending drop removes it.
    assert.ok(history.some(h => h.version === DROP_UNUSED_SCHEMA));
    for (const name of [...droppedTables, ...droppedViews]) assert.equal((await db.query("SELECT to_regclass($1) AS r", [`public.${name}`])).rows[0].r, null, name);
    for (const fn of droppedFunctions) assert.equal((await db.query("SELECT to_regprocedure($1) AS r", [`public.${fn}`])).rows[0].r, null, fn);
    for (const name of keptTables) assert.notEqual((await db.query("SELECT to_regclass($1) AS r", [`public.${name}`])).rows[0].r, null, name);
    const user = "00000000-0000-4000-8000-000000000099";
    await db.query("INSERT INTO auth.users(id,email) VALUES($1,'fresh@example.test')", [user]);
    assert.equal((await db.query("SELECT email FROM public.clearlist_profiles WHERE id=$1", [user])).rows[0].email, "fresh@example.test");
    await assert.rejects(db.exec("BEGIN;" + sql + "COMMIT;"), /public schema is not empty/);
    await db.exec("ROLLBACK");
    assert.equal((await db.query("SELECT count(*)::int AS count FROM auth.users")).rows[0].count, 1);
  } finally { await db.close(); await rm(directory, { recursive: true, force: true }); }
});
