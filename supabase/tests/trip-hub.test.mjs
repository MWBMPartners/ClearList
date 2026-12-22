// What a trip's hub stores (20261228100000_trip_hub; docs/clearlist-v2/ARCHITECTURE.md A11; contract
// android/docs/API_CONTRACT.md §18): a plan's cancel-by date, how many people go, and the draft of where to stay.
import assert from "node:assert/strict";
import test from "node:test";
import { GA, GE, groupsFixture, id, LE, O, Q, R, S, s1, s2, X } from "./groups-fixture.mjs";
import { baseDb, patch, sqlForPglite } from "./schema-fixture.mjs";

const TRIP_HUB = "20261228100000";
const DATE = "2027-05-01 18:00 Europe/Rome";
const DRAFT = JSON.stringify({ v: 1, id: id(901), bases: [{ id: "b1", name: "Hotel Uno" }] });

/** The groups world with Leo viewing Olive's trip R (Gene and Gail edit it) and its stop S. */
async function tripWorld(options) {
  const f = await groupsFixture(options);
  await f.db.exec(`INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ('${R}','${LE}','viewer','Leo')`);
  const plan = async itemID => (await f.row("list_items", itemID, "cancel_by")).cancel_by;
  const trip = () => f.row("grocery_lists", R, "travellers, stay_draft, project_budget_minor::int AS minor, project_budget_currency AS currency");
  return { ...f, plan, trip };
}
async function deleteAccount(f, user) {
  await f.db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,'apple_revoked')", [user.replace(/-/g, "").padEnd(64, "a"), user]);
  await f.service("SELECT public.clearlist_handover_shared_items($1)", [user]);
  await f.db.query("DELETE FROM auth.users WHERE id=$1", [user]);
}
const setPlan = (f, uid, itemID, value) => f.attempt(uid, "UPDATE list_items SET cancel_by=$1 WHERE id=$2 AND deleted_at IS NULL RETURNING id", [value, itemID]);
const setTrip = (f, uid, column, value, list = R) => f.attempt(uid, `UPDATE grocery_lists SET ${column}=$1 WHERE id=$2 AND deleted_at IS NULL RETURNING id`, [value, list]);
const wrote = r => { assert.ok(r.ok, r.message); return r.rows.length; };

test("the file adds three nullable columns with their checks, and no table, function, policy or grant", async () => {
  const before = await baseDb({ skip: [TRIP_HUB] }), after = await baseDb();
  const shape = async f => (await f.db.query(`
    SELECT 'c ' || table_name || '.' || column_name || ' ' || data_type || ' ' || is_nullable || ' ' || COALESCE(column_default, '') AS v FROM information_schema.columns WHERE table_schema = 'public'
    UNION ALL SELECT 'k ' || conrelid::regclass || ' ' || conname FROM pg_constraint WHERE connamespace = 'public'::regnamespace
    UNION ALL SELECT 'f ' || oid::regprocedure || ' ' || prosecdef || ' ' || COALESCE(proacl::text, '') FROM pg_proc WHERE pronamespace = 'public'::regnamespace
    UNION ALL SELECT 'p ' || tablename || ' ' || policyname || ' ' || COALESCE(qual, '') || COALESCE(with_check, '') FROM pg_policies WHERE schemaname = 'public'
    UNION ALL SELECT 'g ' || relname || ' ' || COALESCE(relacl::text, '') FROM pg_class WHERE relnamespace = 'public'::regnamespace
    UNION ALL SELECT 't ' || tgrelid::regclass || ' ' || tgname FROM pg_trigger WHERE NOT tgisinternal`)).rows.map(r => r.v);
  try {
    const old = new Set(await shape(before)), now = await shape(after);
    assert.deepEqual(now.filter(v => !old.has(v)).sort(), [
      "c grocery_lists.stay_draft text YES ", "c grocery_lists.travellers smallint YES ", "c list_items.cancel_by text YES ",
      "k grocery_lists grocery_lists_stay_draft_size", "k grocery_lists grocery_lists_travellers_range", "k list_items list_items_cancel_by_format"]);
    assert.equal(old.size + 6, new Set(now).size);
  } finally { await before.db.close(); await after.db.close(); }
});

