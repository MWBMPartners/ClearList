import assert from "node:assert/strict";
import test from "node:test";
import { baseDb, patch, pendingPatches } from "./schema-fixture.mjs";
import { B, billFixture, editor, id, L, lS, other, owner, pending, R, S1, SB, stranger, T1, U, viewer, XR } from "./bills-fixture.mjs";
import { S2, XS } from "./trips-fixture.mjs";

// The seams between trips (20261107150000) and bills (20261107160000), fixed
// by 20261107160100: a list that holds bills or settlements stays in its tree
// (review S3); muting from a stop mutes the trip (S2); a bill shows only while
// its list and every list above it are live (S8).

const SEAMS = "20261107160100";
const TREE_COLUMNS = "layout, parent_list_id, root_list_id, sort_order_in_parent";
const shape = async (f, list) => f.row("grocery_lists", list, TREE_COLUMNS);
const tree = hint => e => e.code === "23514" && e.message.startsWith("clearlist_tree: ") && e.hint === hint;
/** The refusal the apps map: SQLSTATE 23514, the guard's message prefix, HINT has_bills. */
const hasBills = e => e.code === "23514" && e.message === "clearlist_tree: a list with bills can't change trips" && e.hint === "has_bills";
// Olive's second trip R2 ("Greece", shared with Sam only) with a stop G, and her personal trip P.
const R2 = id(600), G = id(602), P = id(601);
/** A sole-writer row of [list] with the given shape (the personal backup, a tree upload, the first share). */
const soleWriterRow = (f, list, name, parent, order = 0) => f.as(owner, `INSERT INTO grocery_lists(id,user_id,name,${TREE_COLUMNS})
  VALUES ($1,$2,$3,'itinerary',$4,$4,$5)
  ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, layout=EXCLUDED.layout, parent_list_id=EXCLUDED.parent_list_id,
    root_list_id=EXCLUDED.root_list_id, sort_order_in_parent=EXCLUDED.sort_order_in_parent`, [list, owner, name, parent, parent === null ? null : order]);

/**
 * The bills fixture, with Vera (a viewer of trip R) on the stop bill SB on T1: she claimed a Supplì, named a guest,
 * and owes Olive 4 EUR (a settlement on T1 tied to SB); and Olive's trips R2 and P.
 */
