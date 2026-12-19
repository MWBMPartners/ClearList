import assert from "node:assert/strict";
import test from "node:test";
import { A, B, B2, CHORES, G, GA, GE, groupsFixture, GV, LE, LV, O } from "./groups-fixture.mjs";
import { createNotifyHandler, message, supabaseNotifyStore } from "../functions/list-notify/handler.ts";
import { resetProviderToken } from "../functions/list-notify/apns.ts";
import { ecKey } from "./test-keys.mjs";

// list-notify with groups and List Rules (docs/groups/DESIGN.md D33, D37, §3.2 12, §3.3, §6.7, lead decision P6;
// 20261219100000, 20261219100100): group members in every grouped list's audience, mutes on the root or the group,
// the "pending" alert to admins (an older app's "collected" under approval included), and the "reviewed" alert to
// the person who ticked. No credentials or network: the SQL directly, then the real handler with a stubbed APNs.

const token = uid => uid.replace(/-/g, "").padEnd(64, "0");
const HOLDERS = { O, GA, GE, GV, LE, LV, B2 };
const NAME_OF = Object.fromEntries(Object.entries(HOLDERS).map(([k, v]) => [token(v), k]));

async function world() {
  const f = await groupsFixture();
  for (const uid of Object.values(HOLDERS)) await f.attempt(uid, "SELECT clearlist_register_push_device($1,'production')", [token(uid)]);
  /** As list-notify's service role: clearlist_prepare_list_notification. */
  const prepare = async (actor, list, kind, items = []) => (await f.service("SELECT public.clearlist_prepare_list_notification($1,$2,$3,$4) AS r", [list, actor, kind, items]))[0].r;
  /** Who a send reaches, by name, per batch. */
  const audience = r => r.batches.map(b => b.devices.map(d => NAME_OF[d.token]).sort());
  const tick = (uid, item) => f.attempt(uid, "UPDATE list_items SET is_checked = true, checked_by = 'x', checked_at = now() WHERE id=$1", [item]);
  /** Time passes: the last batches, and everything ticked, made pending or reviewed so far, are 2 minutes old. */
  const later = () => f.db.exec(`ALTER TABLE list_items DISABLE TRIGGER trg_list_items_updated_at;
    UPDATE list_items SET updated_at = updated_at - interval '2 minutes', tick_pending_at = tick_pending_at - interval '2 minutes';
    ALTER TABLE list_items ENABLE TRIGGER trg_list_items_updated_at;
    UPDATE clearlist_tick_reviews SET reviewed_at = reviewed_at - interval '2 minutes';
    UPDATE clearlist_list_notifications SET sent_at = sent_at - interval '2 minutes';`);
  return { ...f, prepare, audience, tick, later };
}

test("collected: the group's members hear about every grouped list; list-only members about theirs only", async () => {
  const f = await world();
  try {
    const onA = await f.item(A, O, "Milk2"), onB = await f.item(B, O, "Bins2");
    await f.tick(GE, onA);
    const a = await f.prepare(GE, A, "collected");
    assert.equal(a.kind, "collected");
    assert.deepEqual(f.audience(a), [["B2", "GA", "GV", "LE", "LV", "O"]]);
    await f.tick(LE, await f.item(A, O, "Tea2"));
    assert.deepEqual(f.audience(await f.prepare(LE, A, "collected")), [["B2", "GA", "GE", "GV", "LV", "O"]]);
    await f.tick(GE, onB);
    assert.deepEqual(f.audience(await f.prepare(GE, B, "collected")), [["B2", "GA", "GV", "O"]]);
    // A group viewer and a list-only viewer can't send.
    assert.deepEqual(await f.prepare(GV, A, "collected"), { status: "forbidden" });
    assert.deepEqual(await f.prepare(LV, A, "shopping"), { status: "forbidden" });
    assert.deepEqual(await f.prepare(LE, B, "shopping"), { status: "forbidden" });
    // Mutes: on the group silences every list of it; on A's own row only A.
    await f.later();
    await f.call(GA, "clearlist_set_list_muted", { p_list: G, p_muted: true });
    await f.call(LE, "clearlist_set_list_muted", { p_list: A, p_muted: true });
    await f.call(B2, "clearlist_set_list_muted", { p_list: A, p_muted: true });
    await f.tick(GE, await f.item(A, O, "Eggs2"));
    assert.deepEqual(f.audience(await f.prepare(GE, A, "collected")), [["GV", "LV", "O"]]);
    await f.tick(GE, await f.item(B, O, "Mop2"));
    assert.deepEqual(f.audience(await f.prepare(GE, B, "collected")), [["B2", "GV", "O"]]);
  } finally { await f.db.close(); }
});

