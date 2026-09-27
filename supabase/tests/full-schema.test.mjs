import assert from "node:assert/strict";
import { readdir, readFile } from "node:fs/promises";
import test from "node:test";
import { PGlite } from "@electric-sql/pglite";
import { pgcrypto } from "@electric-sql/pglite/contrib/pgcrypto";
import { pg_trgm } from "@electric-sql/pglite/contrib/pg_trgm";

const snapshot = await readFile(new URL("../bootstrap/public-schema.sql", import.meta.url), "utf8");
// Pending patches = every migration absent from the recovered live history,
// in version order (the same selection bootstrap.py applies).
const applied = new Set(JSON.parse(await readFile(new URL("../bootstrap/migration-history.json", import.meta.url), "utf8")).map(row => row.version));
const patches = await Promise.all((await readdir(new URL("../migrations/", import.meta.url))).filter(name => name.endsWith(".sql") && !applied.has(name.split("_")[0])).sort()
  .map(async name => ({ version: name.split("_")[0], sql: await readFile(new URL(`../migrations/${name}`, import.meta.url), "utf8") })));
const patch = version => patches.find(p => p.version === version).sql;
const id = n => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const owner = id(1), editor = id(2), viewer = id(3), stranger = id(4), list = id(10), item = id(20);

async function fixture({ skip = [] } = {}) {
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
  for (const { version, sql } of patches) if (!skip.includes(version)) await db.exec(sql);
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
    await admin();
    // Dead RPCs are dropped, not patched (G-04); redundant indexes replaced (G-11).
    for (const fn of ["share_list(uuid)", "has_shared_write(uuid,uuid)", "is_shared_collaborator(uuid,uuid)",
      "check_scan_rate_limit(uuid,text,integer)", "reserve_receipt_scan(uuid,integer)", "create_updated_at_trigger(text)"]) {
      assert.equal((await db.query("SELECT to_regprocedure($1) AS fn", [`public.${fn}`])).rows[0].fn, null, fn);
    }
    const indexes = (await db.query("SELECT indexname FROM pg_indexes WHERE schemaname='public'")).rows.map(r => r.indexname);
    for (const gone of ["idx_list_items_list_id", "idx_list_activity_list_id", "idx_list_shares_list", "idx_clearlist_api_usage_user_id"]) assert.equal(indexes.includes(gone), false, gone);
    assert.equal(indexes.includes("idx_clearlist_api_usage_user_called"), true);
  } finally { await db.close(); }
});

test("live share_list allowed tombstone takeover; the pending patch removes the RPC", async () => {
  for (const patched of [false, true]) {
    const { db, asUser, admin } = await fixture({ skip: patched ? [] : ["20260926081115"] });
    try {
      await db.query("UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [list]);
      await asUser(stranger);
      if (patched) {
        await assert.rejects(db.query("SELECT share_list($1) AS r", [list]), /does not exist/);
        continue;
      }
      assert.equal((await db.query("SELECT share_list($1) AS r", [list])).rows[0].r.success, true);
      await admin();
      assert.equal((await db.query("SELECT role FROM list_shares WHERE list_id=$1 AND user_id=$2", [list, stranger])).rows[0].role, "owner");
    } finally { await db.close(); }
  }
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
    await admin();
    await db.query("INSERT INTO share_invites(list_id,invited_by,token) VALUES($1,$2,'preview-test-token')", [list, owner]);
    await asUser(null, "anon");
    await assert.rejects(db.query("SELECT accept_invite('single-use-test-token')"));
    assert.ok((await db.query("SELECT preview_invite('expired-test-token') AS r")).rows[0].r.error);
    assert.equal((await db.query("SELECT preview_invite('single-use-test-token') AS r")).rows[0].r.error, "This invite has already been used");
    assert.equal((await db.query("SELECT preview_invite('preview-test-token') AS r")).rows[0].r.list_name, "Private groceries");
    // Only the hash is stored; a raw-token lookup can no longer match anything.
    await admin();
    assert.equal((await db.query("SELECT count(*)::int AS n FROM share_invites WHERE token IS NOT NULL")).rows[0].n, 0);
  } finally { await db.close(); }
});

