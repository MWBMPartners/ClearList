import assert from "node:assert/strict";
import test from "node:test";
import { alice, bob, carol, fcmToken, id, list, pending, sharedList, token } from "./scan-fixture.mjs";

// Live Activity storage (docs/widgets/DESIGN.md §7.1, P3-S1; 20261220100000_live_activities; API_CONTRACT §2.9, §3.4a,
// §3.12 kind progress, §12): registration and its refusals, ending, the cascades that take a row with its device or
// account, privileges, list-notify's preparation (who hears, the counts, the 5-second gap) and the export. The SQL
// directly against the recovered schema and every pending migration, in PGlite. Handler: list-notify-progress.test.mjs.

const L2 = id(11);
const ACT = c => c.repeat(64);   // an activity's APNs push token (lowercase hex, like a device token)

async function world() {
  const f = await sharedList();
  await f.db.exec(`INSERT INTO grocery_lists(id,user_id,name,emoji,list_type) VALUES ('${L2}','${alice}','Hardware','🔨','grocery');
    INSERT INTO list_shares(list_id,user_id,role) VALUES ('${L2}','${alice}','owner'),('${L2}','${bob}','editor'),('${L2}','${carol}','viewer');
    INSERT INTO list_items(id,list_id,user_id,name,sort_order) VALUES
      ('${id(31)}','${L2}','${alice}','Hammer',1),('${id(32)}','${L2}','${alice}','Nails',2);`);
  /** As [uid] (authenticated): clearlist_register_live_activity. */
  const live = (uid, device, lists, activity) => activity === undefined
    ? f.as(uid, "SELECT clearlist_register_live_activity($1,'shopping',$2)", [device, lists])
    : f.as(uid, "SELECT clearlist_register_live_activity($1,'shopping',$2,$3)", [device, lists, activity]);
  const end = (uid, device, kind = "shopping") => f.as(uid, "SELECT clearlist_end_live_activity($1,$2)", [device, kind]);
  const rows = async (where = "true", params = []) => (await f.db.query(
    `SELECT user_id, device_token, activity_token, kind, list_ids FROM clearlist_live_activities WHERE ${where} ORDER BY device_token`, params)).rows;
  const prepare = actor => f.call("clearlist_prepare_live_update", { p_list: list, p_actor: actor });
  /** Time passes: the last preparations are a minute old. */
  const later = () => f.db.exec("UPDATE clearlist_list_notifications SET sent_at = sent_at - interval '1 minute'");
  return { ...f, live, end, rows, prepare, later };
}

test("registration: an iPhone's activity token and an Android device, stored once per device and kind, lists folded", async () => {
  const f = await world();
  try {
    await f.register(alice, token("a"));
    await f.register(bob, fcmToken("b"), "production", "fcm");
    // The iPhone sends its device token and the activity's token in any case; both are stored lowercase.
    await f.live(alice, token("a").toUpperCase(), [L2, list, L2], ACT("c").toUpperCase());
    await f.live(bob, fcmToken("b"), [list]);
    assert.deepEqual(await f.rows(), [
      { user_id: alice, device_token: token("a"), activity_token: ACT("c"), kind: "shopping", list_ids: [list, L2] },
      { user_id: bob, device_token: fcmToken("b"), activity_token: null, kind: "shopping", list_ids: [list] }]);
    const life = (await f.db.query("SELECT DISTINCT expires_at - created_at AS life FROM clearlist_live_activities")).rows;
    assert.deepEqual(life.map(r => r.life), ["12:00:00"]);
    // A token update replaces the row, and restarts its 12 hours.
    await f.db.exec("UPDATE clearlist_live_activities SET created_at = created_at - interval '1 hour', expires_at = expires_at - interval '1 hour'");
    await f.live(alice, token("a"), [list], ACT("d"));
    assert.deepEqual(await f.rows("user_id = $1", [alice]), [{ user_id: alice, device_token: token("a"), activity_token: ACT("d"), kind: "shopping", list_ids: [list] }]);
    assert.equal((await f.db.query("SELECT expires_at > now() + interval '11 hours 59 minutes' AS fresh FROM clearlist_live_activities WHERE user_id=$1", [alice])).rows[0].fresh, true);
    // At most 12 hours, whatever writes it.
    await assert.rejects(f.db.query("UPDATE clearlist_live_activities SET expires_at = created_at + interval '13 hours'"), /clearlist_live_activities_expiry_check/);
    // One activity token, one row: the same activity on another of Alice's phones moves there.
    await f.register(alice, token("e"));
    await f.live(alice, token("e"), [list], ACT("d"));
    assert.deepEqual((await f.rows("user_id = $1", [alice])).map(r => [r.device_token, r.activity_token]), [[token("e"), ACT("d")]]);
  } finally { await f.db.close(); }
});

