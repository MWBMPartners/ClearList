import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { PGlite } from "@electric-sql/pglite";
import { pgcrypto } from "@electric-sql/pglite/contrib/pgcrypto";
import { pg_trgm } from "@electric-sql/pglite/contrib/pg_trgm";

const snapshot = await readFile(new URL("../bootstrap/public-schema.sql", import.meta.url), "utf8");
const patchNames = ["20260926081115_guard_share_list_existing_ownership.sql", "20260926081816_bound_receipt_scan_attempts.sql", "20260926182918_account_deletion_lifecycle.sql", "20260926190855_guard_deleting_account_rpc_access.sql"];
const patches = await Promise.all(patchNames.map(name => readFile(new URL(`../migrations/${name}`, import.meta.url), "utf8")));
const id = n => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const owner = id(1), editor = id(2), viewer = id(3), stranger = id(4), list = id(10), item = id(20);

async function fixture(guardRPC = true) {
  const db = new PGlite({ extensions: { pgcrypto, pg_trgm } });
  // Platform auth/storage stand-ins only. All public application DDL, policies,
  // grants, views, triggers and functions below are the unmodified live dump.
  await db.exec(`CREATE ROLE anon; CREATE ROLE authenticated; CREATE ROLE service_role BYPASSRLS;
    CREATE SCHEMA auth; CREATE SCHEMA storage; CREATE SCHEMA extensions;
    CREATE EXTENSION pgcrypto WITH SCHEMA extensions; CREATE EXTENSION pg_trgm WITH SCHEMA extensions;
    GRANT USAGE ON SCHEMA extensions TO anon, authenticated, service_role;
    CREATE TABLE auth.users(id uuid PRIMARY KEY, email text);
    CREATE TABLE auth.sessions(id uuid PRIMARY KEY, user_id uuid REFERENCES auth.users(id) ON DELETE CASCADE);
    CREATE TABLE auth.refresh_tokens(id int PRIMARY KEY, session_id uuid REFERENCES auth.sessions(id) ON DELETE CASCADE);
    CREATE FUNCTION auth.uid() RETURNS uuid LANGUAGE sql STABLE AS $$ SELECT nullif(current_setting('request.jwt.claim.sub', true), '')::uuid $$;
    CREATE FUNCTION auth.role() RETURNS text LANGUAGE sql STABLE AS $$ SELECT nullif(current_setting('request.jwt.claim.role', true), '') $$;
    GRANT USAGE ON SCHEMA auth TO anon, authenticated, service_role;
    CREATE TABLE storage.objects(id uuid PRIMARY KEY DEFAULT gen_random_uuid(), bucket_id text NOT NULL, name text NOT NULL, owner uuid, owner_id text);
    ALTER TABLE storage.objects ENABLE ROW LEVEL SECURITY;
    GRANT SELECT ON storage.objects TO authenticated;
    CREATE POLICY "test storage own" ON storage.objects FOR SELECT TO authenticated USING(owner_id = auth.uid()::text);
  `);
  await db.exec(snapshot);
  await db.exec("SET search_path = public, extensions; SET row_security = on;");
  for (const patch of guardRPC ? patches : patches.slice(0, -1)) await db.exec(patch);
  await db.exec(`INSERT INTO auth.users(id,email) VALUES ('${owner}','owner@example.test'),('${editor}','editor@example.test'),('${viewer}','viewer@example.test'),('${stranger}','stranger@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) SELECT id,'Test person',email FROM auth.users;
    INSERT INTO grocery_lists(id,user_id,name) VALUES ('${list}','${owner}','Private groceries');
    INSERT INTO list_shares(list_id,user_id,role) VALUES ('${list}','${owner}','owner'),('${list}','${editor}','editor'),('${list}','${viewer}','viewer');
    INSERT INTO list_items(id,list_id,user_id,name) VALUES ('${item}','${list}','${owner}','Milk');`);
  const asUser = async (uid, role = "authenticated") => {
    await db.exec("RESET ROLE");
    await db.query("SELECT set_config('request.jwt.claim.sub', $1, false), set_config('request.jwt.claim.role', $2, false)", [uid ?? "", role]);
    await db.exec(`SET ROLE ${role}`);
  };
  const admin = async () => { await db.exec("RESET ROLE"); await db.exec("SELECT set_config('request.jwt.claim.sub', '', false)"); };
  return { db, asUser, admin };
}

