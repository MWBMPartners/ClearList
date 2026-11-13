import assert from "node:assert/strict";
import test from "node:test";
import { bob, fcmToken, id, list, token } from "./scan-fixture.mjs";
import { createNotifyHandler, message, settlementBody, supabaseNotifyStore } from "../functions/list-notify/handler.ts";
import { moneyText } from "../functions/_shared/money.ts";
import { resetProviderToken } from "../functions/list-notify/apns.ts";
import { resetFcmAccessToken } from "../functions/list-notify/fcm.ts";

// list-notify kind "settlement" through the real handler with a stubbed store and stubbed APNs/FCM: no network.
// Which step to announce, who hears it, mute, once per step and the one-a-minute throttle are decided by
// clearlist_prepare_settlement_notification (SQL; settlement-notify.test.mjs).

const settlement = id(70);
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

const notice = fields => ({ id: settlement, event: "pending", amount_minor: 2340, currency: "GBP", converted: false, payer: null, ...fields });
const sendResult = (fields, devices = []) => ({
  status: "send", actor: "Alex", list: { name: "Flat 4", emoji: "🏠", type: "general" },
  settlement: notice(fields), batches: [{ count: 1, names: [], all_done: false, note: null, devices }],
});
const iphone = { token: token("a"), environment: "production", platform: "apns" };
const android = { token: fcmToken("b"), environment: "production", platform: "fcm" };