test("registration refusals: the session, the kind, the lists, the device, the activity token and the role", async () => {
  const f = await world();
  try {
    await f.register(alice, token("a"));
    await f.register(bob, fcmToken("b"), "production", "fcm");
    const invalid = f.refusal("22023", "Invalid live activity");
    // No session: anon can't call it; an authenticated request without a user, or an account being deleted, is refused.
    await assert.rejects(f.live(null, token("a"), [list], ACT("c")), f.refusal("42501"));
    await f.asUser(null);
    await assert.rejects(f.db.query("SELECT clearlist_register_live_activity($1,'shopping',$2,$3)", [token("a"), [list], ACT("c")]), f.refusal("42501", "NOT_AUTHENTICATED"));
    await f.admin();
    await f.db.query("INSERT INTO clearlist_push_devices(token,user_id,environment) VALUES($1,$2,'production')", [token("9"), pending]);
    await assert.rejects(f.live(pending, token("9"), [list], ACT("c")), f.refusal("42501", "NOT_AUTHENTICATED"));
    // The kind and the lists.
    await assert.rejects(f.as(alice, "SELECT clearlist_register_live_activity($1,'trip',$2,$3)", [token("a"), [list], ACT("c")]), invalid);
    await assert.rejects(f.as(alice, "SELECT clearlist_register_live_activity($1,NULL,$2,$3)", [token("a"), [list], ACT("c")]), invalid);
    const many = Array.from({ length: 21 }, (_, i) => id(100 + i));
    for (const lists of [null, [], many, [list, null]]) await assert.rejects(f.live(alice, token("a"), lists, ACT("c")), invalid, JSON.stringify(lists));
    await assert.rejects(f.as(alice, "SELECT clearlist_register_live_activity($1,'shopping',ARRAY[[$2::uuid]],$3)", [token("a"), list, ACT("c")]), invalid);
    // The device must be the caller's own registered device.
    const unknown = f.refusal("22023", "Unknown push device");
    for (const [uid, device] of [[alice, token("f")], [bob, token("a")], [alice, fcmToken("b")], [bob, fcmToken("b").toLowerCase()], [alice, null]]) {
      await assert.rejects(f.live(uid, device, [list], uid === alice ? ACT("c") : undefined), unknown, `${uid} ${device}`);
    }
    // An iPhone needs a well-formed activity token; an Android device must send none.
    for (const activity of [null, "xyz", "c".repeat(63), "g".repeat(64), "c".repeat(201)]) {
      await assert.rejects(f.live(alice, token("a"), [list], activity), invalid, String(activity));
    }
    await assert.rejects(f.live(bob, fcmToken("b"), [list], ACT("c")), invalid);
    // Every list must be live and the caller's: a stranger's, a deleted one and an unknown one are refused whole.
    await f.db.query("INSERT INTO grocery_lists(id,user_id,name) VALUES($1,$2,'Secret')", [id(12), carol]);
    const forbidden = f.refusal("42501", "forbidden");
    await assert.rejects(f.live(alice, token("a"), [list, id(12)], ACT("c")), forbidden);
    await assert.rejects(f.live(alice, token("a"), [id(99)], ACT("c")), forbidden);
    await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [L2]);
    await assert.rejects(f.live(alice, token("a"), [list, L2], ACT("c")), forbidden);
    assert.deepEqual(await f.rows(), [], "nothing is written by a refused call");
    // A viewer may follow a list's progress.
    await f.register(carol, token("c"));
    await f.live(carol, token("c"), [list], ACT("e"));
    assert.equal((await f.rows()).length, 1);
  } finally { await f.db.close(); }
});

test("at most five rows a person, the newest kept; expired rows go at the person's next registration", async () => {
  const f = await world();
  try {
    for (let i = 1; i <= 7; i++) {
      await f.register(bob, token(String(i)));
      await f.live(bob, token(String(i)), [list], ACT(`a${i}`));
    }
    assert.deepEqual((await f.rows()).map(r => r.device_token), ["3", "4", "5", "6", "7"].map(token));
    // Two of them are past their 12 hours: Bob's next registration sweeps them (and nobody else's).
    await f.register(alice, token("a"));
    await f.live(alice, token("a"), [list], ACT("a"));
    const past = "created_at = now() - interval '13 hours', expires_at = now() - interval '1 hour'";
    await f.db.query(`UPDATE clearlist_live_activities SET ${past} WHERE device_token = ANY($1)`, [[token("3"), token("4"), token("a")]]);
    await f.live(bob, token("7"), [list], ACT("a7"));
    assert.deepEqual((await f.rows()).map(r => r.device_token), [token("5"), token("6"), token("7"), token("a")]);
  } finally { await f.db.close(); }
});

