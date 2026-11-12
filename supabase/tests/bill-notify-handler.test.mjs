import assert from "node:assert/strict";
import test from "node:test";
import { bob, fcmToken, id, list, token } from "./scan-fixture.mjs";
import { createNotifyHandler, message, noticeMerchant, supabaseNotifyStore } from "../functions/list-notify/handler.ts";
import { resetProviderToken } from "../functions/list-notify/apns.ts";
import { resetFcmAccessToken } from "../functions/list-notify/fcm.ts";

// list-notify kind "bill" through the real handler with a stubbed store and stubbed APNs/FCM: no network.
// Who hears a bill, mute, dedupe and the one-a-minute throttle are decided by
// clearlist_prepare_bill_notification (SQL; bill-notify.test.mjs).

const bill = id(60);
async function keys() {
  const pem = async pair => {
    const pkcs8 = Buffer.from(await crypto.subtle.exportKey("pkcs8", pair.privateKey)).toString("base64");
    return `-----BEGIN PRIVATE KEY-----\n${pkcs8.match(/.{1,64}/g).join("\n")}\n-----END PRIVATE KEY-----\n`;
  };
  const ec = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const rsa = await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048,
    publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
  return {
    apns: { teamID: "TEAM123456", keyID: "KEY1234567", bundleID: "com.mwbm.Clearlist", privateKey: await pem(ec) },
    fcm: { projectID: "clearlist-test", clientEmail: "push@clearlist-test.iam.gserviceaccount.com", privateKey: await pem(rsa) },
  };
}

const sendResult = (source, merchant, devices) => ({
  status: "send", actor: "Sam", list: { name: "Curry night", emoji: "🍛", type: "bills" },
  bill: { id: bill, merchant, source }, batches: [{ count: 0, names: [], all_done: false, devices }],
});
const iphone = { token: token("a"), environment: "production", platform: "apns" };
const android = { token: fcmToken("b"), environment: "production", platform: "fcm" };

async function harness(result) {
  resetProviderToken(); resetFcmAccessToken();
  const h = { calls: [], pushes: [], result };
  const store = {
    async user(jwt) { return jwt === "bob-session" ? { id: bob } : null; },
    async prepare() { return h.items ?? assert.fail("an item batch was prepared"); },
    async prepareBill(...args) { h.calls.push(args); return h.result; },
    async forget() {},
  };
  h.handler = createNotifyHandler(store, await keys(), async (url, init) => {
    const body = init.body.startsWith("{") ? JSON.parse(init.body) : init.body;
    h.pushes.push({ url, init, body });
    return url.includes("oauth2") ? Response.json({ access_token: "fcm-token", expires_in: 3600 }) : new Response(null, { status: 200 });
  });
  h.post = body => h.handler(new Request("https://example.test/list-notify", {
    method: "POST", headers: { Authorization: "Bearer bob-session" }, body: JSON.stringify(body) }));
  return h;
}

