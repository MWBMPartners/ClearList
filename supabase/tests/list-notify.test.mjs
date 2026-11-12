import assert from "node:assert/strict";
import test from "node:test";
import { alice, bob, carol, fcmToken, id, list, pending, sharedList, token } from "./scan-fixture.mjs";
import { createNotifyHandler, itemPhrase, message, supabaseNotifyStore } from "../functions/list-notify/handler.ts";
import { resetProviderToken } from "../functions/list-notify/apns.ts";
import { resetFcmAccessToken } from "../functions/list-notify/fcm.ts";
import { pemBytes } from "../functions/_shared/jwt.ts";

// Shared-list push (20261018120000) against the recovered live schema and
// every pending migration, then the real list-notify handler with a stubbed
// APNs. No credentials, network or paid calls.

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
      ["public.clearlist_register_push_device(text,text,text)", ["authenticated"]],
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

test("shop trips reach every other member every 10 minutes; notes reach the item's person; muting a list silences it", async () => {
  const f = await sharedList();
  try {
    await f.register(alice, token("a"));
    await f.register(carol, token("c"));
    const shop = await f.prepare(bob, "shopping");
    assert.equal(shop.status, "send");
    assert.deepEqual([shop.batches[0].count, shop.batches[0].names, shop.batches[0].all_done], [0, [], false]);
    assert.deepEqual(shop.batches[0].devices.map(d => d.token).sort(), [token("a"), token("c")]);
    const wait = await f.prepare(bob, "shopping");
    assert.equal(wait.status, "wait");
    assert.ok(wait.retry_after > 60);

    // Carol mutes the list: the next trip skips her.
    assert.deepEqual(await f.as(carol, "SELECT clearlist_set_list_muted($1, true) AS ok", [list]), [{ ok: true }]);
    assert.deepEqual(await f.as(id(99), "SELECT clearlist_set_list_muted($1, true) AS ok", [list]).catch(e => e.message), "Account unavailable");
    await f.db.query("UPDATE clearlist_list_notifications SET sent_at = now() - interval '11 minutes'");
    assert.deepEqual((await f.prepare(bob, "shopping")).batches[0].devices.map(d => d.token), [token("a")]);

    // Notes: only on items that are someone else's, written by the actor.
    await f.as(bob, "UPDATE list_items SET assignee_id=$1, notes='  the gluten-free one!  ' WHERE id=$2", [alice, id(21)]);
    await f.as(bob, "UPDATE list_items SET assignee_id=$1 WHERE id=$2", [alice, id(22)]);       // no note
    await f.as(bob, "UPDATE list_items SET assignee_id=$1, notes='big bag' WHERE id=$2", [carol, id(23)]);
    const noted = await f.prepare(bob, "noted", [id(21), id(22), id(23)]);
    assert.deepEqual(noted.batches.map(b => [b.count, b.names, b.note, b.devices.map(d => d.token)]),
      [[1, ["Cake"], "the gluten-free one!", [token("a")]]]);   // Carol muted the list
    await f.as(carol, "SELECT clearlist_set_list_muted($1, false)", [list]);
    await f.later();
    assert.deepEqual((await f.prepare(bob, "noted", [id(23)])).batches.map(b => b.note), ["big bag"]);
  } finally { await f.db.close(); }
});