test("authoritative schema: owner/editor/viewer/revoked/stranger and profile privacy boundaries", async () => {
  const { db, asUser, admin } = await fixture();
  try {
    await asUser(editor);
    assert.equal((await db.query("SELECT * FROM grocery_lists")).rows.length, 1);
    assert.equal((await db.query("SELECT id FROM clearlist_profiles")).rows.length, 1);
    assert.equal((await db.query("SELECT id FROM clearlist_profiles")).rows[0].id, editor);
    assert.equal((await db.query("UPDATE list_items SET name='Oat milk' WHERE id=$1 RETURNING id", [item])).rows.length, 1);
    await db.query("UPDATE grocery_lists SET user_id=$1,is_archived=true,deleted_at=now() WHERE id=$2", [editor, list]);
    const after = (await db.query("SELECT user_id,is_archived,deleted_at FROM grocery_lists WHERE id=$1", [list])).rows[0];
    assert.equal(after.user_id, owner); assert.equal(after.is_archived, false); assert.equal(after.deleted_at, null);
    await asUser(viewer);
    assert.equal((await db.query("SELECT * FROM list_items")).rows.length, 1);
    assert.equal((await db.query("UPDATE list_items SET name='Forbidden' WHERE id=$1 RETURNING id", [item])).rows.length, 0);
    await assert.rejects(db.query("INSERT INTO list_items(list_id,user_id,name) VALUES($1,$2,'Forbidden')", [list, viewer]));
    await asUser(stranger);
    assert.equal((await db.query("SELECT * FROM grocery_lists")).rows.length, 0);
    assert.equal((await db.query("SELECT * FROM list_items")).rows.length, 0);
    await assert.rejects(db.query("INSERT INTO list_shares(list_id,user_id,role) VALUES($1,$2,'owner')", [list, stranger]));
    await admin(); await db.query("DELETE FROM list_shares WHERE user_id=$1", [editor]);
    await asUser(editor);
    assert.equal((await db.query("SELECT * FROM list_items")).rows.length, 0);
    assert.equal((await db.query("UPDATE list_items SET name='Revoked' WHERE id=$1 RETURNING id", [item])).rows.length, 0);
    await asUser(null, "anon");
    await assert.rejects(db.query("SELECT has_shared_write($1,$2)", [list, owner]));
    await assert.rejects(db.query("SELECT is_shared_collaborator($1,$2)", [list, owner]));
  } finally { await db.close(); }
});

test("authoritative invites: secret hashing, single use, expiry/revocation and cross-account denial", async () => {
  const { db, asUser, admin } = await fixture();
  try {
    await asUser(owner);
    await db.query("INSERT INTO share_invites(list_id,invited_by,token,role) VALUES($1,$2,'single-use-test-token','viewer')", [list, owner]);
    const stored = (await db.query("SELECT token,token_hash FROM share_invites")).rows[0];
    assert.equal(stored.token, null); assert.match(stored.token_hash, /^[0-9a-f]{64}$/);
    await asUser(stranger);
    assert.equal((await db.query("SELECT * FROM share_invites")).rows.length, 0);
    // Calls are queued concurrently through PGlite's single connection. This
    // proves persisted single-use semantics, not multi-connection lock timing.
    const results = await Promise.all([db.query("SELECT accept_invite('single-use-test-token') AS r"), db.query("SELECT accept_invite('single-use-test-token') AS r")]);
    assert.equal(results.filter(r => r.rows[0].r.success).length, 1);
    assert.equal(results.filter(r => r.rows[0].r.error).length, 1);
    assert.equal((await db.query("SELECT role FROM list_shares WHERE user_id=$1", [stranger])).rows[0].role, "viewer");
    await admin();
    await db.query("INSERT INTO share_invites(list_id,invited_by,token,expires_at) VALUES($1,$2,'expired-test-token',now()-interval '1 hour')", [list, owner]);
    await db.query("INSERT INTO share_invites(list_id,invited_by,token,revoked_at) VALUES($1,$2,'revoked-test-token',now())", [list, owner]);
    await asUser(editor);
    assert.ok((await db.query("SELECT accept_invite('expired-test-token') AS r")).rows[0].r.error);
    assert.ok((await db.query("SELECT accept_invite('revoked-test-token') AS r")).rows[0].r.error);
    await asUser(null, "anon");
    await assert.rejects(db.query("SELECT accept_invite('single-use-test-token')"));
    assert.ok((await db.query("SELECT preview_invite('expired-test-token') AS r")).rows[0].r.error);
  } finally { await db.close(); }
});