test("activity author names come from the author's profile and shared text is bounded (G-12)", async () => {
  const { db, asUser, admin } = await fixture();
  try {
    await db.query("UPDATE clearlist_profiles SET display_name='Eddie Editor' WHERE id=$1", [editor]);
    await asUser(editor);
    await db.query("INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES($1,$2,'Owner (really)','added','Milk')", [list, editor]);
    assert.equal((await db.query("SELECT user_name FROM list_activity WHERE user_id=$1", [editor])).rows[0].user_name, "Eddie Editor");
    await db.query("INSERT INTO list_items(list_id,user_id,name,notes) VALUES($1,$2,$3,$4)", [list, editor, "a".repeat(1000), "n".repeat(10000)]);
    await assert.rejects(db.query("INSERT INTO list_items(list_id,user_id,name) VALUES($1,$2,$3)", [list, editor, "a".repeat(1001)]), /list_items_name_length/);
    await assert.rejects(db.query("UPDATE list_items SET notes=$1 WHERE id=$2", ["n".repeat(10001), item]), /list_items_notes_length/);
    await assert.rejects(db.query("INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES($1,$2,'x','added',$3)", [list, editor, "i".repeat(1001)]), /list_activity_item_name_length/);
    await asUser(owner);
    await assert.rejects(db.query("UPDATE grocery_lists SET name=$1 WHERE id=$2", ["l".repeat(1001), list]), /grocery_lists_name_length/);
    await assert.rejects(db.query("UPDATE list_shares SET display_name=$1 WHERE user_id=$2", ["d".repeat(201), owner]), /list_shares_display_name_length/);
    await assert.rejects(db.query("UPDATE clearlist_profiles SET display_name=$1 WHERE id=$2", ["d".repeat(201), owner]), /clearlist_profiles_display_name_length/);
    await admin();
    // Service-role writes (no JWT subject) keep their explicit name.
    await db.query("INSERT INTO list_activity(list_id,user_id,user_name,action) VALUES($1,$2,'System','joined')", [list, owner]);
    assert.equal((await db.query("SELECT user_name FROM list_activity WHERE user_id=$1", [owner])).rows[0].user_name, "System");
  } finally { await db.close(); }
});