test("bounds: only a cancel-by date as the apps write it, 1 to 99 people, and a draft within its size", async () => {
  const f = await tripWorld();
  try {
    for (const ok of [DATE, `${DATE} assumed`, "2027-05-01 Europe/Rome", "2027-05-01 UTC assumed", "2027-05-01 America/Argentina/Buenos_Aires", "2027-05-01 Etc/GMT+5", null])
      assert.equal(wrote(await setPlan(f, O, s1, ok)), 1, String(ok));
    for (const bad of ["", "2027-05-01", "tomorrow", "2027-05-01 18:00", `${DATE} guessed`, `${DATE}  assumed`, `${DATE}\n`, " " + DATE, "2027-05-01T18:00 Europe/Rome", `2027-05-01 ${"a".repeat(65)}`])
      assert.equal((await setPlan(f, O, s1, bad)).code, "23514", JSON.stringify(bad));
    for (const ok of [1, 99, null]) assert.equal(wrote(await setTrip(f, O, "travellers", ok)), 1);
    for (const bad of [0, -1, 100]) assert.equal((await setTrip(f, O, "travellers", bad)).code, "23514");
    for (const ok of ["{", "é".repeat(16000), null]) assert.equal(wrote(await setTrip(f, O, "stay_draft", ok)), 1);
    for (const bad of ["", "x".repeat(16001)]) assert.equal((await setTrip(f, O, "stay_draft", bad)).code, "23514");
    // The budget is the project's pair, on any list, never half of it.
    assert.equal(wrote(await f.attempt(O, "UPDATE grocery_lists SET project_budget_minor=120000, project_budget_currency='EUR' WHERE id=$1 RETURNING id", [R])), 1);
    assert.equal((await setTrip(f, O, "project_budget_currency", null)).code, "23514");
  } finally { await f.db.close(); }
});

test("everyone on the trip reads them; editors write them on any plan; a viewer, a stranger and someone removed don't", async () => {
  const f = await tripWorld();
  try {
    // Olive on Gene's plan, Gene on Olive's.
    assert.equal(wrote(await setPlan(f, O, s2, DATE)), 1);
    assert.equal(wrote(await setPlan(f, GE, s1, `${DATE} assumed`)), 1);
    assert.equal(wrote(await setTrip(f, GE, "travellers", 4)), 1);
    assert.equal(wrote(await setTrip(f, GA, "stay_draft", DRAFT)), 1);
    const read = async uid => [
      (await f.attempt(uid, "SELECT cancel_by FROM list_items WHERE id = ANY($1) ORDER BY id", [[s1, s2]])).rows?.map(r => r.cancel_by),
      (await f.attempt(uid, "SELECT travellers, stay_draft FROM grocery_lists WHERE id=$1", [R])).rows];
    const all = [[`${DATE} assumed`, DATE], [{ travellers: 4, stay_draft: DRAFT }]];
    for (const uid of [O, GA, GE, LE]) assert.deepEqual(await read(uid), all);
    assert.deepEqual(await read(X), [[], []]);
    const denied = async uid => {
      for (const r of [await setPlan(f, uid, s1, null), await setTrip(f, uid, "travellers", 9), await setTrip(f, uid, "stay_draft", null)])
        assert.ok(!r.ok || r.rows.length === 0, JSON.stringify(r));
      assert.deepEqual(await read(O), all);
    };
    for (const uid of [LE, X, null]) await denied(uid);
    // Gene is removed with changes still queued: none lands, and Gene reads nothing.
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, GE]);
    await denied(GE);
    assert.deepEqual(await read(GE), [[], []]);
  } finally { await f.db.close(); }
});

test("an older app edits a plan and a trip without losing what it doesn't know", async () => {
  const f = await tripWorld();
  try {
    await setPlan(f, O, s1, DATE);
    await f.db.query("UPDATE grocery_lists SET travellers=3, stay_draft=$2, project_budget_minor=5000, project_budget_currency='EUR' WHERE id=$1", [R, DRAFT]);
    // Its patch, its whole-row upsert, a tick and a cross-out, by the owner and by a member.
    for (const uid of [O, GE]) {
      assert.equal(wrote(await f.attempt(uid, "UPDATE list_items SET start_at='2027-05-03T09:00:00Z', booking_ref='NEWREF1' WHERE id=$1 AND deleted_at IS NULL RETURNING id", [s1])), 1);
      assert.equal(wrote(await f.attempt(uid, `INSERT INTO list_items(id,list_id,user_id,name,quantity,unit,category,is_checked,sort_order,source,notes,start_at,booking_ref)
        VALUES ($1,$2,$3,'Colosseum, early',1,'each','other',true,2,'manual','n','2027-05-03T09:00:00Z','NEWREF1')
        ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, is_checked=EXCLUDED.is_checked, notes=EXCLUDED.notes, start_at=EXCLUDED.start_at, booking_ref=EXCLUDED.booking_ref RETURNING id`, [s1, S, uid])), 1);
      assert.equal(await f.plan(s1), DATE);
      assert.equal(wrote(await f.attempt(uid, "UPDATE grocery_lists SET name='Italy again', event_place='Rome' WHERE id=$1 RETURNING id", [R])), 1);
      assert.deepEqual(await f.trip(), { travellers: 3, stay_draft: DRAFT, minor: 5000, currency: "EUR" });
    }
    assert.equal(wrote(await f.attempt(O, `INSERT INTO grocery_lists(id,user_id,name,emoji,list_type,accent_color_hex) VALUES ($1,$2,'Italy','🧳','general','#112233')
      ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, emoji=EXCLUDED.emoji, accent_color_hex=EXCLUDED.accent_color_hex RETURNING id`, [R, O])), 1);
    assert.deepEqual(await f.trip(), { travellers: 3, stay_draft: DRAFT, minor: 5000, currency: "EUR" });
  } finally { await f.db.close(); }
});

