import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import test from "node:test";
import { alice, bob, carol, id, list, pending, sharedList } from "./scan-fixture.mjs";
import { baseDb, patch, pendingPatches } from "./schema-fixture.mjs";

// The link's starting price (20261107200100, holiday plan M9.11, reinstated by
// the owner on 14 November; design docs/plans/designs/M9e-link-price-check.md
// §2-§3, §7, §10, §11.1): four synced list_items columns that travel as one
// value, bounded by CHECKs, with no trigger and no tie to link (a baseline for
// another link is stale, and the apps ignore it by its key).

const LINK_PRICE = "20261107200100";
const COLUMNS = ["link_price_minor", "link_price_currency", "link_price_at", "link_price_key"];
const dave = id(5);   // on nobody's list
const cake = id(21), crisps = id(22), dip = id(23), lemonade = id(24);
/** LinkPriceBaseline.key: the first 16 lowercase hex digits of SHA-256 of the link's UTF-8. */
const key = link => createHash("sha256").update(link, "utf8").digest("hex").slice(0, 16);
const L = "https://www.johnlewis.com/le-creuset-casserole/p123", other = "https://example.com/";
const at = "2026-10-03T09:41:00Z";
const B = [23900, "GBP", at, key(L)];

async function fixture() {
  const f = await sharedList();
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ('${dave}','dave@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) VALUES ('${dave}','Dave','dave@example.test');
    UPDATE list_items SET link='${L}' WHERE id IN ('${cake}','${crisps}','${dip}');`);
  /** The group's PATCH: all four together (explicit nulls to clear). */
  const setPrice = (uid, item, [minor, currency, time, k] = B) => f.as(uid, `UPDATE list_items SET link_price_minor=$1, link_price_currency=$2,
    link_price_at=$3, link_price_key=$4 WHERE id=$5 RETURNING id`, [minor, currency, time, k, item]);
  const clear = (uid, item) => setPrice(uid, item, [null, null, null, null]);
  /** The stored group, the time as an ISO string ([] when unset). */
  const price = async item => {
    const r = (await f.db.query(`SELECT ${COLUMNS.join(", ")} FROM list_items WHERE id=$1`, [item])).rows[0];
    return r.link_price_minor === null ? [] : [Number(r.link_price_minor), r.link_price_currency, r.link_price_at.toISOString().replace(".000Z", "Z"), r.link_price_key];
  };
  return { ...f, setPrice, clear, price };
}

/** Columns, constraints, functions, triggers, policies, table grants, indexes and the publication's tables. */
async function catalog(db) {
  return new Set((await db.query(`
    SELECT 'col:' || table_name || ':' || column_name || ':' || data_type || ':' || is_nullable || ':' || COALESCE(column_default, '') AS k
      FROM information_schema.columns WHERE table_schema = 'public'
    UNION ALL SELECT 'con:' || conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint
      WHERE connamespace = 'public'::regnamespace AND conrelid <> 0
    UNION ALL SELECT 'fn:' || p.oid::regprocedure::text || ':' || p.prosecdef || ':' || COALESCE(p.proconfig::text, '') || ':' || COALESCE(p.proacl::text, '')
      || ':' || md5(p.prosrc) FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace
    UNION ALL SELECT 'trg:' || tgrelid::regclass::text || ':' || pg_get_triggerdef(oid) FROM pg_trigger WHERE NOT tgisinternal
    UNION ALL SELECT 'pol:' || tablename || ':' || policyname || ':' || permissive || ':' || roles::text || ':' || cmd || ':'
      || COALESCE(qual, '') || ':' || COALESCE(with_check, '') FROM pg_policies WHERE schemaname = 'public'
    UNION ALL SELECT 'grant:' || table_name || ':' || grantee || ':' || privilege_type FROM information_schema.role_table_grants
      WHERE table_schema = 'public'
    UNION ALL SELECT 'idx:' || tablename || ':' || indexdef FROM pg_indexes WHERE schemaname = 'public'
    UNION ALL SELECT 'pub:' || pubname || ':' || tablename FROM pg_publication_tables`)).rows.map(r => r.k));
}

test("the four link price columns are all or none, bounded, and need nothing else", async () => {
  // The schema just before this file (with the live publication, which the base fixture lacks), then this file alone.
  const { db } = await baseDb({ skip: pendingPatches.filter(p => p.version >= LINK_PRICE).map(p => p.version) });
  try {
    await db.exec("CREATE PUBLICATION supabase_realtime FOR TABLE public.list_items, public.grocery_lists, public.list_activity, public.list_shares");
    const before = await catalog(db);
    await db.exec(patch(LINK_PRICE));
    const after = await catalog(db);
    assert.deepEqual([...before].filter(k => !after.has(k)), []);
    assert.deepEqual([...after].filter(k => !before.has(k)).sort(), [
      "col:list_items:link_price_at:timestamp with time zone:YES:",
      "col:list_items:link_price_currency:text:YES:",
      "col:list_items:link_price_key:text:YES:",
      "col:list_items:link_price_minor:bigint:YES:",
      "con:list_items:list_items_link_price_at_finite:CHECK (isfinite(link_price_at))",
      "con:list_items:list_items_link_price_currency_format:CHECK ((link_price_currency ~ '^[A-Z]{3}$'::text))",
      "con:list_items:list_items_link_price_key_format:CHECK ((link_price_key ~ '^[0-9a-f]{16}$'::text))",
      "con:list_items:list_items_link_price_range:CHECK (((link_price_minor >= 1) AND (link_price_minor <= '9999999999'::bigint)))",
      "con:list_items:list_items_link_price_whole:CHECK ((((link_price_minor IS NULL) = (link_price_currency IS NULL)) AND ((link_price_minor IS NULL) = (link_price_at IS NULL)) AND ((link_price_minor IS NULL) = (link_price_key IS NULL))))",
    ]);
    // Realtime sends whole rows (no column list), so the columns reach subscribers with no publication change;
    // table-wide grants reach them too (RLS decides who writes).
    const published = (await db.query("SELECT attnames FROM pg_publication_tables WHERE pubname='supabase_realtime' AND tablename='list_items'")).rows[0].attnames;
    for (const column of COLUMNS) {
      assert.ok(published.includes(column), column);
      for (const priv of ["SELECT", "INSERT", "UPDATE"]) {
        assert.equal((await db.query("SELECT has_column_privilege('authenticated', 'public.list_items', $1, $2) AS ok", [column, priv])).rows[0].ok, true, `${priv} ${column}`);
      }
    }
    assert.doesNotMatch(patch(LINK_PRICE), /PUBLICATION|TRIGGER|FUNCTION|POLICY/i);
  } finally { await db.close(); }

  const f = await fixture();
  try {
    // The design's key vectors (LinkPriceTests.baselineKeyIsTheLinksHashPrefix).
    assert.deepEqual([L, "https://shop.example/p/1?colour=red", other].map(key), ["427696a74965f92b", "895027d47b2066f6", "0f115db062b7c0dd"]);
    const before = (await f.db.query("SELECT version, updated_at FROM list_items WHERE id=$1", [cake])).rows[0];
    assert.deepEqual(await f.setPrice(bob, cake), [{ id: cake }]);
    assert.deepEqual(await f.price(cake), B);
    const after = (await f.db.query("SELECT version, updated_at, last_modified_by FROM list_items WHERE id=$1", [cake])).rows[0];
    assert.deepEqual([after.version, after.last_modified_by], [before.version + 1, bob]);
    assert.ok(after.updated_at > before.updated_at, "delta pulls see it");
    // The amount goes out as a JSON number (bigint), at most the preview's 9,999,999,999.
    assert.deepEqual(await f.setPrice(bob, cake, [9999999999, "JPY", at, key(L)]), [{ id: cake }]);
    assert.deepEqual(await f.as(bob, "SELECT json_typeof(row_to_json(i)->'link_price_minor') AS t, row_to_json(i)->'link_price_minor' AS v FROM list_items i WHERE id=$1", [cake]),
      [{ t: "number", v: 9999999999 }]);
    await f.setPrice(bob, cake, [1, "GBP", at, key(L)]);
    assert.deepEqual(await f.price(cake), [1, "GBP", at, key(L)]);
    // Each bound, on PATCH and insert.
    const refused = (constraint, value, i) => [constraint, B.map((v, j) => (j === i ? value : v))];
    const cases = [
      refused("list_items_link_price_range", 0, 0), refused("list_items_link_price_range", -1, 0), refused("list_items_link_price_range", 10000000000, 0),
      refused("list_items_link_price_currency_format", "gbp", 1), refused("list_items_link_price_currency_format", "GB", 1),
      refused("list_items_link_price_currency_format", "GBPP", 1), refused("list_items_link_price_currency_format", "G8P", 1),
      refused("list_items_link_price_at_finite", "infinity", 2), refused("list_items_link_price_at_finite", "-infinity", 2),
      refused("list_items_link_price_key_format", key(L).toUpperCase(), 3), refused("list_items_link_price_key_format", key(L).slice(0, 15), 3),
      refused("list_items_link_price_key_format", key(L) + "0", 3), refused("list_items_link_price_key_format", "g".repeat(16), 3),
      refused("list_items_link_price_key_format", "", 3),
      // All or none: any one left out is refused.
      ...[0, 1, 2, 3].map(i => refused("list_items_link_price_whole", null, i)),
    ];
    for (const [constraint, group] of cases) {
      const check = e => e.code === "23514" && e.message.includes(`"${constraint}"`);
      await assert.rejects(f.setPrice(bob, crisps, group), check, `${constraint} ${JSON.stringify(group)}`);
      await assert.rejects(f.as(bob, `INSERT INTO list_items(id,list_id,user_id,name,${COLUMNS.join(",")}) VALUES ($1,$2,$3,'Pan',$4,$5,$6,$7)`,
        [id(30), list, bob, ...group]), check, `insert ${constraint} ${JSON.stringify(group)}`);
    }
    assert.deepEqual(await f.price(crisps), []);
    // Four explicit nulls clear it.
    assert.deepEqual(await f.clear(bob, cake), [{ id: cake }]);
    assert.deepEqual(await f.price(cake), []);
    // Nothing else is needed: no link (Lemonade has none), a ticked or crossed-out item, a plan item all take one, unchanged.
    await f.setPrice(bob, lemonade);
    await f.as(bob, "UPDATE list_items SET is_checked=true WHERE id=$1", [lemonade]);
    await f.as(bob, "UPDATE list_items SET crossed_out_at=$1, crossed_out_by='Bob' WHERE id=$2", [at, dip]);
    await f.setPrice(bob, dip);
    await f.as(bob, "UPDATE list_items SET start_at=$1, cost_minor=1200, currency='EUR' WHERE id=$2", [at, dip]);
    assert.deepEqual([await f.price(lemonade), await f.price(dip)], [B, B]);
  } finally { await f.db.close(); }
});

test("owners and editors write the baseline, viewers can't; an older app's full row without the columns keeps it", async () => {
  const f = await fixture();
  try {
    // The owner and an editor write it (a PATCH, and an insert carrying it, as the add bar's first push does).
    assert.deepEqual(await f.setPrice(alice, cake), [{ id: cake }]);
    assert.deepEqual(await f.setPrice(bob, crisps, [19900, "GBP", at, key(L)]), [{ id: crisps }]);
    await f.as(bob, `INSERT INTO list_items(id,list_id,user_id,name,link,${COLUMNS.join(",")}) VALUES ($1,$2,$3,'Casserole',$4,$5,$6,$7,$8)`,
      [id(26), list, bob, L, ...B]);
    assert.deepEqual(await f.price(id(26)), B);
    // The owner's sole-writer rows send all four, as nulls when unset (a merge-duplicates upsert naming them).
    const soleWriter = (item, name, group) => f.as(alice, `INSERT INTO list_items(id,list_id,user_id,name,link,${COLUMNS.join(",")})
      VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9) ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, link=EXCLUDED.link,
      ${COLUMNS.map(c => `${c}=EXCLUDED.${c}`).join(", ")} RETURNING id`, [item, list, alice, name, L, ...group]);
    assert.deepEqual(await soleWriter(id(27), "Kettle", [null, null, null, null]), [{ id: id(27) }]);
    assert.deepEqual(await soleWriter(cake, "Cake", B), [{ id: cake }]);
    assert.deepEqual([await f.price(id(27)), await f.price(cake)], [[], B]);

    // Every member reads it, the viewer included; someone off the list reads nothing.
    assert.deepEqual(await f.as(carol, "SELECT link_price_minor::int AS m, link_price_key AS k FROM list_items WHERE id=$1", [crisps]), [{ m: 19900, k: key(L) }]);
    assert.deepEqual(await f.as(dave, "SELECT link_price_minor FROM list_items"), []);
    // The viewer, a stranger and an account being deleted can't set, change or clear it, nor insert an item with it.
    for (const uid of [carol, dave, pending]) {
      assert.deepEqual(await f.setPrice(uid, dip), [], uid);
      assert.deepEqual(await f.setPrice(uid, cake, [1, "EUR", at, key(other)]), [], uid);
      assert.deepEqual(await f.clear(uid, crisps), [], uid);
      await assert.rejects(f.as(uid, `INSERT INTO list_items(id,list_id,user_id,name,${COLUMNS.join(",")}) VALUES ($1,$2,$3,'Spam',$4,$5,$6,$7)`,
        [id(28), list, uid, ...B]), e => e.code === "42501", uid);
    }
    assert.deepEqual([await f.price(dip), await f.price(cake), await f.price(crisps)], [[], B, [19900, "GBP", at, key(L)]]);

    // An older app (M7 and before) never names the columns: its full rows (merge-duplicates updates only the
    // columns sent) and its PATCHes leave the baseline as it is.
    await f.as(bob, `INSERT INTO list_items(id,list_id,user_id,name,quantity,unit,category,sort_order,is_checked,notes,link)
      VALUES ($1,$2,$3,'Birthday cake',2,'each','bakery',9,false,'Chocolate',$4)
      ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, quantity=EXCLUDED.quantity, unit=EXCLUDED.unit, category=EXCLUDED.category,
        sort_order=EXCLUDED.sort_order, is_checked=EXCLUDED.is_checked, notes=EXCLUDED.notes, link=EXCLUDED.link`, [cake, list, bob, L]);
    await f.as(bob, "UPDATE list_items SET name='Cake', emoji='🎂', due_at=$1 WHERE id=$2", [at, cake]);
    await f.as(alice, "UPDATE list_items SET assignee_id=$1 WHERE id=$2", [bob, cake]);
    await f.as(alice, "UPDATE list_items SET is_checked=true, checked_by='Alice', checked_at=$1 WHERE id=$2", [at, cake]);
    assert.deepEqual(await f.price(cake), B);
    // Server maintenance keeps it: a leaver's assignments released, account deletion's handover, a tombstone.
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [list, bob]);
    assert.deepEqual((await f.db.query("SELECT assignee_id FROM list_items WHERE id=$1", [cake])).rows[0], { assignee_id: null });
    await f.db.query(`INSERT INTO list_items(id,list_id,user_id,name,link,${COLUMNS.join(",")}) VALUES ($1,$2,$3,'Pan',$4,$5,$6,$7,$8)`,
      [id(29), list, pending, L, ...B]);
    assert.equal(await f.call("clearlist_handover_shared_items", { p_user: pending }), 1);
    assert.deepEqual((await f.db.query("SELECT user_id FROM list_items WHERE id=$1", [id(29)])).rows[0], { user_id: alice });
    await f.as(alice, "UPDATE list_items SET deleted_at=now() WHERE id=$1", [cake]);
    assert.deepEqual([await f.price(cake), await f.price(id(29))], [B, B]);
  } finally { await f.db.close(); }
});

test("clearing a link leaves the baseline, which the apps ignore by its key", async () => {
  const f = await fixture();
  try {
    await f.setPrice(bob, cake);
    // An older app removes the link (link-only PATCH, or a full row with link null): accepted, and the baseline stays.
    assert.deepEqual(await f.as(bob, "UPDATE list_items SET link=NULL WHERE id=$1 RETURNING link", [cake]), [{ link: null }]);
    assert.deepEqual(await f.price(cake), B);
    // An older app changes the link: the baseline stays, now stale, since its key is another link's.
    await f.as(bob, "UPDATE list_items SET link=$1 WHERE id=$2", [other, cake]);
    const [stored] = await f.as(carol, "SELECT link, link_price_key FROM list_items WHERE id=$1", [cake]);
    assert.equal(stored.link_price_key, key(L));
    assert.notEqual(key(stored.link), stored.link_price_key, "a stale baseline: the apps ignore it");
    // The next write replaces it whole, for the new link.
    assert.deepEqual(await f.setPrice(bob, cake, [19900, "GBP", "2026-11-12T10:00:00Z", key(other)]), [{ id: cake }]);
    assert.deepEqual(await f.price(cake), [19900, "GBP", "2026-11-12T10:00:00Z", key(other)]);
    // A baseline with no link at all is stored too (no CHECK ties them), and an item can lose both in one write.
    await f.as(bob, `INSERT INTO list_items(id,list_id,user_id,name,${COLUMNS.join(",")}) VALUES ($1,$2,$3,'Pan',$4,$5,$6,$7)`, [id(26), list, bob, ...B]);
    assert.deepEqual(await f.price(id(26)), B);
    assert.deepEqual(await f.as(bob, `UPDATE list_items SET link=NULL, ${COLUMNS.map(c => `${c}=NULL`).join(", ")} WHERE id=$1 RETURNING id`, [crisps]),
      [{ id: crisps }]);
    assert.deepEqual(await f.price(crisps), []);
  } finally { await f.db.close(); }
});