test("ending: the caller's row for that device and kind goes; idempotent; never anyone else's", async () => {
  const f = await world();
  try {
    await f.register(alice, token("a"));
    await f.register(bob, fcmToken("b"), "production", "fcm");
    await f.live(alice, token("a"), [list], ACT("c"));
    await f.live(bob, fcmToken("b"), [list]);
    // Bob can't end Alice's; an FCM token matches exactly; another kind is nothing.
    await f.end(bob, token("a"));
    await f.end(bob, fcmToken("b").toLowerCase());
    await f.end(alice, token("a"), "trip");
    await f.end(null, token("a")).catch(() => {});
    assert.equal((await f.rows()).length, 2);
    await f.end(alice, token("a").toUpperCase());
    await f.end(alice, token("a"));
    await f.end(bob, fcmToken("b"));
    assert.deepEqual(await f.rows(), []);
  } finally { await f.db.close(); }
});

test("cascades: sign-out, a dead device token, the 20-device cap and account deletion take the rows with them", async () => {
  const f = await world();
  try {
    await f.register(alice, token("a"));
    await f.register(bob, fcmToken("b"), "production", "fcm");
    await f.register(carol, token("c"));
    await f.live(alice, token("a"), [list], ACT("a"));
    await f.live(bob, fcmToken("b"), [list]);
    await f.live(carol, token("c"), [list], ACT("c"));
    // Sign-out: the device row goes, its activity with it.
    await f.as(alice, "SELECT clearlist_unregister_push_device($1)", [token("a")]);
    // A dead device token (list-notify's forget).
    await f.call("clearlist_forget_push_devices", { p_tokens: [fcmToken("b")] });
    assert.deepEqual((await f.rows()).map(r => r.user_id), [carol]);
    // The 20-device cap: Carol's oldest device goes when she registers her twenty-first.
    await f.db.exec("UPDATE clearlist_push_devices SET updated_at = now() - interval '1 day'");
    for (let i = 0; i < 20; i++) await f.register(carol, (1000 + i).toString(16).padStart(64, "0"));
    assert.deepEqual(await f.rows(), []);
    // Account deletion: through the device row and through user_id. A row on a device that moved to Bob's account
    // still goes with Carol's account.
    await f.register(carol, token("c"));
    await f.live(carol, token("c"), [list], ACT("c"));
    await f.register(carol, token("d"));
    await f.live(carol, token("d"), [L2], ACT("d"));
    await f.register(bob, token("d"));   // the phone now signs into Bob
    assert.equal((await f.rows("user_id = $1", [carol])).length, 2);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [carol]);
    assert.deepEqual(await f.rows(), []);
  } finally { await f.db.close(); }
});

test("privileges: no client can touch the table; registration is authenticated only; preparation is service only", async () => {
  const f = await world();
  try {
    const may = async (role, fn) => (await f.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, fn])).rows[0].ok;
    for (const [fn, allowed] of [
      ["public.clearlist_register_live_activity(text,text,uuid[],text)", ["authenticated"]],
      ["public.clearlist_end_live_activity(text,text)", ["authenticated"]],
      ["public.clearlist_prepare_live_update(uuid,uuid)", ["service_role"]],
      ["public.clearlist_forget_live_activities(text[])", ["service_role"]],
    ]) {
      for (const role of ["anon", "authenticated", "service_role"]) assert.equal(await may(role, fn), allowed.includes(role), `${role} ${fn}`);
      const config = (await f.db.query("SELECT prosecdef, proconfig FROM pg_proc WHERE oid = $1::regprocedure", [fn])).rows[0];
      assert.deepEqual(config, { prosecdef: true, proconfig: ['search_path=""'] }, fn);
    }
    for (const role of ["anon", "authenticated"]) {
      for (const p of ["SELECT", "INSERT", "UPDATE", "DELETE"]) {
        assert.equal((await f.db.query("SELECT has_table_privilege($1, 'public.clearlist_live_activities', $2) AS ok", [role, p])).rows[0].ok, false, `${role} ${p}`);
      }
    }
    assert.equal((await f.db.query("SELECT relrowsecurity FROM pg_class WHERE oid = 'public.clearlist_live_activities'::regclass")).rows[0].relrowsecurity, true);
    await f.asUser(bob);
    await assert.rejects(f.db.query("SELECT * FROM clearlist_live_activities"), /permission denied/);
    await f.admin();
    // In no realtime publication.
    assert.deepEqual((await f.db.query("SELECT pubname FROM pg_publication_tables WHERE tablename = 'clearlist_live_activities'")).rows, []);
  } finally { await f.db.close(); }
});