async function seeded() {
  const f = await billFixture();
  await f.db.query("INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(520), SB, viewer]);
  await f.db.query("INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'Gina (guest of Vera)')", [id(521), SB]);
  await f.claim(viewer, lS, id(520), U);
  await f.as(viewer, `INSERT INTO bill_settlements(id,list_id,bill_id,from_user_id,to_user_id,amount_minor,currency)
    VALUES ($1,$2,$3,$4,$5,400,'EUR')`, [id(530), T1, SB, viewer, owner]);
  await f.db.exec(`INSERT INTO grocery_lists(id,user_id,name,layout) VALUES ('${R2}','${owner}','Greece','itinerary'),('${P}','${owner}','Personal trip','itinerary');
    INSERT INTO grocery_lists(id,user_id,name,layout,parent_list_id,sort_order_in_parent,is_archived,archive_reason)
      VALUES ('${G}','${owner}','Athens','itinerary','${R2}',0,true,'In a trip');
    INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ('${R2}','${owner}','owner','Olive'),('${R2}','${stranger}','editor','Sam');`);
  /** What [uid] reads of T1's bills: bills, places, claims and settlements. */
  const sees = async uid => ({
    bills: (await f.as(uid, "SELECT id FROM bills WHERE list_id=$1", [T1])).map(r => r.id),
    people: (await f.as(uid, "SELECT name FROM bill_participants WHERE list_id=$1 ORDER BY name", [T1])).map(r => r.name),
    claims: (await f.as(uid, "SELECT parts FROM bill_claims WHERE list_id=$1", [T1])).length,
    settlements: (await f.as(uid, "SELECT id FROM bill_settlements WHERE list_id=$1", [T1])).length,
  });
  return { ...f, sees };
}
const TRIP_R_SEES = { bills: [SB], people: ["Gina (guest of Vera)", "Olive", "Vera"], claims: 1, settlements: 1 };
const NOTHING = { bills: [], people: [], claims: 0, settlements: 0 };

// ── S3: a list with bills stays in its tree ──────────────────────────────────

test("a stop with bills can't leave its trip: not to another trip, a personal one or the top level, by PATCH or upsert", async () => {
  const f = await seeded();
  try {
    const before = await shape(f, T1);
    const move = parent => f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [parent, T1]);
    // Under Olive's other shared trip, or a stop of it (a stale device's move, or "upload (it moves)").
    await assert.rejects(move(R2), hasBills);
    await assert.rejects(move(G), hasBills);
    // The owner's structure group, as the metadata journal PATCHes it.
    await assert.rejects(f.as(owner, `UPDATE grocery_lists SET layout='itinerary', parent_list_id=$1, root_list_id=$1, sort_order_in_parent=3
      WHERE id=$2`, [R2, T1]), hasBills);
    // Into her personal trip by a sole-writer upsert (the personal backup's stale shape, a tree upload).
    await assert.rejects(soleWriterRow(f, T1, "Trastevere", P), hasBills);
    // Out to the top level: moveStopOutOfSharedTrip's PATCH, the backup's four nulls, and the bare column.
    await assert.rejects(f.as(owner, `UPDATE grocery_lists SET layout='itinerary', parent_list_id=NULL, root_list_id=NULL,
      sort_order_in_parent=NULL WHERE id=$1`, [T1]), hasBills);
    await assert.rejects(soleWriterRow(f, T1, "Trastevere", null), hasBills);
    await assert.rejects(move(null), hasBills);
    // Nothing moved: trip R's people keep the bill, and trip R2's never see it or join it.
    assert.deepEqual(await shape(f, T1), before);
    assert.deepEqual(await f.sees(viewer), TRIP_R_SEES);
    assert.deepEqual(await f.sees(stranger), NOTHING);
    await assert.rejects(f.as(stranger, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(540), SB, stranger]), f.refusal("42501"));
    await f.claim(viewer, lS, id(520), 0);
    // Within its tree it moves freely: under the other stop, under the trip itself, and back.
    for (const [parent, order] of [[S2, 0], [R, 5], [S1, 0]]) {
      await f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1, sort_order_in_parent=$2 WHERE id=$3", [parent, order, T1]);
      assert.deepEqual(await shape(f, T1), { layout: "itinerary", parent_list_id: parent, root_list_id: R, sort_order_in_parent: order }, parent);
      assert.deepEqual((await f.sees(viewer)).bills, [SB], parent);
    }
    // An editor's stale shape is still kept, not refused (only the owner shapes a tree).
    assert.deepEqual(await f.as(editor, "UPDATE grocery_lists SET parent_list_id=NULL, root_list_id=NULL WHERE id=$1 RETURNING id", [T1]), [{ id: T1 }]);
    assert.deepEqual(await shape(f, T1), before);
  } finally { await f.db.close(); }
});

test("any bill or settlement row pins its list, live or soft-deleted; a list with neither moves as before", async () => {
  const f = await seeded();
  try {
    const out = list => f.as(owner, "UPDATE grocery_lists SET parent_list_id=NULL WHERE id=$1", [list]);
    // A deleted bill's rows are still read by the trip's members (its tombstone, people, guest and claims): it pins T1
    // on its own (Vera's settlement on T1 is removed first, so only the deleted bill names it).
    await f.service("DELETE FROM bill_settlements WHERE id=$1", [id(530)]);
    await f.as(owner, "UPDATE bills SET deleted_at=now() WHERE id=$1", [SB]);
    assert.deepEqual(await f.sees(viewer), { ...TRIP_R_SEES, settlements: 0 });
    assert.notEqual((await f.as(viewer, "SELECT deleted_at FROM bills WHERE id=$1", [SB]))[0].deleted_at, null);
    await assert.rejects(out(T1), hasBills);
    await assert.rejects(f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [R2, T1]), hasBills);
    assert.equal((await shape(f, T1)).root_list_id, R);
    // S2 has neither: it goes to the other trip and back, and out to the top level.
    await f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [R2, S2]);
    assert.equal((await shape(f, S2)).root_list_id, R2);
    await f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [R, S2]);
    assert.equal((await shape(f, S2)).root_list_id, R);
    // A settlement alone (no bill) names two of the trip's people: it pins S2 too, deleted or not.
    await f.as(viewer, `INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency)
      VALUES ($1,$2,$3,$4,250,'EUR')`, [id(531), S2, viewer, editor]);
    await assert.rejects(out(S2), hasBills);
    await f.as(viewer, "UPDATE bill_settlements SET deleted_at=now() WHERE id=$1", [id(531)]);
    await assert.rejects(out(S2), hasBills);
    assert.equal((await shape(f, S2)).root_list_id, R);
    // Once no row names the list (only the service role hard-deletes), it moves.
    await f.service("DELETE FROM bill_settlements WHERE id=$1", [id(531)]);
    await out(S2);
    assert.deepEqual(await shape(f, S2), { layout: "itinerary", parent_list_id: null, root_list_id: null, sort_order_in_parent: null });
    await f.service("DELETE FROM bills WHERE list_id=$1", [XS]);
    await f.as(other, "UPDATE grocery_lists SET parent_list_id=NULL WHERE id=$1", [XS]);
    assert.equal((await shape(f, XS)).parent_list_id, null);
  } finally { await f.db.close(); }
});

