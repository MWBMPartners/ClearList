// A shared trip (20261107150000) on the recovered live schema and every
// pending migration, as the trip tests use it. Not a test file itself.
import { baseDb, id } from "./schema-fixture.mjs";

export { id };
export const TRIPS = "20261107150000";
export const owner = id(1), editor = id(2), viewer = id(3), stranger = id(4), other = id(5), pending = id(6);
// The trip R with stops S1 and S2, and S1's sub-stop T1; another owner's trip XR with stop XS.
export const R = id(10), S1 = id(11), S2 = id(12), T1 = id(13), XR = id(20), XS = id(21);
// One plan in each list (pR in R, p1 in S1, p2 in S2, pT in T1, px in XS).
export const pR = id(30), p1 = id(31), p2 = id(32), pT = id(33), px = id(34);
export const TREE = [R, S1, S2, T1];
export const PLANS = [pR, p1, p2, pT];
export const token = c => c.repeat(64);

/**
 * Olive owns trip R, shared with Eddie (editor), Vera (viewer) and Pat (editor,
 * account being deleted). Sam is on nothing. Xavi owns trip XR. Stops are
 * filed as the apps store them (is_archived, "In a trip"). With [trip] false,
 * only the people (for a schema without trips, or other lists).
 */
export async function tripFixture({ skip = [], trip = !skip.includes(TRIPS) } = {}) {
  const f = await baseDb({ skip });
  const people = [[owner, "Olive"], [editor, "Eddie"], [viewer, "Vera"], [stranger, "Sam"], [other, "Xavi"], [pending, "Pat"]];
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ${people.map(([u]) => `('${u}','${u}@example.test')`).join(",")};
    INSERT INTO clearlist_profiles(id,display_name,email) VALUES ${people.map(([u, n]) => `('${u}','${n}','${u}@example.test')`).join(",")};
    INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ('${"d".repeat(64)}','${pending}','apple_revoked');`);
  if (trip) {
    await f.db.exec(`INSERT INTO grocery_lists(id,user_id,name,layout,parent_list_id,sort_order_in_parent,is_archived,archive_reason) VALUES
        ('${R}','${owner}','Italy','itinerary',NULL,NULL,false,NULL),
        ('${S1}','${owner}','Rome','itinerary','${R}',0,true,'In a trip'),
        ('${S2}','${owner}','Florence','itinerary','${R}',1,true,'In a trip'),
        ('${T1}','${owner}','Trastevere','itinerary','${S1}',0,true,'In a trip'),
        ('${XR}','${other}','Spain','itinerary',NULL,NULL,false,NULL),
        ('${XS}','${other}','Madrid','itinerary','${XR}',0,true,'In a trip');
      INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES
        ('${R}','${owner}','owner','Olive'),('${R}','${editor}','editor','Eddie'),('${R}','${viewer}','viewer','Vera'),
        ('${R}','${pending}','editor','Pat'),('${XR}','${other}','owner','Xavi');
      INSERT INTO list_items(id,list_id,user_id,name) VALUES
        ('${pR}','${R}','${owner}','Passports'),('${p1}','${S1}','${owner}','Colosseum'),('${p2}','${S2}','${owner}','Uffizi'),
        ('${pT}','${T1}','${owner}','Dinner at Da Enzo'),('${px}','${XS}','${other}','Prado');`);
  }

  /** As [uid] (null: anon), as PostgREST runs a request; the rows. */
  const as = async (uid, sql, params = []) => {
    await f.asUser(uid, uid === null ? "anon" : "authenticated");
    try { return (await f.db.query(sql, params)).rows; } finally { await f.admin(); }
  };
  /** As the service role (the Edge functions); the rows. */
  const service = async (sql, params = []) => {
    await f.asUser(null, "service_role");
    try { return (await f.db.query(sql, params)).rows; } finally { await f.admin(); }
  };
  const ids = rows => rows.map(r => r.id).sort();
  /** The ids [uid] can SELECT from [table]. */
  const visible = async (uid, table, where = "true", params = []) => ids(await as(uid, `SELECT id FROM ${table} WHERE ${where}`, params));
  const row = async (table, rowID, columns = "*") => (await f.db.query(`SELECT ${columns} FROM ${table} WHERE id=$1`, [rowID])).rows[0];
  /** A SQLSTATE, message and hint matcher for assert.rejects. */
  const refusal = (code, message, hint) => e => e.code === code && (message === undefined || (message instanceof RegExp ? message.test(e.message) : e.message === message))
    && (hint === undefined || e.hint === hint);
  return { ...f, as, service, ids, visible, row, refusal };
}