test("authoritative lifecycle: private ledger, storage ownership, JWT denial and all user FK cleanup", async () => {
  const { db, asUser, admin } = await fixture();
  try {
    await db.query("INSERT INTO list_activity(list_id,user_id,user_name,action) VALUES($1,$2,'private name','joined')", [list, editor]);
    await db.query("INSERT INTO share_invites(list_id,invited_by,token,used_by,use_count) VALUES($1,$2,'used-test-token',$3,1)", [list, owner, editor]);
    await db.query("INSERT INTO receipt_scan_log(user_id,device_token) VALUES($1,'private-device')", [editor]);
    await db.query("INSERT INTO storage.objects(bucket_id,name,owner_id) VALUES('receipts','editor-object',$1),('receipts','owner-object',$2)", [editor, owner]);
    await asUser(editor);
    await assert.rejects(db.query("SELECT * FROM clearlist_account_deletions"));
    await assert.rejects(db.query("SELECT * FROM clearlist_deletion_storage($1)", [owner]));
    await admin();
    await db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES($1,$2,'apple_revoked')", ["a".repeat(64), editor]);
    await db.query("UPDATE clearlist_account_deletions SET created_at = now() - interval '2 years'");
    assert.equal((await db.query("SELECT * FROM clearlist_find_deletion_request($1)", ["a".repeat(64)])).rows[0].user_id, editor);
    await db.query("INSERT INTO auth.sessions VALUES($1,$2),($3,$4)", [id(80), editor, id(81), owner]);
    await db.query("INSERT INTO auth.refresh_tokens VALUES(1,$1),(2,$2)", [id(80), id(81)]);
    await assert.rejects(db.query("SELECT clearlist_revoke_deletion_sessions($1)", [owner]));
    await asUser(editor);
    await assert.rejects(db.query("SELECT clearlist_revoke_deletion_sessions($1)", [editor]));
    assert.equal((await db.query("SELECT * FROM grocery_lists")).rows.length, 0);
    assert.equal((await db.query("SELECT * FROM clearlist_profiles")).rows.length, 0);
    await admin();
    await db.query("SELECT clearlist_revoke_deletion_sessions($1)", [editor]);
    assert.deepEqual((await db.query("SELECT user_id FROM auth.sessions")).rows, [{ user_id: owner }]);
    assert.deepEqual((await db.query("SELECT id FROM auth.refresh_tokens")).rows, [{ id: 2 }]);
    await admin();
    assert.deepEqual((await db.query("SELECT name FROM clearlist_deletion_storage($1)", [editor])).rows, [{ name: "editor-object" }]);
    await db.query("DELETE FROM auth.users WHERE id=$1", [editor]);
    assert.equal((await db.query("SELECT * FROM list_activity WHERE user_id=$1", [editor])).rows.length, 0);
    assert.equal((await db.query("SELECT * FROM receipt_scan_log WHERE device_token='private-device'")).rows.length, 0);
    assert.equal((await db.query("SELECT used_by FROM share_invites")).rows[0].used_by, null);
    assert.equal((await db.query("SELECT user_id FROM clearlist_account_deletions")).rows[0].user_id, null);
    assert.equal((await db.query("SELECT * FROM clearlist_find_deletion_request($1)", ["a".repeat(64)])).rows.length, 1);
    await db.query("UPDATE clearlist_account_deletions SET created_at = now() - interval '2 years'");
    assert.equal((await db.query("SELECT * FROM clearlist_find_deletion_request($1)", ["a".repeat(64)])).rows.length, 1);
    await asUser(editor); // JWT still carries the deleted subject.
    assert.equal((await db.query("SELECT public.clearlist_account_active() AS active")).rows[0].active, false);
    assert.equal((await db.query("SELECT * FROM clearlist_profiles")).rows.length, 0);
    await admin();
    await db.query("DELETE FROM auth.users WHERE id=$1", [owner]);
    assert.equal((await db.query("SELECT * FROM grocery_lists")).rows.length, 0);
    assert.equal((await db.query("SELECT * FROM share_invites")).rows.length, 0);
  } finally { await db.close(); }
});