test("the audience is the list's owner and members: the owner without a membership row, never anyone else", async () => {
  const f = await sharedList();
  const stranger = id(5);
  try {
    await f.register(alice, token("a"));
    await f.register(carol, token("c"));
    await f.db.query("INSERT INTO auth.users(id,email) VALUES($1,'stranger@example.test')", [stranger]);
    await f.db.query("INSERT INTO clearlist_push_devices(token,user_id,environment) VALUES($1,$2,'production')", [token("e"), stranger]);
    // grocery_lists.user_id alone makes Alice the owner.
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [list, alice]);
    const shop = await f.prepare(bob, "shopping");
    assert.deepEqual(shop.batches[0].devices.map(d => d.token).sort(), [token("a"), token("c")]);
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

test("Android devices: FCM tokens are kept exactly as issued and reach batches with their platform", async () => {
  const f = await sharedList();
  const count = async platform => (await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_devices WHERE platform=$1", [platform])).rows[0].n;
  try {
    await f.register(alice, fcmToken("a"), "production", "fcm");
    await f.register(carol, token("c").toUpperCase(), "production", "apns");
    assert.deepEqual((await f.db.query("SELECT token, platform FROM clearlist_push_devices ORDER BY platform")).rows,
      [{ token: token("c"), platform: "apns" }, { token: fcmToken("a"), platform: "fcm" }]);
    for (const [t, platform] of [[fcmToken("b"), "apns"], ["tooShort", "fcm"], ["has spaces ".repeat(5), "fcm"],
                                 [token("b"), "webpush"], [token("b"), null]]) {
      await assert.rejects(f.register(bob, t, "production", platform), /Invalid push device/, `${platform} ${t}`);
    }

    await f.tick(bob, id(21));
    const sent = await f.prepare(bob, "collected");
    assert.deepEqual(sent.batches[0].devices.sort((x, y) => x.platform.localeCompare(y.platform)), [
      { token: token("c"), environment: "production", platform: "apns" },
      { token: fcmToken("a"), environment: "production", platform: "fcm" }]);

    // Sign-out matches an FCM token exactly; an APNs one in any case.
    await f.as(alice, "SELECT clearlist_unregister_push_device($1)", [fcmToken("a").toLowerCase()]);
    assert.equal(await count("fcm"), 1);
    await f.as(alice, "SELECT clearlist_unregister_push_device($1)", [fcmToken("a")]);
    assert.equal(await count("fcm"), 0);
    await f.as(carol, "SELECT clearlist_unregister_push_device($1)", [token("c").toUpperCase()]);
    assert.equal(await count("apns"), 0);
    await f.register(alice, fcmToken("a"), "production", "fcm");
    await f.call("clearlist_forget_push_devices", { p_tokens: [fcmToken("a")] });
    assert.equal(await count("fcm"), 0);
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
  assert.equal(message("shopping", send, { ...batch, count: 0, names: [] }).body, "James is at the shop. Add anything you need now.");
  assert.equal(message("noted", send, { ...batch, count: 1, names: ["Cake"], note: "the gluten-free one!" }).body,
    "James on Cake: \u201Cthe gluten-free one!\u201D");
  assert.equal(message("noted", send, { ...batch, count: 2, names: ["Cake", "Dip"], note: "x" }).body, "James left notes on Cake and Dip");
});

test("wording: the actor's name and the list's name are cleaned for every kind", () => {
  // Display names and list names are people's own text: bidi overrides, line breaks and zero-width characters
  // would otherwise reach the lock screen (an override can make "Sam" read as someone else).
  const send = { status: "send", actor: " Sam\u202E\n\u200Bbank ", list: { name: "Curry\u202E\nnight\u2066", emoji: " \u{1F35B}\u200B ", type: "grocery" },
    bill: { id: id(60), merchant: "Dishoom", source: "scan" }, batches: [] };
  const batch = { count: 1, names: ["Dal"], all_done: false, note: "extra spicy", devices: [] };
  const bodies = {
    collected: "Sam bank collected Dal", given: "Sam bank gave you Dal", shopping: "Sam bank is at the shop. Add anything you need now.",
    noted: "Sam bank on Dal: \u201Cextra spicy\u201D", bill: "Sam bank scanned a receipt at Dishoom \u2014 pick what you had",
  };
  for (const [kind, body] of Object.entries(bodies)) assert.deepEqual(message(kind, send, batch), { title: "\u{1F35B} Curry night", body }, kind);
  // Nothing left of the name is "Someone", as with no display name; emoji sequences and joined scripts are kept.
  assert.equal(message("collected", { ...send, actor: "\u200B\u202E\u2060" }, batch).body, "Someone collected Dal");
  const family = "\u{1F468}\u200D\u{1F469}\u200D\u{1F467}", persian = "\u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645";
  assert.deepEqual(message("shopping", { ...send, actor: persian, list: { ...send.list, name: "Holiday", emoji: family } }, batch),
    { title: `${family} Holiday`, body: `${persian} is at the shop. Add anything you need now.` });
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
    // JSON pushes, or Google's form-encoded token exchange.
    const body = init.body.startsWith("{") ? JSON.parse(init.body) : init.body;
    h.pushes.push({ url, init, body });
    return h.apns(url, body);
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
      { token: token("a"), environment: "production", platform: "apns" },
      { token: token("c"), environment: "sandbox", platform: "apns" }] },
  ] };
  const h = harness({ apns: config, fcm: null }, send);
  assert.equal((await h.handler(new Request("https://example.test", { method: "OPTIONS" }))).status, 204);
  assert.equal((await h.handler(new Request("https://example.test", { method: "GET" }))).status, 405);
  assert.equal((await h.post({ listId: list, kind: "collected" }, null)).status, 401);
  assert.equal((await h.post({ listId: list, kind: "collected" }, "Bearer stranger")).status, 401);
  for (const bad of [{}, { listId: "not-a-uuid", kind: "collected" }, { listId: list, kind: "shout" },
                     { listId: list, kind: "given" }, { listId: list, kind: "noted" }, { listId: list, kind: "given", itemIds: ["x"] }]) {
    assert.equal((await h.post(bad)).status, 400, JSON.stringify(bad));
  }
  const unconfigured = harness({ apns: null, fcm: null }, send);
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
    assert.deepEqual(sent.batches[0].devices, [{ token: token("a"), environment: "production", platform: "apns" }]);
    await store.forget([token("a")]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_devices")).rows[0].n, 0);
    const broken = supabaseNotifyStore({ getUser: async () => ({ data: { user: null }, error: null }),
      rpc: async () => ({ data: { status: "send" }, error: null }) });
    await assert.rejects(broken.prepare(list, bob, "collected", []), /Invalid notification batch/);
  } finally { await f.db.close(); }
});

