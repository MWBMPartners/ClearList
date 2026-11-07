import assert from "node:assert/strict";
import test from "node:test";
import { alice, bob, carol, id, list, pending, sharedList, token } from "./scan-fixture.mjs";
import { baseDb, patch, pendingPatches } from "./schema-fixture.mjs";

// Crossing out (20261107130000) against the recovered live schema and every
// pending migration: the list_items.crossed_out_at / crossed_out_by pair, the
// trigger that keeps a ticked item from also being crossed out (for every app
// version), and the "Everything's done" rule that ignores crossed-out items.

const CROSS_OUT = "20261107130000";
const dave = id(5);   // on nobody's list
const cake = id(21), crisps = id(22), dip = id(23), lemonade = id(24);
const at = "2026-11-07T10:00:00Z";

async function fixture() {
  const f = await sharedList();
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ('${dave}','dave@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) VALUES ('${dave}','Dave','dave@example.test');`);
  /** The app's cross-out PATCH: both columns together (nulls to restore). */
  const crossOut = (uid, item, by = "Bob", when = at) =>
    f.as(uid, "UPDATE list_items SET crossed_out_at=$1, crossed_out_by=$2 WHERE id=$3 RETURNING id", [when, by, item]);
  const restore = (uid, item) => crossOut(uid, item, null, null);
  /** The stored row, with the time as an ISO string. */
  const row = async item => {
    const r = (await f.db.query(`SELECT is_checked, crossed_out_at, crossed_out_by, version, updated_at, last_modified_by
      FROM list_items WHERE id=$1`, [item])).rows[0];
    return { ...r, crossed_out_at: r.crossed_out_at?.toISOString() ?? null };
  };
  const pair = async item => { const r = await row(item); return [r.is_checked, r.crossed_out_at, r.crossed_out_by]; };
  return { ...f, crossOut, restore, row, pair };
}
const crossed = (by = "Bob", when = at) => [false, new Date(when).toISOString(), by];
const plain = [false, null, null];
const ticked = [true, null, null];

test("crossing out is a synced pair: editors write it, viewers can't, names are bounded", async () => {
  const f = await fixture();
  try {
    const before = await f.row(cake);
    assert.deepEqual(await f.crossOut(bob, cake), [{ id: cake }]);
    assert.deepEqual(await f.pair(cake), crossed());
    const after = await f.row(cake);
    assert.deepEqual([after.version, after.last_modified_by], [before.version + 1, bob]);
    assert.ok(after.updated_at > before.updated_at, "delta pulls see it");
    // The owner too; a personal-list backup sends the time with no name.
    await f.crossOut(alice, crisps, "Alice");
    await f.crossOut(alice, dip, null);
    assert.deepEqual(await f.pair(dip), crossed(null));
    // A new app's insert carries the pair once set.
    await f.as(alice, "INSERT INTO list_items(id,list_id,user_id,name,crossed_out_at,crossed_out_by) VALUES($1,$2,$3,'Tent',$4,'Alice')",
      [id(26), list, alice, at]);
    assert.deepEqual(await f.pair(id(26)), crossed("Alice"));

    // Every member reads it, viewers included; strangers read nothing.
    assert.deepEqual(await f.as(carol, "SELECT crossed_out_by FROM list_items WHERE id=ANY($1) ORDER BY name", [[cake, crisps, dip]]),
      [{ crossed_out_by: "Bob" }, { crossed_out_by: "Alice" }, { crossed_out_by: null }]);
    assert.deepEqual(await f.as(dave, "SELECT crossed_out_by FROM list_items"), []);
    // Viewers, strangers and accounts being deleted can't cross out or restore.
    for (const uid of [carol, dave, pending]) {
      assert.deepEqual(await f.crossOut(uid, lemonade, "Mallory"), [], uid);
      assert.deepEqual(await f.restore(uid, cake), [], uid);
      await assert.rejects(f.as(uid, "INSERT INTO list_items(list_id,user_id,name,crossed_out_at,crossed_out_by) VALUES($1,$2,'Spam',$3,'Mallory')",
        [list, uid, at]), uid);
    }
    assert.deepEqual([await f.pair(lemonade), await f.pair(cake)], [plain, crossed()]);
    // Restoring sends explicit nulls.
    assert.deepEqual(await f.restore(bob, cake), [{ id: cake }]);
    assert.deepEqual(await f.pair(cake), plain);

    // At most 200 characters (code points, not bytes), as the apps cut it.
    for (const name of ["é".repeat(200), "😀".repeat(200), "s".repeat(200)]) {
      await f.crossOut(bob, lemonade, name);
      assert.deepEqual(await f.pair(lemonade), crossed(name), `${name.slice(0, 2)}…`);
    }
    for (const name of ["é".repeat(201), "😀".repeat(201)]) {
      await assert.rejects(f.crossOut(bob, cake, name), /list_items_crossed_out_by_length/);
      await assert.rejects(f.as(bob, "INSERT INTO list_items(list_id,user_id,name,crossed_out_at,crossed_out_by) VALUES($1,$2,'Long',$3,$4)",
        [list, bob, at, name]), /list_items_crossed_out_by_length/);
    }
    // A name needs a time: one sent alone is dropped, not refused, and clearing
    // the time clears the name.
    assert.deepEqual(await f.as(bob, "UPDATE list_items SET crossed_out_by='Bob' WHERE id=$1 RETURNING crossed_out_by", [cake]), [{ crossed_out_by: null }]);
    await f.as(bob, "INSERT INTO list_items(id,list_id,user_id,name,crossed_out_by) VALUES($1,$2,$3,'Rope','Bob')", [id(27), list, bob]);
    assert.deepEqual(await f.pair(id(27)), plain);
    await f.as(bob, "UPDATE list_items SET crossed_out_at=NULL WHERE id=$1", [crisps]);
    assert.deepEqual(await f.pair(crisps), plain);

    // The checks hold even for a writer that gets past the trigger.
    await f.db.exec("ALTER TABLE list_items DISABLE TRIGGER list_items_cross_out");
    await assert.rejects(f.db.query("UPDATE list_items SET crossed_out_by='Bob' WHERE id=$1", [cake]), /list_items_crossed_out_by_needs_time/);
    await assert.rejects(f.db.query("UPDATE list_items SET crossed_out_at=now(), crossed_out_by=$1 WHERE id=$2", ["s".repeat(201), cake]),
      /list_items_crossed_out_by_length/);
    await f.db.exec("ALTER TABLE list_items ENABLE TRIGGER list_items_cross_out");
  } finally { await f.db.close(); }
});

test("a tick clears the cross-out, even from an app that never sends the columns", async () => {
  const f = await fixture();
  try {
    // An older app ticks a crossed-out item with is_checked alone.
    await f.crossOut(bob, cake);
    await f.tick(alice, cake);
    assert.deepEqual(await f.pair(cake), ticked);
    // Unticking restores nothing.
    await f.as(alice, "UPDATE list_items SET is_checked=false, checked_by=NULL, checked_at=NULL WHERE id=$1", [cake]);
    assert.deepEqual(await f.pair(cake), plain);

    // A cross-out sent for a ticked item is dropped, not refused, and the write
    // still bumps the row, so the sender's next delta pull brings the tick.
    await f.tick(alice, crisps);
    const before = await f.row(crisps);
    assert.deepEqual(await f.crossOut(bob, crisps), [{ id: crisps }]);
    const after = await f.row(crisps);
    assert.deepEqual(await f.pair(crisps), ticked);
    assert.ok(after.version > before.version && after.updated_at > before.updated_at);

    // Offline race, the other order: the cross-out lands, then the tick.
    await f.crossOut(bob, dip);
    await f.as(alice, "UPDATE list_items SET is_checked=true, checked_by='Alice', checked_at=$1 WHERE id=$2", [at, dip]);
    assert.deepEqual(await f.pair(dip), ticked);

    // One write that ticks and crosses out: the tick wins.
    await f.as(bob, "UPDATE list_items SET is_checked=true, crossed_out_at=$1, crossed_out_by='Bob' WHERE id=$2", [at, lemonade]);
    assert.deepEqual(await f.pair(lemonade), ticked);
    // An insert of a checked, crossed-out row keeps the tick only.
    await f.as(alice, `INSERT INTO list_items(id,list_id,user_id,name,is_checked,checked_by,checked_at,crossed_out_at,crossed_out_by)
      VALUES($1,$2,$3,'Tent',true,'Alice',$4,$4,'Alice')`, [id(26), list, alice, at]);
    assert.deepEqual(await f.pair(id(26)), ticked);

    // An older app's full-row upsert (merge-duplicates, no cross-out keys)
    // that ticks clears it too; one that unticks restores nothing.
    const upsert = (uid, item, name, checked) => f.as(uid, `INSERT INTO list_items(id,list_id,user_id,name,is_checked,checked_by)
      VALUES($1,$2,$3,$4,$5,$6) ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, is_checked=EXCLUDED.is_checked, checked_by=EXCLUDED.checked_by`,
    [item, list, uid, name, checked, checked ? "Bob" : null]);
    await f.as(alice, "UPDATE list_items SET is_checked=false WHERE id=$1", [lemonade]);
    await f.crossOut(alice, lemonade, "Alice");
    await upsert(bob, lemonade, "Lemonade", true);
    assert.deepEqual(await f.pair(lemonade), ticked);
    await upsert(bob, lemonade, "Lemonade", false);
    assert.deepEqual(await f.pair(lemonade), plain);
  } finally { await f.db.close(); }
});

test("an older app's edits leave a cross-out alone", async () => {
  const f = await fixture();
  try {
    await f.crossOut(bob, cake);
    // PATCHes of other columns, as every app version sends them.
    await f.as(alice, "UPDATE list_items SET name='Birthday cake' WHERE id=$1", [cake]);
    await f.as(alice, "UPDATE list_items SET quantity=2, unit='each', notes='Chocolate', sort_order=9, emoji='🎂', due_at=$1 WHERE id=$2", [at, cake]);
    await f.as(bob, "UPDATE list_items SET assignee_id=$1 WHERE id=$2", [alice, cake]);
    assert.deepEqual(await f.pair(cake), crossed());
    // A full-row upsert that leaves the item unticked and omits the pair.
    await f.as(alice, `INSERT INTO list_items(id,list_id,user_id,name,is_checked) VALUES($1,$2,$3,'Cake',false)
      ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, is_checked=EXCLUDED.is_checked`, [cake, list, alice]);
    const kept = (await f.db.query("SELECT name, added_by, assignee_name, crossed_out_by FROM list_items WHERE id=$1", [cake])).rows[0];
    assert.deepEqual(kept, { name: "Cake", added_by: null, assignee_name: "Alice", crossed_out_by: "Bob" });
    assert.deepEqual(await f.pair(cake), crossed());

    // Server maintenance keeps it too: leaving a list releases the leaver's
    // items, and account deletion hands a leaver's items to the list owner.
    await f.as(bob, "UPDATE list_items SET assignee_id=$1 WHERE id=$2", [bob, crisps]);
    await f.crossOut(bob, crisps);
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [list, bob]);
    assert.deepEqual((await f.db.query("SELECT assignee_id FROM list_items WHERE id=$1", [crisps])).rows[0], { assignee_id: null });
    assert.deepEqual(await f.pair(crisps), crossed());
    await f.db.query("INSERT INTO list_items(id,list_id,user_id,name,crossed_out_at,crossed_out_by) VALUES($1,$2,$3,'Balloons',$4,'Pending')",
      [id(28), list, pending, at]);
    assert.equal(await f.call("clearlist_handover_shared_items", { p_user: pending }), 1);
    assert.deepEqual((await f.db.query("SELECT user_id FROM list_items WHERE id=$1", [id(28)])).rows[0], { user_id: alice });
    assert.deepEqual(await f.pair(id(28)), crossed("Pending"));
    // A tombstone keeps it.
    await f.as(alice, "UPDATE list_items SET deleted_at=now() WHERE id=$1", [cake]);
    assert.deepEqual(await f.pair(cake), crossed());
  } finally { await f.db.close(); }
});