test("wording: scanned or added, with or without a merchant; merchants are bounded", () => {
  const send = merchant => source => sendResult(source, merchant, []);
  const body = (source, merchant) => message("bill", sendResult(source, merchant, []), sendResult(source, merchant, []).batches[0]).body;
  assert.equal(body("scan", "Dishoom"), "Sam scanned a receipt at Dishoom — pick what you had");
  assert.equal(body("scan", null), "Sam scanned a receipt — pick what you had");
  assert.equal(body("manual", "Dishoom"), "Sam added a bill at Dishoom — pick what you had");
  assert.equal(body("manual", null), "Sam added a bill — pick what you had");
  assert.equal(body("scan", "  \n "), "Sam scanned a receipt — pick what you had");
  assert.equal(message("bill", sendResult("scan", null, []), sendResult("scan", null, []).batches[0]).title, "🍛 Curry night");
  assert.equal(typeof send, "function");

  // The §4.2 vectors.
  assert.equal(noticeMerchant("Dishoom Covent Garden"), "Dishoom Covent Garden");
  assert.equal(noticeMerchant("  Dishoom\n\tKing's Cross "), "Dishoom King's Cross");
  assert.equal(noticeMerchant("a".repeat(60)), "a".repeat(39) + "…");
  assert.equal(noticeMerchant("‮moordish"), "moordish");
  assert.equal(noticeMerchant(""), null);
  assert.equal(noticeMerchant(null), null);
  assert.equal(noticeMerchant(42), null);
  // Exactly 40 stays; 41 is cut to 39 + the ellipsis; a trailing space before the cut is trimmed.
  assert.equal(noticeMerchant("b".repeat(40)), "b".repeat(40));
  assert.equal(noticeMerchant("b".repeat(41)), "b".repeat(39) + "…");
  assert.equal(noticeMerchant("c".repeat(38) + " " + "d".repeat(10)), "c".repeat(38) + "…");
  // Graphemes, not code units: 41 flags (two code points each) are cut at a cluster boundary.
  const flag = "\u{1F1EC}\u{1F1E7}";
  assert.equal(noticeMerchant(flag.repeat(41)), flag.repeat(39) + "\u2026");
  assert.equal(noticeMerchant(flag.repeat(40)), flag.repeat(40));
  assert.equal(noticeMerchant("Café".repeat(10)), "Café".repeat(10));
  assert.equal(noticeMerchant("​‍⁠﻿\u0000"), null);
  // The alert, with a 60-character merchant, carries the cut name.
  assert.equal(body("scan", "x".repeat(60)), `Sam scanned a receipt at ${"x".repeat(39)}… — pick what you had`);
});

test("merchants: ZWJ and ZWNJ are kept inside emoji and words; every invisible character goes", () => {
  const family = "\u{1F468}\u200D\u{1F469}\u200D\u{1F467}";
  assert.equal(noticeMerchant(`${family} Family`), `${family} Family`);
  assert.equal(noticeMerchant("\u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645"), "\u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645");
  // An emoji ZWJ sequence counts as one grapheme toward the 40.
  assert.equal(noticeMerchant(family.repeat(41)), family.repeat(39) + "\u2026");
  // A joiner alone, or beside a space, goes; so do the characters the first cleaner missed.
  assert.equal(noticeMerchant("\u200DDishoom \u200C"), "Dishoom");
  assert.equal(noticeMerchant("Dish\u00ADoom\u180E\u2061\u{E0041}\uFFF9\u3164\uFFA0\u115F\u1160\u206A"), "Dishoom");
  assert.equal(noticeMerchant("\u00AD\u3164\u{E0041}"), null);
  // The flag of England (an emoji tag sequence) stays whole.
  const england = "\u{1F3F4}\u{E0067}\u{E0062}\u{E0065}\u{E006E}\u{E0067}\u{E007F}";
  assert.equal(noticeMerchant(`The ${england} Arms`), `The ${england} Arms`);
});

test("list-notify bill: billId is required, the bill must be the list's, and APNs and FCM payloads carry billID", async () => {
  const h = await harness(sendResult("scan", "Dishoom Covent Garden", [iphone, android]));
  for (const bad of [{ listId: list, kind: "bill" }, { listId: list, kind: "bill", billId: "nope" }, { listId: list, kind: "bill", billId: 7 },
    { listId: list, kind: "bill", billId: bill, itemIds: [id(21)] }]) {
    assert.equal((await h.post(bad)).status, 400, JSON.stringify(bad));
  }
  assert.equal(h.calls.length, 0);
  // An empty itemIds is fine; the ids are lower-cased.
  const ok = await h.post({ listId: list.toUpperCase(), kind: "bill", billId: bill.toUpperCase(), itemIds: [] });
  assert.deepEqual([ok.status, await ok.json()], [200, { sent: 2 }]);
  assert.deepEqual(h.calls, [[list, bill, bob]]);

  const alert = { title: "🍛 Curry night", body: "Sam scanned a receipt at Dishoom Covent Garden — pick what you had" };
  const apns = h.pushes.find(p => p.url.includes("api.push.apple.com"));
  assert.deepEqual(apns.body, { aps: { alert, sound: "default", "thread-id": list }, listID: list, billID: bill });
  const fcm = h.pushes.find(p => p.url.includes("fcm.googleapis.com"));
  assert.deepEqual(fcm.body.message.data, { listID: list, billID: bill });
  assert.deepEqual(fcm.body.message.notification, alert);
});

