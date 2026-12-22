import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { DROP_UNUSED_SCHEMA, droppedFunctions, droppedTables, droppedViews, keptTables } from "./dropped-schema.mjs";
import { baseDb, id, patch, pendingPatches as patches } from "./schema-fixture.mjs";

const owner = id(1), editor = id(2), viewer = id(3), stranger = id(4), list = id(10), item = id(20);

/** Owner, editor and viewer share one list with one item; the stranger has nothing. */
async function fixture({ skip = [] } = {}) {
  const f = await baseDb({ skip });
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ('${owner}','owner@example.test'),('${editor}','editor@example.test'),('${viewer}','viewer@example.test'),('${stranger}','stranger@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) SELECT id,'Test person',email FROM auth.users;
    INSERT INTO grocery_lists(id,user_id,name) VALUES ('${list}','${owner}','Private groceries');
    INSERT INTO list_shares(list_id,user_id,role) VALUES ('${list}','${owner}','owner'),('${list}','${editor}','editor'),('${list}','${viewer}','viewer');
    INSERT INTO list_items(id,list_id,user_id,name) VALUES ('${item}','${list}','${owner}','Milk');`);
  return f;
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

test("an unused invite that outlived Stop Sharing cannot re-share the list (R2-J3-04)", async () => {
  for (const patched of [false, true]) {
    // 20261219100000 (list groups) re-creates accept_invite with the same check, so it is skipped too (with the file after it),
    // and so are 20261220100100 (join codes), whose clearlist_accept_invite_row carries it, and 20261226100000 (recipes
    // and meals) and 20261228100000 (the trip hub), which edit a function of the file after groups.
    const { db, asUser, admin } = await fixture({ skip: patched ? [] : ["20260927100300", "20261219100000", "20261219100100", "20261220100100", "20261226100000", "20261228100000", "20270101100000"] });
    try {
      // Stop Sharing whose invite DELETE was lost: memberships gone, links left.
      await asUser(owner);
      await db.query("INSERT INTO share_invites(list_id,invited_by,role,token) VALUES($1,$2,'editor','unused-link'),($1,$2,'editor','owner-own-link')", [list, owner]);
      assert.equal((await db.query("DELETE FROM list_shares WHERE list_id=$1 RETURNING 1", [list])).rows.length, 3);
      await asUser(stranger);
      const accepted = (await db.query("SELECT accept_invite('unused-link') AS r")).rows[0].r;
      if (!patched) {
        // The live exploit: the stranger joins, reads and edits; the owner row is re-created.
        assert.equal(accepted.success, true);
        assert.deepEqual((await db.query("SELECT name FROM list_items WHERE list_id=$1", [list])).rows, [{ name: "Milk" }]);
        assert.equal((await db.query("UPDATE list_items SET name='pwned' WHERE list_id=$1 RETURNING 1", [list])).rows.length, 1);
        await admin();
        assert.deepEqual((await db.query("SELECT user_id FROM list_shares WHERE list_id=$1 ORDER BY role", [list])).rows.map(r => r.user_id), [stranger, owner]);
        continue;
      }
      assert.deepEqual(accepted, { error: "This list is no longer shared" });
      assert.equal((await db.query("SELECT * FROM list_items WHERE list_id=$1", [list])).rows.length, 0);
      assert.equal((await db.query("UPDATE list_items SET name='pwned' WHERE list_id=$1 RETURNING 1", [list])).rows.length, 0);
      // Even the owner's own leftover link cannot mark the list shared again.
      await asUser(owner);
      assert.deepEqual((await db.query("SELECT accept_invite('owner-own-link') AS r")).rows[0].r, { error: "This list is no longer shared" });
      await asUser(null, "anon");
      assert.deepEqual((await db.query("SELECT preview_invite('unused-link') AS r")).rows[0].r, { error: "This list is no longer shared" });
      await admin();
      assert.equal((await db.query("SELECT count(*)::int AS n FROM list_shares WHERE list_id=$1", [list])).rows[0].n, 0);
      assert.deepEqual((await db.query("SELECT use_count FROM share_invites ORDER BY token_hash")).rows, [{ use_count: 0 }, { use_count: 0 }]);
      assert.equal((await db.query("SELECT name FROM list_items WHERE id=$1", [item])).rows[0].name, "Milk");
      // Re-sharing restores the owner row, and links minted for it work again.
      await asUser(owner);
      await db.query("INSERT INTO list_shares(list_id,user_id,role) VALUES($1,$2,'owner')", [list, owner]);
      await db.query("INSERT INTO share_invites(list_id,invited_by,role,token) VALUES($1,$2,'viewer','fresh-link')", [list, owner]);
      await asUser(stranger);
      assert.equal((await db.query("SELECT accept_invite('fresh-link') AS r")).rows[0].r.role, "viewer");
      assert.equal((await db.query("SELECT * FROM list_items WHERE list_id=$1", [list])).rows.length, 1);
    } finally { await db.close(); }
  }
});

test("invite expiry comes from the server clock for client inserts (R2-J3-13)", async () => {
  for (const patched of [false, true]) {
    const { db, asUser, admin } = await fixture({ skip: patched ? [] : ["20260927100400"] });
    try {
      await asUser(owner);
      // A device clock two days slow, and one a year fast, as the app sends them.
      await db.query("INSERT INTO share_invites(list_id,invited_by,role,token,expires_at) VALUES($1,$2,'editor','slow-clock',now()+interval '5 days'),($1,$2,'editor','fast-clock',now()+interval '372 days')", [list, owner]);
      const returned = (await db.query("INSERT INTO share_invites(list_id,invited_by,role,token,expires_at) VALUES($1,$2,'viewer','returned',now()-interval '1 day') RETURNING expires_at > now() AS live", [list, owner])).rows[0];
      await admin();
      const days = (await db.query("SELECT round(extract(epoch FROM expires_at - now()) / 86400)::int AS d FROM share_invites ORDER BY token_hash")).rows.map(r => r.d).sort((a, b) => a - b);
      if (!patched) { assert.deepEqual(days, [-1, 5, 372]); assert.equal(returned.live, false); continue; }
      assert.deepEqual(days, [7, 7, 7]);
      // return=representation hands the app the server's value.
      assert.equal(returned.live, true);
      // Omitted by a client: the default now matches the app's promise too.
      await asUser(owner);
      await db.query("INSERT INTO share_invites(list_id,invited_by,role,token) VALUES($1,$2,'editor','omitted')", [list, owner]);
      // Administrative inserts keep an explicit value (expired-invite tests, support).
      await admin();
      await db.query("INSERT INTO share_invites(list_id,invited_by,token,expires_at) VALUES($1,$2,'admin-expired',now()-interval '1 hour')", [list, owner]);
      const byToken = async t => (await db.query("SELECT round(extract(epoch FROM expires_at - now()) / 3600)::int AS h FROM share_invites WHERE token_hash=encode(extensions.digest($1,'sha256'),'hex')", [t])).rows[0].h;
      assert.equal(await byToken("omitted"), 168);
      assert.equal(await byToken("admin-expired"), -1);
    } finally { await db.close(); }
  }
});

test("rollout order: step A lists every pending non-destructive patch in version order and only the drop waits (R2-J3-01)", async () => {
  // Step A pushes every pending file except the drop, in version order; step B
  // pushes the export-gated drop alone. Files sorting after the drop therefore
  // apply before it in production but after it in a version-order bootstrap,
  // so they must not touch anything it removes.
  const rollout = await readFile(new URL("../ROLLOUT.md", import.meta.url), "utf8");
  const listed = heading => [...rollout.slice(rollout.indexOf(heading)).split("\n### ")[0].matchAll(/^#   (\d{14}_\w+)$/gm)].map(m => m[1]);
  const names = patches.map(p => p.name);
  assert.deepEqual(listed("### Step A"), names.filter(n => !n.startsWith(DROP_UNUSED_SCHEMA)));
  assert.deepEqual(listed("### Step B"), names.filter(n => n.startsWith(DROP_UNUSED_SCHEMA)));
  const removed = [...droppedTables, ...droppedViews, ...droppedFunctions.map(f => f.replace("()", ""))];
  for (const { version, sql } of patches.filter(p => p.version > DROP_UNUSED_SCHEMA)) {
    for (const name of removed) assert.doesNotMatch(sql, new RegExp(`\\b${name}\\b`), `${version} references ${name}`);
  }
  // The drop-deferred state is a valid end state: everything the app uses works
  // and the legacy tables are still present until the export is done.
  const { db, asUser, admin } = await fixture({ skip: [DROP_UNUSED_SCHEMA] });
  try {
    for (const name of droppedTables) assert.notEqual((await db.query("SELECT to_regclass($1) AS r", [`public.${name}`])).rows[0].r, null, name);
    await asUser(owner);
    await db.query("INSERT INTO share_invites(list_id,invited_by,role,token) VALUES($1,$2,'editor','deferred-drop-link')", [list, owner]);
    await asUser(stranger);
    assert.equal((await db.query("SELECT accept_invite('deferred-drop-link') AS r")).rows[0].r.success, true);
    // The two live exposures the non-destructive set closes (see ROLLOUT.md).
    assert.equal((await db.query("SELECT id FROM clearlist_profiles WHERE id<>$1", [stranger])).rows.length, 0);
    await db.query("INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES($1,$2,'Owner','deleted','Everything')", [list, stranger]);
    await admin();
    assert.equal((await db.query("SELECT user_name FROM list_activity WHERE user_id=$1", [stranger])).rows[0].user_name, "Test person");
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

test("item attribution: added_by is the adder's profile name, can't be spoofed or changed, and old rows are backfilled", async () => {
  const ATTRIBUTION = "20261014120000";
  // 20261219100100 replaces list_items_added_by, which this file then creates again (CREATE FUNCTION): left out with it,
  // with the file before it, which it needs, and with 20261226100000 and 20261228100000, which edit a function of its.
  const { db, asUser, admin } = await fixture({ skip: [ATTRIBUTION, "20261219100000", "20261219100100", "20261226100000", "20261228100000", "20270101100000"] });
  const addedBy = async itemID => (await db.query("SELECT added_by FROM list_items WHERE id=$1", [itemID])).rows[0].added_by;
  try {
    // Rows from before the migration: the seeded Milk (owner, no name yet), a
    // tombstone, one already attributed, and one whose author has no name.
    const [gone, kept, nameless] = [id(30), id(31), id(32)];
    await db.query("UPDATE clearlist_profiles SET display_name=NULL WHERE id=$1", [viewer]);
    await db.query(`INSERT INTO list_items(id,list_id,user_id,name,added_by,deleted_at) VALUES
      ($1,$4,$5,'Bread',NULL,now()),($2,$4,$5,'Eggs','Kept',NULL),($3,$4,$6,'Jam',NULL,NULL)`, [gone, kept, nameless, list, editor, viewer]);
    const before = (await db.query("SELECT updated_at FROM list_items WHERE id=$1", [item])).rows[0].updated_at;
    await db.exec(patch(ATTRIBUTION));
    assert.equal(await addedBy(item), "Test person");
    assert.ok((await db.query("SELECT updated_at FROM list_items WHERE id=$1", [item])).rows[0].updated_at > before);
    assert.equal(await addedBy(gone), null);
    assert.equal(await addedBy(kept), "Kept");
    assert.equal(await addedBy(nameless), null);

    // Inserts take the inserting user's own profile name, whatever was sent.
    await db.query("UPDATE clearlist_profiles SET display_name='  Eddie Editor ' WHERE id=$1", [editor]);
    const [spoofed, unsent, fallback, long] = [id(33), id(34), id(35), id(36)];
    await asUser(editor);
    await db.query("INSERT INTO list_items(id,list_id,user_id,name,added_by) VALUES($1,$2,$3,'Tea','Olive Owner')", [spoofed, list, editor]);
    await db.query("INSERT INTO list_items(id,list_id,user_id,name) VALUES($1,$2,$3,'Coffee')", [unsent, list, editor]);
    assert.equal(await addedBy(spoofed), "Eddie Editor");
    assert.equal(await addedBy(unsent), "Eddie Editor");
    // Updates, including the app's upsert, can never change it.
    await db.query("UPDATE list_items SET added_by='Eddie Editor',name='Oat milk' WHERE id=$1", [item]);
    assert.deepEqual((await db.query("SELECT name,added_by FROM list_items WHERE id=$1", [item])).rows[0], { name: "Oat milk", added_by: "Test person" });
    await db.query("INSERT INTO list_items(id,list_id,user_id,name,added_by) VALUES($1,$2,$3,'Green tea','Mallory') ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name,added_by=EXCLUDED.added_by", [spoofed, list, editor]);
    assert.deepEqual((await db.query("SELECT name,added_by FROM list_items WHERE id=$1", [spoofed])).rows[0], { name: "Green tea", added_by: "Eddie Editor" });
    await db.query("UPDATE list_items SET added_by=NULL WHERE id=$1", [kept]);
    assert.equal(await addedBy(kept), "Kept");

    // Without a profile name the sent value is kept, trimmed and bounded.
    await admin(); await db.query("UPDATE clearlist_profiles SET display_name=NULL WHERE id=$1", [editor]);
    await asUser(editor);
    await db.query("INSERT INTO list_items(id,list_id,user_id,name,added_by) VALUES($1,$2,$3,'Rice',' Sam '),($4,$2,$3,'Oats',$5)", [fallback, list, editor, long, "s".repeat(300)]);
    assert.equal(await addedBy(fallback), "Sam");
    assert.equal((await addedBy(long)).length, 200);

    // Service-role writes (no JWT subject) keep and change their explicit value.
    await admin();
    const imported = id(37);
    await db.query("INSERT INTO list_items(id,list_id,user_id,name,added_by) VALUES($1,$2,$3,'Flour','Import')", [imported, list, owner]);
    assert.equal(await addedBy(imported), "Import");
    await db.query("UPDATE list_items SET added_by='Fixed' WHERE id=$1", [imported]);
    assert.equal(await addedBy(imported), "Fixed");
  } finally { await db.close(); }
});

test("item assignees: members are named from their profile, others by name only, and leaving hands items back", async () => {
  const { db, asUser, admin } = await fixture();
  const row = async itemID => (await db.query("SELECT assignee_id, assignee_name FROM list_items WHERE id=$1", [itemID])).rows[0];
  try {
    await db.query("UPDATE clearlist_profiles SET display_name='Eddie' WHERE id=$1", [editor]);
    await db.query("UPDATE clearlist_profiles SET display_name='Vera' WHERE id=$1", [viewer]);
    const [crisps, cake, chores] = [id(40), id(41), id(42)];
    await asUser(editor);
    // Claiming: the sent name is replaced by the claimer's profile name.
    await db.query("INSERT INTO list_items(id,list_id,user_id,name,assignee_id,assignee_name) VALUES($1,$2,$3,'Crisps',$3,'Olive Owner')", [crisps, list, editor]);
    assert.deepEqual(await row(crisps), { assignee_id: editor, assignee_name: "Eddie" });
    // Any member can be given an item, viewers included.
    await db.query("UPDATE list_items SET assignee_id=$1, assignee_name='x' WHERE id=$2", [viewer, item]);
    assert.deepEqual(await row(item), { assignee_id: viewer, assignee_name: "Vera" });
    // Someone without the app is a name only; a non-member's id is dropped.
    await db.query("INSERT INTO list_items(id,list_id,user_id,name,assignee_name) VALUES($1,$2,$3,'Hoover',' Lily ')", [chores, list, editor]);
    assert.deepEqual(await row(chores), { assignee_id: null, assignee_name: "Lily" });
    await db.query("INSERT INTO list_items(id,list_id,user_id,name,assignee_id,assignee_name) VALUES($1,$2,$3,'Cake',$4,'Stan')", [cake, list, editor, stranger]);
    assert.deepEqual(await row(cake), { assignee_id: null, assignee_name: "Stan" });
    await db.query("UPDATE list_items SET assignee_name=$1 WHERE id=$2", ["n".repeat(300), cake]);
    assert.equal((await row(cake)).assignee_name.length, 200);
    // Other edits leave the assignment alone; unassigning clears both columns.
    await db.query("UPDATE list_items SET name='Salted crisps' WHERE id=$1", [crisps]);
    assert.deepEqual(await row(crisps), { assignee_id: editor, assignee_name: "Eddie" });
    await db.query("UPDATE list_items SET assignee_id=NULL, assignee_name=NULL WHERE id=$1", [cake]);
    assert.deepEqual(await row(cake), { assignee_id: null, assignee_name: null });
    // Viewers can't change assignments (or anything else).
    await asUser(viewer);
    assert.equal((await db.query("UPDATE list_items SET assignee_id=$1 WHERE id=$2", [viewer, chores])).affectedRows, 0);

    // Feed entries for claims and hand-offs, within bounds.
    await asUser(editor);
    await db.query("INSERT INTO list_activity(list_id,user_id,user_name,action,item_name,target_name) VALUES($1,$2,'x','assigned','Hoover','Lily')", [list, editor]);
    await db.query("INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES($1,$2,'x','claimed','Crisps')", [list, editor]);
    await assert.rejects(db.query("INSERT INTO list_activity(list_id,user_id,user_name,action) VALUES($1,$2,'x','stole')", [list, editor]), /list_activity_action_check/);
    await assert.rejects(db.query("INSERT INTO list_activity(list_id,user_id,user_name,action,target_name) VALUES($1,$2,'x','assigned',$3)", [list, editor, "t".repeat(201)]), /list_activity_target_name_length/);

    // Leaving hands the leaver's items back, visibly to the next delta pull.
    await admin();
    const before = (await db.query("SELECT updated_at FROM list_items WHERE id=$1", [crisps])).rows[0].updated_at;
    await asUser(editor);
    await db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [list, editor]);
    await admin();
    assert.deepEqual(await row(crisps), { assignee_id: null, assignee_name: null });
    assert.ok((await db.query("SELECT updated_at FROM list_items WHERE id=$1", [crisps])).rows[0].updated_at > before);
    assert.deepEqual(await row(chores), { assignee_id: null, assignee_name: "Lily" });
    assert.deepEqual(await row(item), { assignee_id: viewer, assignee_name: "Vera" });
    // Deleting an assigned member's account, then the list itself, both go through.
    await db.query("DELETE FROM auth.users WHERE id=$1", [viewer]);
    assert.deepEqual(await row(item), { assignee_id: null, assignee_name: null });
    await db.query("DELETE FROM grocery_lists WHERE id=$1", [list]);
    assert.equal((await db.query("SELECT count(*)::int AS n FROM list_items WHERE list_id=$1", [list])).rows[0].n, 0);
  } finally { await db.close(); }
});

test("authoritative lifecycle: private ledger, storage ownership, JWT denial and all user FK cleanup", async () => {
  const { db, asUser, admin } = await fixture();
  try {
    await db.query("INSERT INTO list_activity(list_id,user_id,user_name,action) VALUES($1,$2,'private name','joined')", [list, editor]);
    await db.query("INSERT INTO share_invites(list_id,invited_by,token,used_by,use_count) VALUES($1,$2,'used-test-token',$3,1)", [list, owner, editor]);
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
    // 20260927100300 and 20261219100000 (list groups, with the file after it) re-create accept_invite with this guard, so
    // they are skipped too, as are 20261220100100 (join codes: clearlist_accept_invite_row carries it), 20261226100000
    // and 20261228100000, which edit a function of the file after groups.
    const { db, asUser, admin } = await fixture({ skip: patched ? [] : ["20260926190855", "20260927100300", "20261219100000", "20261219100100", "20261220100100", "20261226100000", "20261228100000", "20270101100000"] });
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
      // Nor vote on a trip's plan (20261107190000), nor read the votes there.
      await admin(); await db.query("UPDATE grocery_lists SET layout='itinerary' WHERE id=$1", [list]);
      await asUser(owner);
      assert.equal((await db.query("SELECT clearlist_set_plan_vote($1,$2,true) AS r", [list, item])).rows[0].r.voted, true);
      await asUser(editor);
      await assert.rejects(db.query("SELECT clearlist_set_plan_vote($1,$2,true)", [list, item]), e => e.code === "42501" && e.message === "Not a member of this list");
      assert.equal((await db.query("SELECT * FROM plan_votes")).rows.length, 0);
      await admin(); await db.query("DELETE FROM auth.users WHERE id=$1", [stranger]);
      await asUser(stranger);
      assert.equal((await db.query("SELECT accept_invite('rpc-guard-invite') AS r")).rows[0].r.error, "Account unavailable");
    } finally { await db.close(); }
  }
});

test("clients cannot attach triggers to, truncate or reference public tables (G-01)", async () => {
  // Exploit against the recovered live grants: anon attaches set_updated_at to
  // share_invites (no updated_at column) and every accept_invite then fails.
  // Keep version order: the drop removes sync_recipe_save_count(), which
  // 20260927100000 revokes.
  const live = await fixture({ skip: ["20260927100000", DROP_UNUSED_SCHEMA] });
  try {
    await live.db.query("INSERT INTO share_invites(list_id,invited_by,token) VALUES($1,$2,'trigger-test-token')", [list, owner]);
    await live.asUser(null, "anon");
    await live.db.query("SELECT create_updated_at_trigger('share_invites')");
    await live.asUser(stranger);
    await assert.rejects(live.db.query("SELECT accept_invite('trigger-test-token')"), /updated_at/);
    await live.admin();
    await live.db.exec(patch("20260927100000")); // also removes the planted trigger
    await live.db.exec(patch(DROP_UNUSED_SCHEMA));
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

// Every public relation and function, plus each table-level object keyed by
// its table, so a diff shows exactly what a migration removed.
async function catalog(db) {
  return new Set((await db.query(`
    SELECT 'rel:' || c.relkind::text || ':' || c.relname AS k FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'v', 'm', 'S', 'f')
    UNION ALL SELECT 'fn:' || p.oid::regprocedure::text FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace WHERE n.nspname = 'public'
    UNION ALL SELECT 'idx:' || tablename || ':' || indexname FROM pg_indexes WHERE schemaname = 'public'
    UNION ALL SELECT 'con:' || conrelid::regclass::text || ':' || conname FROM pg_constraint WHERE connamespace = 'public'::regnamespace AND conrelid <> 0
    UNION ALL SELECT 'pol:' || tablename || ':' || policyname FROM pg_policies WHERE schemaname IN ('public', 'storage')
    UNION ALL SELECT 'trg:' || tgrelid::regclass::text || ':' || tgname FROM pg_trigger WHERE NOT tgisinternal
    UNION ALL SELECT 'pub:' || pubname || ':' || tablename FROM pg_publication_tables`)).rows.map(r => r.k));
}
const rowCounts = async (db, tables) => {
  const counts = {};
  for (const t of tables) counts[t] = (await db.query(`SELECT count(*)::int AS n FROM public.${t}`)).rows[0].n;
  return counts;
};

test("unused legacy schema: from the recovered live schema with rows present, the drop removes exactly the proven-unused objects", async () => {
  const { db, asUser, admin } = await fixture({ skip: [DROP_UNUSED_SCHEMA] });
  try {
    const recipe = id(30), receipt = id(40);
    // One row in every table the migration drops (FKs, triggers and view joins populated).
    await db.exec(`INSERT INTO shared_lists(list_id,owner_id,collaborator_id,accepted_at) VALUES ('${list}','${owner}','${editor}',now());
      INSERT INTO shared_list_activity(list_id,user_id,action) VALUES ('${list}','${editor}','added');
      INSERT INTO shared_list_presence(list_id,user_id) VALUES ('${list}','${editor}');
      INSERT INTO shared_list_spending(list_id,user_id,amount) VALUES ('${list}','${editor}',4.5);
      INSERT INTO shared_item_comments(list_id,item_id,user_id,comment) VALUES ('${list}','${item}','${editor}','Semi-skimmed');
      INSERT INTO household_members(user_id,name) VALUES ('${owner}','Owner');
      INSERT INTO budget_history(user_id,list_id,week_start,budget_amount,spent_amount) VALUES ('${owner}','${list}','2026-09-21',50,40);
      INSERT INTO frequently_bought_together(user_id,item_a,item_b) VALUES ('${owner}','bread','milk');
      INSERT INTO item_variants(user_id,normalized_name,raw_name) VALUES ('${owner}','milk','Whole milk 2L');
      INSERT INTO recipes(id,author_id,title,is_public) VALUES ('${recipe}','${owner}','Soup',true);
      INSERT INTO recipe_saves(recipe_id,user_id) VALUES ('${recipe}','${editor}');
      INSERT INTO purchase_history(id,user_id,total,linked_list_id) VALUES ('${receipt}','${owner}',12.5,'${list}');
      INSERT INTO purchase_items(receipt_id,user_id,raw_name,normalized_name,unit_price,total_price) VALUES ('${receipt}','${owner}','MILK 2L','milk',1.5,1.5);
      INSERT INTO receipt_scan_log(user_id,device_token) VALUES ('${owner}','device');`);
    for (const view of droppedViews) assert.equal((await db.query(`SELECT count(*)::int AS n FROM public.${view}`)).rows[0].n, 1, view);
    // The operator's ROLLOUT.md pre-push query runs read-only against this shape
    // and refuses a role whose counts RLS would filter.
    const countsSql = await readFile(new URL("../rollout/drop-unused-schema-counts.sql", import.meta.url), "utf8");
    await asUser(editor);
    await assert.rejects(db.exec(countsSql), /subject to RLS/);
    await db.exec("ROLLBACK");
    await admin();
    const precheck = (await db.exec(countsSql)).find(r => r.fields.some(f => f.name === "row_count"));
    assert.deepEqual(precheck.rows.map(r => r.tbl), [...droppedTables].sort());
    for (const row of precheck.rows) { assert.equal(Number(row.row_count), 1, row.tbl); assert.ok(row.last_write, row.tbl); }
    const keptBefore = await rowCounts(db, keptTables);
    const before = await catalog(db);

    await db.exec(patch(DROP_UNUSED_SCHEMA));
    const after = await catalog(db);
    assert.deepEqual([...after].filter(k => !before.has(k)), []);
    const removed = [...before].filter(k => !after.has(k)).sort();
    assert.deepEqual(removed.filter(k => k.startsWith("rel:")),
      [...droppedTables.map(t => `rel:r:${t}`), ...droppedViews.map(v => `rel:v:${v}`)].sort());
    assert.deepEqual(removed.filter(k => k.startsWith("fn:")), droppedFunctions.map(f => `fn:${f}`));
    // Every other removed index/constraint/policy/trigger belonged to a dropped table.
    const gone = new Set(droppedTables);
    for (const k of removed.filter(k => !/^(rel|fn):/.test(k))) assert.ok(gone.has(k.split(":")[1]), k);
    assert.ok(removed.includes("pol:household_members:household: read")); // a policy that read shared_lists
    // Kept tables keep their rows (recipes.save_count, which the app decodes, is untouched).
    assert.deepEqual(await rowCounts(db, keptTables), keptBefore);
    assert.equal((await db.query("SELECT save_count FROM recipes WHERE id=$1", [recipe])).rows[0].save_count, 1);
    // Explicit IF EXISTS drops: re-applying is a no-op.
    await db.exec(patch(DROP_UNUSED_SCHEMA));
    assert.deepEqual([...await catalog(db)].sort(), [...after].sort());
  } finally { await db.close(); }
});

test("unused legacy schema: an unexpected dependency stops the drop atomically (no CASCADE)", async () => {
  const { db } = await fixture({ skip: [DROP_UNUSED_SCHEMA] });
  try {
    await db.exec("CREATE VIEW public.external_consumer AS SELECT id FROM public.shared_lists");
    await assert.rejects(db.exec(patch(DROP_UNUSED_SCHEMA)), /depends? on/);
    for (const name of ["external_consumer", "shared_lists", "item_purchase_frequency", "purchase_history"]) {
      assert.notEqual((await db.query("SELECT to_regclass($1) AS r", [`public.${name}`])).rows[0].r, null, name);
    }
  } finally { await db.close(); }
});

test("after the drop, every table and RPC the app, website and Edge functions use still works", async () => {
  const { db, asUser, admin } = await fixture();
  try {
    for (const name of [...droppedTables, ...droppedViews]) assert.equal((await db.query("SELECT to_regclass($1) AS r", [`public.${name}`])).rows[0].r, null, name);
    for (const name of keptTables) assert.notEqual((await db.query("SELECT to_regclass($1) AS r", [`public.${name}`])).rows[0].r, null, name);
    const list2 = id(12), item2 = id(23);
    // Owner: profile upsert, list/item upserts, owner membership bootstrap, invite (ServicesSupabaseManager).
    await asUser(owner);
    await db.query("INSERT INTO clearlist_profiles(id,display_name,email) VALUES($1,'Olive','owner@example.test') ON CONFLICT (id) DO UPDATE SET display_name=EXCLUDED.display_name,email=EXCLUDED.email", [owner]);
    await db.query("INSERT INTO grocery_lists(id,user_id,name) VALUES($1,$2,'Weekly shop') ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name", [list2, owner]);
    await db.query("INSERT INTO list_items(id,list_id,user_id,name) VALUES($1,$2,$3,'Eggs') ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name", [item2, list2, owner]);
    // Plain first insert: the app's ON CONFLICT DO UPDATE form is rejected by
    // list_shares RLS on the unmodified live snapshot too (BACKEND_REVIEW.md).
    await db.query("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES($1,$2,'owner','Olive')", [list2, owner]);
    await db.query("INSERT INTO share_invites(list_id,invited_by,role,token,expires_at) VALUES($1,$2,'editor','app-surface-token',now()+interval '7 days')", [list2, owner]);
    assert.equal((await db.query("SELECT id FROM share_invites WHERE list_id=$1 AND used_by IS NULL AND revoked_at IS NULL AND expires_at>now()", [list2])).rows.length, 1);
    // Invitee: accept_invite and set_display_name RPCs, pull, patch, activity feed, leave.
    await asUser(stranger);
    assert.equal((await db.query("SELECT accept_invite('app-surface-token') AS r")).rows[0].r.list_id, list2);
    await db.query("SELECT set_display_name('Sam')");
    assert.equal((await db.query("SELECT display_name FROM clearlist_profiles WHERE id=$1", [stranger])).rows[0].display_name, "Sam");
    assert.deepEqual((await db.query("SELECT role,display_name FROM list_shares WHERE user_id=$1", [stranger])).rows, [{ role: "editor", display_name: "Sam" }]);
    assert.equal((await db.query("SELECT * FROM list_shares WHERE list_id=$1 ORDER BY joined_at", [list2])).rows.length, 2);
    assert.equal((await db.query("SELECT * FROM grocery_lists WHERE id=$1", [list2])).rows.length, 1);
    assert.equal((await db.query("SELECT * FROM list_items WHERE list_id=$1 ORDER BY updated_at", [list2])).rows.length, 1);
    assert.deepEqual((await db.query("UPDATE list_items SET crossed_out_at='2026-11-07T10:00:00Z',crossed_out_by='Sam' WHERE id=$1 AND deleted_at IS NULL RETURNING crossed_out_by", [item2])).rows, [{ crossed_out_by: "Sam" }]);
    assert.equal((await db.query("UPDATE list_items SET is_checked=true WHERE id=$1 AND deleted_at IS NULL RETURNING id", [item2])).rows.length, 1);
    assert.deepEqual((await db.query("SELECT crossed_out_at,crossed_out_by FROM list_items WHERE id=$1", [item2])).rows, [{ crossed_out_at: null, crossed_out_by: null }]);
    assert.equal((await db.query("UPDATE list_items SET link='https://example.com/eggs' WHERE id=$1 AND deleted_at IS NULL RETURNING id", [item2])).rows.length, 1);
    // The link's starting price (20261107200100), PATCHed as one group; the key is that link's.
    assert.deepEqual((await db.query(`UPDATE list_items SET link_price_minor=239, link_price_currency='GBP', link_price_at='2026-11-12T10:00:00Z',
      link_price_key='cf00c3eb2456c38a' WHERE id=$1 AND deleted_at IS NULL RETURNING link_price_currency`, [item2])).rows, [{ link_price_currency: "GBP" }]);
    // The list's dates and place groups, each PATCHed whole.
    assert.deepEqual((await db.query(`UPDATE grocery_lists SET event_at=$1, event_end_at=$2 WHERE id=$3
      RETURNING event_end_at IS NOT NULL AS has_end`, ["2026-11-20T09:00:00Z", "2026-11-27T09:00:00Z", list2])).rows, [{ has_end: true }]);
    assert.deepEqual((await db.query(`UPDATE grocery_lists SET event_place=$1, place_name=$1, place_address=NULL, place_lat=$2, place_lng=$3,
      place_maps_id=NULL, place_tz=$4 WHERE id=$5 RETURNING place_name, place_tz`, ["Barcelona", 41.387, 2.170, "Europe/Madrid", list2])).rows,
    [{ place_name: "Barcelona", place_tz: "Europe/Madrid" }]);
    await db.query("INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES($1,$2,'Sam','checked','Eggs')", [list2, stranger]);
    assert.equal((await db.query("SELECT user_name FROM list_activity WHERE list_id=$1 ORDER BY created_at DESC LIMIT 50", [list2])).rows[0].user_name, "Sam");
    await db.query("UPDATE list_items SET deleted_at=now() WHERE id=$1", [item2]);
    await db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [list2, stranger]);
    // Owner: revoke invite, soft-delete and unshare.
    await asUser(owner);
    await db.query("UPDATE share_invites SET revoked_at=now() WHERE list_id=$1", [list2]);
    await db.query("UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [list2]);
    await db.query("DELETE FROM share_invites WHERE list_id=$1", [list2]);
    await db.query("DELETE FROM list_shares WHERE list_id=$1", [list2]);
    // Recipes: public fetch by share code (anon), ingredients, import counter trigger.
    const recipe = (await db.query("INSERT INTO recipes(author_id,title,is_public) VALUES($1,'Soup',true) RETURNING id,share_code", [owner])).rows[0];
    await db.query("INSERT INTO recipe_ingredients(recipe_id,name,normalized_name) VALUES($1,'Leeks','leek')", [recipe.id]);
    await asUser(null, "anon");
    const fetched = (await db.query("SELECT * FROM recipes WHERE share_code=$1", [recipe.share_code])).rows[0];
    assert.equal(fetched.save_count, 0); assert.equal(fetched.import_count, 0);
    assert.equal((await db.query("SELECT * FROM recipe_ingredients WHERE recipe_id=$1 ORDER BY sort_order", [recipe.id])).rows.length, 1);
    await asUser(editor);
    await db.query("INSERT INTO recipe_imports(recipe_id,user_id,list_id) VALUES($1,$2,$3)", [recipe.id, editor, list]);
    assert.equal((await db.query("SELECT * FROM recipe_imports WHERE recipe_id=$1", [recipe.id])).rows.length, 1);
    // The counter trigger runs with caller rights, so only the author's own
    // import passes recipes RLS (unchanged live behavior).
    await asUser(owner);
    await db.query("INSERT INTO recipe_imports(recipe_id,user_id) VALUES($1,$2)", [recipe.id, owner]);
    assert.equal((await db.query("SELECT import_count FROM recipes WHERE id=$1", [recipe.id])).rows[0].import_count, 1);
    // parse-receipt: service scan reservation and outcome; owner reads own usage and balance.
    await asUser(null, "service_role");
    const quota = (await db.query("SELECT clearlist_reserve_receipt_scan($1) AS r", [owner])).rows[0].r;
    assert.equal(quota.allowed, true);
    assert.equal((await db.query("SELECT clearlist_finish_receipt_scan($1,$2,true,NULL,'claude-sonnet-5-5',1,1,10) AS r", [quota.reservation_id, owner])).rows[0].r, true);
    // Kept for parse-receipt versions deployed before scan billing.
    assert.equal((await db.query("SELECT reserve_receipt_scan_attempt($1,30) AS r", [owner])).rows[0].r.allowed, true);
    await asUser(owner);
    assert.equal((await db.query("SELECT * FROM clearlist_api_usage")).rows.length, 2);
    assert.equal((await db.query("SELECT clearlist_scan_balance() AS b")).rows[0].b.freeScansRemaining, 2);
    // link-preview: service rate-limit reservation. It isn't a scan.
    await asUser(null, "service_role");
    assert.deepEqual((await db.query("SELECT clearlist_reserve_link_preview($1) AS r", [owner])).rows[0].r, { allowed: true, reason: null, retry_after: null });
    await asUser(owner);
    assert.equal((await db.query("SELECT * FROM clearlist_api_usage")).rows.length, 3);
    assert.equal((await db.query("SELECT clearlist_scan_balance() AS b")).rows[0].b.freeScansRemaining, 2);
    // places and weather: service rate-limit reservations and the shared Apple cache. Neither is a scan.
    await asUser(null, "service_role");
    for (const service of ["places", "eta", "weather"]) {
      assert.deepEqual((await db.query("SELECT clearlist_reserve_apple_call($1,$2) AS r", [owner, service])).rows[0].r, { allowed: true, reason: null, retry_after: null }, service);
    }
    // The functions' own calls: a cache hit (cost 0) and history windows (cost 3), named as they send them.
    assert.deepEqual((await db.query("SELECT clearlist_reserve_apple_call(p_user => $1, p_service => 'places', p_cost => 0) AS r", [owner])).rows[0].r,
      { allowed: true, reason: null, retry_after: null });
    assert.deepEqual((await db.query("SELECT clearlist_reserve_apple_call(p_user => $1, p_service => 'weather-history', p_cost => 3) AS r", [owner])).rows[0].r,
      { allowed: true, reason: null, retry_after: null });
    const forecastKey = "weather:v1:forecast:" + "f".repeat(64), geoKey = "places:v1:geo:" + "0".repeat(64);
    await db.query("SELECT clearlist_apple_cache_put($1)", [[{ key: forecastKey, value: { fetchedAt: 1, days: [], hours: [] }, ttl: 10800 }, { key: geoKey, value: null, ttl: 86400 }]]);
    const hits = (await db.query("SELECT clearlist_apple_cache_get($1) AS r", [[forecastKey, geoKey, "weather:v1:quota"]])).rows[0].r;
    assert.deepEqual(Object.fromEntries(Object.entries(hits).map(([k, hit]) => [k, hit.value])),
      { [forecastKey]: { fetchedAt: 1, days: [], hours: [] }, [geoKey]: null });
    // Each hit carries its row's remaining seconds: the TTL, rounded up to the next 10 minutes.
    assert.ok(hits[forecastKey].ttl >= 10799 && hits[forecastKey].ttl <= 10800 + 600, `${hits[forecastKey].ttl}`);
    assert.ok(hits[geoKey].ttl >= 86399 && hits[geoKey].ttl <= 86400 + 600, `${hits[geoKey].ttl}`);
    await asUser(owner);
    assert.equal((await db.query("SELECT * FROM clearlist_api_usage")).rows.length, 10);
    assert.equal((await db.query("SELECT clearlist_scan_balance() AS b")).rows[0].b.freeScansRemaining, 2);
    // Shared bills (20261107160000), as the apps write them: the owner and the editor run them, the viewer joins and claims.
    const bill = id(50), viewerPlace = id(51), editorPlace = id(52), peroni = id(53), claim = `INSERT INTO bill_claims(line_id,participant_id,parts) VALUES ($1,$2,$3)
      ON CONFLICT (line_id,participant_id) DO UPDATE SET line_id=EXCLUDED.line_id, participant_id=EXCLUDED.participant_id, parts=EXCLUDED.parts`;
    await asUser(editor);
    await db.query(`INSERT INTO bills(id,list_id,source,mode,currency,service_minor,service_split,tip_minor,tip_split,tax_minor,tax_split,discount_minor,discount_split,status,merchant)
      VALUES ($1,$2,'scan','one_paid','GBP',206,'pro_rata',0,'pro_rata',0,'pro_rata',0,'equal','open','Dishoom') ON CONFLICT (id) DO NOTHING`, [bill, list]);
    await db.query("INSERT INTO bill_participants(id,bill_id,user_id,position) VALUES ($1,$2,$3,0) ON CONFLICT (id) DO NOTHING", [editorPlace, bill, editor]);
    await db.query("INSERT INTO bill_lines(id,bill_id,name,quantity,unit_price_minor,total_minor,position) VALUES ($1,$2,'Peroni',3,550,1650,0) ON CONFLICT (id) DO NOTHING", [peroni, bill]);
    assert.deepEqual((await db.query("UPDATE bills SET payer_participant_id=$1 WHERE id=$2 RETURNING id", [editorPlace, bill])).rows, [{ id: bill }]);
    // Bill extras (20261107200000): the extras probe, and a grocery split's insert with its receipt.
    assert.deepEqual((await db.query("SELECT receipt_id FROM bills WHERE id='00000000-0000-0000-0000-000000000000'")).rows, []);
    assert.deepEqual((await db.query("INSERT INTO bills(id,list_id,source,mode,currency,receipt_id) VALUES ($1,$2,'scan','one_paid','GBP',$3) ON CONFLICT (id) DO NOTHING RETURNING receipt_id",
      [id(56), list, id(57)])).rows, [{ receipt_id: id(57) }]);
    await asUser(viewer);
    await db.query("INSERT INTO bill_participants(id,bill_id,user_id,position) VALUES ($1,$2,$3,1) ON CONFLICT (id) DO NOTHING", [viewerPlace, bill, viewer]);
    await db.query(claim, [peroni, viewerPlace, 2 * 720720]);
    assert.deepEqual((await db.query("SELECT parts FROM bill_claims WHERE list_id=$1 AND parts > 0", [list])).rows, [{ parts: 1441440 }]);
    await assert.rejects(db.query("INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'GBP')", [id(54), list]), e => e.code === "42501");
    await db.query("INSERT INTO bill_settlements(id,list_id,bill_id,from_user_id,to_user_id,amount_minor,currency) VALUES ($1,$2,$3,$4,$5,1100,'GBP')",
      [id(55), list, bill, viewer, editor]);
    assert.deepEqual((await db.query("UPDATE bill_settlements SET settled_at='2026-11-07T21:00:00Z' WHERE id=$1 RETURNING amount_minor", [id(55)])).rows, [{ amount_minor: 1100 }]);
    // "I didn't have any" (20261107200000): the mark op, then the unfiltered claims pull.
    assert.deepEqual((await db.query(`INSERT INTO bill_claims(line_id,participant_id,parts,had_none) VALUES ($1,$2,0,true) ON CONFLICT (line_id,participant_id)
      DO UPDATE SET line_id=EXCLUDED.line_id, participant_id=EXCLUDED.participant_id, parts=EXCLUDED.parts, had_none=EXCLUDED.had_none RETURNING parts, had_none`,
    [peroni, viewerPlace])).rows, [{ parts: 0, had_none: true }]);
    assert.deepEqual((await db.query("SELECT participant_id, parts, had_none FROM bill_claims WHERE list_id=$1 ORDER BY line_id, participant_id", [list])).rows,
      [{ participant_id: viewerPlace, parts: 0, had_none: true }]);
    await asUser(owner);
    await db.query(claim, [peroni, editorPlace, 720720]);
    assert.equal((await db.query("SELECT count(*)::int AS n FROM bill_participants WHERE list_id=$1 AND deleted_at IS NULL", [list])).rows[0].n, 2);
    await assert.rejects(db.query(claim, [peroni, viewerPlace, 2 * 720720 + 1]), e => e.code === "23514");
    assert.deepEqual((await db.query("SELECT from_user_id, settled_at IS NOT NULL AS settled FROM bill_settlements WHERE list_id=$1", [list])).rows,
      [{ from_user_id: viewer, settled: true }]);
    // Balances (20261107170000), as the apps write them: a quick expense (one line, closed), a converted settle-up (one
    // row per currency, one group) undone and restored by its recipient, a recurring template and the bill an editor's
    // app asks the server for, payment handles and the RPC that reads them, and fx's limit.
    const expense = id(66), taxi = id(67), editorShare = id(68), viewerShare = id(69), template = id(64);
    await asUser(editor);
    await db.query("INSERT INTO bills(id,list_id,source,mode,currency,status,merchant) VALUES ($1,$2,'expense','one_paid','GBP','open','Taxi') ON CONFLICT (id) DO NOTHING", [expense, list]);
    await db.query("INSERT INTO bill_participants(id,bill_id,user_id,position) VALUES ($1,$3,$4,0),($2,$3,$5,1) ON CONFLICT (id) DO NOTHING", [editorShare, viewerShare, expense, editor, viewer]);
    await db.query("INSERT INTO bill_lines(id,bill_id,name,quantity,total_minor,position) VALUES ($1,$2,'Taxi',1,4000,0) ON CONFLICT (id) DO NOTHING", [taxi, expense]);
    for (const place of [editorShare, viewerShare]) await db.query(claim, [taxi, place, 360360]);
    await db.query("UPDATE bills SET payer_participant_id=$1 WHERE id=$2", [editorShare, expense]);
    assert.deepEqual((await db.query("UPDATE bills SET status='closed' WHERE id=$1 RETURNING source, status", [expense])).rows, [{ source: "expense", status: "closed" }]);
    await asUser(viewer);
    await db.query(`INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency,settled_at,group_id,paid_minor,paid_currency,fx_date)
      VALUES ($1,$3,$4,$5,2000,'GBP','2026-11-12T20:00:00Z',$6,2860,'GBP','2026-11-12'),($2,$3,$4,$5,1000,'EUR','2026-11-12T20:00:00Z',$6,2860,'GBP','2026-11-12')
      ON CONFLICT (id) DO NOTHING`, [id(60), id(61), list, viewer, editor, id(62)]);
    await assert.rejects(db.query("INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency) VALUES ($1,$2,$3,$4,2000,'GBP')",
      [id(63), list, viewer, editor]), e => e.code === "23505" && e.message === "This payment is waiting to be confirmed");
    // Both sides agree (20261107170000, 13 November): it waits for Eddie, who confirms the whole group with one row's id,
    // then undoes and restores it.
    assert.deepEqual((await db.query("SELECT DISTINCT status FROM bill_settlements WHERE group_id=$1", [id(62)])).rows, [{ status: "pending" }]);
    await asUser(null, "service_role");
    assert.equal((await db.query("SELECT clearlist_prepare_settlement_notification($1,$2,$3) AS r", [list, id(60), viewer])).rows[0].r.status, "send");
    await asUser(editor);
    assert.deepEqual((await db.query("SELECT clearlist_confirm_settlement($1) AS r", [id(61)])).rows[0].r.rows.map(r => r.status), ["confirmed", "confirmed"]);
    assert.equal((await db.query("UPDATE bill_settlements SET deleted_at='2026-11-12T20:05:00Z' WHERE group_id=$1 RETURNING id", [id(62)])).rows.length, 2);
    assert.equal((await db.query("UPDATE bill_settlements SET deleted_at=NULL WHERE group_id=$1 RETURNING id", [id(62)])).rows.length, 2);
    await db.query(`INSERT INTO bill_recurrences(id,list_id,name,currency,amount_minor,repeats,anchor_date,payer_user_id,shares,paused)
      VALUES ($1,$2,'Cleaner','GBP',6000,'weekly',(now() AT TIME ZONE 'UTC')::date,$3,$4,false) ON CONFLICT (id) DO NOTHING`,
    [template, list, editor, JSON.stringify([{ user_id: editor, weight: 1, parts: 360360 }, { user_id: viewer, weight: 1, parts: 360360 }])]);
    assert.equal((await db.query("SELECT clearlist_add_recurring_bill($1, 0) AS r", [template])).rows[0].r.status, "created");
    assert.equal((await db.query("SELECT clearlist_add_recurring_bill($1, 0) AS r", [template])).rows[0].r.status, "exists");
    await asUser(viewer);
    assert.deepEqual((await db.query("SELECT clearlist_add_recurring_bill($1, 1) AS r", [template])).rows[0].r, { status: "forbidden" });
    assert.deepEqual((await db.query("SELECT source, status FROM bills WHERE recurrence_id=$1", [template])).rows, [{ source: "recurring", status: "closed" }]);
    assert.equal((await db.query("SELECT id FROM bill_recurrences WHERE list_id=$1", [list])).rows.length, 1);
    assert.deepEqual((await db.query("UPDATE clearlist_profiles SET pay_monzo='vera' WHERE id=$1 RETURNING pay_monzo", [viewer])).rows, [{ pay_monzo: "vera" }]);
    await asUser(owner);
    assert.deepEqual((await db.query("SELECT clearlist_payment_links($1) AS r", [list])).rows[0].r, [{ user_id: viewer, monzo: "vera", paypal: null, revolut: null }]);
    await asUser(stranger);
    await assert.rejects(db.query("SELECT clearlist_payment_links($1) AS r", [list]), e => e.code === "42501");
    await asUser(null, "service_role");
    assert.deepEqual((await db.query("SELECT clearlist_reserve_fx_call($1) AS r", [viewer])).rows[0].r, { allowed: true, reason: null, retry_after: null });
    // list-notify and delete-account's service-role RPCs.
    await asUser(null, "service_role");
    const announced = (await db.query("SELECT clearlist_prepare_bill_notification($1,$2,$3) AS r", [list, bill, editor])).rows[0].r;
    assert.deepEqual([announced.status, announced.bill], ["send", { id: bill, merchant: "Dishoom", source: "scan" }]);
    await assert.rejects(db.query("SELECT clearlist_release_bills($1)", [viewer]), /No authorized pending deletion/);
    // Ideas board votes (20261107190000) on a shared trip: the owner makes the list a trip; the probe, then owner,
    // editor and viewer vote, take it back and vote again through the RPC, and read each other's votes.
    await asUser(owner);
    assert.deepEqual((await db.query("UPDATE grocery_lists SET layout='itinerary' WHERE id=$1 RETURNING layout", [list])).rows, [{ layout: "itinerary" }]);
    assert.deepEqual((await db.query("SELECT id FROM plan_votes WHERE id='00000000-0000-0000-0000-000000000000'")).rows, []);
    const vote = async voted => (await db.query("SELECT clearlist_set_plan_vote($1,$2,$3) AS r", [list, item, voted])).rows[0].r;
    for (const uid of [owner, editor, viewer]) {
      await asUser(uid);
      const cast = await vote(true);
      assert.deepEqual([cast.user_id, cast.list_id, cast.item_id, cast.voted], [uid, list, item, true], uid);
      assert.deepEqual([(await vote(false)).id, (await vote(true)).voted], [cast.id, true], uid);
    }
    assert.deepEqual((await db.query("SELECT count(*)::int AS n FROM plan_votes WHERE list_id=$1 AND voted", [list])).rows, [{ n: 3 }]);
    await admin();
  } finally { await db.close(); }
});

test("deleting an account leaves former places on others' bills, keeps every split, and takes the bills of their own lists", async () => {
  const U = 720720;
  // Every participant's line amounts, as the rounding-free part of the split
  // (claims and lines unchanged means BillMath gives everyone the same totals).
  const split = db => db.query(`SELECT p.id, sum(l.total_minor * c.parts / (l.quantity::bigint * ${U}))::int AS items, string_agg(c.line_id || '=' || c.parts, ',' ORDER BY c.line_id) AS claims
    FROM bill_participants p JOIN bill_claims c ON c.participant_id = p.id JOIN bill_lines l ON l.id = c.line_id
    WHERE p.deleted_at IS NULL GROUP BY p.id ORDER BY p.id`).then(r => r.rows);
  // Everyone else's places, as members see them (the release only clears who last edited them).
  const placesSql = "SELECT id, bill_id, list_id, user_id, kind, name, position, created_at, deleted_at FROM bill_participants WHERE id = ANY($1) ORDER BY id";
  for (const path of ["release RPC", "foreign keys only"]) {
    const { db, asUser, admin } = await fixture();
    try {
      await db.exec(`UPDATE clearlist_profiles SET display_name='Eddie' WHERE id='${editor}';
        UPDATE clearlist_profiles SET display_name='Vera' WHERE id='${viewer}';`);
      const bill = id(50), places = { owner: id(51), editor: id(52), viewer: id(53), guest: id(54) }, peroni = id(55), pasta = id(56);
      const editorList = id(60), editorBill = id(61), onEditorsBill = id(62);
      const run = async (uid, sql, params = []) => { await asUser(uid); try { return (await db.query(sql, params)).rows; } finally { await admin(); } };
      // Eddie runs a bill on Olive's list: Olive, Vera and the guest Gus are on it, and Eddie paid.
      await run(editor, "INSERT INTO bills(id,list_id,currency,merchant) VALUES ($1,$2,'GBP','Dishoom')", [bill, list]);
      await run(editor, `INSERT INTO bill_participants(id,bill_id,user_id,name) VALUES ($1,$5,$6,NULL),($2,$5,$7,NULL),($3,$5,$8,NULL),($4,$5,NULL,'Gus')`,
        [places.owner, places.editor, places.viewer, places.guest, bill, owner, editor, viewer]);
      await run(editor, "INSERT INTO bill_lines(id,bill_id,name,quantity,total_minor) VALUES ($1,$3,'Peroni',3,1650),($2,$3,'Pasta',1,1200)", [peroni, pasta, bill]);
      await run(editor, "UPDATE bills SET payer_participant_id=$1 WHERE id=$2", [places.editor, bill]);
      await run(editor, "INSERT INTO bill_claims(line_id,participant_id,parts) VALUES ($1,$2,$4),($3,$2,$4),($1,$5,$4)", [peroni, places.editor, pasta, U, places.guest]);
      await run(viewer, "INSERT INTO bill_claims(line_id,participant_id,parts) VALUES ($1,$2,$3)", [peroni, places.viewer, U]);
      // He'd claimed the wine before taking it off the bill: a removed line's claim, which the release must still get past.
      await run(editor, "INSERT INTO bill_lines(id,bill_id,name,total_minor) VALUES ($1,$2,'Wine',2000)", [id(59), bill]);
      await run(editor, "INSERT INTO bill_claims(line_id,participant_id,parts) VALUES ($1,$2,$3)", [id(59), places.editor, U]);
      await run(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [id(59)]);
      await run(editor, "UPDATE bills SET status='closed' WHERE id=$1", [bill]);
      // Vera paid Eddie; Eddie recorded that Gus paid him.
      await run(viewer, "INSERT INTO bill_settlements(id,list_id,bill_id,from_user_id,to_user_id,amount_minor,currency) VALUES ($1,$2,$3,$4,$5,550,'GBP')",
        [id(57), list, bill, viewer, editor]);
      await run(editor, "INSERT INTO bill_settlements(id,list_id,bill_id,from_guest,to_user_id,amount_minor,currency) VALUES ($1,$2,$3,'Gus',$4,550,'GBP')",
        [id(58), list, bill, editor]);
      // Eddie's own list, shared with Vera, with Vera's bill on it.
      await run(editor, "INSERT INTO grocery_lists(id,user_id,name) VALUES ($1,$2,'Eddie''s')", [editorList, editor]);
      await run(editor, "INSERT INTO list_shares(list_id,user_id,role) VALUES ($1,$2,'owner')", [editorList, editor]);
      await db.query("INSERT INTO list_shares(list_id,user_id,role) VALUES ($1,$2,'editor')", [editorList, viewer]);
      await run(viewer, "INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'GBP')", [editorBill, editorList]);
      await run(viewer, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3),($4,$2,$5)", [id(63), editorBill, viewer, onEditorsBill, editor]);
      // M8 (20261107170000): his payment handles, a template on Olive's list he pays and shares, and one he made.
      await run(editor, "UPDATE clearlist_profiles SET pay_monzo='eddie', pay_revolut='eddie' WHERE id=$1", [editor]);
      const shares = JSON.stringify([{ user_id: owner, weight: 1, parts: 360360 }, { user_id: editor, weight: 1, parts: 360360 }]);
      await run(owner, `INSERT INTO bill_recurrences(id,list_id,name,currency,amount_minor,repeats,anchor_date,payer_user_id,shares)
        VALUES ($1,$2,'Rent','GBP',100000,'monthly',(now() AT TIME ZONE 'UTC')::date,$3,$4)`, [id(64), list, editor, shares]);
      await run(editor, `INSERT INTO bill_recurrences(id,list_id,name,currency,amount_minor,repeats,anchor_date,payer_user_id,shares)
        VALUES ($1,$2,'Wifi','GBP',3000,'monthly',(now() AT TIME ZONE 'UTC')::date,$3,$4)`, [id(65), list, owner, shares]);
      const before = await split(db);
      const others = (await db.query(placesSql, [[places.owner, places.viewer, places.guest]])).rows;

      if (path === "release RPC") {
        // Clients can't call it, and the service role only for a pending deletion.
        for (const uid of [editor, owner]) await assert.rejects(run(uid, "SELECT clearlist_release_bills($1)", [editor]), /permission denied/);
        await asUser(null, "service_role");
        await assert.rejects(db.query("SELECT clearlist_release_bills($1)", [editor]), e => e.code === "42501" && /No authorized pending deletion/.test(e.message));
        await admin();
        await db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,'apple_revoked')", ["e".repeat(64), editor]);
        await asUser(null, "service_role");
        // Two places (Olive's bill and his own list's), retried safely.
        assert.equal((await db.query("SELECT clearlist_release_bills($1) AS n", [editor])).rows[0].n, 2);
        assert.equal((await db.query("SELECT clearlist_release_bills($1) AS n", [editor])).rows[0].n, 0);
        await admin();
        // Nothing in any bill table names him any more, before the Auth delete.
        for (const [table, columns] of [["bills", ["created_by", "closed_by", "last_modified_by"]], ["bill_lines", ["last_modified_by"]],
          ["bill_participants", ["user_id", "last_modified_by"]], ["bill_claims", ["last_modified_by"]],
          ["bill_settlements", ["from_user_id", "to_user_id", "created_by", "last_modified_by"]],
          ["bill_recurrences", ["payer_user_id", "created_by", "last_modified_by"]]]) {
          for (const column of columns) {
            assert.equal((await db.query(`SELECT count(*)::int AS n FROM ${table} WHERE ${column} = $1`, [editor])).rows[0].n, 0, `${table}.${column}`);
          }
        }
        // His handles are gone, and the templates he paid or shared in lost him and paused.
        assert.deepEqual((await db.query("SELECT pay_monzo, pay_paypal, pay_revolut FROM clearlist_profiles WHERE id=$1", [editor])).rows,
          [{ pay_monzo: null, pay_paypal: null, pay_revolut: null }]);
        assert.deepEqual((await db.query("SELECT id, payer_user_id, paused, shares FROM bill_recurrences ORDER BY id")).rows, [
          { id: id(64), payer_user_id: null, paused: true, shares: [{ user_id: owner, weight: 1, parts: 360360 }] },
          { id: id(65), payer_user_id: owner, paused: true, shares: [{ user_id: owner, weight: 1, parts: 360360 }] }]);
      }
      await db.query("DELETE FROM auth.users WHERE id=$1", [editor]);

      // His place stays, unnamed, with its claims; it still pays; everyone else's place, claims and amounts are as they were.
      assert.deepEqual((await db.query("SELECT kind, user_id, name, deleted_at FROM bill_participants WHERE id=$1", [places.editor])).rows,
        [{ kind: "former", user_id: null, name: null, deleted_at: null }]);
      assert.deepEqual(await split(db), before.filter(r => r.id !== onEditorsBill));
      assert.deepEqual((await db.query(placesSql, [[places.owner, places.viewer, places.guest]])).rows, others);
      assert.deepEqual((await db.query("SELECT status, created_by, closed_by, payer_participant_id FROM bills WHERE id=$1", [bill])).rows,
        [{ status: "closed", created_by: null, closed_by: null, payer_participant_id: places.editor }]);
      // His profile, handles and all, went with the Auth delete; a template he paid lost its payer and paused either way.
      assert.deepEqual((await db.query("SELECT id FROM clearlist_profiles WHERE id=$1", [editor])).rows, []);
      assert.deepEqual((await db.query("SELECT payer_user_id, paused, created_by FROM bill_recurrences WHERE id=$1", [id(64)])).rows,
        [{ payer_user_id: null, paused: true, created_by: owner }]);
      assert.deepEqual((await db.query("SELECT created_by FROM bill_recurrences WHERE id=$1", [id(65)])).rows, [{ created_by: null }]);
      // His settlements keep the amount without naming him.
      assert.deepEqual((await db.query("SELECT id, from_user_id, from_guest, to_user_id, amount_minor, created_by FROM bill_settlements ORDER BY id")).rows, [
        { id: id(57), from_user_id: viewer, from_guest: null, to_user_id: null, amount_minor: 550, created_by: viewer },
        { id: id(58), from_user_id: null, from_guest: "Gus", to_user_id: null, amount_minor: 550, created_by: null }]);
      // Vera still reads the bill and sees a former member's place; the line's capacity still counts it.
      await asUser(viewer);
      assert.deepEqual((await db.query("SELECT kind, name FROM bill_participants WHERE bill_id=$1 ORDER BY position, id", [bill])).rows.map(r => r.kind).sort(),
        ["former", "guest", "member", "member"]);
      await admin();
      // His own list's bills went with the list.
      for (const table of ["bills", "bill_lines", "bill_participants", "bill_claims", "bill_settlements"]) {
        assert.equal((await db.query(`SELECT count(*)::int AS n FROM ${table} WHERE list_id=$1`, [editorList])).rows[0].n, 0, `${path} ${table}`);
      }
      // Without the RPC only the bare editor ids (last_modified_by, no foreign key) are left; the RPC clears those too.
      const left = (await db.query("SELECT count(*)::int AS n FROM bill_claims WHERE last_modified_by=$1", [editor])).rows[0].n;
      assert.equal(left, path === "release RPC" ? 0 : 4, path);
    } finally { await db.close(); }
  }
});

// PostgREST upserts name the conflict target, and ON CONFLICT (cols) needs
// SELECT on the new row: "list_shares: member read" cannot pass before it
// exists. The app therefore sends a plain insert and treats 409 as existing.
const ownerUpsert = "INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES($1,$2,'owner',$3) ON CONFLICT (list_id,user_id) DO UPDATE SET role=EXCLUDED.role,display_name=EXCLUDED.display_name";
const ownerInsert = "INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES($1,$2,'owner',$3)";

test("owner membership bootstrap: merge-duplicates is RLS-rejected; plain insert, 23505 on re-share, name PATCH and non-owner denial", async () => {
  const { db, asUser, admin } = await fixture();
  try {
    const fresh = id(13);
    await asUser(owner);
    await db.query("INSERT INTO grocery_lists(id,user_id,name) VALUES($1,$2,'First share')", [fresh, owner]);
    // (a) Old client (resolution=merge-duplicates) on a first share.
    await assert.rejects(db.query(ownerUpsert, [fresh, owner, "Olive"]), e => e.code === "42501" && /row-level security/.test(e.message));
    // (b) New client: plain insert on first share; a re-share is a unique
    // violation (PostgREST 409), not an RLS denial, and changes nothing.
    assert.equal((await db.query(ownerInsert, [fresh, owner, "Olive"])).affectedRows, 1);
    await assert.rejects(db.query(ownerInsert, [fresh, owner, "Other"]), e => e.code === "23505");
    // (c) Follow-up PATCH of the owner's display name.
    assert.equal((await db.query("UPDATE list_shares SET display_name=$1 WHERE list_id=$2 AND user_id=$3", ["Olive O", fresh, owner])).affectedRows, 1);
    await admin();
    assert.deepEqual((await db.query("SELECT user_id,role,display_name FROM list_shares WHERE list_id=$1", [fresh])).rows, [{ user_id: owner, role: "owner", display_name: "Olive O" }]);
    // (d) Neither insert path, nor the PATCH, lets a stranger or an existing editor become owner.
    for (const [uid, target] of [[stranger, fresh], [stranger, list], [editor, list]]) {
      await asUser(uid);
      await assert.rejects(db.query(ownerInsert, [target, uid, "Mallory"]), e => e.code === "42501", `${uid} plain insert`);
      await assert.rejects(db.query(ownerUpsert, [target, uid, "Mallory"]), e => e.code === "42501", `${uid} merge-duplicates`);
      assert.equal((await db.query("UPDATE list_shares SET role='owner',display_name='Mallory' WHERE list_id=$1 AND user_id=$2", [target, uid])).affectedRows, 0);
    }
    await admin();
    assert.deepEqual((await db.query("SELECT list_id,user_id FROM list_shares WHERE list_id=ANY($1) AND role='owner' ORDER BY list_id", [[list, fresh]])).rows,
      [{ list_id: list, user_id: owner }, { list_id: fresh, user_id: owner }]);
    assert.equal((await db.query("SELECT role FROM list_shares WHERE list_id=$1 AND user_id=$2", [list, editor])).rows[0].role, "editor");
    assert.equal((await db.query("SELECT count(*)::int AS n FROM list_shares WHERE user_id=$1", [stranger])).rows[0].n, 0);
  } finally { await db.close(); }
});

// BE-T03: recipes are the author's until public; what others can read and write is only that.
test("recipes: private recipes, others' imports and ingredients are invisible; only authors write", async () => {
  const { db, as, service } = await fixture();
  try {
    const [priv, pub, gone] = [id(31), id(32), id(33)];
    await service(`INSERT INTO recipes(id,author_id,title,is_public,deleted_at) VALUES
      ('${priv}','${owner}','Private stew',false,NULL), ('${pub}','${owner}','Public soup',true,NULL), ('${gone}','${owner}','Deleted pie',true,now())`);
    await service(`INSERT INTO recipe_ingredients(id,recipe_id,name,normalized_name) VALUES
      ('${id(41)}','${priv}','Beef','beef'), ('${id(42)}','${pub}','Leeks','leek'), ('${id(43)}','${gone}','Apples','apple')`);
    await service(`INSERT INTO recipe_imports(id,recipe_id,user_id) VALUES ('${id(51)}','${pub}','${owner}'), ('${id(52)}','${pub}','${stranger}')`);
    const titles = uid => as(uid, "SELECT title FROM recipes ORDER BY title").then(rows => rows.map(r => r.title));
    const ingredients = uid => as(uid, "SELECT name FROM recipe_ingredients ORDER BY name").then(rows => rows.map(r => r.name));
    // The author sees all three; anyone else, signed in or not, sees only the live public one.
    assert.deepEqual(await titles(owner), ["Deleted pie", "Private stew", "Public soup"]);
    assert.deepEqual(await ingredients(owner), ["Apples", "Beef", "Leeks"]);
    for (const uid of [stranger, editor, null]) {
      assert.deepEqual(await titles(uid), ["Public soup"], String(uid));
      assert.deepEqual(await ingredients(uid), ["Leeks"], String(uid));
    }
    // Imports belong to the person who made them, public recipe or not.
    assert.deepEqual((await as(owner, "SELECT id FROM recipe_imports")).map(r => r.id), [id(51)]);
    assert.deepEqual((await as(stranger, "SELECT id FROM recipe_imports")).map(r => r.id), [id(52)]);
    assert.deepEqual(await as(editor, "SELECT id FROM recipe_imports"), []);
    assert.deepEqual(await as(null, "SELECT id FROM recipe_imports"), []);
    // Only the author writes a recipe or its ingredients.
    assert.deepEqual(await as(stranger, "UPDATE recipes SET title='Hijacked' WHERE id=$1 RETURNING id", [pub]), []);
    assert.deepEqual(await as(stranger, "DELETE FROM recipes WHERE id=$1 RETURNING id", [pub]), []);
    await assert.rejects(as(stranger, "INSERT INTO recipes(author_id,title) VALUES($1,'Forged')", [owner]), { code: "42501" });
    await assert.rejects(as(stranger, "INSERT INTO recipe_ingredients(recipe_id,name,normalized_name) VALUES($1,'Poison','poison')", [pub]), { code: "42501" });
    assert.deepEqual(await as(stranger, "UPDATE recipe_ingredients SET name='Poison' WHERE recipe_id=$1 RETURNING id", [pub]), []);
    assert.deepEqual(await as(stranger, "DELETE FROM recipe_ingredients WHERE recipe_id=$1 RETURNING id", [pub]), []);
    // The author can't hand a recipe to someone else, and writes their own.
    await assert.rejects(as(owner, "UPDATE recipes SET author_id=$1 WHERE id=$2", [stranger, pub]), { code: "42501" });
    assert.equal((await as(owner, "UPDATE recipes SET title='Leek soup' WHERE id=$1 RETURNING id", [pub])).length, 1);
    assert.equal((await as(owner, "INSERT INTO recipe_ingredients(recipe_id,name,normalized_name) VALUES($1,'Stock','stock') RETURNING id", [pub])).length, 1);
    const left = await service("SELECT (SELECT count(*) FROM recipes)::int AS recipes, (SELECT count(*) FROM recipe_ingredients)::int AS ingredients");
    assert.deepEqual(left, [{ recipes: 3, ingredients: 4 }]);
    assert.equal((await service("SELECT title FROM recipes WHERE id=$1", [pub]))[0].title, "Leek soup");
  } finally { await db.close(); }
});

test("recipe imports: a person records only their own, and can't reassign or move another's", async () => {
  const { db, as, service } = await fixture();
  try {
    const pub = id(32);
    await service(`INSERT INTO recipes(id,author_id,title,is_public) VALUES ('${pub}','${owner}','Public soup',true)`);
    await assert.rejects(as(stranger, "INSERT INTO recipe_imports(recipe_id,user_id) VALUES($1,$2)", [pub, owner]), { code: "42501" });
    const [mine] = await as(stranger, "INSERT INTO recipe_imports(recipe_id,user_id) VALUES($1,$2) RETURNING id", [pub, stranger]);
    await assert.rejects(as(stranger, "UPDATE recipe_imports SET user_id=$1 WHERE id=$2", [owner, mine.id]), { code: "42501" });
    assert.deepEqual(await as(owner, "UPDATE recipe_imports SET list_id=NULL WHERE id=$1 RETURNING id", [mine.id]), []);
    assert.deepEqual(await as(owner, "DELETE FROM recipe_imports WHERE id=$1 RETURNING id", [mine.id]), []);
    assert.equal((await as(stranger, "DELETE FROM recipe_imports WHERE id=$1 RETURNING id", [mine.id])).length, 1);
  } finally { await db.close(); }
});

// BE-T04: what an editor can change on an item, and what the stamp trigger keeps theirs to.
test("items: an editor can't move an item into a list they only view or don't belong to, change its user_id, or forge last_modified_by", async () => {
  const { db, as, service } = await fixture();
  try {
    const [viewList, foreignList, editList] = [id(11), id(12), id(13)];
    // The stranger owns two lists (the editor only views one, and isn't on the other); the owner has a second list the editor edits.
    await service(`INSERT INTO grocery_lists(id,user_id,name) VALUES ('${viewList}','${stranger}','Viewed'),('${foreignList}','${stranger}','Foreign'),('${editList}','${owner}','Also edited')`);
    await service(`INSERT INTO list_shares(list_id,user_id,role) VALUES ('${viewList}','${stranger}','owner'),('${viewList}','${editor}','viewer'),('${foreignList}','${stranger}','owner'),('${editList}','${owner}','owner'),('${editList}','${editor}','editor')`);
    const where = () => service("SELECT list_id FROM list_items WHERE id=$1", [item]).then(rows => rows[0].list_id);
    for (const target of [viewList, foreignList]) {
      await assert.rejects(as(editor, "UPDATE list_items SET list_id=$1 WHERE id=$2", [target, item]), { code: "42501" }, target);
      assert.equal(await where(), list);
    }
    // A list that doesn't exist is as refused as one they can't write to.
    await assert.rejects(as(editor, "UPDATE list_items SET list_id=$1 WHERE id=$2", [id(99), item]), e => e.code === "42501" || e.code === "23503");
    assert.equal(await where(), list);
    // A viewer can't move it anywhere, and a stranger sees nothing to move.
    assert.deepEqual(await as(viewer, "UPDATE list_items SET list_id=$1 WHERE id=$2 RETURNING id", [list, item]), []);
    assert.deepEqual(await as(stranger, "UPDATE list_items SET list_id=$1 WHERE id=$2 RETURNING id", [foreignList, item]), []);
    // The other list the editor can write to is a legal destination.
    assert.equal((await as(editor, "UPDATE list_items SET list_id=$1 WHERE id=$2 RETURNING id", [editList, item])).length, 1);
    assert.equal(await where(), editList);
    assert.equal((await as(editor, "UPDATE list_items SET list_id=$1 WHERE id=$2 RETURNING id", [list, item])).length, 1);

    // Authorship: user_id stays the creator's, last_modified_by is the caller's, and the version counts the edits.
    const before = (await service("SELECT version, user_id, last_modified_at FROM list_items WHERE id=$1", [item]))[0];
    const [row] = await as(editor, "UPDATE list_items SET name='Oat milk', user_id=$1, last_modified_by=$1, version=99 WHERE id=$2 RETURNING user_id, last_modified_by, version, last_modified_at", [stranger, item]);
    assert.equal(row.user_id, owner);
    assert.equal(row.last_modified_by, editor);
    assert.equal(row.version, before.version + 1);
    assert.ok(row.last_modified_at >= before.last_modified_at);
    // The owner editing it afterwards is stamped as the owner.
    const [again] = await as(owner, "UPDATE list_items SET name='Milk', last_modified_by=$1 WHERE id=$2 RETURNING last_modified_by, user_id, version", [editor, item]);
    assert.deepEqual([again.last_modified_by, again.user_id, again.version], [owner, owner, before.version + 2]);
    // An insert: the creator must be the caller, and last_modified_by is stamped whatever the row says.
    await assert.rejects(as(editor, "INSERT INTO list_items(list_id,user_id,name) VALUES($1,$2,'Forged')", [list, owner]), { code: "42501" });
    await assert.rejects(as(editor, "INSERT INTO list_items(list_id,user_id,name) VALUES($1,$2,'Elsewhere')", [foreignList, editor]), { code: "42501" });
    const [made] = await as(editor, "INSERT INTO list_items(list_id,user_id,name,last_modified_by) VALUES($1,$2,'Bread',$3) RETURNING user_id, last_modified_by", [list, editor, owner]);
    assert.deepEqual(made, { user_id: editor, last_modified_by: editor });
    // The service role (account deletion's handover) is the one writer that may set both.
    const [handed] = await service("UPDATE list_items SET user_id=$1, last_modified_by=$1 WHERE id=$2 RETURNING user_id, last_modified_by", [viewer, item]);
    assert.deepEqual(handed, { user_id: viewer, last_modified_by: viewer });
  } finally { await db.close(); }
});