test("a list whose only open items are crossed out is all done", async () => {
  const f = await fixture();
  try {
    await f.register(alice, token("a"));
    await f.register(carol, token("c"));
    // Crossing out alerts nobody: it isn't a tick (decision D8).
    await f.crossOut(bob, dip);
    assert.deepEqual(await f.prepare(bob, "collected"), { status: "nothing" });

    // Lemonade is still open, so the list isn't done; the crossed-out Dip
    // isn't collected.
    await f.tick(bob, cake, crisps);
    const first = await f.prepare(bob, "collected");
    assert.deepEqual([first.batches[0].count, first.batches[0].names, first.batches[0].all_done], [2, ["Cake", "Crisps"], false]);

    // Ticking the last open item finishes it, though Dip is still crossed out.
    await f.later();
    await f.tick(bob, lemonade);
    const done = await f.prepare(bob, "collected");
    assert.deepEqual([done.batches[0].count, done.batches[0].names, done.batches[0].all_done], [1, ["Lemonade"], true]);
    assert.deepEqual(done.batches[0].devices.map(d => d.token).sort(), [token("a"), token("c")]);

    // The reverse: once Dip is restored, the list isn't done.
    await f.later();
    await f.restore(bob, dip);
    await f.as(bob, "UPDATE list_items SET is_checked=false WHERE id=$1", [cake]);
    await f.tick(bob, cake);
    const reopened = await f.prepare(bob, "collected");
    assert.deepEqual([reopened.batches[0].count, reopened.batches[0].names, reopened.batches[0].all_done], [1, ["Cake"], false]);

    // Ticking a crossed-out item collects it (and clears the cross-out).
    await f.later();
    await f.crossOut(alice, dip, "Alice");
    await f.tick(bob, dip);
    const last = await f.prepare(bob, "collected");
    assert.deepEqual([last.batches[0].count, last.batches[0].names, last.batches[0].all_done], [1, ["Dip"], true]);
    assert.deepEqual(await f.pair(dip), ticked);

    // Someone else adds an item: open, so not done; crossed out by them, done.
    const retick = async () => {
      await f.later();
      await f.as(bob, "UPDATE list_items SET is_checked=false WHERE id=$1", [cake]);
      await f.tick(bob, cake);
      return (await f.prepare(bob, "collected")).batches[0].all_done;
    };
    await f.as(alice, "INSERT INTO list_items(id,list_id,user_id,name) VALUES($1,$2,$3,'Napkins')", [id(29), list, alice]);
    assert.equal(await retick(), false);
    await f.crossOut(alice, id(29), "Alice");
    assert.equal(await retick(), true);
  } finally { await f.db.close(); }
});