test("list-notify bill: forbidden, wait (the per-minute throttle) and nothing are the usual answers", async () => {
  const h = await harness({ status: "forbidden" });
  const ask = () => h.post({ listId: list, kind: "bill", billId: bill });
  assert.equal((await ask()).status, 403);
  h.result = { status: "wait", retry_after: 37 };
  const wait = await ask();
  assert.deepEqual([wait.status, await wait.json()], [429, { error: "Too soon", retryAfter: 37 }]);
  h.result = { status: "nothing" };
  assert.deepEqual(await (await ask()).json(), { sent: 0 });
  assert.equal(h.pushes.length, 0);
  // A send with no devices (everyone muted or no app) sends nothing.
  h.result = sendResult("manual", "Dishoom", []);
  assert.deepEqual(await (await ask()).json(), { sent: 0 });
  assert.equal(h.pushes.length, 0);
});

test("other kinds' push payloads are unchanged", async () => {
  const h = await harness(null);
  h.items = { status: "send", actor: "Bob", list: { name: "Party", emoji: "🎉", type: "grocery" }, batches: [
    { count: 2, names: ["Cake", "Crisps"], all_done: false, devices: [iphone, android] }] };
  // A stray billId on another kind changes nothing.
  const res = await h.post({ listId: list, kind: "collected", billId: bill });
  assert.deepEqual(await res.json(), { sent: 2 });
  const alert = { title: "🎉 Party", body: "Bob collected Cake and Crisps" };
  assert.equal(h.pushes.find(p => p.url.includes("api.push.apple.com")).init.body,
    JSON.stringify({ aps: { alert, sound: "default", "thread-id": list }, listID: list }));
  const fcm = h.pushes.find(p => p.url.includes("fcm.googleapis.com"));
  assert.equal(fcm.init.body, JSON.stringify({ message: { token: fcmToken("b"), notification: alert, data: { listID: list },
    android: { priority: "HIGH", ttl: "86400s", notification: { channel_id: "shared_lists", sound: "default" } } } }));
});

test("list-notify store adapter: prepareBill calls the bill rpc and insists on the bill it asked about", async () => {
  const calls = [];
  let data = { status: "send", actor: "Sam", list: { name: "Curry night", emoji: "🍛", type: "bills" },
    bill: { id: bill, merchant: "Dishoom", source: "scan" }, batches: [{ count: 0, names: [], all_done: false, devices: [
      { token: token("a"), environment: "production" }, { token: "short", environment: "production" }] }] };
  let error = null;
  const store = supabaseNotifyStore({ rpc: async (name, args) => { calls.push([name, args]); return { data, error }; } });
  const sent = await store.prepareBill(list, bill, bob);
  assert.deepEqual(calls, [["clearlist_prepare_bill_notification", { p_list: list, p_bill: bill, p_actor: bob }]]);
  assert.deepEqual([sent.status, sent.bill, sent.batches[0].devices.length], ["send", { id: bill, merchant: "Dishoom", source: "scan" }, 1]);
  for (const status of [{ status: "nothing" }, { status: "forbidden" }, { status: "wait", retry_after: 12 }]) {
    data = status;
    assert.deepEqual(await store.prepareBill(list, bill, bob), status);
  }
  // A bill the database didn't mean, or none, or an unknown source, is refused.
  const send = { status: "send", actor: "Sam", list: { name: "L", emoji: "", type: "" }, batches: [] };
  for (const wrong of [{ ...send, bill: { id: id(61), merchant: null, source: "scan" } }, send, { ...send, bill: { id: bill, merchant: null, source: "import" } }]) {
    data = wrong;
    await assert.rejects(store.prepareBill(list, bill, bob), /Invalid notification batch/);
  }
  error = { message: "boom" };
  await assert.rejects(store.prepareBill(list, bill, bob), /Notification batch failed/);
});
