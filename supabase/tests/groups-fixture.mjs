// The list groups world (20261219100000_list_groups, 20261219100100_item_rules_history; docs/groups/DESIGN.md
// §6), on the recovered live schema and every pending migration. Not a test file itself.
//
// Olive (O) owns the group G ("Family") with lists A ("Groceries") and B ("Chores"). On G: Gail (GA, editor and
// delegated admin, joined 2 January), Gene (GE, editor, 3 January), Gwen (GV, viewer, 4 January) and Bea (B2,
// viewer, 5 January). On A alone: Leo (LE, editor), Lena (LV, viewer) and Bea again (editor). Xena (X) is on
// nothing; Dora (D) is on G as an editor and her account is being deleted. Olive's plain list P is shared with
// Gene (editor) and Leo (viewer); her personal list Q is shared with nobody. Gail owns her own plain list M,
// shared with Leo. Olive's trip R (stop S) is shared with Gene (editor) and Gail (editor and trip admin).
//
// Items: on A, a1 (Olive), a2 (Gene), a3 (Leo), a4 (Leo, ticked by Gene); on B, b1 (Olive), b2 (Gene); on G,
// g1 (Olive, an "other item"); on S, s1 (Olive), s2 (Gene). Feed rows on G, A and B. RSVPs on A and B. A
// usable invite on G and one on A. A bill on A.
import { baseDb, id } from "./schema-fixture.mjs";

export { id };
export const GROUPS = "20261219100000", RULES = "20261219100100";
export const NEW = [GROUPS, RULES];
export const O = id(101), GA = id(102), GE = id(103), GV = id(104), LE = id(105), LV = id(106), B2 = id(107), X = id(108), D = id(109);
export const G = id(201), A = id(202), B = id(203), P = id(204), Q = id(205), M = id(206), R = id(207), S = id(208);
export const a1 = id(301), a2 = id(302), a3 = id(303), a4 = id(304), b1 = id(311), b2 = id(312), g1 = id(321), s1 = id(331), s2 = id(332);
export const BILL = id(401), INV_G = id(411), INV_A = id(412);
export const PEOPLE = [[O, "Olive"], [GA, "Gail"], [GE, "Gene"], [GV, "Gwen"], [LE, "Leo"], [LV, "Lena"], [B2, "Bea"], [X, "Xena"], [D, "Dora"]];
export const NAMES = Object.fromEntries(PEOPLE.map(([u, n]) => [u, n]));
export const NOT_ON_LIST = "Not a member of this list";
export const INVALID = "Invalid request";
export const ADMINS_ONLY = "Only admins can do this";
export const OWNER_ONLY = "Only the owner can do this";
export const EVERYDAY = { membersAdd: true, membersTick: true, tickApproval: false, membersClear: true, membersDeleteOwn: true };
export const CHORES = { membersAdd: true, membersTick: true, tickApproval: true, membersClear: false, membersDeleteOwn: false };