test("a top-level list with bills can't be pulled into a trip; Make This a Trip and Turn Back into a List keep the tree and its bills", async () => {
  const f = await seeded();
  try {
    // Make This a Trip on the shared dinner list: a layout PATCH, its own root, its bills still everyone's.
    await f.as(owner, "UPDATE grocery_lists SET layout='itinerary' WHERE id=$1", [L]);
    assert.deepEqual(await shape(f, L), { layout: "itinerary", parent_list_id: null, root_list_id: null, sort_order_in_parent: null });
    assert.ok((await f.as(viewer, "SELECT id FROM bills WHERE list_id=$1", [L])).some(r => r.id === B));
    // While shared it can't become a stop at all (the guard's 'shared', as before).
    await assert.rejects(f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [R, L]), tree("shared"));
    // Stop Sharing leaves its row orphaned with its bills (the app re-identifies its copy); the row can't join a trip.
    await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1", [L]);
    await assert.rejects(f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [R, L]), hasBills);
    await assert.rejects(soleWriterRow(f, L, "Dinner club", P), hasBills);
    assert.equal((await shape(f, L)).parent_list_id, null);
    // Turn Back into a List: a trip with a bill on its root and on deleted stops becomes a list, which stays its own root.
    await f.as(editor, "INSERT INTO bills(id,list_id,currency,merchant) VALUES ($1,$2,'EUR','Autogrill')", [id(550), R]);
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE parent_list_id=$1", [R]);
    await f.as(owner, "UPDATE grocery_lists SET layout=NULL WHERE id=$1", [R]);
    assert.deepEqual(await shape(f, R), { layout: null, parent_list_id: null, root_list_id: null, sort_order_in_parent: null });
    assert.deepEqual((await f.as(viewer, "SELECT id FROM bills WHERE list_id = ANY($1) ORDER BY id", [[R, S1, T1]])).map(r => r.id), [id(550)]);
    assert.deepEqual(await shape(f, T1), { layout: "itinerary", parent_list_id: S1, root_list_id: R, sort_order_in_parent: 0 });
  } finally { await f.db.close(); }
});

test("upserts that keep a stop where it is pass, and re-identified copies are new rows that go anywhere", async () => {
  const f = await seeded();
  try {
    // A tree upload's or the first share's sole-writer rows for the whole tree, parents first, where they already are:
    // the INSERT pass sees a proposed row and the UPDATE pass no move, so the stop with bills isn't refused.
    await f.as(owner, `INSERT INTO grocery_lists(id,user_id,name,${TREE_COLUMNS}) VALUES
        ($1,$5,'Italy','itinerary',NULL,NULL,NULL),($2,$5,'Rome','itinerary',$1,$1,0),($3,$5,'Florence','itinerary',$1,$1,1),
        ($4,$5,'Trastevere','itinerary',$2,$1,0)
      ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, layout=EXCLUDED.layout, parent_list_id=EXCLUDED.parent_list_id,
        root_list_id=EXCLUDED.root_list_id, sort_order_in_parent=EXCLUDED.sort_order_in_parent`, [R, S1, S2, T1, owner]);
    await soleWriterRow(f, T1, "Trastevere!", S1);
    assert.deepEqual(await f.row("grocery_lists", T1, `name, ${TREE_COLUMNS}`),
      { name: "Trastevere!", layout: "itinerary", parent_list_id: S1, root_list_id: R, sort_order_in_parent: 0 });
    // Stop Sharing, a detach and a re-adoption give the copy new ids: its rows are new, with no bills, and go anywhere.
    const T1b = id(610), S1b = id(611);
    await soleWriterRow(f, S1b, "Rome", P);
    await soleWriterRow(f, T1b, "Trastevere", S1b);
    await soleWriterRow(f, T1b, "Trastevere", null);
    assert.equal((await shape(f, T1b)).parent_list_id, null);
    // The old row keeps its tree and its bill.
    assert.equal((await shape(f, T1)).root_list_id, R);
    assert.deepEqual(await f.sees(viewer), TRIP_R_SEES);
  } finally { await f.db.close(); }
});