test("preparation: only active owners and editors of the live list; one per list and actor every 5 seconds", async () => {
  const f = await world();
  try {
    for (const actor of [carol, pending, id(99)]) assert.deepEqual(await f.prepare(actor), { status: "forbidden" }, actor);
    await assert.rejects(f.call("clearlist_prepare_live_update", { p_list: null, p_actor: bob }), /Invalid live update/);
    // Nobody to hear it: nothing, but the time is recorded.
    assert.deepEqual(await f.prepare(bob), { status: "nothing" });
    const wait = await f.prepare(bob);
    assert.equal(wait.status, "wait");
    assert.ok(wait.retry_after >= 1 && wait.retry_after <= 5, String(wait.retry_after));
    assert.deepEqual((await f.db.query("SELECT kind FROM clearlist_list_notifications WHERE actor_id=$1", [bob])).rows, [{ kind: "progress" }]);
    // Another actor, and another kind, have their own gaps.
    assert.deepEqual(await f.prepare(alice), { status: "nothing" });
    assert.equal((await f.call("clearlist_prepare_list_notification", { p_list: list, p_actor: bob, p_kind: "shopping", p_items: [] })).status, "send");
    await f.later();
    assert.deepEqual(await f.prepare(bob), { status: "nothing" });
    await f.db.query("UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [list]);
    await f.later();
    assert.deepEqual(await f.prepare(alice), { status: "forbidden" });
  } finally { await f.db.close(); }
});

test("preparation: the other members' activities on the list, with counts only, on devices that are still theirs", async () => {
  const f = await world();
  try {
    await f.register(alice, token("a"));
    await f.register(carol, fcmToken("c"), "production", "fcm");
    await f.register(bob, token("b"), "sandbox");
    await f.live(alice, token("a"), [list], ACT("a"));
    await f.live(carol, fcmToken("c"), [L2, list]);
    await f.live(bob, token("b"), [list], ACT("b"));
    await f.as(bob, "UPDATE list_items SET is_checked=true WHERE id = ANY($1)", [[id(21), id(31)]]);
    const sent = await f.prepare(bob);
    assert.equal(sent.status, "send");
    // Never Bob's own; the exact shape, by device token.
    assert.deepEqual(sent.targets, [
      { platform: "apns", environment: "production", token: ACT("a"), device: token("a"), checked: 1, total: 4 },
      { platform: "fcm", environment: "production", token: null, device: fcmToken("c"), lists: [list, L2], checked: 2, total: 6 }]);
    // Counts only: no item, list or person's name, and no amount.
    const text = JSON.stringify(sent);
    for (const name of ["Cake", "Crisps", "Dip", "Lemonade", "Hammer", "Nails", "Party", "Hardware", "Alice", "Bob", "Carol"]) {
      assert.equal(text.includes(name), false, name);
    }
    // Alice's iPhone sees Bob's progress when he ticks; Bob hears Alice's.
    await f.later();
    assert.deepEqual((await f.prepare(alice)).targets.map(t => t.device), [token("b"), fcmToken("c")].sort());
  } finally { await f.db.close(); }
});

test("counts: crossed-out and deleted items are left out, pending ticks aren't ticked, lists the holder can't reach don't count", async () => {
  const f = await world();
  try {
    await f.register(carol, token("c"));
    await f.live(carol, token("c"), [list, L2], ACT("c"));
    const counts = async () => { await f.later(); const r = await f.prepare(bob); return r.targets.map(t => [t.checked, t.total]); };
    assert.deepEqual(await counts(), [[0, 6]]);
    await f.as(bob, "UPDATE list_items SET is_checked=true WHERE id = ANY($1)", [[id(21), id(22), id(32)]]);
    assert.deepEqual(await counts(), [[3, 6]]);
    // A crossed-out item and a deleted one (ticked here) count as neither.
    await f.db.query("UPDATE list_items SET crossed_out_at = now() WHERE id = $1", [id(23)]);
    await f.db.query("UPDATE list_items SET deleted_at = now() WHERE id = $1", [id(32)]);
    assert.deepEqual(await counts(), [[2, 4]]);
    // A pending tick (List Rules approval) is stored unticked: it isn't counted as ticked.
    await f.db.query("UPDATE list_items SET tick_pending_by=$1, tick_pending_at=now(), tick_pending_name='Bob' WHERE id=$2", [bob, id(24)]);
    assert.deepEqual((await f.db.query("SELECT is_checked FROM list_items WHERE id=$1", [id(24)])).rows, [{ is_checked: false }]);
    assert.deepEqual(await counts(), [[2, 4]]);
    // Carol leaves L2: its items no longer count for her (Hammer is the only live one left there).
    await f.as(bob, "UPDATE list_items SET is_checked=true WHERE id=$1", [id(31)]);
    assert.deepEqual(await counts(), [[3, 4]]);
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L2, carol]);
    assert.deepEqual(await counts(), [[2, 3]]);
    // A deleted list of hers doesn't count either.
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role) VALUES ($1,$2,'viewer')", [L2, carol]);
    await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [L2]);
    assert.deepEqual(await counts(), [[2, 3]]);
  } finally { await f.db.close(); }
});

