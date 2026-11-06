// The base schema (schema-fixture.mjs) with three accounts and a service-role
// RPC client shaped like the supabase-js calls the Edge functions make. Not a
// test file itself.
import { baseDb, id } from "./schema-fixture.mjs";

export { id };
export const alice = id(1), bob = id(2), pending = id(3);
// Bearer token -> account, for the stubbed Auth getUser.
const tokens = { "alice-session": alice, "bob-session": bob, "pending-session": pending };

export async function scanFixture() {
  const { db, asUser, admin } = await baseDb();
  await db.exec(`INSERT INTO auth.users(id,email) VALUES ('${alice}','alice@example.test'),('${bob}','bob@example.test'),('${pending}','pending@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) SELECT id,'Test person',email FROM auth.users;
    INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ('${"d".repeat(64)}','${pending}','apple_revoked');`);

  /** supabase-js `rpc` semantics: named arguments, { data, error }. */
  const rpc = async (fn, args = {}) => {
    await asUser(null, "service_role");
    const keys = Object.keys(args);
    try {
      const { rows } = await db.query(`SELECT public.${fn}(${keys.map((k, i) => `${k} => $${i + 1}`).join(", ")}) AS r`, keys.map(k => args[k]));
      return { data: rows[0].r, error: null };
    } catch (error) {
      return { data: null, error };
    } finally {
      await admin();
    }
  };
  const client = {
    async getUser(jwt) {
      const uid = tokens[jwt];
      return uid ? { data: { user: { id: uid } }, error: null } : { data: { user: null }, error: { status: 401 } };
    },
    rpc,
  };
  const call = async (fn, args) => {
    const { data, error } = await rpc(fn, args);
    if (error) throw error;
    return data;
  };
  const balance = async uid => {
    await asUser(uid);
    try { return (await db.query("SELECT clearlist_scan_balance() AS b")).rows[0].b; } finally { await admin(); }
  };
  /** Successful (or PENDING) usage rows, as earlier scans leave them. */
  const seedScans = (uid, n, { at = "now()", success = true, code = null } = {}) =>
    db.query(`INSERT INTO clearlist_api_usage(user_id,endpoint,success,error_code,called_at)
      SELECT $1,'parse-receipt',$2,$3,${at} FROM generate_series(1,$4)`, [uid, success, code, n]);
  return { db, asUser, admin, client, call, balance, seedScans };
}

/** First instant of the next UTC calendar month, as the contract formats it. */
export function nextMonthUTC(now = new Date()) {
  return new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth() + 1, 1)).toISOString().replace(".000Z", "Z");
}

// ── A shared list (push, costs, RSVPs) ──────────────────────────────────────

export const carol = id(4), list = id(10);
export const token = c => c.repeat(64);
/** An FCM registration token: mixed case, ":" "-" "_", as Firebase issues them. */
export const fcmToken = c => `${c}Xy9_-:APA91b${c.repeat(140)}`;

/** Alice owns a shared list; Bob edits; Carol views; Pending is mid-deletion. */
export async function sharedList() {
  const f = await scanFixture();
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ('${carol}','carol@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) VALUES ('${carol}','Carol','carol@example.test');
    UPDATE clearlist_profiles SET display_name='Alice' WHERE id='${alice}';
    UPDATE clearlist_profiles SET display_name='Bob' WHERE id='${bob}';
    INSERT INTO grocery_lists(id,user_id,name,emoji,list_type) VALUES ('${list}','${alice}','Party','🎉','grocery');
    INSERT INTO list_shares(list_id,user_id,role) VALUES ('${list}','${alice}','owner'),('${list}','${bob}','editor'),
      ('${list}','${carol}','viewer'),('${list}','${pending}','editor');
    INSERT INTO list_items(id,list_id,user_id,name,sort_order) VALUES
      ('${id(21)}','${list}','${alice}','Cake',1),('${id(22)}','${list}','${alice}','Crisps',2),
      ('${id(23)}','${list}','${alice}','Dip',3),('${id(24)}','${list}','${alice}','Lemonade',4);`);
  const as = async (uid, sql, params = []) => {
    await f.asUser(uid);
    try { return (await f.db.query(sql, params)).rows; } finally { await f.admin(); }
  };
  // As the iPhone app calls it (two arguments), or with a platform as Android does.
  const register = (uid, t, env = "production", platform) => platform === undefined
    ? as(uid, "SELECT clearlist_register_push_device($1,$2)", [t, env])
    : as(uid, "SELECT clearlist_register_push_device($1,$2,$3)", [t, env, platform]);
  const tick = (uid, ...ids) => as(uid, "UPDATE list_items SET is_checked=true WHERE id = ANY($1)", [ids]);
  const prepare = (actor, kind, items = []) =>
    f.call("clearlist_prepare_list_notification", { p_list: list, p_actor: actor, p_kind: kind, p_items: items });
  /** Time passes: the last batch and everything ticked so far are 2 minutes old. */
  const later = async () => {
    await f.db.exec(`ALTER TABLE list_items DISABLE TRIGGER trg_list_items_updated_at;
      UPDATE list_items SET updated_at = updated_at - interval '2 minutes';
      ALTER TABLE list_items ENABLE TRIGGER trg_list_items_updated_at;
      UPDATE clearlist_list_notifications SET sent_at = sent_at - interval '2 minutes';`);
  };
  return { ...f, as, register, tick, prepare, later };
}
