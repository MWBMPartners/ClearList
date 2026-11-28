import assert from "node:assert/strict";
import test from "node:test";
import { alice, bob, carol, id, list, pending, sharedList } from "./scan-fixture.mjs";
import { baseDb, patch, pendingPatches } from "./schema-fixture.mjs";

// Places and date ranges on lists (20261107140000) against the recovered live
// schema and every pending migration: the grocery_lists.event_end_at and place_*
// columns with their CHECKs, and the trigger that drops an end before the start
// and a place event_place no longer names (rather than refusing the write), for
// every app version.

const PLACES = "20261107140000";
const dave = id(5);   // on nobody's list
const start = "2026-11-20T09:00:00Z", end = "2026-11-27T09:00:00Z";
const COLUMNS = ["place_name", "place_address", "place_lat", "place_lng", "place_maps_id", "place_tz"];
const sagrada = { place_name: "Sagrada Família", place_address: "Carrer de Mallorca, 401, Barcelona, Spain",
  place_lat: 41.403629, place_lng: 2.174356, place_maps_id: "I6FD7682FD36BB3BE", place_tz: "Europe/Madrid" };
const noPlace = Object.fromEntries(COLUMNS.map(c => [c, null]));

async function fixture() {
  const f = await sharedList();
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ('${dave}','dave@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) VALUES ('${dave}','Dave','dave@example.test');`);
  /** The apps' place-group PATCH: event_place and all six place columns together. */
  const setPlace = (uid, place, text = place.place_name, listID = list) => f.as(uid,
    `UPDATE grocery_lists SET event_place=$1, place_name=$2, place_address=$3, place_lat=$4, place_lng=$5, place_maps_id=$6, place_tz=$7
     WHERE id=$8 RETURNING id`, [text, ...COLUMNS.map(c => place[c] ?? null), listID]);
  /** The stored event, with times as ISO strings. */
  const event = async (listID = list) => {
    const r = (await f.db.query(`SELECT event_at, event_end_at, event_place, ${COLUMNS.join(", ")}, updated_at, last_modified_by
      FROM grocery_lists WHERE id=$1`, [listID])).rows[0];
    return { ...r, event_at: r.event_at?.toISOString() ?? null, event_end_at: r.event_end_at?.toISOString() ?? null };
  };
  const place = async (listID = list) => {
    const e = await event(listID);
    return Object.fromEntries(COLUMNS.map(c => [c, e[c]]));
  };
  const dates = async (listID = list) => { const e = await event(listID); return [e.event_at, e.event_end_at]; };
  return { ...f, setPlace, event, place, dates };
}
const iso = t => new Date(t).toISOString();

test("place CHECKs", async () => {
  const f = await fixture();
  const refused = (place, constraint, why, text) => assert.rejects(f.setPlace(bob, place, text), new RegExp(constraint), why);
  try {
    // A full valid place and an all-null place are accepted.
    assert.deepEqual(await f.setPlace(bob, sagrada), [{ id: list }]);
    assert.deepEqual(await f.place(), sagrada);
    await f.setPlace(bob, noPlace, null);
    assert.deepEqual(await f.place(), noPlace);
    // Only a name and coordinates are required; the edges of every range are in.
    for (const p of [{ place_name: "Somewhere", place_lat: 0, place_lng: 0 },
      { place_name: "North Pole", place_lat: 90, place_lng: 180 }, { place_name: "South", place_lat: -90, place_lng: -180 },
      { place_name: "é".repeat(200), place_lat: -0.000001, place_lng: 1e-6, place_address: "a".repeat(500) },
      { place_name: "😀".repeat(200), place_lat: 1, place_lng: 1, place_address: "😀".repeat(500), place_maps_id: "!".repeat(100) + "~".repeat(100) }]) {
      assert.deepEqual(await f.setPlace(bob, p), [{ id: list }], p.place_name.slice(0, 10));
      assert.deepEqual(await f.place(), { ...noPlace, ...p }, p.place_name.slice(0, 10));
    }
    for (const tz of ["Europe/London", "UTC", "America/Argentina/Buenos_Aires", "Etc/GMT+10", "Etc/GMT-14", "America/Port-au-Prince",
      "A" + "b".repeat(63)]) {
      await f.setPlace(bob, { ...sagrada, place_tz: tz });
      assert.equal((await f.place()).place_tz, tz);
    }

    // Coordinates: finite and in range.
    for (const [lat, lng] of [[90.0000001, 0], [-91, 0], [0, 181], [0, -180.0000001], [Number.NaN, 0], [Number.POSITIVE_INFINITY, 0],
      [Number.NEGATIVE_INFINITY, 0], [0, Number.NaN], [0, Number.POSITIVE_INFINITY]]) {
      await refused({ ...sagrada, place_lat: lat, place_lng: lng }, `grocery_lists_place_${Number.isFinite(lat) && Math.abs(lat) <= 90 ? "lng" : "lat"}_range`, `${lat},${lng}`);
    }
    // A place is a name and both coordinates, or nothing.
    await refused({ place_name: "No coordinates" }, "grocery_lists_place_complete", "a name without coordinates");
    await refused({ place_name: "No longitude", place_lat: 1 }, "grocery_lists_place_complete", "no longitude");
    await refused({ place_name: "No latitude", place_lng: 1 }, "grocery_lists_place_complete", "no latitude");
    await refused({ place_lat: 1, place_lng: 1 }, "grocery_lists_place_complete", "coordinates without a name", null);
    await refused({ place_lat: 1, place_lng: 1 }, "grocery_lists_place_complete", "coordinates without a name, with text", "Somewhere");
    for (const part of ["place_address", "place_maps_id", "place_tz"]) {
      await refused({ [part]: { place_address: "1 High St", place_maps_id: "I1", place_tz: "Europe/London" }[part] },
        "grocery_lists_place_complete", `${part} without a place`, "Somewhere");
    }
    // Text bounds, in code points: event_place's own bound (200) refuses a
    // 201-character name first; an empty name or address is refused.
    await refused({ ...sagrada, place_name: "é".repeat(201) }, "grocery_lists_(event_place|place_name)_length", "201-character name");
    await refused({ ...sagrada, place_name: "" }, "grocery_lists_place_name_length", "empty name");
    await refused({ ...sagrada, place_address: "a".repeat(501) }, "grocery_lists_place_address_length", "501-character address");
    await refused({ ...sagrada, place_address: "😀".repeat(501) }, "grocery_lists_place_address_length", "501 emoji");
    await refused({ ...sagrada, place_address: "" }, "grocery_lists_place_address_length", "empty address");
    // Apple Maps IDs: 1-200 printable ASCII characters, nothing else.
    for (const mapsID of ["", "I6FD 7682", "Ié", "I\u00a0", "I\t", "I\n", "x".repeat(201), "I\u007f"]) {
      await refused({ ...sagrada, place_maps_id: mapsID }, "grocery_lists_place_maps_id_format", JSON.stringify(mapsID));
    }
    // Time zones: an IANA-shaped name of at most 64 characters.
    for (const tz of ["Europe/London/X/Y", "../etc", "/London", "Europe/", "Europe London", "Europe//London", "1Europe/London", "",
      "Europe/Lon.don", "Europe/London\n", "A" + "b".repeat(64), "Europe/Zürich"]) {
      await refused({ ...sagrada, place_tz: tz }, "grocery_lists_place_tz_format", JSON.stringify(tz));
    }
    // Inserts are checked the same way.
    await assert.rejects(f.as(alice, `INSERT INTO grocery_lists(id,user_id,name,event_place,place_name,place_lat,place_lng)
      VALUES($1,$2,'Trip','Far','Far',91,0)`, [id(11), alice]), /grocery_lists_place_lat_range/);
    // Nothing above was stored.
    assert.equal((await f.place()).place_tz, "A" + "b".repeat(63));

    // The checks hold even for a writer that gets past the trigger.
    await f.db.exec("ALTER TABLE grocery_lists DISABLE TRIGGER grocery_lists_event_consistency");
    await assert.rejects(f.db.query("UPDATE grocery_lists SET event_place=NULL, place_name=$1 WHERE id=$2", ["n".repeat(201), list]),
      /grocery_lists_place_name_length/);
    await assert.rejects(f.db.query("UPDATE grocery_lists SET place_name=NULL WHERE id=$1", [list]), /grocery_lists_place_complete/);
    await f.db.exec("ALTER TABLE grocery_lists ENABLE TRIGGER grocery_lists_event_consistency");
  } finally { await f.db.close(); }
});

test("the end is dropped without a start or before it", async () => {
  const f = await fixture();
  const patch = (uid, sets, params, listID = list) => f.as(uid, `UPDATE grocery_lists SET ${sets} WHERE id=$${params.length + 1} RETURNING id`, [...params, listID]);
  try {
    // On insert (a new app's first share, or a backup row).
    const insert = (listID, at, endAt) => f.as(alice, "INSERT INTO grocery_lists(id,user_id,name,event_at,event_end_at) VALUES($1,$2,'Trip',$3,$4)",
      [listID, alice, at, endAt]);
    await insert(id(11), null, end);
    await insert(id(12), end, start);
    await insert(id(13), start, start);
    await insert(id(14), start, end);
    assert.deepEqual([await f.dates(id(11)), await f.dates(id(12)), await f.dates(id(13)), await f.dates(id(14))],
      [[null, null], [iso(end), null], [iso(start), iso(start)], [iso(start), iso(end)]]);

    // On update: an end alone, with no start, is dropped (and the write still
    // bumps the row, so the sender's next pull brings the server's value).
    const before = await f.event();
    assert.deepEqual(await patch(bob, "event_end_at=$1", [end]), [{ id: list }]);
    const after = await f.event();
    assert.deepEqual([after.event_at, after.event_end_at], [null, null]);
    assert.ok(after.updated_at > before.updated_at);
    assert.equal(after.last_modified_by, bob);
    // The dates group together: kept when the end isn't before the start.
    await patch(bob, "event_at=$1, event_end_at=$2", [start, end]);
    assert.deepEqual(await f.dates(), [iso(start), iso(end)]);
    await patch(bob, "event_at=$1, event_end_at=$2", [end, start]);
    assert.deepEqual(await f.dates(), [iso(end), null]);
    await patch(bob, "event_at=$1, event_end_at=$2", [start, start]);
    assert.deepEqual(await f.dates(), [iso(start), iso(start)]);
    await patch(bob, "event_end_at=$1", ["2026-11-20T08:59:59Z"]);
    assert.deepEqual(await f.dates(), [iso(start), null]);
    await patch(bob, "event_end_at=$1", [end]);
    assert.deepEqual(await f.dates(), [iso(start), iso(end)]);

    // An older app moves the start (event_at alone): past the end drops it,
    // before the end keeps it.
    await patch(alice, "event_at=$1", ["2026-11-21T09:00:00Z"]);
    assert.deepEqual(await f.dates(), ["2026-11-21T09:00:00.000Z", iso(end)]);
    await patch(alice, "event_at=$1", ["2026-11-28T09:00:00Z"]);
    assert.deepEqual(await f.dates(), ["2026-11-28T09:00:00.000Z", null]);
    // An older app's Remove Event Details (event_at and event_place cleared) drops the end and the place.
    await patch(bob, "event_at=$1, event_end_at=$2", [start, end]);
    await f.setPlace(bob, sagrada);
    await patch(alice, "event_at=NULL, event_place=NULL", []);
    assert.deepEqual(await f.dates(), [null, null]);
    assert.deepEqual(await f.place(), noPlace);
    // Clearing the end sends an explicit null.
    await patch(bob, "event_at=$1, event_end_at=$2", [start, end]);
    await patch(bob, "event_end_at=NULL", []);
    assert.deepEqual(await f.dates(), [iso(start), null]);
    // Writes that name no event column leave the dates alone, as does a tombstone.
    await patch(bob, "event_end_at=$1", [end]);
    await patch(bob, "name='Barcelona', emoji='🏖️', budget=200", []);
    await patch(alice, "deleted_at=now()", []);
    assert.deepEqual(await f.dates(), [iso(start), iso(end)]);
  } finally { await f.db.close(); }
});

test("an end more than 366 days after the start is dropped, and infinite dates are refused (20261107140100)", async () => {
  const f = await fixture();
  const patch = (sets, params) => f.as(bob, `UPDATE grocery_lists SET ${sets} WHERE id=$${params.length + 1} RETURNING id`, [...params, list]);
  try {
    // 366 days is the longest span kept; a second more drops the end (dropped, not refused, like an end before the start).
    await patch("event_at=$1, event_end_at=$2", [start, "2027-11-21T09:00:00Z"]);
    assert.deepEqual(await f.dates(), [iso(start), "2027-11-21T09:00:00.000Z"]);
    assert.deepEqual(await patch("event_at=$1, event_end_at=$2", [start, "2027-11-21T09:00:01Z"]), [{ id: list }]);
    assert.deepEqual(await f.dates(), [iso(start), null]);
    // An older app moving the start back past the span drops the end too.
    await patch("event_at=$1, event_end_at=$2", [start, end]);
    await f.as(alice, "UPDATE grocery_lists SET event_at=$1 WHERE id=$2", ["2025-11-20T09:00:00Z", list]);
    assert.deepEqual(await f.dates(), ["2025-11-20T09:00:00.000Z", null]);
    // On insert too.
    await f.as(alice, "INSERT INTO grocery_lists(id,user_id,name,event_at,event_end_at) VALUES($1,$2,'Long',$3,$4)",
      [id(21), alice, start, "2028-01-01T00:00:00Z"]);
    assert.deepEqual(await f.dates(id(21)), [iso(start), null]);
    // Infinite ends are dropped by the trigger (no app can parse them); infinite starts are refused.
    for (const value of ["infinity", "-infinity"]) {
      await patch("event_at=$1, event_end_at=$2::timestamptz", [start, value]);
      assert.deepEqual(await f.dates(), [iso(start), null], value);
      await assert.rejects(patch("event_at=$1::timestamptz", [value]), /grocery_lists_event_at_finite/, value);
      await assert.rejects(f.as(alice, "INSERT INTO grocery_lists(id,user_id,name,event_at) VALUES($1,$2,'Never',$3::timestamptz)", [id(22), alice, value]),
        /grocery_lists_event_at_finite/, value);
    }
    // The end's CHECK holds for a writer that gets past the trigger.
    await f.db.exec("ALTER TABLE grocery_lists DISABLE TRIGGER grocery_lists_event_consistency");
    await assert.rejects(f.db.query("UPDATE grocery_lists SET event_end_at='infinity' WHERE id=$1", [list]), /grocery_lists_event_end_at_finite/);
    await f.db.exec("ALTER TABLE grocery_lists ENABLE TRIGGER grocery_lists_event_consistency");
    // event_at's CHECK is NOT VALID (existing rows aren't rescanned; ROLLOUT.md's pre-check counts them), and the
    // end's is validated.
    assert.deepEqual((await f.db.query(`SELECT conname, convalidated FROM pg_constraint
      WHERE conname IN ('grocery_lists_event_at_finite', 'grocery_lists_event_end_at_finite') ORDER BY conname`)).rows,
    [{ conname: "grocery_lists_event_at_finite", convalidated: false }, { conname: "grocery_lists_event_end_at_finite", convalidated: true }]);
  } finally { await f.db.close(); }
});

test("an older app's text edit drops the place", async () => {
  const f = await fixture();
  try {
    // A PATCH of event_place alone (an older build's edit) clears all six columns.
    await f.setPlace(bob, sagrada);
    await f.as(alice, "UPDATE grocery_lists SET event_place='Sagrada Familia, Barcelona' WHERE id=$1", [list]);
    assert.deepEqual([(await f.event()).event_place, await f.place()], ["Sagrada Familia, Barcelona", noPlace]);
    // ...and so does clearing the text.
    await f.setPlace(bob, sagrada);
    await f.as(alice, "UPDATE grocery_lists SET event_place=NULL WHERE id=$1", [list]);
    assert.deepEqual(await f.place(), noPlace);

    // A merge-duplicates upsert (an older build's full row) without event_place
    // keeps the place; one that sends the same text keeps it; one that changes it drops it.
    const upsert = (uid, columns, values) => f.as(uid, `INSERT INTO grocery_lists(id,user_id,name,${columns.join(",")})
      VALUES($1,$2,$3${columns.map((_, i) => `,$${i + 4}`).join("")})
      ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name${columns.map(c => `,${c}=EXCLUDED.${c}`).join("")}`, [list, alice, "Party", ...values]);
    await f.setPlace(bob, sagrada);
    await upsert(alice, ["emoji", "accent_color_hex"], ["🎉", "#FF9500"]);
    assert.deepEqual(await f.place(), sagrada);
    await upsert(alice, ["event_at", "event_place"], [start, sagrada.place_name]);
    assert.deepEqual(await f.place(), sagrada);
    await upsert(alice, ["event_at", "event_place"], [start, "Barcelona"]);
    assert.deepEqual([(await f.event()).event_place, await f.place()], ["Barcelona", noPlace]);
    // A new app's full row carries the whole place group, so it keeps it.
    await upsert(alice, ["event_place", ...COLUMNS], [sagrada.place_name, ...COLUMNS.map(c => sagrada[c])]);
    assert.deepEqual(await f.place(), sagrada);

    // A consistent PATCH of all seven keeps them; a place whose name the text
    // doesn't give is dropped, not refused.
    const parc = { place_name: "Park Güell", place_address: null, place_lat: 41.414495, place_lng: 2.152695, place_maps_id: null, place_tz: "Europe/Madrid" };
    assert.deepEqual(await f.setPlace(bob, parc), [{ id: list }]);
    assert.deepEqual(await f.place(), parc);
    assert.deepEqual(await f.setPlace(bob, sagrada, "Somewhere else"), [{ id: list }]);
    assert.deepEqual([(await f.event()).event_place, await f.place()], ["Somewhere else", noPlace]);
    // A place sent without the text keeps it only while the stored text names it.
    await f.as(bob, `UPDATE grocery_lists SET ${COLUMNS.map((c, i) => `${c}=$${i + 1}`).join(", ")} WHERE id=$7`, [...COLUMNS.map(c => sagrada[c]), list]);
    assert.deepEqual(await f.place(), noPlace);
    await f.as(bob, "UPDATE grocery_lists SET event_place=$1 WHERE id=$2", [sagrada.place_name, list]);
    await f.as(bob, `UPDATE grocery_lists SET ${COLUMNS.map((c, i) => `${c}=$${i + 1}`).join(", ")} WHERE id=$7`, [...COLUMNS.map(c => sagrada[c]), list]);
    assert.deepEqual(await f.place(), sagrada);
    // The text must match exactly (no trimming or case folding).
    for (const text of ["sagrada família", "Sagrada Família ", " Sagrada Família"]) {
      await f.setPlace(bob, sagrada, text);
      assert.deepEqual(await f.place(), noPlace, JSON.stringify(text));
    }

    // Writes that name no event column keep the place: other columns, the
    // owner's archive and pin, and a tombstone.
    await f.setPlace(bob, sagrada);
    await f.as(bob, "UPDATE grocery_lists SET name='Barcelona', budget=300 WHERE id=$1", [list]);
    await f.as(alice, "UPDATE grocery_lists SET is_pinned=true, is_archived=true WHERE id=$1", [list]);
    await f.as(alice, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [list]);
    assert.deepEqual(await f.place(), sagrada);

    // Inserts: a new app's place with its text is kept; one without it is dropped.
    await f.as(alice, `INSERT INTO grocery_lists(id,user_id,name,event_place,${COLUMNS.join(",")}) VALUES($1,$2,'Trip',$3,$4,$5,$6,$7,$8,$9)`,
      [id(11), alice, sagrada.place_name, ...COLUMNS.map(c => sagrada[c])]);
    await f.as(alice, `INSERT INTO grocery_lists(id,user_id,name,${COLUMNS.join(",")}) VALUES($1,$2,'Trip',$3,$4,$5,$6,$7,$8)`,
      [id(12), alice, ...COLUMNS.map(c => sagrada[c])]);
    assert.deepEqual([await f.place(id(11)), await f.place(id(12))], [sagrada, noPlace]);
  } finally { await f.db.close(); }
});

test("viewers can't set a place and editors can", async () => {
  const f = await fixture();
  try {
    const before = await f.event();
    assert.deepEqual(await f.setPlace(bob, sagrada), [{ id: list }]);
    const after = await f.event();
    assert.deepEqual([after.last_modified_by, after.updated_at > before.updated_at], [bob, true]);
    assert.deepEqual(await f.as(bob, "UPDATE grocery_lists SET event_at=$1, event_end_at=$2 WHERE id=$3 RETURNING id", [start, end, list]), [{ id: list }]);
    // The owner too.
    const parc = { ...sagrada, place_name: "Park Güell", place_maps_id: null };
    assert.deepEqual(await f.setPlace(alice, parc), [{ id: list }]);
    // Every member reads them, viewers included; strangers read nothing.
    const read = uid => f.as(uid, `SELECT event_end_at IS NOT NULL AS has_end, ${COLUMNS.join(", ")} FROM grocery_lists WHERE id=$1`, [list]);
    assert.deepEqual(await read(carol), [{ has_end: true, ...parc }]);
    assert.deepEqual(await read(dave), []);
    // Viewers, strangers and accounts being deleted can't set, change or clear them.
    for (const uid of [carol, dave, pending]) {
      assert.deepEqual(await f.setPlace(uid, sagrada), [], uid);
      assert.deepEqual(await f.setPlace(uid, {}, null), [], uid);
      assert.deepEqual(await f.as(uid, "UPDATE grocery_lists SET event_end_at=NULL WHERE id=$1 RETURNING id", [list]), [], uid);
    }
    assert.deepEqual(await f.place(), parc);
    assert.deepEqual(await f.dates(), [iso(start), iso(end)]);
    // Anyone may put a place on their own list.
    await f.as(dave, `INSERT INTO grocery_lists(id,user_id,name,event_place,place_name,place_lat,place_lng) VALUES($1,$2,'Mine','Home','Home',51.5,-0.12)`,
      [id(15), dave]);
    assert.deepEqual(await f.as(dave, "SELECT place_name FROM grocery_lists WHERE id=$1", [id(15)]), [{ place_name: "Home" }]);
  } finally { await f.db.close(); }
});

/** Columns, checks, functions (with their security and grants), triggers, policies, table grants, indexes and publications. */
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
    UNION ALL SELECT 'rls:' || relname || ':' || relrowsecurity || ':' || relforcerowsecurity FROM pg_class
      WHERE relnamespace = 'public'::regnamespace AND relkind = 'r'
    UNION ALL SELECT 'pub:' || pubname || ':' || tablename FROM pg_publication_tables`)).rows.map(r => r.k));
}
const bodies = async db => Object.fromEntries((await db.query(
  "SELECT p.oid::regprocedure::text AS fn, md5(p.prosrc) AS h FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace")).rows.map(r => [r.fn, r.h]));

test("the migration adds the event columns, their checks, one invoker trigger and the service-only cache and RPCs, and changes no other policy, grant or function", async () => {
  // The schema as it stood just before this file, then this file alone.
  const { db } = await baseDb({ skip: pendingPatches.filter(p => p.version >= PLACES).map(p => p.version) });
  try {
    const before = await catalog(db), beforeBodies = await bodies(db);
    await db.exec(patch(PLACES));
    const after = await catalog(db), afterBodies = await bodies(db);
    assert.deepEqual([...before].filter(k => !after.has(k)), []);
    const added = [...after].filter(k => !before.has(k)).sort();
    const service = ["DELETE", "INSERT", "REFERENCES", "SELECT", "TRIGGER", "TRUNCATE", "UPDATE"];
    assert.deepEqual(added.filter(k => !k.startsWith("fn:")), [
      "col:clearlist_apple_cache:expires_at:timestamp with time zone",
      "col:clearlist_apple_cache:key:text",
      "col:clearlist_apple_cache:value:jsonb",
      "col:grocery_lists:event_end_at:timestamp with time zone",
      "col:grocery_lists:place_address:text",
      "col:grocery_lists:place_lat:double precision",
      "col:grocery_lists:place_lng:double precision",
      "col:grocery_lists:place_maps_id:text",
      "col:grocery_lists:place_name:text",
      "col:grocery_lists:place_tz:text",
      "con:clearlist_apple_cache:clearlist_apple_cache_key_format:CHECK ((key ~ '^[a-z]+:v[0-9]+:[!-~]{1,180}$'::text))",
      "con:clearlist_apple_cache:clearlist_apple_cache_pkey:PRIMARY KEY (key)",
      "con:clearlist_apple_cache:clearlist_apple_cache_value_size:CHECK (((value IS NULL) OR (octet_length((value)::text) <= 262144)))",
      "con:grocery_lists:grocery_lists_place_address_length:CHECK (((char_length(place_address) >= 1) AND (char_length(place_address) <= 500)))",
      "con:grocery_lists:grocery_lists_place_complete:CHECK ((((place_name IS NULL) = (place_lat IS NULL)) AND ((place_lat IS NULL) = (place_lng IS NULL)) AND ((place_name IS NOT NULL) OR ((place_address IS NULL) AND (place_maps_id IS NULL) AND (place_tz IS NULL)))))",
      "con:grocery_lists:grocery_lists_place_lat_range:CHECK (((place_lat >= ('-90'::integer)::double precision) AND (place_lat <= (90)::double precision)))",
      "con:grocery_lists:grocery_lists_place_lng_range:CHECK (((place_lng >= ('-180'::integer)::double precision) AND (place_lng <= (180)::double precision)))",
      "con:grocery_lists:grocery_lists_place_maps_id_format:CHECK ((place_maps_id ~ '^[!-~]{1,200}$'::text))",
      "con:grocery_lists:grocery_lists_place_name_length:CHECK (((char_length(place_name) >= 1) AND (char_length(place_name) <= 200)))",
      "con:grocery_lists:grocery_lists_place_tz_format:CHECK (((char_length(place_tz) <= 64) AND (place_tz ~ '^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$'::text)))",
      // The owner's and service_role's privileges only: no anon or authenticated grant.
      ...service.map(p => `grant:clearlist_apple_cache:postgres:${p}`),
      ...service.map(p => `grant:clearlist_apple_cache:service_role:${p}`),
      "idx:clearlist_apple_cache:CREATE INDEX idx_clearlist_apple_cache_expires ON public.clearlist_apple_cache USING btree (expires_at)",
      "idx:clearlist_apple_cache:CREATE UNIQUE INDEX clearlist_apple_cache_pkey ON public.clearlist_apple_cache USING btree (key)",
      // The restrictive active-account policy every public table carries, and no permissive one.
      "pol:clearlist_apple_cache:clearlist: active account:RESTRICTIVE:{authenticated}:ALL:( SELECT clearlist_account_active() AS clearlist_account_active):( SELECT clearlist_account_active() AS clearlist_account_active)",
      "rls:clearlist_apple_cache:true:false",
      "trg:grocery_lists:CREATE TRIGGER grocery_lists_event_consistency BEFORE INSERT OR UPDATE OF event_at, event_end_at, event_place, place_name, place_address, place_lat, place_lng, place_maps_id, place_tz ON public.grocery_lists FOR EACH ROW EXECUTE FUNCTION grocery_lists_event_consistency()",
    ]);
    // Three SECURITY DEFINER RPCs that only service_role may execute, and the
    // SECURITY INVOKER trigger function; all with an empty search_path and no
    // anon, authenticated or PUBLIC EXECUTE.
    assert.deepEqual(added.filter(k => k.startsWith("fn:")), [
      'fn:clearlist_apple_cache_get(text[]):true:{"search_path=\\"\\""}:{postgres=X/postgres,service_role=X/postgres}',
      'fn:clearlist_apple_cache_put(jsonb):true:{"search_path=\\"\\""}:{postgres=X/postgres,service_role=X/postgres}',
      'fn:clearlist_reserve_apple_call(uuid,text):true:{"search_path=\\"\\""}:{postgres=X/postgres,service_role=X/postgres}',
      'fn:grocery_lists_event_consistency():false:{"search_path=\\"\\""}:{postgres=X/postgres,service_role=X/postgres}',
    ]);
    // No existing function body changed (nothing else lists grocery_lists' columns).
    assert.deepEqual(Object.keys(afterBodies).filter(fn => beforeBodies[fn] !== undefined && beforeBodies[fn] !== afterBodies[fn]), []);
    // Table-wide grants reach the new list columns (RLS decides who may write).
    for (const column of ["event_end_at", ...COLUMNS]) {
      for (const priv of ["SELECT", "INSERT", "UPDATE"]) {
        assert.equal((await db.query("SELECT has_column_privilege('authenticated', 'public.grocery_lists', $1, $2) AS ok", [column, priv])).rows[0].ok, true, `${priv} ${column}`);
      }
    }
  } finally { await db.close(); }
});