test("targets: not someone who left the list, not an account being deleted, not a phone now signed into another account, not expired", async () => {
  const f = await world();
  try {
    await f.register(alice, token("a"));
    await f.register(carol, token("c"));
    await f.live(alice, token("a"), [list], ACT("a"));
    await f.live(carol, token("c"), [list], ACT("c"));
    // Someone mid-deletion (their row written before it started).
    await f.db.query("INSERT INTO clearlist_push_devices(token,user_id,environment) VALUES($1,$2,'production')", [token("9"), pending]);
    await f.db.query("INSERT INTO clearlist_live_activities(user_id,device_token,activity_token,kind,list_ids,expires_at) VALUES($1,$2,$3,'shopping',$4,now() + interval '1 hour')",
      [pending, token("9"), ACT("9"), [list]]);
    const heard = async () => { await f.later(); const r = await f.prepare(bob); return r.status === "send" ? r.targets.map(t => t.device) : []; };
    assert.deepEqual(await heard(), [token("a"), token("c")]);
    // Carol leaves.
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [list, carol]);
    assert.deepEqual(await heard(), [token("a")]);
    // Alice's phone signs into Bob's account: her row stays (until it expires) but nothing reaches that phone for her.
    await f.register(bob, token("a"));
    assert.deepEqual(await heard(), []);
    assert.equal((await f.rows("user_id = $1", [alice])).length, 1);
    // Expired rows are swept by any preparation.
    await f.db.query("UPDATE clearlist_live_activities SET created_at = now() - interval '13 hours', expires_at = now() - interval '1 hour' WHERE user_id = $1", [alice]);
    await heard();
    assert.deepEqual(await f.rows("user_id = $1", [alice]), []);
  } finally { await f.db.close(); }
});

test("dead activity tokens are forgotten; the export lists a person's activities without either token", async () => {
  const f = await world();
  try {
    await f.register(alice, token("a"));
    await f.register(bob, fcmToken("b"), "production", "fcm");
    await f.live(alice, token("a"), [list], ACT("a"));
    await f.live(bob, fcmToken("b"), [list, L2]);
    const page = (await f.as(bob, "SELECT clearlist_account_export() AS r"))[0].r;
    assert.equal(page.account.live_activities.length, 1);
    assert.deepEqual(Object.keys(page.account.live_activities[0]).sort(), ["created_at", "expires_at", "id", "kind", "list_ids", "user_id"]);
    assert.deepEqual([page.account.live_activities[0].user_id, page.account.live_activities[0].list_ids], [bob, [list, L2]]);
    const text = JSON.stringify(page);
    assert.equal(text.includes(fcmToken("b")), false);
    const alices = JSON.stringify((await f.as(alice, "SELECT clearlist_account_export() AS r"))[0].r);
    assert.equal(alices.includes(ACT("a")), false);
    assert.equal(alices.includes(token("a")), false);
    // The account export's other blocks are unchanged.
    assert.deepEqual(Object.keys(page.account).sort(), ["auth", "betas", "inbox", "live_activities", "notification_prefs", "plan_grants", "profile", "push_devices", "storage_objects"]);
    await f.call("clearlist_forget_live_activities", { p_tokens: [ACT("a"), ACT("z")] });
    assert.deepEqual((await f.rows()).map(r => r.user_id), [bob]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_devices")).rows[0].n, 2, "the devices stay");
  } finally { await f.db.close(); }
});