/** Columns, checks, functions (with their security and grants), triggers, policies, table grants and the realtime
 *  publication's tables (as full-schema.test.mjs's catalog). */
async function catalog(db) {
  return new Set((await db.query(`
    SELECT 'col:' || table_name || ':' || column_name || ':' || data_type AS k FROM information_schema.columns WHERE table_schema = 'public'
    UNION ALL SELECT 'con:' || conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint
      WHERE connamespace = 'public'::regnamespace AND conrelid <> 0
    UNION ALL SELECT 'fn:' || p.oid::regprocedure::text || ':' || p.prosecdef || ':' || COALESCE(p.proconfig::text, '') || ':' || COALESCE(p.proacl::text, '')
      FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace
    UNION ALL SELECT 'trg:' || tgrelid::regclass::text || ':' || pg_get_triggerdef(oid) FROM pg_trigger WHERE NOT tgisinternal
    UNION ALL SELECT 'pol:' || tablename || ':' || policyname || ':' || permissive || ':' || roles::text || ':' || cmd || ':'
      || COALESCE(qual, '') || ':' || COALESCE(with_check, '') FROM pg_policies WHERE schemaname = 'public'
    UNION ALL SELECT 'grant:' || table_name || ':' || grantee || ':' || privilege_type FROM information_schema.role_table_grants
      WHERE table_schema = 'public'
    UNION ALL SELECT 'idx:' || tablename || ':' || indexdef FROM pg_indexes WHERE schemaname = 'public'
    UNION ALL SELECT 'pub:' || pubname || ':' || tablename FROM pg_publication_tables`)).rows.map(r => r.k));
}
const bodies = async db => Object.fromEntries((await db.query(
  "SELECT p.oid::regprocedure::text AS fn, md5(p.prosrc) AS h FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace")).rows.map(r => [r.fn, r.h]));