async function rsaKey() {
  const pair = await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048,
    publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
  const pkcs8 = Buffer.from(await crypto.subtle.exportKey("pkcs8", pair.privateKey)).toString("base64");
  // As in a service-account JSON: real line breaks and a trailing one.
  return { publicKey: pair.publicKey, pem: `-----BEGIN PRIVATE KEY-----\n${pkcs8.match(/.{1,64}/g).join("\n")}\n-----END PRIVATE KEY-----\n` };
}

test("list-notify: Android devices go through FCM with a service-account token; iPhones still through APNs", async () => {
  resetProviderToken();
  resetFcmAccessToken();
  const tokenURL = "https://oauth2.googleapis.com/token";
  const decode = part => JSON.parse(Buffer.from(part, "base64url").toString());
  const rsa = await rsaKey();
  const apns = { teamID: "TEAM123456", keyID: "KEY1234567", privateKey: (await testKey()).pem, bundleID: "com.mwbm.Clearlist" };
  const fcm = { projectID: "clearlist-test", clientEmail: "push@clearlist-test.iam.gserviceaccount.com", privateKey: rsa.pem };
  const send = { status: "send", actor: "Bob", list: { name: "Party", emoji: "🎉", type: "grocery" }, batches: [
    { count: 1, names: ["Cake"], all_done: false, devices: [
      { token: token("a"), environment: "production", platform: "apns" },
      { token: fcmToken("c"), environment: "production", platform: "fcm" },
      { token: fcmToken("d"), environment: "production", platform: "fcm" }] },
  ] };
  const google = (url, body) => url === tokenURL ? Response.json({ access_token: "ya29.test", expires_in: 3600 })
    : body?.message?.token === fcmToken("d")
      ? Response.json({ error: { code: 404, status: "NOT_FOUND", details: [
          { "@type": "type.googleapis.com/google.firebase.fcm.v1.FcmError", errorCode: "UNREGISTERED" }] } }, { status: 404 })
      : new Response(null, { status: 200 });
  const h = harness({ apns, fcm }, send);
  h.apns = google;

  const ok = await h.post({ listId: list, kind: "collected" });
  assert.deepEqual(await ok.json(), { sent: 2 });
  assert.deepEqual(h.forgotten, [fcmToken("d")]);   // uninstalled; the iPhone and the other Android stay
  assert.ok(h.pushes.some(p => p.url === `https://api.push.apple.com/3/device/${token("a")}`));

  // A genuine RS256 service-account assertion, exchanged for an access token.
  const exchange = h.pushes.filter(p => p.url === tokenURL);
  assert.equal(exchange.length, 1);
  const form = new URLSearchParams(exchange[0].body);
  assert.equal(form.get("grant_type"), "urn:ietf:params:oauth:grant-type:jwt-bearer");
  const [header, claims, signature] = form.get("assertion").split(".");
  assert.deepEqual(decode(header), { alg: "RS256", typ: "JWT" });
  const c = decode(claims);
  assert.deepEqual([c.iss, c.scope, c.aud, c.exp - c.iat],
    [fcm.clientEmail, "https://www.googleapis.com/auth/firebase.messaging", tokenURL, 3600]);
  assert.ok(await crypto.subtle.verify("RSASSA-PKCS1-v1_5", rsa.publicKey, Buffer.from(signature, "base64url"),
    new TextEncoder().encode(`${header}.${claims}`)));

  const android = h.pushes.find(p => p.body?.message?.token === fcmToken("c"));
  assert.equal(android.url, "https://fcm.googleapis.com/v1/projects/clearlist-test/messages:send");
  assert.equal(android.init.headers.authorization, "Bearer ya29.test");
  assert.deepEqual(android.body.message, {
    token: fcmToken("c"),
    notification: { title: "🎉 Party", body: "Bob collected Cake" },
    data: { listID: list },
    android: { priority: "HIGH", ttl: "86400s", notification: { channel_id: "shared_lists", sound: "default" } },
  });

  // The access token is reused.
  h.pushes.length = 0;
  await h.post({ listId: list, kind: "collected" });
  assert.equal(h.pushes.filter(p => p.url === tokenURL).length, 0);

  // Google unreachable: Android alerts fail this round, the iPhone still gets its alert, nothing is forgotten.
  resetFcmAccessToken();
  h.forgotten.length = 0;
  h.apns = url => url === tokenURL ? new Response("{}", { status: 500 }) : new Response(null, { status: 200 });
  assert.deepEqual(await (await h.post({ listId: list, kind: "collected" })).json(), { sent: 1 });
  assert.deepEqual(h.forgotten, []);

  // Only FCM configured: iPhones are skipped, not forgotten.
  resetFcmAccessToken();
  const androidOnly = harness({ apns: null, fcm }, send);
  androidOnly.apns = google;
  assert.deepEqual(await (await androidOnly.post({ listId: list, kind: "collected" })).json(), { sent: 1 });
  assert.equal(androidOnly.pushes.some(p => p.url.includes("push.apple.com")), false);
  assert.deepEqual(androidOnly.forgotten, [fcmToken("d")]);
});