test("pending: an older app's collected under approval becomes pending, to the admins only, with mutes and preferences", async () => {
  const f = await world();
  try {
    await f.setRules(A, CHORES);
    const one = await f.item(A, O, "Hoover"), two = await f.item(A, O, "Dishes");
    await f.tick(LE, one); await f.tick(LE, two);
    const r = await f.prepare(LE, A, "collected");
    assert.equal(r.status, "send");
    assert.equal(r.kind, "pending");
    assert.deepEqual(f.audience(r), [["GA", "O"]]);
    assert.deepEqual([r.batches[0].count, r.batches[0].names, r.batches[0].all_done], [2, ["Hoover", "Dishes"], false]);
    // Its rate limit is pending's; a second call waits.
    assert.equal((await f.prepare(LE, A, "pending")).status, "wait");
    assert.deepEqual((await f.db.query("SELECT kind FROM clearlist_list_notifications WHERE actor_id=$1", [LE])).rows, [{ kind: "pending" }]);
    // Nothing new since: nothing.
    await f.later();
    assert.deepEqual(await f.prepare(LE, A, "pending"), { status: "nothing" });
    // An admin's collected stays collected (admins' ticks don't wait).
    await f.tick(GA, await f.item(A, O, "Iron"));
    assert.equal((await f.prepare(GA, A, "collected")).kind, "collected");
    // Mutes on the group and "items collected" alerts off take admins out.
    await f.tick(GE, await f.item(A, O, "Dust"));
    await f.call(GA, "clearlist_set_list_muted", { p_list: G, p_muted: true });
    await f.attempt(O, "SELECT clearlist_set_notification_prefs(true, false)");
    assert.deepEqual(f.audience(await f.prepare(GE, A, "pending")), [[]]);
    // The owner of the root and the group's delegated admins only: never a plain member.
    await f.later();
    await f.call(GA, "clearlist_set_list_muted", { p_list: G, p_muted: false });
    await f.tick(LE, await f.item(A, O, "Polish"));
    assert.deepEqual(f.audience(await f.prepare(LE, A, "pending")), [["GA"]]);
  } finally { await f.db.close(); }
});

test("reviewed (P6): the person who ticked hears what an admin did, once per outcome; never the admin's own ticks", async () => {
  const f = await world();
  try {
    await f.setRules(A, CHORES);
    const [i1, i2, i3] = [await f.item(A, O, "Bins"), await f.item(A, O, "Floor"), await f.item(A, O, "Car")];
    await f.tick(LE, i1); await f.tick(LE, i2); await f.tick(GE, i3);
    await f.call(GA, "clearlist_review_ticks", { p_list: A, p_items: [i1, i3], p_action: "confirm" });
    await f.call(GA, "clearlist_review_ticks", { p_list: A, p_items: [i2], p_action: "reject" });
    const r = await f.prepare(GA, A, "reviewed");
    assert.equal(r.kind, "reviewed");
    const batches = r.batches.map(b => [f.audience({ batches: [b] })[0], b.outcome, b.count, b.names]);
    assert.deepEqual(batches.sort(), [[["GE"], "confirmed", 1, ["Car"]], [["LE"], "confirmed", 1, ["Bins"]], [["LE"], "rejected", 1, ["Floor"]]].sort());
    // Once: the next call has nothing new.
    await f.later();
    assert.deepEqual(await f.prepare(GA, A, "reviewed"), { status: "nothing" });
    // Someone who left, muted the list or turned the alerts off hears nothing.
    await f.tick(LE, await f.item(A, O, "Shed"));
    const shed = (await f.db.query("SELECT id FROM list_items WHERE name='Shed'")).rows[0].id;
    await f.call(LE, "clearlist_set_list_muted", { p_list: A, p_muted: true });
    await f.call(GA, "clearlist_review_ticks", { p_list: A, p_items: [shed], p_action: "confirm" });
    assert.deepEqual(await f.prepare(GA, A, "reviewed"), { status: "nothing" });
    // A ticker's withdraw records no review.
    await f.later();
    await f.tick(GE, await f.item(A, O, "Garage"));
    const garage = (await f.db.query("SELECT id FROM list_items WHERE name='Garage'")).rows[0].id;
    await f.call(GE, "clearlist_review_ticks", { p_list: A, p_items: [garage], p_action: "withdraw" });
    assert.deepEqual(await f.prepare(GE, A, "reviewed"), { status: "nothing" });
    // Bad kinds are still refused.
    await assert.rejects(f.service("SELECT public.clearlist_prepare_list_notification($1,$2,'approve','{}')", [A, GA]), /Invalid list notification/);
  } finally { await f.db.close(); }
});

