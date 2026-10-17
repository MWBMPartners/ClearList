import assert from "node:assert/strict";
import test from "node:test";
import { alice, bob, pending, scanFixture } from "./scan-fixture.mjs";
import { createNotifyHandler, itemPhrase, message, supabaseNotifyStore } from "../functions/list-notify/handler.ts";
import { pemBytes, resetProviderToken } from "../functions/list-notify/apns.ts";

// Shared-list push (20261018120000) against the recovered live schema and
// every pending migration, then the real list-notify handler with a stubbed
// APNs. No credentials, network or paid calls.

const id = n => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const carol = id(4), list = id(10);
const token = c => c.repeat(64);

/** Alice owns a shared list; Bob edits; Carol views; Pending is mid-deletion. */
async function sharedList() {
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
  const register = (uid, t, env = "production") => as(uid, "SELECT clearlist_register_push_device($1,$2)", [t, env]);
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

test("devices and preferences belong to the caller; clients can't reach batches", async () => {
  const f = await sharedList();
  try {
    await f.register(bob, token("b").toUpperCase(), "sandbox");
    assert.deepEqual((await f.db.query("SELECT token, user_id, environment FROM clearlist_push_devices")).rows,
      [{ token: token("b"), user_id: bob, environment: "sandbox" }]);
    // The phone signs into Alice: the token moves with it.
    await f.register(alice, token("b"));
    assert.deepEqual((await f.db.query("SELECT user_id, environment FROM clearlist_push_devices")).rows, [{ user_id: alice, environment: "production" }]);
    for (const [t, env] of [["xyz", "production"], [token("c"), "staging"], [null, "production"]]) {
      await assert.rejects(f.register(bob, t, env), /Invalid push device/);
    }
    await assert.rejects(f.register(pending, token("d")), /Account unavailable/);
    // Bob can't unregister Alice's device; Alice can.
    await f.as(bob, "SELECT clearlist_unregister_push_device($1)", [token("b")]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_devices")).rows[0].n, 1);
    await f.as(alice, "SELECT clearlist_unregister_push_device($1)", [token("b")]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_devices")).rows[0].n, 0);
    // At most 20 devices per account.
    for (let i = 0; i < 22; i++) await f.register(bob, i.toString(16).padStart(64, "0"));
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_devices WHERE user_id=$1", [bob])).rows[0].n, 20);

    assert.deepEqual((await f.as(bob, "SELECT clearlist_notification_prefs() AS p"))[0].p, { itemsGiven: true, itemsCollected: true });
    await f.as(bob, "SELECT clearlist_set_notification_prefs(false, true)");
    assert.deepEqual((await f.as(bob, "SELECT clearlist_notification_prefs() AS p"))[0].p, { itemsGiven: false, itemsCollected: true });
    assert.deepEqual((await f.as(alice, "SELECT clearlist_notification_prefs() AS p"))[0].p, { itemsGiven: true, itemsCollected: true });

    const may = async (role, fn) => (await f.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, fn])).rows[0].ok;
    for (const [fn, allowed] of [
      ["public.clearlist_register_push_device(text,text)", ["authenticated"]],
      ["public.clearlist_unregister_push_device(text)", ["authenticated"]],
      ["public.clearlist_notification_prefs()", ["authenticated"]],
      ["public.clearlist_set_notification_prefs(boolean,boolean)", ["authenticated"]],
      ["public.clearlist_prepare_list_notification(uuid,uuid,text,uuid[])", ["service_role"]],
      ["public.clearlist_forget_push_devices(text[])", ["service_role"]],
    ]) {
      for (const role of ["anon", "authenticated", "service_role"]) assert.equal(await may(role, fn), allowed.includes(role), `${role} ${fn}`);
    }
    for (const table of ["clearlist_push_devices", "clearlist_notification_prefs", "clearlist_list_notifications"]) {
      await f.asUser(bob);
      await assert.rejects(f.db.query(`SELECT * FROM ${table}`), /permission denied/, table);
      await f.admin();
    }
  } finally { await f.db.close(); }
});

test("collected: what the actor ticked since their last batch, to everyone else, once a minute", async () => {
  const f = await sharedList();
  try {
    await f.register(alice, token("a"));
    await f.register(bob, token("b"));
    await f.register(carol, token("c"), "sandbox");
    assert.deepEqual(await f.prepare(bob, "collected"), { status: "nothing" });

    await f.tick(bob, id(21), id(22));
    await f.tick(alice, id(23));   // Alice's tick isn't Bob's news
    const first = await f.prepare(bob, "collected");
    assert.equal(first.status, "send");
    assert.equal(first.actor, "Bob");
    assert.deepEqual(first.list, { name: "Party", emoji: "🎉", type: "grocery" });
    assert.equal(first.batches.length, 1);
    const [batch] = first.batches;
    assert.deepEqual([batch.count, batch.names, batch.all_done], [2, ["Cake", "Crisps"], false]);
    // Everyone but Bob, viewers included.
    assert.deepEqual(batch.devices.map(d => d.token).sort(), [token("a"), token("c")]);
    assert.deepEqual(batch.devices.find(d => d.token === token("c")).environment, "sandbox");

    const wait = await f.prepare(bob, "collected");
    assert.equal(wait.status, "wait");
    assert.ok(wait.retry_after > 0 && wait.retry_after <= 60);

    // A minute on, Bob ticks the last item: only that one is new, and the list is done.
    await f.later();
    await f.tick(bob, id(24));
    await f.as(alice, "SELECT clearlist_set_notification_prefs(true, false)");
    const done = await f.prepare(bob, "collected");
    assert.deepEqual([done.batches[0].count, done.batches[0].names, done.batches[0].all_done], [1, ["Lemonade"], true]);
    assert.deepEqual(done.batches[0].devices.map(d => d.token), [token("c")]);   // Alice turned these off
  } finally { await f.db.close(); }
});

test("given: items the actor gave to other members, one batch each, never their own or someone else's hand-offs", async () => {
  const f = await sharedList();
  try {
    await f.register(alice, token("a"));
    await f.register(carol, token("c"));
    const give = (actor, item, to) => f.as(actor, "UPDATE list_items SET assignee_id=$1 WHERE id=$2", [to, item]);
    await give(bob, id(21), alice);
    await give(bob, id(22), alice);
    await give(bob, id(23), carol);
    await give(bob, id(24), bob);          // claimed for himself
    await give(alice, id(23), carol);      // now last modified by Alice
    const ids = [id(21), id(22), id(23), id(24)];
    const sent = await f.prepare(bob, "given", ids);
    assert.equal(sent.status, "send");
    assert.deepEqual(sent.batches.map(b => [b.count, b.names, b.devices.map(d => d.token)]),
      [[2, ["Cake", "Crisps"], [token("a")]]]);
    assert.equal((await f.prepare(bob, "given", ids)).status, "wait");

    await f.later();
    await f.as(alice, "SELECT clearlist_set_notification_prefs(false, true)");
    await give(bob, id(21), carol);
    await give(bob, id(22), alice);
    const next = await f.prepare(bob, "given", ids);
    assert.deepEqual(next.batches.map(b => [b.count, b.names]), [[1, ["Cake"]]]);
    assert.deepEqual(next.batches[0].devices.map(d => d.token), [token("c")]);
  } finally { await f.db.close(); }
});

test("only active owners and editors can send; bad requests are refused", async () => {
  const f = await sharedList();
  try {
    for (const actor of [carol, pending, id(99)]) {
      assert.deepEqual(await f.prepare(actor, "collected"), { status: "forbidden" }, actor);
    }
    await f.db.query("UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [list]);
    assert.deepEqual(await f.prepare(alice, "collected"), { status: "forbidden" });
    await assert.rejects(f.prepare(alice, "shouted"), /Invalid list notification/);
    await assert.rejects(f.call("clearlist_prepare_list_notification",
      { p_list: list, p_actor: alice, p_kind: "given", p_items: Array.from({ length: 501 }, (_, i) => id(1000 + i)) }),
      /Invalid list notification/);
    await f.register(bob, token("b"));
    await f.call("clearlist_forget_push_devices", { p_tokens: [token("b")] });
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_devices")).rows[0].n, 0);
  } finally { await f.db.close(); }
});

// ── list-notify handler: actual code, stubbed store and APNs ────────────────

test("wording: names, counts and the finished list", () => {
  assert.equal(itemPhrase(1, ["Cake"]), "Cake");
  assert.equal(itemPhrase(2, ["Cake", "Crisps"]), "Cake and Crisps");
  assert.equal(itemPhrase(3, ["Cake", "Crisps", "Dip"]), "Cake, Crisps and Dip");
  assert.equal(itemPhrase(5, ["Cake", "Crisps", "Dip"]), "5 items: Cake, Crisps, Dip and 2 more");
  assert.equal(itemPhrase(2, []), "2 items");
  const send = { status: "send", actor: "James", list: { name: "Party", emoji: "🎉", type: "grocery" }, batches: [] };
  const batch = { count: 5, names: ["Cake", "Crisps", "Dip"], all_done: false, devices: [] };
  assert.deepEqual(message("collected", send, batch), { title: "🎉 Party", body: "James collected 5 items: Cake, Crisps, Dip and 2 more" });
  assert.equal(message("collected", send, { ...batch, count: 1, names: ["Dip"], all_done: true }).body,
    "James collected Dip. Everything's done 🎉");
  assert.equal(message("collected", { ...send, list: { ...send.list, type: "todo" } }, { ...batch, count: 1, names: ["Hoover"] }).body,
    "James ticked off Hoover");
  assert.equal(message("given", send, { ...batch, count: 2, names: ["Hoover", "Bins"] }).body, "James gave you Hoover and Bins");
});

async function testKey() {
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const pkcs8 = Buffer.from(await crypto.subtle.exportKey("pkcs8", pair.privateKey)).toString("base64");
  return { publicKey: pair.publicKey, pem: `-----BEGIN PRIVATE KEY-----\\n${pkcs8.match(/.{1,64}/g).join("\\n")}\\n-----END PRIVATE KEY-----` };
}

function harness(config, result) {
  const h = { prepared: [], forgotten: [], pushes: [], result, apns: () => new Response(null, { status: 200 }) };
  const store = {
    async user(jwt) { return jwt === "bob-session" ? { id: bob } : null; },
    async prepare(...args) { h.prepared.push(args); return h.result; },
    async forget(tokens) { h.forgotten.push(...tokens); },
  };
  h.handler = createNotifyHandler(store, config, async (url, init) => {
    h.pushes.push({ url, init, body: JSON.parse(init.body) });
    return h.apns(url);
  });
  h.post = (body, auth = "Bearer bob-session") => h.handler(new Request("https://example.test/list-notify", {
    method: "POST", headers: auth ? { Authorization: auth } : {}, body: JSON.stringify(body),
  }));
  return h;
}

test("list-notify: refuses before any batch, then sends one alert per device and forgets dead tokens", async () => {
  resetProviderToken();
  const key = await testKey();
  assert.equal(pemBytes(key.pem).length > 100, true);
  const config = { teamID: "TEAM123456", keyID: "KEY1234567", privateKey: key.pem, bundleID: "com.mwbm.Clearlist" };
  const send = { status: "send", actor: "Bob", list: { name: "Party", emoji: "🎉", type: "grocery" }, batches: [
    { count: 2, names: ["Cake", "Crisps"], all_done: false, devices: [
      { token: token("a"), environment: "production" }, { token: token("c"), environment: "sandbox" }] },
  ] };
  const h = harness(config, send);
  assert.equal((await h.handler(new Request("https://example.test", { method: "OPTIONS" }))).status, 204);
  assert.equal((await h.handler(new Request("https://example.test", { method: "GET" }))).status, 405);
  assert.equal((await h.post({ listId: list, kind: "collected" }, null)).status, 401);
  assert.equal((await h.post({ listId: list, kind: "collected" }, "Bearer stranger")).status, 401);
  for (const bad of [{}, { listId: "not-a-uuid", kind: "collected" }, { listId: list, kind: "shout" },
                     { listId: list, kind: "given" }, { listId: list, kind: "given", itemIds: ["x"] }]) {
    assert.equal((await h.post(bad)).status, 400, JSON.stringify(bad));
  }
  const unconfigured = harness(null, send);
  const refused = await unconfigured.post({ listId: list, kind: "collected" });
  assert.equal(refused.status, 503);
  assert.equal((await refused.json()).code, "push_unconfigured");
  assert.equal(unconfigured.prepared.length + h.prepared.length, 0);

  h.apns = url => url.includes(token("c"))
    ? Response.json({ reason: "BadDeviceToken" }, { status: 400 })
    : new Response(null, { status: 200 });
  const ok = await h.post({ listId: list.toUpperCase(), kind: "collected" });
  assert.equal(ok.status, 200);
  assert.deepEqual(await ok.json(), { sent: 1 });
  assert.deepEqual(h.prepared, [[list, bob, "collected", []]]);
  assert.deepEqual(h.forgotten, [token("c")]);
  assert.deepEqual(h.pushes.map(p => p.url).sort(), [
    `https://api.push.apple.com/3/device/${token("a")}`, `https://api.sandbox.push.apple.com/3/device/${token("c")}`]);
  const push = h.pushes[0];
  assert.deepEqual(push.body, { aps: { alert: { title: "🎉 Party", body: "Bob collected Cake and Crisps" }, sound: "default", "thread-id": list }, listID: list });
  assert.equal(push.init.method, "POST");
  assert.equal(push.init.headers["apns-topic"], "com.mwbm.Clearlist");
  assert.equal(push.init.headers["apns-push-type"], "alert");
  // A genuine ES256 provider token, signed by the configured key and reused.
  const [header, claims, signature] = push.init.headers.authorization.replace("bearer ", "").split(".");
  const decode = part => JSON.parse(Buffer.from(part, "base64url").toString());
  assert.deepEqual(decode(header), { alg: "ES256", kid: "KEY1234567" });
  assert.equal(decode(claims).iss, "TEAM123456");
  assert.ok(await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key.publicKey,
    Buffer.from(signature, "base64url"), new TextEncoder().encode(`${header}.${claims}`)));
  assert.equal(h.pushes[1].init.headers.authorization, push.init.headers.authorization);

  h.result = { status: "wait", retry_after: 42 };
  const wait = await h.post({ listId: list, kind: "given", itemIds: [id(21)] });
  assert.deepEqual([wait.status, await wait.json()], [429, { error: "Too soon", retryAfter: 42 }]);
  h.result = { status: "forbidden" };
  assert.equal((await h.post({ listId: list, kind: "collected" })).status, 403);
  h.result = { status: "nothing" };
  assert.deepEqual(await (await h.post({ listId: list, kind: "collected" })).json(), { sent: 0 });
  // APNs unreachable: reported, nothing forgotten.
  h.result = send;
  h.forgotten.length = 0;
  h.apns = () => { throw new Error("no route"); };
  assert.deepEqual(await (await h.post({ listId: list, kind: "collected" })).json(), { sent: 0 });
  assert.deepEqual(h.forgotten, []);
});

test("list-notify store adapter reads the SQL result and rejects malformed ones", async () => {
  const f = await sharedList();
  try {
    await f.register(alice, token("a"));
    await f.tick(bob, id(21));
    const store = supabaseNotifyStore(f.client);
    const sent = await store.prepare(list, bob, "collected", []);
    assert.equal(sent.status, "send");
    assert.deepEqual(sent.batches[0].devices, [{ token: token("a"), environment: "production" }]);
    await store.forget([token("a")]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_devices")).rows[0].n, 0);
    const broken = supabaseNotifyStore({ getUser: async () => ({ data: { user: null }, error: null }),
      rpc: async () => ({ data: { status: "send" }, error: null }) });
    await assert.rejects(broken.prepare(list, bob, "collected", []), /Invalid notification batch/);
  } finally { await f.db.close(); }
});