test("the migration adds the pair, its checks and one invoker trigger, and changes no policy, grant or other function", async () => {
  // The schema as it stood just before this file, then this file alone.
  const { db } = await baseDb({ skip: pendingPatches.filter(p => p.version >= CROSS_OUT).map(p => p.version) });
  try {
    // The live realtime publication (bootstrap.test.mjs restores these four tables); the base fixture has none, so
    // without it the `pub:` rows would pin nothing. Realtime sends whole rows: the pair needs no publication change.
    await db.exec("CREATE PUBLICATION supabase_realtime FOR TABLE public.list_items, public.grocery_lists, public.list_activity, public.list_shares");
    const before = await catalog(db), beforeBodies = await bodies(db);
    assert.deepEqual([...before].filter(k => k.startsWith("pub:")).sort(), [
      "pub:supabase_realtime:grocery_lists", "pub:supabase_realtime:list_activity",
      "pub:supabase_realtime:list_items", "pub:supabase_realtime:list_shares",
    ]);
    await db.exec(patch(CROSS_OUT));
    const after = await catalog(db), afterBodies = await bodies(db);
    assert.deepEqual([...before].filter(k => !after.has(k)), []);
    const added = [...after].filter(k => !before.has(k)).sort();
    assert.deepEqual(added.filter(k => !k.startsWith("fn:")), [
      "col:list_items:crossed_out_at:timestamp with time zone",
      "col:list_items:crossed_out_by:text",
      "con:list_items:list_items_crossed_out_by_length:CHECK ((char_length(crossed_out_by) <= 200))",
      "con:list_items:list_items_crossed_out_by_needs_time:CHECK (((crossed_out_by IS NULL) OR (crossed_out_at IS NOT NULL)))",
      "trg:list_items:CREATE TRIGGER list_items_cross_out BEFORE INSERT OR UPDATE OF is_checked, crossed_out_at, crossed_out_by ON public.list_items FOR EACH ROW EXECUTE FUNCTION list_items_cross_out()",
    ]);
    // The trigger function: SECURITY INVOKER, empty search_path, no client EXECUTE.
    assert.equal(added.filter(k => k.startsWith("fn:")).length, 1);
    assert.match(added.find(k => k.startsWith("fn:")), /^fn:list_items_cross_out\(\):false:\{"search_path=\\"\\""\}:/);
    const may = async role => (await db.query("SELECT has_function_privilege($1, 'public.list_items_cross_out()', 'EXECUTE') AS ok", [role])).rows[0].ok;
    assert.deepEqual([await may("anon"), await may("authenticated")], [false, false]);
    assert.equal((await db.query("SELECT EXISTS (SELECT 1 FROM pg_proc p, aclexplode(p.proacl) a WHERE p.oid = 'public.list_items_cross_out()'::regprocedure AND a.grantee = 0) AS e")).rows[0].e, false);
    // Only the push function's body changed; its security and grants didn't
    // (they are part of its unchanged catalog entry above).
    const changed = Object.keys(afterBodies).filter(fn => beforeBodies[fn] !== undefined && beforeBodies[fn] !== afterBodies[fn]);
    assert.deepEqual(changed, ["clearlist_prepare_list_notification(uuid,uuid,text,uuid[])"]);
    // Table-wide grants reach the new columns (RLS decides who may write).
    for (const column of ["crossed_out_at", "crossed_out_by"]) {
      for (const priv of ["SELECT", "INSERT", "UPDATE"]) {
        assert.equal((await db.query("SELECT has_column_privilege('authenticated', 'public.list_items', $1, $2) AS ok", [column, priv])).rows[0].ok, true, `${priv} ${column}`);
      }
    }
  } finally { await db.close(); }
});