// ── S2: muting from a stop mutes the trip ───────────────────────────────────

test("muting from a stop mutes the trip; non-members, unknown lists and accounts being deleted get what they did", async () => {
  const f = await seeded();
  try {
    const mute = (uid, list, muted) => f.as(uid, "SELECT clearlist_set_list_muted($1,$2) AS r", [list, muted]).then(rows => rows[0].r);
    const muted = async (list, uid) => (await f.db.query("SELECT alerts_muted FROM list_shares WHERE list_id=$1 AND user_id=$2", [list, uid])).rows[0].alerts_muted;
    const shares = async () => (await f.db.query("SELECT list_id, user_id, alerts_muted FROM list_shares ORDER BY list_id, user_id")).rows;
    // Vera mutes trip R from its sub-stop, unmutes it from a stop, mutes it from the root.
    assert.equal(await mute(viewer, T1, true), true);
    assert.equal(await muted(R, viewer), true);
    assert.equal(await mute(viewer, S1, false), true);
    assert.equal(await muted(R, viewer), false);
    assert.equal(await mute(viewer, R, true), true);
    assert.equal(await muted(R, viewer), true);
    // The owner too (her row is on the root), and Xavi from his own stop.
    assert.equal(await mute(owner, T1, true), true);
    assert.equal(await muted(R, owner), true);
    assert.equal(await mute(other, XS, true), true);
    assert.equal(await muted(XR, other), true);
    // A plain shared list is its own root, as before.
    assert.equal(await mute(viewer, L, true), true);
    assert.equal(await muted(L, viewer), true);
    // Someone not on the trip, by a stop or the root, and an id that isn't a list: false, and no row changes.
    const before = await shares();
    for (const [uid, list] of [[stranger, T1], [stranger, R], [other, T1], [other, S1], [viewer, G], [stranger, id(999)], [viewer, id(999)]]) {
      assert.equal(await mute(uid, list, true), false, `${uid} ${list}`);
    }
    assert.deepEqual(await shares(), before);
    // The existing refusals are unchanged.
    await assert.rejects(mute(pending, T1, true), f.refusal("42501", "Account unavailable"));
    await assert.rejects(mute(viewer, null, true), f.refusal("22023", "Invalid mute"));
    await assert.rejects(mute(viewer, T1, null), f.refusal("22023", "Invalid mute"));
    // What it's for: a stop's bill alert skips Vera once she muted from the stop.
    await mute(viewer, T1, false);
    await f.as(viewer, "SELECT clearlist_register_push_device($1,'production')", ["c".repeat(64)]);
    await f.as(editor, "SELECT clearlist_register_push_device($1,'production')", ["b".repeat(64)]);
    await f.as(editor, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(560), SB, editor]);
    assert.equal(await mute(viewer, T1, true), true);
    const sent = (await f.service("SELECT clearlist_prepare_bill_notification($1,$2,$3) AS r", [T1, SB, owner]))[0].r;
    assert.equal(sent.status, "send");
    assert.deepEqual(sent.batches.flatMap(b => b.devices.map(d => d.token)), ["b".repeat(64)]);
  } finally { await f.db.close(); }
});

// ── S8: every list above a bill's list must be live ─────────────────────────