test("authoritative lifecycle: private ledger, storage ownership, JWT denial and all user FK cleanup", async () => {
  const { db, asUser, admin } = await fixture();
  try {
    await db.query("INSERT INTO list_activity(list_id,user_id,user_name,action) VALUES($1,$2,'private name','joined')", [list, editor]);
    await db.query("INSERT INTO share_invites(list_id,invited_by,token,used_by,use_count) VALUES($1,$2,'used-test-token',$3,1)", [list, owner, editor]);
    await db.query("INSERT INTO receipt_scan_log(user_id,device_token) VALUES($1,'private-device')", [editor]);
    await db.query("INSERT INTO storage.objects(bucket_id,name,owner_id) VALUES('receipts','editor-object',$1),('receipts','owner-object',$2)", [editor, owner]);
    const editorList = id(11), editorItem = id(21), sharedItem = id(22);
    await asUser(editor);
    await db.query("INSERT INTO list_items(id,list_id,user_id,name) VALUES($1,$2,$3,'Added by editor')", [sharedItem, list, editor]);
    await db.query("INSERT INTO grocery_lists(id,user_id,name) VALUES($1,$2,'Editor own list')", [editorList, editor]);
    await db.query("INSERT INTO list_items(id,list_id,user_id,name) VALUES($1,$2,$3,'Editor own item')", [editorItem, editorList, editor]);
    await assert.rejects(db.query("SELECT * FROM clearlist_account_deletions"));
    await assert.rejects(db.query("SELECT * FROM clearlist_deletion_storage($1)", [owner]));
    await assert.rejects(db.query("SELECT clearlist_handover_shared_items($1)", [editor]));
    await asUser(null, "service_role");
    await assert.rejects(db.query("SELECT clearlist_handover_shared_items($1)", [editor]), /No authorized pending deletion/);
    await admin();
    const sharedBefore = (await db.query("SELECT updated_at,version FROM list_items WHERE id=$1", [sharedItem])).rows[0];
    await db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES($1,$2,'apple_revoked')", ["a".repeat(64), editor]);
    // G-03: items the deleting collaborator added to other owners' lists are
    // handed to the list owner (visible to delta pulls), not cascade-deleted.
    await asUser(null, "service_role");
    assert.equal((await db.query("SELECT clearlist_handover_shared_items($1) AS n", [editor])).rows[0].n, 1);
    assert.equal((await db.query("SELECT clearlist_handover_shared_items($1) AS n", [editor])).rows[0].n, 0);
    await admin();
    const sharedAfter = (await db.query("SELECT user_id,updated_at,version FROM list_items WHERE id=$1", [sharedItem])).rows[0];
    assert.equal(sharedAfter.user_id, owner);
    assert.equal(sharedAfter.version, sharedBefore.version + 1);
    assert.ok(sharedAfter.updated_at >= sharedBefore.updated_at);
    assert.equal((await db.query("SELECT user_id FROM list_items WHERE id=$1", [editorItem])).rows[0].user_id, editor);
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
    assert.equal((await db.query("SELECT user_id FROM list_items WHERE id=$1", [sharedItem])).rows[0].user_id, owner);
    assert.equal((await db.query("SELECT * FROM list_items WHERE id=$1 OR list_id=$2", [editorItem, editorList])).rows.length, 0);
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
    const { db, asUser, admin } = await fixture({ skip: patched ? [] : ["20260926190855"] });
    try {
      await db.query("INSERT INTO share_invites(list_id,invited_by,token) VALUES($1,$2,'rpc-guard-invite')", [list, owner]);
      await db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES($1,$2,'apple_revoked')", ["b".repeat(64), stranger]);
      await asUser(stranger);
      assert.equal((await db.query("SELECT * FROM grocery_lists")).rows.length, 0);
      const joined = (await db.query("SELECT accept_invite('rpc-guard-invite') AS r")).rows[0].r;
      if (!patched) {
        // Concrete original exploit: restrictive RLS alone is insufficient.
        assert.equal(joined.success, true);
        await db.query("SELECT set_display_name('Still writing')");
        await admin();
        assert.equal((await db.query("SELECT display_name FROM clearlist_profiles WHERE id=$1", [stranger])).rows[0].display_name, "Still writing");
        continue;
      }
      assert.equal(joined.error, "Account unavailable");
      await assert.rejects(db.query("SELECT set_display_name('Forbidden')"), /Account unavailable/);
      for (const fn of ["is_list_member", "is_list_owner"]) {
        assert.equal((await db.query(`SELECT ${fn}($1,$2) AS allowed`, [list, owner])).rows[0].allowed, false);
      }
      assert.equal((await db.query("SELECT has_list_role($1,$2,ARRAY['owner']) AS allowed", [list, owner])).rows[0].allowed, false);
      await assert.rejects(db.query("SELECT clearlist_user_active($1)", [owner]));
      await admin();
      assert.equal((await db.query("SELECT use_count FROM share_invites")).rows[0].use_count, 0);
      assert.equal((await db.query("SELECT display_name FROM clearlist_profiles WHERE id=$1", [stranger])).rows[0].display_name, "Test person");
      await asUser(null, "service_role");
      assert.equal((await db.query("SELECT reserve_receipt_scan_attempt($1,30) AS r", [stranger])).rows[0].r.reason, "account_unavailable");
      assert.equal((await db.query("SELECT reserve_receipt_scan_attempt($1,30) AS r", [owner])).rows[0].r.allowed, true);
      await asUser(owner);
      assert.equal((await db.query("SELECT is_list_owner($1,$2) AS allowed", [list, owner])).rows[0].allowed, true);
      assert.equal((await db.query("SELECT is_list_member($1,$2) AS allowed", [list, editor])).rows[0].allowed, false);
      // G-02: membership helpers no longer re-check account state per row. A
      // pending *member* still sees and changes nothing: the restrictive
      // active-account policy denies every statement.
      await admin();
      await db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES($1,$2,'apple_revoked')", ["c".repeat(64), editor]);
      await asUser(editor);
      assert.equal((await db.query("SELECT is_list_member($1,$2) AS allowed", [list, editor])).rows[0].allowed, true);
      for (const table of ["grocery_lists", "list_items", "list_shares", "list_activity"]) {
        assert.equal((await db.query(`SELECT * FROM ${table}`)).rows.length, 0, table);
      }
      assert.equal((await db.query("UPDATE list_items SET name='Pending write' WHERE id=$1 RETURNING id", [item])).rows.length, 0);
      await assert.rejects(db.query("INSERT INTO list_items(list_id,user_id,name) VALUES($1,$2,'Pending insert')", [list, editor]));
      await admin(); await db.query("DELETE FROM auth.users WHERE id=$1", [stranger]);
      await asUser(stranger);
      assert.equal((await db.query("SELECT accept_invite('rpc-guard-invite') AS r")).rows[0].r.error, "Account unavailable");
    } finally { await db.close(); }
  }
});

