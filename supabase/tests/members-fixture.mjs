// The membership tests' world (20261217120000_membership_succession), on the
// AI trip tests' people and trip. Not a test file itself.
//
// Olive owns trip R (stops S1 Rome and S2 Florence, S1's sub-stop T1),
// shared with Eddie (editor, joined 2 January), Vera (viewer, 3 January), Pat
// (editor and admin since 15 January, account being deleted) and Ada (editor,
// joined 5 January, admin since 1 February). Remy was removed. Olive's plain
// list L is shared with Eddie (2 January) and Vera (3 January); her trip P is
// shared with nobody. Sam is on nothing; Xavi owns trip XR.
//
// On R: four invites (one usable, one used, one expired, one revoked); a bill
// SB on T1 by Olive and a bill EB on S1 by Eddie; a confirmed settlement on R
// from Eddie to Vera; a recurring bill RB on R by Eddie; Olive's and Ada's
// "Always allow"; votes by Olive and Eddie on Rome's plan; an AI draft with
// votes by Olive and Ada. On L: one usable invite.
import { editor, id, L, other, owner, P, p1, pending, R, removed, S1, S2, stranger, T1, tripAdmin, tripAiFixture, viewer, XR } from "./trip-ai-fixture.mjs";

export * from "./trip-ai-fixture.mjs";
export const MEMBERS = "20261217120000";
export const SB = id(90), EB = id(91), ST = id(92), RB = id(93), DRAFT = id(94);
export const INV = { usable: id(95), used: id(96), expired: id(97), revoked: id(98), plain: id(99) };
// Every caller the matrices try (null: anon). "deleting" is Pat (an admin whose account is being deleted).
export const CALLERS = [["owner", owner], ["admin", tripAdmin], ["editor", editor], ["viewer", viewer], ["stranger", stranger],
  ["other", other], ["removed", removed], ["deleting", pending], ["anon", null]];
export const NOT_ON_LIST = "Not a member of this list";
export const INVALID_MEMBERS = "Invalid membership request";
export const ADMINS_ONLY_MEMBERS = "Only admins can manage members";
export const OWNER_ONLY = "Only the owner can do this";
// Every list of Olive's trip, and of her other lists, for owner checks.
export const TRIP_LISTS = [R, S1, S2, T1];