async function harness(result) {
  resetProviderToken(); resetFcmAccessToken();
  const h = { calls: [], pushes: [], result };
  const store = {
    async user(jwt) { return jwt === "bob-session" ? { id: bob } : null; },
    async prepare() { return h.items ?? assert.fail("an item batch was prepared"); },
    async prepareBill() { return assert.fail("a bill was prepared"); },
    async prepareSettlement(...args) { h.calls.push(args); return h.result; },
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

test("money is written with the currency's ISO exponent, in British English", () => {
  assert.equal(moneyText(2340, "GBP"), "£23.40");
  assert.equal(moneyText(1000, "EUR"), "€10.00");
  assert.equal(moneyText(500, "USD"), "US$5.00");
  assert.equal(moneyText(4953, "JPY"), "JP¥4,953");
  // A code without a symbol is followed by a no-break space, as the apps' formatters write it.
  assert.equal(moneyText(1, "ISK"), "ISK 1");
  assert.equal(moneyText(1234, "KWD"), "KWD 1.234");
  assert.equal(moneyText(12345, "CLF"), "CLF 1.2345");
  // IQD: ISO's 3 digits, not CLDR's 0.
  assert.equal(moneyText(1500, "IQD"), "IQD 1.500");
  assert.equal(moneyText(5, "GBP"), "£0.05");
  assert.equal(moneyText(0, "GBP"), "£0.00");
  // A code with no sign of its own (XXX: Intl's generic "¤") is written as the code with a no-break space, as every
  // other code without a sign (review N8); so is an unknown one.
  assert.equal(moneyText(1, "XXX"), "XXX 0.01");
  assert.equal(moneyText(100, "ZZZ"), "ZZZ 1.00");
  for (const code of ["XXX", "XTS", "XAU", "ZZZ"]) assert.ok(!moneyText(1, code).includes("¤"), code);
  // The largest a payment can be: 20 rows of 10^9.
  assert.equal(moneyText(20000000000, "GBP"), "£200,000,000.00");
  assert.equal(moneyText(1000000007, "GBP"), "£10,000,000.07");
});

test("wording: a payment sent, confirmed or declined; someone else's record names the payer; a converted settle-up doesn't say who paid", () => {
  const body = fields => settlementBody("Alex", notice(fields));
  assert.equal(body({}), "Alex says they paid you £23.40");
  assert.equal(body({ payer: "Vera" }), "Alex says Vera paid you £23.40");
  assert.equal(body({ converted: true, amount_minor: 2799 }), "Alex says you're settled up: £27.99 in total");
  assert.equal(body({ event: "confirmed" }), "Alex confirmed your £23.40");
  assert.equal(body({ event: "confirmed", converted: true, amount_minor: 2799 }), "Alex confirmed your settle-up of £27.99");
  assert.equal(body({ event: "declined" }), "Alex hasn't received your £23.40 yet");
  assert.equal(body({ event: "declined", converted: true, amount_minor: 2799 }), "Alex hasn't agreed to your settle-up of £27.99 yet");
  assert.equal(body({ event: "declined", currency: "JPY", amount_minor: 4953 }), "Alex hasn't received your JP¥4,953 yet");
  // The payer's name is people's own text, cleaned as an actor is; nothing left is "Someone".
  assert.equal(body({ payer: " Ve‮ra\n " }), "Alex says Vera paid you £23.40");
  assert.equal(body({ payer: "​" }), "Alex says Someone paid you £23.40");
  // Through message(): the list's title and the actor cleaned as for every kind.
  const send = { ...sendResult({}), actor: " ‮Sam " };
  assert.deepEqual(message("settlement", send, send.batches[0]), { title: "🏠 Flat 4", body: "Sam says they paid you £23.40" });
  assert.deepEqual(message("settlement", { ...send, actor: "​" }, send.batches[0]).body, "Someone says they paid you £23.40");
});

test("list-notify settlement: settlementId is required, ids are lowercased, and APNs and FCM payloads carry settlementID", async () => {
  const h = await harness(sendResult({}, [iphone, android]));
  for (const bad of [{ listId: list, kind: "settlement" }, { listId: list, kind: "settlement", settlementId: "nope" },
    { listId: list, kind: "settlement", settlementId: 7 }, { listId: list, kind: "settlement", settlementId: settlement, itemIds: [id(21)] },
    { listId: list, kind: "settlement", billId: settlement }, { listId: "nope", kind: "settlement", settlementId: settlement }]) {
    assert.equal((await h.post(bad)).status, 400, JSON.stringify(bad));
  }
  assert.equal(h.calls.length, 0);
  // An empty itemIds is fine, a stray billId changes nothing, and the ids are lower-cased.
  const ok = await h.post({ listId: list.toUpperCase(), kind: "settlement", settlementId: settlement.toUpperCase(), itemIds: [], billId: id(60) });
  assert.deepEqual([ok.status, await ok.json()], [200, { sent: 2 }]);
  assert.deepEqual(h.calls, [[list, settlement, bob]]);

  const alert = { title: "🏠 Flat 4", body: "Alex says they paid you £23.40" };
  const apns = h.pushes.find(p => p.url.includes("api.push.apple.com"));
  assert.deepEqual(apns.body, { aps: { alert, sound: "default", "thread-id": list }, listID: list, settlementID: settlement });
  const fcm = h.pushes.find(p => p.url.includes("fcm.googleapis.com"));
  assert.deepEqual(fcm.body.message.data, { listID: list, settlementID: settlement });
  assert.deepEqual(fcm.body.message.notification, alert);
});

test("list-notify settlement: forbidden, wait (the per-minute throttle) and nothing are the usual answers; a send without its payment is a 500", async () => {
  const h = await harness({ status: "forbidden" });
  const ask = () => h.post({ listId: list, kind: "settlement", settlementId: settlement });
  const refused = await ask();
  assert.deepEqual([refused.status, (await refused.json()).error], [403, "Not allowed to announce this payment"]);
  h.result = { status: "wait", retry_after: 37 };
  const wait = await ask();
  assert.deepEqual([wait.status, await wait.json()], [429, { error: "Too soon", retryAfter: 37 }]);
  h.result = { status: "nothing" };
  assert.deepEqual(await (await ask()).json(), { sent: 0 });
  // A send with no devices (muted, or no app) sends nothing.
  h.result = sendResult({ event: "confirmed" }, []);
  assert.deepEqual(await (await ask()).json(), { sent: 0 });
  h.result = { ...sendResult({}, [iphone]), settlement: undefined };
  assert.equal((await ask()).status, 500);
  assert.equal(h.pushes.length, 0);
});

test("list-notify store adapter: prepareSettlement calls the settlement rpc and insists on the payment it asked about", async () => {
  const calls = [];
  let data = { ...sendResult({ event: "declined", payer: "ignored" }), batches: [{ count: 1, names: [], all_done: false, devices: [
    { token: token("a"), environment: "production" }, { token: "short", environment: "production" }] }] };
  let error = null;
  const store = supabaseNotifyStore({ rpc: async (name, args) => { calls.push([name, args]); return { data, error }; } });
  const sent = await store.prepareSettlement(list, settlement, bob);
  assert.deepEqual(calls, [["clearlist_prepare_settlement_notification", { p_list: list, p_settlement: settlement, p_actor: bob }]]);
  assert.deepEqual([sent.status, sent.settlement, sent.batches[0].devices.length],
    ["send", { id: settlement, event: "declined", amount_minor: 2340, currency: "GBP", converted: false, payer: "ignored" }, 1]);
  for (const status of [{ status: "nothing" }, { status: "forbidden" }, { status: "wait", retry_after: 12 }]) {
    data = status;
    assert.deepEqual(await store.prepareSettlement(list, settlement, bob), status);
  }
  // A payment the database didn't mean, or none, or an unknown step, a bad amount or currency, is refused.
  const send = { status: "send", actor: "Sam", list: { name: "L", emoji: "", type: "" }, batches: [] };
  for (const wrong of [{ ...send, settlement: notice({ id: id(71) }) }, send, { ...send, settlement: notice({ event: "cancelled" }) },
    { ...send, settlement: notice({ amount_minor: -1 }) }, { ...send, settlement: notice({ amount_minor: 1.5 }) },
    { ...send, settlement: notice({ amount_minor: "2340" }) }, { ...send, settlement: notice({ currency: "gbp" }) }]) {
    data = wrong;
    await assert.rejects(store.prepareSettlement(list, settlement, bob), /Invalid notification batch/, JSON.stringify(wrong.settlement));
  }
  error = { message: "boom" };
  await assert.rejects(store.prepareSettlement(list, settlement, bob), /Notification batch failed/);
});

test("other kinds' payloads are unchanged by the settlement kind", async () => {
  const h = await harness(null);
  h.items = { status: "send", actor: "Bob", list: { name: "Party", emoji: "🎉", type: "grocery" }, batches: [
    { count: 2, names: ["Cake", "Crisps"], all_done: false, devices: [iphone, android] }] };
  // A stray settlementId on another kind changes nothing.
  const res = await h.post({ listId: list, kind: "collected", settlementId: settlement });
  assert.deepEqual(await res.json(), { sent: 2 });
  const alert = { title: "🎉 Party", body: "Bob collected Cake and Crisps" };
  assert.equal(h.pushes.find(p => p.url.includes("api.push.apple.com")).init.body,
    JSON.stringify({ aps: { alert, sound: "default", "thread-id": list }, listID: list }));
  const fcm = h.pushes.find(p => p.url.includes("fcm.googleapis.com"));
  assert.deepEqual(fcm.body.message.data, { listID: list });
});