test("clients cannot attach triggers to, truncate or reference public tables (G-01)", async () => {
  // Exploit against the recovered live grants: anon attaches set_updated_at to
  // share_invites (no updated_at column) and every accept_invite then fails.
  const live = await fixture({ skip: ["20260927100000"] });
  try {
    await live.db.query("INSERT INTO share_invites(list_id,invited_by,token) VALUES($1,$2,'trigger-test-token')", [list, owner]);
    await live.asUser(null, "anon");
    await live.db.query("SELECT create_updated_at_trigger('share_invites')");
    await live.asUser(stranger);
    await assert.rejects(live.db.query("SELECT accept_invite('trigger-test-token')"), /updated_at/);
    await live.admin();
    await live.db.exec(patch("20260927100000")); // also removes the planted trigger
    await live.asUser(stranger);
    assert.equal((await live.db.query("SELECT accept_invite('trigger-test-token') AS r")).rows[0].r.success, true);
  } finally { await live.db.close(); }

  const { db, asUser, admin } = await fixture();
  try {
    for (const [uid, role] of [[null, "anon"], [editor, "authenticated"]]) {
      await asUser(uid, role);
      await assert.rejects(db.query("SELECT create_updated_at_trigger('share_invites')"), /does not exist/);
      await assert.rejects(db.query("CREATE TRIGGER planted BEFORE UPDATE ON public.share_invites FOR EACH ROW EXECUTE FUNCTION public.set_updated_at()"), /permission denied/);
      await assert.rejects(db.query("TRUNCATE public.list_items"), /permission denied/);
    }
    await admin();
    const leaked = await db.query(`SELECT c.relname, r.role, p.priv FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
      CROSS JOIN (VALUES ('anon'), ('authenticated')) r(role) CROSS JOIN (VALUES ('TRIGGER'), ('TRUNCATE'), ('REFERENCES')) p(priv)
      WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'v', 'm') AND has_table_privilege(r.role, c.oid, p.priv)`);
    assert.deepEqual(leaked.rows, []);
    // Future tables keep ordinary (RLS-governed) DML defaults but not DDL-adjacent ones.
    await db.exec("CREATE TABLE public.future_table(id int)");
    assert.deepEqual((await db.query("SELECT has_table_privilege('anon','public.future_table','TRIGGER') AS t, has_table_privilege('authenticated','public.future_table','TRUNCATE') AS tr, has_table_privilege('authenticated','public.future_table','SELECT') AS s")).rows[0], { t: false, tr: false, s: true });
    // Triggers still fire for clients without EXECUTE on the trigger functions.
    await asUser(editor);
    const updated = (await db.query("UPDATE list_items SET name='Still stamped' WHERE id=$1 RETURNING version, last_modified_by", [item])).rows[0];
    assert.equal(updated.version, 2); assert.equal(updated.last_modified_by, editor);
  } finally { await db.close(); }
});