/** The world above, on every pending migration not in [skip]. */
export async function groupsFixture({ skip = [] } = {}) {
  const f = await baseDb({ skip });
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ${PEOPLE.map(([u]) => `('${u}','${u}@example.test')`).join(",")};
    INSERT INTO clearlist_profiles(id,display_name,email) VALUES ${PEOPLE.map(([u, n]) => `('${u}','${n}','${u}@example.test')`).join(",")};
    INSERT INTO grocery_lists(id,user_id,name,emoji,layout) VALUES
      ('${G}','${O}','Family','🏠','group'),('${P}','${O}','Party','🎉',NULL),('${Q}','${O}','Mine','📝',NULL),
      ('${M}','${GA}','Gail''s','📝',NULL),('${R}','${O}','Italy','🧳','itinerary');
    INSERT INTO grocery_lists(id,user_id,name,emoji,group_id) VALUES
      ('${A}','${O}','Groceries','🛒','${G}'),('${B}','${O}','Chores','🧹','${G}');
    INSERT INTO grocery_lists(id,user_id,name,layout,parent_list_id,sort_order_in_parent,is_archived,archive_reason)
      VALUES ('${S}','${O}','Rome','itinerary','${R}',0,true,'In a trip');
    INSERT INTO list_shares(list_id,user_id,role,display_name,joined_at) VALUES
      ('${G}','${O}','owner','Olive','2026-01-01T00:00:00Z'),('${G}','${GA}','editor','Gail','2026-01-02T00:00:00Z'),
      ('${G}','${GE}','editor','Gene','2026-01-03T00:00:00Z'),('${G}','${GV}','viewer','Gwen','2026-01-04T00:00:00Z'),
      ('${G}','${B2}','viewer','Bea','2026-01-05T00:00:00Z'),('${G}','${D}','editor','Dora','2026-01-06T00:00:00Z'),
      ('${A}','${O}','owner','Olive','2026-01-01T00:00:00Z'),('${A}','${LE}','editor','Leo','2026-01-07T00:00:00Z'),
      ('${A}','${LV}','viewer','Lena','2026-01-08T00:00:00Z'),('${A}','${B2}','editor','Bea','2026-01-09T00:00:00Z'),
      ('${P}','${O}','owner','Olive','2026-01-01T00:00:00Z'),('${P}','${GE}','editor','Gene','2026-01-02T00:00:00Z'),
      ('${P}','${LE}','viewer','Leo','2026-01-03T00:00:00Z'),
      ('${M}','${GA}','owner','Gail','2026-01-01T00:00:00Z'),('${M}','${LE}','editor','Leo','2026-01-02T00:00:00Z'),
      ('${R}','${O}','owner','Olive','2026-01-01T00:00:00Z'),('${R}','${GE}','editor','Gene','2026-01-02T00:00:00Z'),
      ('${R}','${GA}','editor','Gail','2026-01-03T00:00:00Z');
    INSERT INTO trip_admins(trip_id,user_id,granted_by,granted_at) VALUES
      ('${G}','${GA}','${O}','2026-02-01T00:00:00Z'),('${R}','${GA}','${O}','2026-02-01T00:00:00Z');
    INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ('${"e".repeat(64)}','${D}','apple_revoked');
    INSERT INTO list_items(id,list_id,user_id,name,added_by) VALUES
      ('${a1}','${A}','${O}','Milk','Olive'),('${a2}','${A}','${GE}','Bread','Gene'),('${a3}','${A}','${LE}','Eggs','Leo'),
      ('${b1}','${B}','${O}','Bins','Olive'),('${b2}','${B}','${GE}','Dishes','Gene'),('${g1}','${G}','${O}','Stamps','Olive'),
      ('${s1}','${S}','${O}','Colosseum','Olive'),('${s2}','${S}','${GE}','Gelato','Gene');
    INSERT INTO list_items(id,list_id,user_id,name,added_by,is_checked,checked_at,checked_by,checked_by_id) VALUES
      ('${a4}','${A}','${LE}','Butter','Leo',true,now(),'Gene','${GE}');
    INSERT INTO list_activity(list_id,user_id,user_name,action,item_name) VALUES
      ('${G}','${O}','Olive','added','Stamps'),('${A}','${O}','Olive','added','Milk'),('${B}','${O}','Olive','added','Bins');
    INSERT INTO list_rsvps(list_id,user_id,status) VALUES ('${A}','${GE}','going'),('${A}','${LE}','maybe'),('${B}','${GE}','going');
    INSERT INTO share_invites(id,list_id,invited_by,role,token,expires_at) VALUES
      ('${INV_G}','${G}','${O}','editor','group-link',now() + interval '6 days'),
      ('${INV_A}','${A}','${O}','viewer','list-link',now() + interval '6 days');
    INSERT INTO bills(id,list_id,created_by,source,currency,merchant) VALUES ('${BILL}','${A}','${O}','manual','GBP','Shop');`);

  // Inside tx(), each statement runs in a savepoint, so a refusal leaves the transaction usable.
  let depth = 0;
  /** Runs [sql] as [uid] (null: anon), as PostgREST runs a request: {ok, rows} or {ok: false, code, message, hint}. */
  const attempt = async (uid, sql, params = []) => {
    if (depth) await f.db.exec("SAVEPOINT group_try");
    try {
      await f.asUser(uid, uid === null ? "anon" : "authenticated");
      const rows = (await f.db.query(sql, params)).rows;
      await f.admin();
      if (depth) await f.db.exec("RELEASE SAVEPOINT group_try");
      return { ok: true, rows };
    } catch (e) {
      if (depth) await f.db.exec("ROLLBACK TO SAVEPOINT group_try");
      await f.admin();
      return { ok: false, code: e.code, message: e.message, hint: e.hint ?? null };
    }
  };
  /** Calls public.[fn] as [uid] with named arguments, as PostgREST does: {ok, data} or {ok: false, code, message, hint}. */
  const call = async (uid, fn, args = {}) => {
    const names = Object.keys(args);
    const r = await attempt(uid, `SELECT public.${fn}(${names.map((n, i) => `${n} => $${i + 1}`).join(", ")}) AS r`, Object.values(args));
    return r.ok ? { ok: true, data: r.rows[0].r } : r;
  };
  /** Runs [fn] in a transaction that is always rolled back. */
  const tx = async fn => {
    await f.db.exec("BEGIN");
    depth++;
    try { return await fn(); } finally { depth--; await f.db.exec("ROLLBACK"); await f.admin(); }
  };
  /** The stored row [rowID] of [table] (superuser). */
  const row = async (table, rowID, columns = "*") => (await f.db.query(`SELECT ${columns} FROM ${table} WHERE id=$1`, [rowID])).rows[0];
  /** Sets [list]'s rules as the superuser (five values, as clearlist_set_list_rules stores them). */
  const setRules = async (list, r) => f.db.query(`UPDATE grocery_lists SET rule_members_add=$2, rule_members_tick=$3, rule_tick_approval=$4,
    rule_members_clear=$5, rule_members_delete_own=$6 WHERE id=$1`, [list, r.membersAdd, r.membersTick, r.tickApproval, r.membersClear, r.membersDeleteOwn]);
  /** The feed rows of [list] (action, user, item_name), oldest first. */
  const feed = async (list, actions = null) => (await f.db.query(`SELECT action, user_id, item_name, item_count, target_name FROM list_activity
    WHERE list_id=$1 AND ($2::text[] IS NULL OR action = ANY($2)) ORDER BY created_at, id`, [list, actions])).rows;
  /** A new item on [list] by [author] (superuser, as a pull would find it). */
  const item = async (list, author, name, extra = {}) => {
    const cols = ["list_id", "user_id", "name", ...Object.keys(extra)];
    const vals = [list, author, name, ...Object.values(extra)];
    return (await f.db.query(`INSERT INTO list_items(${cols.join(",")}) VALUES (${cols.map((_, i) => `$${i + 1}`).join(",")}) RETURNING id`, vals)).rows[0].id;
  };
  const sorted = a => [...a].sort();
  return { ...f, call, attempt, tx, row, setRules, feed, item, sorted };
}

/** Asserts [r] is a refusal with [code], [message] and [hint] (undefined: not checked). */
export function refused(assert, r, code, message, hint) {
  assert.equal(r.ok, false, JSON.stringify(r));
  assert.equal(r.code, code, JSON.stringify(r));
  if (message instanceof RegExp) assert.match(r.message, message); else if (message !== undefined) assert.equal(r.message, message, JSON.stringify(r));
  if (hint !== undefined) assert.equal(r.hint, hint, JSON.stringify(r));
}