test("stale writes: other fields are left alone, the same value goes to the last writer whole, and a removed plan takes nothing", async () => {
  const f = await tripWorld();
  try {
    // Two phones, each sending only what it changed.
    await setPlan(f, O, s1, DATE);
    await f.attempt(GE, "UPDATE list_items SET start_at='2027-05-03T09:00:00Z' WHERE id=$1", [s1]);
    await setTrip(f, O, "travellers", 2);
    await setTrip(f, GE, "stay_draft", DRAFT);
    assert.equal(await f.plan(s1), DATE);
    assert.deepEqual([(await f.trip()).travellers, (await f.trip()).stay_draft], [2, DRAFT]);
    // The same value, the later one from a phone that was offline: one of the two, never a mix.
    await setPlan(f, GE, s1, "2027-04-20 America/New_York assumed");
    assert.equal(await f.plan(s1), "2027-04-20 America/New_York assumed");
    // Removed meanwhile: the late write touches no row and doesn't bring it back.
    await f.db.query("UPDATE list_items SET deleted_at=now() WHERE id=$1", [s1]);
    assert.equal(wrote(await setPlan(f, GE, s1, DATE)), 0);
    assert.ok((await f.row("list_items", s1, "deleted_at")).deleted_at);
    await f.db.query("UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [R]);
    const late = await setTrip(f, GE, "travellers", 8);
    assert.ok(!late.ok || late.rows.length === 0);
    assert.equal((await f.trip()).travellers, 2);
  } finally { await f.db.close(); }
});

test("List Rules: a member who can't add still edits a plan, and a refused addition keeps nothing on the trip", async () => {
  const f = await tripWorld();
  try {
    for (const list of [R, S]) await f.setRules(list, { membersAdd: false, membersTick: false, tickApproval: true, membersClear: false, membersDeleteOwn: false });
    assert.equal(wrote(await setPlan(f, GE, s1, DATE)), 1);
    const mine = id(951);
    await f.attempt(GE, "INSERT INTO list_items(id,list_id,user_id,name,cancel_by) VALUES ($1,$2,$3,'Dinner',$4)", [mine, S, GE, DATE]);
    const row = await f.row("list_items", mine, "removed_kind, deleted_at");
    assert.equal(row.removed_kind, "not_added");
    assert.ok(row.deleted_at);
    // An admin's addition carries it.
    assert.ok((await f.attempt(GA, "INSERT INTO list_items(id,list_id,user_id,name,cancel_by) VALUES ($1,$2,$3,'Lunch',$4)", [id(952), S, GA, DATE])).ok);
    assert.equal(await f.plan(id(952)), DATE);
  } finally { await f.db.close(); }
});

test("a packing list inside the trip is an ordinary list of type packing, with the trip's members", async () => {
  const f = await tripWorld();
  try {
    const packing = id(961);
    assert.ok((await f.attempt(O, `INSERT INTO grocery_lists(id,user_id,name,emoji,list_type,layout,parent_list_id,sort_order_in_parent,is_archived,archive_reason)
      VALUES ($1,$2,'Packing','🧳','packing','itinerary',$3,1,true,'In a trip')`, [packing, O, R])).ok);
    assert.deepEqual(await f.row("grocery_lists", packing, "list_type, layout, root_list_id"), { list_type: "packing", layout: "itinerary", root_list_id: R });
    assert.ok((await f.attempt(GE, "INSERT INTO list_items(list_id,user_id,name) VALUES ($1,$2,'Socks')", [packing, GE])).ok);
    assert.equal((await f.attempt(LE, "SELECT name FROM list_items WHERE list_id=$1", [packing])).rows.length, 1);
    assert.equal((await f.attempt(X, "SELECT name FROM list_items WHERE list_id=$1", [packing])).rows.length, 0);
  } finally { await f.db.close(); }
});

test("a finished trip's copy is a new personal trip: nothing of it touches the shared one, and sending it twice makes one", async () => {
  const f = await tripWorld();
  try {
    const root = id(971), stop = id(972), plan = id(973);
    const send = async () => {
      assert.ok((await f.attempt(GE, `INSERT INTO grocery_lists(id,user_id,name,emoji,layout) VALUES ($1,$2,'Italy','🧳','itinerary') ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name`, [root, GE])).ok);
      assert.ok((await f.attempt(GE, `INSERT INTO grocery_lists(id,user_id,name,layout,parent_list_id,sort_order_in_parent) VALUES ($1,$2,'Rome','itinerary',$3,0) ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name`, [stop, GE, root])).ok);
      assert.ok((await f.attempt(GE, `INSERT INTO list_items(id,list_id,user_id,name) VALUES ($1,$2,$3,'Colosseum') ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name`, [plan, stop, GE])).ok);
    };
    const shared = await f.row("grocery_lists", R);
    await send(); await send();
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM grocery_lists WHERE user_id=$1 AND layout='itinerary'", [GE])).rows[0].n, 2);
    for (const uid of [O, GA, LE]) assert.deepEqual((await f.attempt(uid, "SELECT id FROM grocery_lists WHERE id = ANY($1)", [[root, stop]])).rows, []);
    assert.deepEqual(await f.row("grocery_lists", R), shared);
  } finally { await f.db.close(); }
});

test("the account export has them, and deleting an account hands a shared trip over with them and takes a personal one", async () => {
  const f = await tripWorld();
  try {
    await setPlan(f, O, s1, DATE);
    await f.db.query("UPDATE grocery_lists SET travellers=3, stay_draft=$2 WHERE id=$1", [R, DRAFT]);
    await f.db.query("UPDATE grocery_lists SET layout='itinerary', travellers=1, stay_draft=$2 WHERE id=$1", [Q, DRAFT]);
    const { sections } = (await f.call(O, "clearlist_account_export", { p_limit: 1000 })).data;
    assert.deepEqual(sections.lists.filter(l => [R, Q].includes(l.id)).map(l => [l.travellers, l.stay_draft]).sort(), [[1, DRAFT], [3, DRAFT]]);
    assert.equal(sections.items.find(i => i.id === s1).cancel_by, DATE);
    await deleteAccount(f, O);
    assert.equal(await f.row("grocery_lists", Q), undefined);
    assert.deepEqual([(await f.trip()).travellers, (await f.trip()).stay_draft, await f.plan(s1)], [3, DRAFT, DATE]);
    assert.notEqual((await f.row("grocery_lists", R, "user_id")).user_id, O);
  } finally { await f.db.close(); }
});

test("upgrade: no row changes, running it again changes nothing, and it ends as a schema built from nothing", async () => {
  // 20270101100000 edits the same function after it, so it is left out on both sides.
  const f = await tripWorld({ skip: [TRIP_HUB, "20270101100000"] });
  try {
    const rows = async () => (await f.db.query("SELECT 'l' AS k, to_jsonb(x) AS r FROM grocery_lists x UNION ALL SELECT 'i', to_jsonb(x) FROM list_items x ORDER BY 1, 2")).rows;
    const scrub = async db => (await db.query("SELECT md5(pg_get_functiondef(oid)) AS d, proacl::text AS a FROM pg_proc WHERE proname='clearlist_scrub_items'")).rows;
    const before = await rows();
    // Without it the column is unknown, which is why an app sends it only for a plan that has one.
    assert.equal((await setPlan(f, O, s1, DATE)).code, "42703");
    await f.db.exec(sqlForPglite(patch(TRIP_HUB)));
    const strip = ({ k, r: { cancel_by, travellers, stay_draft, ...r } }) => { assert.ok(!cancel_by && !travellers && !stay_draft); return { k, r }; };
    const sorted = all => all.map(x => JSON.stringify(x)).sort();
    assert.deepEqual(sorted((await rows()).map(strip)), sorted(before.map(({ k, r }) => ({ k, r }))));
    await setPlan(f, O, s1, DATE);
    const once = [await rows(), await scrub(f.db)];
    await f.db.exec(sqlForPglite(patch(TRIP_HUB)));
    assert.deepEqual([await rows(), await scrub(f.db)], once);
    const fresh = await baseDb({ skip: ["20270101100000"] });
    try { assert.deepEqual(await scrub(f.db), await scrub(fresh.db)); } finally { await fresh.db.close(); }
    // A body this file doesn't recognise stops it.
    await f.db.exec("CREATE OR REPLACE FUNCTION public.clearlist_scrub_items(p_ids uuid[]) RETURNS integer LANGUAGE sql AS 'SELECT 0'");
    await assert.rejects(f.db.exec(sqlForPglite(patch(TRIP_HUB))), /clearlist_scrub_items has changed/);
  } finally { await f.db.close(); }
});