test("a sub-stop restored under a still-deleted stop shows no bills until its stop is back", async () => {
  const f = await seeded();
  try {
    const role = async uid => (await f.service("SELECT clearlist_bill_list_role($1,$2) AS r", [T1, uid]))[0].r;
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [S1]);
    assert.deepEqual(await f.sees(viewer), NOTHING);
    // A hand-made PATCH restores T1 alone (no app restores a list): its bills stay hidden from everyone, Olive included.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=NULL WHERE id=$1", [T1]);
    assert.equal((await f.row("grocery_lists", T1, "deleted_at")).deleted_at, null);
    for (const uid of [owner, editor, viewer]) {
      assert.deepEqual(await f.sees(uid), NOTHING, uid);
      assert.equal(await role(uid), null, uid);
    }
    // Nobody writes to them either, and the bill isn't announced.
    await assert.rejects(f.claim(viewer, lS, id(520), 0), f.refusal("42501"));
    await assert.rejects(f.as(editor, "INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'EUR')", [id(570), T1]), f.refusal("42501"));
    assert.deepEqual(await f.as(owner, "UPDATE bills SET merchant='x' WHERE id=$1 RETURNING id", [SB]), []);
    assert.deepEqual((await f.service("SELECT clearlist_prepare_bill_notification($1,$2,$3) AS r", [T1, SB, owner]))[0].r, { status: "forbidden" });
    // Once its stop is back, so are its bills.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=NULL WHERE id=$1", [S1]);
    assert.deepEqual(await f.sees(viewer), TRIP_R_SEES);
    assert.deepEqual([await role(owner), await role(viewer), await role(stranger)], ["owner", "viewer", null]);
    // A stop under its live trip, and a list outside any tree, answer as before.
    assert.equal((await f.service("SELECT clearlist_bill_list_role($1,$2) AS r", [S1, editor]))[0].r, "editor");
    assert.equal((await f.service("SELECT clearlist_bill_list_role($1,$2) AS r", [L, viewer]))[0].r, "viewer");
  } finally { await f.db.close(); }
});

// ── What the file changes ────────────────────────────────────────────────────

test("the file replaces three function bodies, keeping their signatures, security, settings and grants, and changes nothing else", async () => {
  // The schema just before this file, then this file alone, with function bodies checked (production's default).
  const { db } = await baseDb({ skip: pendingPatches.filter(p => p.version >= SEAMS).map(p => p.version) });
  try {
    const catalog = async () => new Set((await db.query(`
      SELECT 'fn:' || p.oid::regprocedure::text || ':' || p.prosecdef || ':' || p.provolatile::text || ':' || p.proowner::regrole::text || ':'
        || COALESCE(p.proconfig::text, '') || ':' || COALESCE(p.proacl::text, '') AS k FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace
      UNION ALL SELECT 'col:' || table_name || ':' || column_name || ':' || data_type FROM information_schema.columns WHERE table_schema = 'public'
      UNION ALL SELECT 'con:' || conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint
        WHERE connamespace = 'public'::regnamespace AND conrelid <> 0
      UNION ALL SELECT 'trg:' || tgrelid::regclass::text || ':' || pg_get_triggerdef(oid) FROM pg_trigger WHERE NOT tgisinternal
      UNION ALL SELECT 'pol:' || tablename || ':' || policyname || ':' || permissive || ':' || roles::text || ':' || cmd || ':'
        || COALESCE(qual, '') || ':' || COALESCE(with_check, '') FROM pg_policies WHERE schemaname = 'public'
      UNION ALL SELECT 'grant:' || table_name || ':' || grantee || ':' || privilege_type FROM information_schema.role_table_grants WHERE table_schema = 'public'
      UNION ALL SELECT 'idx:' || indexdef FROM pg_indexes WHERE schemaname = 'public'`)).rows.map(r => r.k));
    const bodies = async () => Object.fromEntries((await db.query(
      "SELECT p.oid::regprocedure::text AS fn, md5(p.prosrc) AS h FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace")).rows.map(r => [r.fn, r.h]));
    const before = await catalog(), beforeBodies = await bodies();
    assert.equal(before.has('fn:grocery_lists_tree_guard():true:v:postgres:{"search_path=\\"\\""}:{postgres=X/postgres,service_role=X/postgres}'), true);
    await db.exec("SET check_function_bodies = on");
    await db.exec(patch(SEAMS));
    assert.deepEqual([...await catalog()].sort(), [...before].sort());
    const afterBodies = await bodies();
    assert.deepEqual(Object.keys(afterBodies).filter(fn => afterBodies[fn] !== beforeBodies[fn]).sort(),
      ["clearlist_bill_list_role(uuid,uuid)", "clearlist_set_list_muted(uuid,boolean)", "grocery_lists_tree_guard()"]);
    // Applying it again is harmless (each statement replaces a body).
    await db.exec(patch(SEAMS));
    assert.deepEqual(await bodies(), afterBodies);
  } finally { await db.close(); }
});
