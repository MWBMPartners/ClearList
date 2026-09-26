import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";

// PGLITE_MODULE may point to an existing local package, avoiding installs.
// Otherwise install @electric-sql/pglite@0.3.16 in the test environment.
const { PGlite } = await import(process.env.PGLITE_MODULE ?? "@electric-sql/pglite");
const original = await readFile(new URL("../migrations/20260626144448_sharing_security_hardening.sql", import.meta.url), "utf8");
const patch = await readFile(new URL("../migrations/20260926081115_guard_share_list_existing_ownership.sql", import.meta.url), "utf8");
const owner = "00000000-0000-4000-8000-000000000001";
const stranger = "00000000-0000-4000-8000-000000000002";
const deletedList = "00000000-0000-4000-8000-000000000010";
const activeList = "00000000-0000-4000-8000-000000000011";
const newList = "00000000-0000-4000-8000-000000000012";

test("share_list never grants ownership of another user's tombstone", async () => {
  const db = new PGlite();
  try {
    // Minimal isolated contract fixture; deliberately NOT a replacement for
    // the missing historical Supabase migrations or a full RLS integration test.
    await db.exec(`
      CREATE ROLE anon; CREATE ROLE authenticated;
      CREATE SCHEMA auth;
      CREATE FUNCTION auth.uid() RETURNS uuid LANGUAGE sql AS $$
        SELECT nullif(current_setting('request.jwt.claim.sub', true), '')::uuid;
      $$;
      CREATE TABLE grocery_lists (id uuid PRIMARY KEY, user_id uuid NOT NULL, name text NOT NULL, deleted_at timestamptz);
      CREATE TABLE clearlist_profiles (id uuid PRIMARY KEY, display_name text);
      CREATE TABLE list_shares (list_id uuid REFERENCES grocery_lists(id), user_id uuid, role text, display_name text, UNIQUE(list_id,user_id));
      INSERT INTO grocery_lists VALUES
        ('${deletedList}', '${owner}', 'Deleted private list', now()),
        ('${activeList}', '${owner}', 'Active private list', null);
    `);
    const asUser = (uid) => db.query("SELECT set_config('request.jwt.claim.sub', $1, false)", [uid ?? ""]);
    const share = async (id) => (await db.query("SELECT share_list($1::uuid) AS result", [id])).rows[0].result;

    // Demonstrate the original bug against real Postgres function execution.
    const oldFunction = original.match(/CREATE OR REPLACE FUNCTION public\.share_list[\s\S]*?\$\$;/)[0];
    await db.exec(oldFunction);
    await asUser(stranger);
    assert.equal((await share(deletedList)).success, true);
    assert.equal((await db.query("SELECT role FROM list_shares WHERE user_id = $1", [stranger])).rows[0].role, "owner");
    await db.exec("DELETE FROM list_shares");

    await db.exec(patch);
    assert.ok((await share(deletedList)).error);
    assert.ok((await share(activeList)).error);
    assert.equal((await db.query("SELECT * FROM list_shares")).rows.length, 0);
    await asUser(null);
    assert.ok((await share(newList)).error);
    await asUser(owner);
    assert.ok((await share(deletedList)).error);
    assert.ok((await share(null)).error);
    assert.equal((await share(activeList)).success, true);
    assert.equal((await share(activeList)).success, true);
    assert.equal((await share(newList)).success, true);
    assert.equal((await db.query("SELECT * FROM list_shares")).rows.length, 2);
    assert.equal((await db.query("SELECT name FROM grocery_lists WHERE id = $1", [activeList])).rows[0].name, "Active private list");
    assert.equal((await db.query("SELECT has_function_privilege('anon', 'public.share_list(uuid)', 'EXECUTE') AS allowed")).rows[0].allowed, false);
    assert.equal((await db.query("SELECT has_function_privilege('authenticated', 'public.share_list(uuid)', 'EXECUTE') AS allowed")).rows[0].allowed, true);
  } finally {
    await db.close();
  }
});