/** The world above, on every pending migration not in [skip]. */
export async function membersFixture({ skip = [] } = {}) {
  const f = await tripAiFixture({ skip });
  await f.db.exec(`
    UPDATE list_shares SET joined_at = CASE user_id
      WHEN '${owner}' THEN '2026-01-01T00:00:00Z'::timestamptz WHEN '${editor}' THEN '2026-01-02T00:00:00Z'::timestamptz
      WHEN '${viewer}' THEN '2026-01-03T00:00:00Z'::timestamptz WHEN '${pending}' THEN '2026-01-04T00:00:00Z'::timestamptz
      WHEN '${tripAdmin}' THEN '2026-01-05T00:00:00Z'::timestamptz END
    WHERE list_id IN ('${R}', '${L}');
    UPDATE trip_admins SET granted_at = CASE user_id WHEN '${pending}' THEN '2026-01-15T00:00:00Z'::timestamptz
      ELSE '2026-02-01T00:00:00Z'::timestamptz END WHERE trip_id = '${R}';
    INSERT INTO share_invites(id,list_id,invited_by,role,token,expires_at,use_count,used_by,revoked_at) VALUES
      ('${INV.usable}','${R}','${owner}','editor','usable-link',now() + interval '6 days',0,NULL,NULL),
      ('${INV.used}','${R}','${owner}','viewer','used-link',now() + interval '6 days',1,'${editor}',NULL),
      ('${INV.expired}','${R}','${owner}','editor','expired-link',now() - interval '1 day',0,NULL,NULL),
      ('${INV.revoked}','${R}','${owner}','editor','revoked-link',now() + interval '6 days',0,NULL,'2026-12-01T00:00:00Z'),
      ('${INV.plain}','${L}','${owner}','editor','plain-link',now() + interval '6 days',0,NULL,NULL);
    INSERT INTO bills(id,list_id,created_by,source,currency,merchant) VALUES
      ('${SB}','${T1}','${owner}','manual','EUR','Da Enzo'),('${EB}','${S1}','${editor}','manual','EUR','Gelato');
    INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency,created_by,status,confirmed_at,confirmed_by)
      VALUES ('${ST}','${R}','${editor}','${viewer}',1200,'EUR','${editor}','confirmed',now(),'${viewer}');
    INSERT INTO bill_recurrences(id,list_id,created_by,name,currency,amount_minor,repeats,anchor_date,payer_user_id,shares)
      VALUES ('${RB}','${R}','${editor}','Villa','EUR',100000,'monthly','2027-03-01','${viewer}',
              '[{"user_id":"${editor}","weight":1,"parts":360360},{"user_id":"${viewer}","weight":1,"parts":360360}]');
    INSERT INTO trip_ai_consents(trip_id,user_id,mode,policy_version) VALUES
      ('${R}','${owner}','shared',1),('${R}','${tripAdmin}','shared',1);
    INSERT INTO plan_votes(item_id,list_id,user_id,voted) VALUES ('${p1}','${S1}','${owner}',true),('${p1}','${S1}','${editor}',true);`);
  await f.db.query(`INSERT INTO trip_ai_suggestions(id,trip_id,mode,list_id,name,reason,category,zone,travel_mode,transport,poll_open)
    VALUES ($1,$2,'shared',$3,'Pantheon','Close by','history','Europe/Rome','walk','walk',true)`, [DRAFT, R, S1]);
  await f.db.query("INSERT INTO trip_ai_votes(suggestion_id,user_id,revision,value) VALUES ($1,$2,1,'yes'),($1,$3,1,'no')", [DRAFT, owner, tripAdmin]);

  /** The owner of every list in [lists], as {id: user}. */
  const owners = async (lists = TRIP_LISTS) => Object.fromEntries((await f.db.query("SELECT id, user_id FROM grocery_lists WHERE id = ANY($1)", [lists])).rows
    .map(r => [r.id, r.user_id]));
  /** The invites of [list], as {id: "usable" | "revoked" | …}, by what accept_invite would answer. */
  const invites = async (list = R) => Object.fromEntries((await f.db.query(`SELECT id, revoked_at IS NOT NULL AS revoked, invited_by FROM share_invites
    WHERE list_id = $1`, [list])).rows.map(r => [r.id, `${r.revoked ? "revoked" : "open"}|${r.invited_by}`]));
  /** The membership feed rows (left, joined and the admin and owner actions), oldest first. */
  const feed = async (list = R) => (await f.db.query(`SELECT user_id, user_name, action, target_name FROM list_activity
    WHERE list_id = $1 AND action IN ('left', 'joined', 'admin_added', 'admin_removed', 'owner_changed', 'became_owner')
    ORDER BY created_at, id`, [list])).rows.map(r => [r.action, r.user_id, r.target_name]);
  /** The "Always allow" rows of [trip], as user ids, sorted. */
  const consents = async (trip = R) => (await f.db.query("SELECT user_id FROM trip_ai_consents WHERE trip_id=$1 ORDER BY 1", [trip])).rows.map(r => r.user_id);
  /** Everything a membership change may touch, for "nothing changed" checks. */
  const world = async () => ({
    owners: await owners([...TRIP_LISTS, L, P]),
    shares: (await f.db.query("SELECT list_id || '|' || user_id || '|' || role AS k FROM list_shares ORDER BY 1")).rows.map(r => r.k),
    grants: (await f.db.query("SELECT trip_id || '|' || user_id || '|' || COALESCE(granted_by::text, '-') AS k FROM trip_admins ORDER BY 1")).rows.map(r => r.k),
    invites: { ...await invites(R), ...await invites(L) },
    feed: [...await feed(R), ...await feed(L)],
    consents: await consents(),
    votes: (await f.db.query("SELECT user_id FROM plan_votes ORDER BY 1")).rows.map(r => r.user_id),
    aiVotes: (await f.db.query("SELECT user_id FROM trip_ai_votes ORDER BY 1")).rows.map(r => r.user_id),
  });
  // Inside tx(), each call runs in a savepoint, so a refusal leaves the transaction usable.
  let depth = 0;
  const rpc = async (uid, fn, args) => {
    if (!depth) return f.call(uid, fn, args);
    const names = Object.keys(args);
    const sql = `SELECT public.${fn}(${names.map((n, i) => `${n} => $${i + 1}`).join(", ")}) AS r`;
    await f.db.exec("SAVEPOINT member_call");
    try {
      await f.asUser(uid, uid === null ? "anon" : "authenticated");
      const data = (await f.db.query(sql, Object.values(args))).rows[0].r;
      await f.admin();
      await f.db.exec("RELEASE SAVEPOINT member_call");
      return { ok: true, data };
    } catch (e) {
      await f.db.exec("ROLLBACK TO SAVEPOINT member_call");
      await f.admin();
      return { ok: false, code: e.code, message: e.message, hint: e.hint ?? null };
    }
  };
  /** Runs [fn] in a transaction that is always rolled back (deferred checks never run in it). */
  const tx = async fn => {
    await f.db.exec("BEGIN");
    depth++;
    try { return await fn(); } finally { depth--; await f.db.exec("ROLLBACK"); await f.admin(); }
  };
  const members = (uid, list = R) => rpc(uid, "clearlist_list_members", { p_list: list });
  const setRole = (uid, member, role, list = R) => rpc(uid, "clearlist_set_member_role", { p_list: list, p_member: member, p_role: role });
  const remove = (uid, member, list = R) => rpc(uid, "clearlist_remove_member", { p_list: list, p_member: member });
  const leave = (uid, list = R) => rpc(uid, "clearlist_leave_list", { p_list: list });
  const transfer = (uid, to, list = R) => rpc(uid, "clearlist_transfer_ownership", { p_list: list, p_new_owner: to });
  const setAdmin = (uid, member, enabled, trip = R) => rpc(uid, "clearlist_set_trip_admin", { p_trip: trip, p_member: member, p_enabled: enabled });
  /** Marks [user]'s account as being deleted (delete-account's first phase). */
  const startDeletion = (user, hash) => f.db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,'apple_revoked')",
    [hash, user]);
  return { ...f, tx, owners, invites, feed, consents, world, members, setRole, remove, leave, transfer, setAdmin, startDeletion };
}

/** Asserts [r] is a refusal with [code], [message] and [hint] (undefined: not checked). */
export function refused(assert, r, code, message, hint) {
  assert.equal(r.ok, false, JSON.stringify(r));
  assert.equal(r.code, code, JSON.stringify(r));
  if (message instanceof RegExp) assert.match(r.message, message); else if (message !== undefined) assert.equal(r.message, message, JSON.stringify(r));
  if (hint !== undefined) assert.equal(r.hint, hint, JSON.stringify(r));
}