test("pending/deleted accounts cannot bypass RLS through definer RPCs or probe other memberships", async () => {
  for (const patched of [false, true]) {
    const { db, asUser, admin } = await fixture(patched);
    try {
      const newList = id(92);
      await db.query("INSERT INTO share_invites(list_id,invited_by,token) VALUES($1,$2,'rpc-guard-invite')", [list, owner]);
      await db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES($1,$2,'apple_revoked')", ["b".repeat(64), stranger]);
      await asUser(stranger);
      assert.equal((await db.query("SELECT * FROM grocery_lists")).rows.length, 0);
      const joined = (await db.query("SELECT accept_invite('rpc-guard-invite') AS r")).rows[0].r;
      const shared = (await db.query("SELECT share_list($1) AS r", [newList])).rows[0].r;
      if (!patched) {
        // Concrete original exploit: restrictive RLS alone is insufficient.
        assert.equal(joined.success, true); assert.equal(shared.success, true);
        await db.query("SELECT set_display_name('Still writing')");
        await admin();
        assert.equal((await db.query("SELECT display_name FROM clearlist_profiles WHERE id=$1", [stranger])).rows[0].display_name, "Still writing");
        continue;
      }
      assert.equal(joined.error, "Account unavailable"); assert.equal(shared.error, "Account unavailable");
      await assert.rejects(db.query("SELECT set_display_name('Forbidden')"), /Account unavailable/);
      for (const fn of ["is_list_member", "is_list_owner", "has_shared_write", "is_shared_collaborator"]) {
        assert.equal((await db.query(`SELECT ${fn}($1,$2) AS allowed`, [list, owner])).rows[0].allowed, false);
      }
      assert.equal((await db.query("SELECT has_list_role($1,$2,ARRAY['owner']) AS allowed", [list, owner])).rows[0].allowed, false);
      await assert.rejects(db.query("SELECT clearlist_user_active($1)", [owner]));
      await admin();
      assert.equal((await db.query("SELECT use_count FROM share_invites")).rows[0].use_count, 0);
      assert.equal((await db.query("SELECT * FROM grocery_lists WHERE id=$1", [newList])).rows.length, 0);
      assert.equal((await db.query("SELECT display_name FROM clearlist_profiles WHERE id=$1", [stranger])).rows[0].display_name, "Test person");
      await asUser(null, "service_role");
      for (const fn of ["reserve_receipt_scan", "reserve_receipt_scan_attempt"]) {
        assert.equal((await db.query(`SELECT ${fn}($1,30) AS r`, [stranger])).rows[0].r.allowed, false);
        assert.equal((await db.query(`SELECT ${fn}($1,30) AS r`, [owner])).rows[0].r.allowed, true);
      }
      assert.equal((await db.query("SELECT check_scan_rate_limit($1,NULL,20) AS allowed", [stranger])).rows[0].allowed, false);
      await asUser(owner);
      assert.equal((await db.query("SELECT is_list_owner($1,$2) AS allowed", [list, owner])).rows[0].allowed, true);
      assert.equal((await db.query("SELECT is_list_member($1,$2) AS allowed", [list, editor])).rows[0].allowed, false);
      await admin(); await db.query("DELETE FROM auth.users WHERE id=$1", [stranger]);
      await asUser(stranger);
      assert.equal((await db.query("SELECT share_list($1) AS r", [newList])).rows[0].r.error, "Account unavailable");
    } finally { await db.close(); }
  }
});