test("wording: pending and reviewed (OWNER REVIEW)", () => {
  const send = { status: "send", actor: "Leo", list: { name: "Chores", emoji: "🧹", type: "todo" }, batches: [] };
  const batch = (count, names, outcome) => ({ count, names, all_done: false, note: null, devices: [], ...(outcome ? { outcome } : {}) });
  assert.deepEqual(message("pending", send, batch(2, ["Bins", "Floor"])), { title: "🧹 Chores", body: "Leo ticked Bins and Floor. Tap to approve." });
  assert.deepEqual(message("reviewed", { ...send, actor: "Olive" }, batch(1, ["Bins"], "confirmed")), { title: "🧹 Chores", body: "Olive approved Bins" });
  assert.deepEqual(message("reviewed", { ...send, actor: "Olive" }, batch(4, ["Bins", "Floor", "Car"], "rejected")),
    { title: "🧹 Chores", body: "Olive didn't approve 4 items: Bins, Floor, Car and 1 more" });
});

test("list-notify: the kinds are accepted, and a send is worded by the kind the database prepared", async () => {
  resetProviderToken();
  const key = await ecKey({ escaped: true });
  const config = { teamID: "TEAM123456", keyID: "KEY1234567", privateKey: key.pem, bundleID: "com.mwbm.Clearlist" };
  const prepared = [];
  let result = { status: "send", kind: "pending", actor: "Leo", list: { name: "Chores", emoji: "🧹", type: "todo" },
    batches: [{ count: 1, names: ["Bins"], all_done: false, note: null, devices: [{ token: "a".repeat(64), environment: "production", platform: "apns" }] }] };
  const pushes = [];
  const handler = createNotifyHandler({
    async user(jwt) { return jwt === "leo" ? { id: LE } : null; },
    async prepare(...args) { prepared.push(args); return result; },
    async forget() {},
  }, { apns: config, fcm: null }, async (url, init) => { pushes.push(JSON.parse(init.body)); return new Response(null, { status: 200 }); });
  const post = body => handler(new Request("https://example.test/list-notify", { method: "POST", headers: { Authorization: "Bearer leo" }, body: JSON.stringify(body) }));
  // An older app asks for "collected"; the database prepared "pending": the alert says so.
  assert.deepEqual(await (await post({ listId: A, kind: "collected" })).json(), { sent: 1 });
  assert.equal(pushes[0].aps.alert.body, "Leo ticked Bins. Tap to approve.");
  for (const kind of ["pending", "reviewed"]) assert.equal((await post({ listId: A, kind })).status, 200, kind);
  assert.deepEqual(prepared.map(p => p[2]), ["collected", "pending", "reviewed"]);
  // A reviewed batch carries its outcome.
  result = { ...result, kind: "reviewed", actor: "Gail", batches: [{ ...result.batches[0], outcome: "rejected" }] };
  await post({ listId: A, kind: "reviewed" });
  assert.equal(pushes.at(-1).aps.alert.body, "Gail didn't approve Bins");
  // An unknown kind in a send is ignored (the asked kind words it).
  result = { ...result, kind: "shout", actor: "Gene", batches: [{ ...result.batches[0], outcome: undefined }] };
  await post({ listId: A, kind: "collected" });
  assert.equal(pushes.at(-1).aps.alert.body, "Gene ticked off Bins");
  // The store adapter passes the new kinds through.
  const calls = [];
  const store = supabaseNotifyStore({ rpc: async (fn, args) => { calls.push([fn, args.p_kind]); return { data: { status: "nothing" }, error: null }; } });
  assert.deepEqual(await store.prepare(A, LE, "reviewed", []), { status: "nothing" });
  assert.deepEqual(calls, [["clearlist_prepare_list_notification", "reviewed"]]);
});
