// End-to-end encrypted push alerts (docs/gdpr/PUSH_E2E.md): the crypto against the shared vectors (push-e2e-vectors.json,
// which the iOS and Android tests read too), the payload shapes, and both notifiers sealing for devices that have a key
// while devices without one get today's alert. No network: APNs and FCM are stubbed. The SQL half is
// push-e2e-sql.test.mjs; what Apple and Google see is scanned for canaries in gdpr-third-party.test.mjs.
import assert from "node:assert/strict";
import { createCipheriv, createDecipheriv, createHash, randomBytes } from "node:crypto";
import { readFileSync } from "node:fs";
import test from "node:test";
import {
  aadText, apnsPayloadFor, apnsSealedPayload, decodeDeviceKey, DEFAULT_PUSH_POLICY, deliveryFor, E2E_VERSION, fcmMessageFor,
  fitAlert, GENERIC_ALERT, keyID, MAX_PLAINTEXT_BYTES, openAlert, PAD_BLOCK, parseKeys, plaintextBytes, pushPolicy, sealAlert,
  TITLE_MAX_BYTES, TITLE_MAX_GRAPHEMES,
} from "../functions/_shared/push-e2e.ts";
import { graphemes } from "../functions/_shared/notice-text.ts";
import { createNotifyHandler, message } from "../functions/list-notify/handler.ts";
import { resetProviderToken } from "../functions/list-notify/apns.ts";
import { resetFcmAccessToken } from "../functions/list-notify/fcm.ts";
import { alertContent, pushPayload, runNotify } from "../functions/inbox-worker/notify.ts";
import { captureConsole } from "./gdpr/capture.mjs";
import { pushKeys } from "./notify-fixtures.mjs";
import { fcmToken, id, token } from "./scan-fixture.mjs";

const VECTORS = JSON.parse(readFileSync(new URL("./push-e2e-vectors.json", import.meta.url), "utf8"));
const bytes = b64 => new Uint8Array(Buffer.from(b64, "base64"));
const b64 = u8 => Buffer.from(u8).toString("base64");
const contentOf = v => ({ category: v.category, ...v.alert });
/** A fresh device key, as an app makes one: 32 random bytes, standard base64. */
const newKey = () => b64(randomBytes(32));

// ── The vectors ─────────────────────────────────────────────────────────────────────────────────────────────────────

test("vectors: node:crypto re-derives every ciphertext, and the server seals the same bytes", async () => {
  assert.equal(VECTORS.version, E2E_VERSION);
  assert.deepEqual(VECTORS.generic, { ...GENERIC_ALERT });
  assert.ok(VECTORS.vectors.length >= 5);
  for (const v of VECTORS.vectors) {
    const key = bytes(v.key), nonce = bytes(v.nonce);
    assert.equal(key.length, 32, v.name);
    assert.equal(nonce.length, 12, v.name);
    // The key id and the AAD, by their definitions.
    assert.equal(v.kid, createHash("sha256").update(key).digest().subarray(0, 4).toString("hex"), v.name);
    assert.equal(await keyID(key), v.kid, v.name);
    assert.equal(v.aad, `clearlist-push:1:${v.category}:${v.id}`, v.name);
    assert.equal(aadText(v.category, v.id), v.aad, v.name);
    // The padded plaintext: the JSON, then spaces to a multiple of 256.
    const padded = Buffer.alloc(v.padded_length, 0x20);
    Buffer.from(v.plaintext, "utf8").copy(padded);
    assert.equal(v.padded_length % PAD_BLOCK, 0, v.name);
    assert.ok(Buffer.byteLength(v.plaintext) <= v.padded_length && Buffer.byteLength(v.plaintext) > v.padded_length - PAD_BLOCK, v.name);
    assert.deepEqual(Buffer.from(plaintextBytes(v.alert)), padded, v.name);
    // node:crypto, independently: the same ciphertext and tag.
    const cipher = createCipheriv("aes-256-gcm", key, nonce, { authTagLength: 16 });
    cipher.setAAD(Buffer.from(v.aad, "utf8"));
    assert.equal(Buffer.concat([cipher.update(padded), cipher.final(), cipher.getAuthTag()]).toString("base64"), v.ciphertext, v.name);
    // The server's sealer, given the vector's id and nonce: the same envelope, byte for byte.
    assert.deepEqual(await sealAlert(key, contentOf(v), { id: v.id, nonce }), v.envelope, v.name);
    assert.equal(v.envelope.c, v.ciphertext, v.name);
    // And the example payloads are what the server builds around that envelope.
    assert.deepEqual(apnsSealedPayload({ ...contentOf(v), apnsCategory: v.apns.aps.category }, v.envelope), v.apns, v.name);
    assert.deepEqual((await fcmMessageFor(contentOf(v), { mode: "generic" })).data, v.alert.data, "a generic FCM message keeps the routing ids");
    assert.deepEqual(v.fcm_data, { v: "1", kid: v.kid, cat: v.category, id: v.id, n: v.nonce, c: v.ciphertext }, v.name);
  }
});

test("vectors: a device opens each one to the alert, from the APNs envelope and from the FCM data map", async () => {
  for (const v of VECTORS.vectors) {
    assert.deepEqual(await openAlert([bytes(v.key)], v.envelope), v.alert, v.name);
    assert.deepEqual(await openAlert([bytes(v.key)], v.apns.e2e), v.alert, v.name);
    assert.deepEqual(await openAlert([bytes(v.key)], v.fcm_data), v.alert, v.name);
    // node:crypto opens it too, and the trailing bytes are spaces only.
    const decipher = createDecipheriv("aes-256-gcm", bytes(v.key), bytes(v.nonce), { authTagLength: 16 });
    decipher.setAAD(Buffer.from(v.aad, "utf8"));
    const sealed = Buffer.from(v.ciphertext, "base64");
    decipher.setAuthTag(sealed.subarray(sealed.length - 16));
    const plain = Buffer.concat([decipher.update(sealed.subarray(0, sealed.length - 16)), decipher.final()]);
    assert.equal(plain.toString("utf8").trimEnd(), v.plaintext, v.name);
    assert.ok(plain.subarray(Buffer.byteLength(v.plaintext)).every(b => b === 0x20), v.name);
  }
  // After a rotation the device still holds the previous key; the envelope's kid picks it.
  const r = VECTORS.rotation;
  assert.deepEqual(await openAlert(r.keys.map(bytes), r.envelope), r.alert);
});

test("vectors: every failure case gives the generic text (null), never a partial alert", async () => {
  assert.ok(VECTORS.failures.length >= 10);
  for (const f of VECTORS.failures) assert.equal(await openAlert(f.keys.map(bytes), f.envelope), null, f.name);
  // And shapes a device must not trip over.
  const [v] = VECTORS.vectors;
  for (const envelope of [{}, { ...v.envelope, c: "%%%" }, { ...v.envelope, n: undefined }, { ...v.envelope, v: "2" }, { ...v.envelope, kid: 5 }]) {
    assert.equal(await openAlert([bytes(v.key)], envelope), null, JSON.stringify(envelope).slice(0, 60));
  }
  assert.equal(await openAlert([], v.envelope), null, "no key at all");
});

// ── Keys, policy and delivery ───────────────────────────────────────────────────────────────────────────────────────

test("device keys: canonical standard base64 of 32 bytes, not all zero; anything else is refused", () => {
  const [v] = VECTORS.vectors;
  assert.deepEqual(decodeDeviceKey(v.key), bytes(v.key));
  for (let i = 0; i < 50; i++) { const k = newKey(); assert.equal(b64(decodeDeviceKey(k)), k); }
  for (const bad of [
    "", null, 42, v.key.slice(0, -1), `${v.key}=`, v.key.replace("=", ""), b64(randomBytes(31)), b64(randomBytes(33)),
    b64(Buffer.alloc(32)), `${v.key.slice(0, 42)}9=`, v.key.replace(/A/, "-"), ` ${v.key}`, Buffer.from(randomBytes(32)).toString("hex"),
  ]) assert.equal(decodeDeviceKey(bad), null, String(bad));
});

test("delivery: a key seals; no key keeps today's plaintext until PUSH_LEGACY_PLAINTEXT=off; a failed lookup never sends plaintext", () => {
  const key = newKey();
  const keys = new Map([[token("a"), key], [token("b"), "not a key"]]);
  assert.equal(deliveryFor(token("a"), keys).mode, "sealed");
  assert.deepEqual(deliveryFor(token("a"), keys).key, bytes(key));
  assert.equal(deliveryFor(token("b"), keys).mode, "generic", "a stored key that won't decode never falls back to plaintext");
  assert.equal(deliveryFor(token("c"), keys).mode, "legacy");
  assert.equal(deliveryFor(token("c"), keys, { legacyPlaintext: false }).mode, "generic");
  assert.equal(deliveryFor(token("a"), keys, { legacyPlaintext: false }).mode, "sealed");
  for (const policy of [DEFAULT_PUSH_POLICY, { legacyPlaintext: false }]) {
    assert.equal(deliveryFor(token("a"), null, policy).mode, "generic");
    assert.equal(deliveryFor(token("c"), null, policy).mode, "generic");
  }
  assert.deepEqual([pushPolicy(undefined), pushPolicy(""), pushPolicy("on"), pushPolicy("false"), pushPolicy("off"), pushPolicy(" OFF ")]
    .map(p => p.legacyPlaintext), [true, true, true, true, false, false]);
  assert.deepEqual(parseKeys([{ token: "t", key: "k" }, { token: 1, key: "x" }, null, "x", { token: "u" }]), new Map([["t", "k"]]));
  assert.deepEqual(parseKeys(null), new Map());
});

// ── Sizes, padding and freshness ────────────────────────────────────────────────────────────────────────────────────

test("sizes: an oversized alert is cut by graphemes before sealing, and both payloads stay under 4096 bytes", async () => {
  const key = bytes(newKey());
  const family = "\u{1F468}‍\u{1F469}‍\u{1F467}‍\u{1F466}";
  const listID = id(5), billID = id(60);
  const huge = { category: "list", title: `🛒 ${family.repeat(400)}`, body: `${"Ava ".repeat(10)}${"é".repeat(1500)} ${family.repeat(200)}`,
    thread: listID, data: { listID, billID } };
  const fitted = fitAlert(huge);
  assert.ok(Buffer.byteLength(JSON.stringify(fitted)) <= MAX_PLAINTEXT_BYTES);
  assert.ok(graphemes(fitted.title).length <= TITLE_MAX_GRAPHEMES);
  assert.ok(Buffer.byteLength(JSON.stringify(fitted.title)) <= TITLE_MAX_BYTES);
  assert.ok(Buffer.byteLength(fitted.body) > 1000, "the body keeps most of the room");
  assert.ok(fitted.title.endsWith("…") && fitted.body.endsWith("…"));
  // Cut at grapheme boundaries: every cluster kept is one of the source's (the family emoji is never split).
  const source = new Set([...graphemes(huge.title), ...graphemes(huge.body)]);
  for (const g of [...graphemes(fitted.title), ...graphemes(fitted.body)].filter(g => g !== "…")) assert.ok(source.has(g), JSON.stringify(g));
  assert.deepEqual(fitted.data, huge.data, "routing ids are never cut");

  const apns = await apnsPayloadFor(huge, { mode: "sealed", key });
  const fcm = await fcmMessageFor(huge, { mode: "sealed", key });
  assert.ok(Buffer.byteLength(JSON.stringify(apns)) <= 4096, `APNs ${Buffer.byteLength(JSON.stringify(apns))}`);
  const fcmData = Object.entries(fcm.data).reduce((n, [k, val]) => n + Buffer.byteLength(k) + Buffer.byteLength(val), 0);
  assert.ok(fcmData <= 4096, `FCM data ${fcmData}`);
  assert.deepEqual(await openAlert([key], apns.e2e), fitted);
  // An everyday alert is not touched.
  const plain = { category: "list", title: "🎉 Party", body: "Bob collected Cake", thread: listID, data: { listID } };
  assert.deepEqual(fitAlert(plain), { title: plain.title, body: plain.body, thread: listID, data: { listID } });
  // A lone surrogate (from stored text) becomes U+FFFD, so every device's JSON parser takes it.
  assert.equal(fitAlert({ ...plain, body: "Bob \uD800 x" }).body, "Bob \uFFFD x");
});

test("padding and freshness: short alerts are the same length to Apple and Google; every seal has a new nonce and id", async () => {
  const key = bytes(newKey());
  const base = { category: "list", thread: id(5), data: { listID: id(5) } };
  const short = await sealAlert(key, { ...base, title: "🎉 Party", body: "Bob is at the shop. Add anything you need now." });
  const shorter = await sealAlert(key, { ...base, title: "A", body: "B" });
  assert.equal(short.c.length, shorter.c.length);
  assert.equal(bytes(short.c).length, PAD_BLOCK + 16);
  const again = await sealAlert(key, { ...base, title: "A", body: "B" });
  assert.notEqual(again.n, shorter.n);
  assert.notEqual(again.id, shorter.id);
  assert.notEqual(again.c, shorter.c);
  assert.match(again.id, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  assert.equal(bytes(again.n).length, 12);
  // The envelope's clear fields, and nothing else.
  assert.deepEqual(Object.keys(again).sort(), ["c", "cat", "id", "kid", "n", "v"]);
});

// ── Category live (docs/widgets/DESIGN.md §7.3; PUSH_E2E §3.9) ──────────────────────────────────────────────────

test("category live: seals and opens with the reference opener; its AAD binds live; never plaintext or a generic alert", async () => {
  const key = bytes(newKey());
  const content = { category: "live", title: "", body: "", thread: "live",
    data: { live: "shopping", listIDs: `${id(5)},${id(6)}`, checked: "7", total: "12" } };
  // Empty titles and bodies are left alone; the padding is a list alert's.
  assert.deepEqual(fitAlert(content), { title: "", body: "", thread: "live", data: content.data });
  const envelope = await sealAlert(key, content);
  assert.equal(envelope.cat, "live");
  assert.equal(bytes(envelope.c).length, PAD_BLOCK + 16);
  assert.deepEqual(await openAlert([key], envelope), { title: "", body: "", thread: "live", data: content.data });
  // The AAD binds the category: the same envelope relabelled as list (or inbox) opens to nothing, and the AADs differ.
  assert.notEqual(aadText("live", envelope.id), aadText("list", envelope.id));
  for (const cat of ["list", "inbox", "lives"]) assert.equal(await openAlert([key], { ...envelope, cat }), null, cat);
  // A list alert relabelled as live opens to nothing either.
  const list = await sealAlert(key, { category: "list", title: "🎉 Party", body: "Bob collected Cake", thread: id(5), data: { listID: id(5) } });
  assert.equal(await openAlert([key], { ...list, cat: "live" }), null);
  // FCM: sealed for a device with a key; null (nothing is sent) for a device without one, under either policy.
  const sealed = await fcmMessageFor(content, { mode: "sealed", key });
  assert.equal(sealed.notification, undefined);
  assert.equal(sealed.data.cat, "live");
  assert.deepEqual(await openAlert([key], sealed.data), { title: "", body: "", thread: "live", data: content.data });
  assert.equal(await fcmMessageFor(content, { mode: "generic" }), null);
  assert.equal(await fcmMessageFor(content, { mode: "legacy" }), null);
  // A list alert is unchanged by it.
  assert.deepEqual((await fcmMessageFor({ category: "list", title: "T", body: "B", thread: id(5), data: { listID: id(5) } }, { mode: "legacy" })).notification,
    { title: "T", body: "B" });
});

// ── list-notify ─────────────────────────────────────────────────────────────────────────────────────────────────────

const iphoneKeyed = { token: token("a"), environment: "production", platform: "apns" };
const androidKeyed = { token: fcmToken("b"), environment: "production", platform: "fcm" };
const iphoneOld = { token: token("c"), environment: "sandbox", platform: "apns" };
const androidOld = { token: fcmToken("d"), environment: "production", platform: "fcm" };
const DEVICE_KEYS = new Map([[iphoneKeyed.token, newKey()], [androidKeyed.token, newKey()]]);
const keyOf = t => bytes(DEVICE_KEYS.get(t));

/** list-notify over a stubbed store and stubbed APNs/FCM: every request out, and what each device received. */
async function listNotify(result, request, { keys = DEVICE_KEYS, lookup, policy } = {}) {
  resetProviderToken(); resetFcmAccessToken();
  const out = [];
  const lookups = [];
  const store = {
    async user() { return { id: id(2) }; }, async forget() {},
    async prepare() { return result; }, async prepareBill() { return result; }, async prepareSettlement() { return result; },
    keys: lookup ?? (async tokens => { lookups.push(tokens); return new Map(tokens.filter(t => keys.has(t)).map(t => [t, keys.get(t)])); }),
  };
  const config = { ...(await pushKeys()), ...(policy ? { policy } : {}) };
  const handler = createNotifyHandler(store, config, async (url, init) => {
    if (String(url).includes("oauth2")) return Response.json({ access_token: "fcm-access", expires_in: 3600 });
    out.push({ url: String(url), headers: init.headers, body: init.body, json: JSON.parse(init.body) });
    return new Response(null, { status: 200 });
  });
  const res = await handler(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer s" }, body: JSON.stringify(request) }));
  const apnsTo = t => out.find(o => o.url.endsWith(`/3/device/${t}`))?.json;
  const fcmTo = t => out.find(o => o.json.message?.token === t)?.json.message;
  return { res, out, lookups, apnsTo, fcmTo };
}

const sendOf = (devices, extra = {}) => ({ status: "send", actor: "Siobhán Ní Bhriain", list: { name: "Party", emoji: "🎉", type: "grocery" },
  batches: [{ count: 2, names: ["Cake", "Crisps"], all_done: false, note: null, devices }], ...extra });

test("list-notify: a device with a key gets a sealed alert that opens to today's text; one without gets today's payload, byte for byte", async () => {
  const send = sendOf([iphoneKeyed, androidKeyed, iphoneOld, androidOld]);
  const listID = id(5);
  const { res, out, lookups, apnsTo, fcmTo } = await listNotify(send, { listId: listID, kind: "collected" });
  assert.deepEqual(await res.json(), { sent: 4 });
  assert.equal(out.length, 4);
  assert.deepEqual(lookups, [[iphoneKeyed.token, androidKeyed.token, iphoneOld.token, androidOld.token]], "one lookup for the whole send");
  const today = message("collected", send, send.batches[0]);
  assert.deepEqual(today, { title: "🎉 Party", body: "Siobhán Ní Bhriain collected Cake and Crisps" });

  // iPhone with a key: generic text, mutable-content, the category as the thread, the envelope; nothing else.
  const a = apnsTo(iphoneKeyed.token);
  assert.deepEqual(Object.keys(a).sort(), ["aps", "e2e"]);
  assert.deepEqual(a.aps, { alert: { title: "ClearList", body: "New activity" }, sound: "default", "mutable-content": 1, "thread-id": "list" });
  assert.deepEqual(await openAlert([keyOf(iphoneKeyed.token)], a.e2e), { ...today, thread: listID, data: { listID } });
  assert.equal(await openAlert([keyOf(androidKeyed.token)], a.e2e), null, "another device's key opens nothing");
  // Android with a key: a data-only message (the app posts it), no notification block, no channel in clear.
  const b = fcmTo(androidKeyed.token);
  assert.deepEqual(Object.keys(b).sort(), ["android", "data", "token"]);
  assert.deepEqual(b.android, { priority: "HIGH", ttl: "86400s" });
  assert.deepEqual(Object.keys(b.data).sort(), ["c", "cat", "id", "kid", "n", "v"]);
  assert.deepEqual([b.data.v, b.data.cat], ["1", "list"]);
  assert.deepEqual(await openAlert([keyOf(androidKeyed.token)], b.data), { ...today, thread: listID, data: { listID } });
  // Without a key: exactly today's payloads.
  assert.deepEqual(apnsTo(iphoneOld.token), { aps: { alert: today, sound: "default", "thread-id": listID }, listID });
  assert.deepEqual(fcmTo(androidOld.token), { token: androidOld.token, notification: today, data: { listID },
    android: { priority: "HIGH", ttl: "86400s", notification: { channel_id: "shared_lists", sound: "default" } } });
  // The headers are today's for every device (alert push type: the extension runs on an alert with mutable-content).
  for (const o of out.filter(o => /(^|\.)push\.apple\.com$/.test(new URL(String(o.url)).hostname))) assert.equal(o.headers["apns-push-type"], "alert");
});

test("list-notify: a bill's and a payment's ids ride inside the envelope, not beside it", async () => {
  const listID = id(5), billID = id(60), settlementID = id(61);
  for (const [request, extra, opens] of [
    [{ listId: listID, kind: "bill", billId: billID }, { bill: { id: billID, merchant: "Dishoom", source: "scan" } }, { billID }],
    [{ listId: listID, kind: "settlement", settlementId: settlementID },
      { settlement: { id: settlementID, event: "pending", amount_minor: 2340, currency: "GBP", converted: false, payer: null } }, { settlementID }],
  ]) {
    const send = sendOf([iphoneKeyed, androidKeyed], extra);
    const { apnsTo, fcmTo } = await listNotify(send, request);
    const a = apnsTo(iphoneKeyed.token), b = fcmTo(androidKeyed.token);
    for (const raw of [JSON.stringify(a), JSON.stringify(b)]) {
      for (const secret of [listID, ...Object.values(opens), "Dishoom", "£23.40", "Siobh"]) assert.ok(!raw.includes(secret), `${request.kind}: ${secret} in clear`);
    }
    const opened = await openAlert([keyOf(iphoneKeyed.token)], a.e2e);
    assert.deepEqual(opened, { ...message(request.kind, send, send.batches[0]), thread: listID, data: { listID, ...opens } });
    assert.deepEqual(await openAlert([keyOf(androidKeyed.token)], b.data), opened);
  }
});

test("list-notify: PUSH_LEGACY_PLAINTEXT=off sends a device without a key the generic text with today's routing ids", async () => {
  const send = sendOf([iphoneKeyed, iphoneOld, androidOld]);
  const listID = id(5);
  const { apnsTo, fcmTo } = await listNotify(send, { listId: listID, kind: "collected" }, { policy: { legacyPlaintext: false } });
  assert.deepEqual(apnsTo(iphoneOld.token), { aps: { alert: { title: "ClearList", body: "New activity" }, sound: "default", "thread-id": listID }, listID });
  assert.deepEqual(fcmTo(androidOld.token).notification, { title: "ClearList", body: "New activity" });
  assert.deepEqual(fcmTo(androidOld.token).data, { listID });
  assert.ok(apnsTo(iphoneKeyed.token).e2e, "a keyed device is sealed whatever the switch");
});

test("list-notify: a failed key lookup sends every device the generic text, logs one fixed line and never the key", async () => {
  const key = DEVICE_KEYS.get(iphoneKeyed.token);
  const send = sendOf([iphoneKeyed, androidKeyed, iphoneOld]);
  const { lines, result } = await captureConsole(() => listNotify(send, { listId: id(5), kind: "collected" },
    { lookup: async () => { throw new Error(`lookup broke near ${key}`); } }));
  for (const t of [iphoneKeyed.token, iphoneOld.token]) assert.deepEqual(result.apnsTo(t).aps.alert, { title: "ClearList", body: "New activity" });
  assert.deepEqual(result.fcmTo(androidKeyed.token).notification, { title: "ClearList", body: "New activity" });
  assert.deepEqual(lines, ["Push keys lookup failed"]);
  assert.ok(!result.out.some(o => o.body.includes(key)), "the key never travels");
  assert.deepEqual(await result.res.json(), { sent: 3 });
});

test("list-notify: only devices a configured service reaches are looked up", async () => {
  resetProviderToken(); resetFcmAccessToken();
  const lookups = [];
  const send = sendOf([iphoneKeyed, androidKeyed]);
  const store = { async user() { return { id: id(2) }; }, async forget() {}, async prepare() { return send; },
    async keys(t) { lookups.push(t); return new Map(); } };
  const handler = createNotifyHandler(store, { apns: (await pushKeys()).apns, fcm: null }, async () => new Response(null, { status: 200 }));
  await handler(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer s" }, body: JSON.stringify({ listId: id(5), kind: "collected" }) }));
  assert.deepEqual(lookups, [[iphoneKeyed.token]]);
});

// ── The Smart Inbox notifier ────────────────────────────────────────────────────────────────────────────────────────

async function inboxRun({ keys = DEVICE_KEYS, lookup, policy } = {}) {
  resetProviderToken(); resetFcmAccessToken();
  const k = await pushKeys();
  const sent = [];
  const logs = [];
  const fetcher = async (url, init) => {
    if (String(url).includes("oauth2")) return Response.json({ access_token: "fcm-access", expires_in: 3600 });
    sent.push({ url: String(url), json: JSON.parse(init.body), body: init.body });
    return new Response(null, { status: 200 });
  };
  const owner = id(9), importID = id(3);
  const store = {
    async candidates() { return { digest: [], urgent: [{ owner_id: owner, import_id: importID, action_id: id(4), kind: "trip.create", reason: "time_conflict", version: 1, updated_at: "2026-12-18T10:00:00Z" }] }; },
    async owners() { return [{ owner_id: owner, digest: false, urgent: true }]; },
    async context() { return { time_zone: "Europe/London", today: "2026-12-18", actions: [], shared_trips: [], devices: [iphoneKeyed, androidKeyed, iphoneOld, androidOld] }; },
    async record() { return true; }, async forget() {},
    keys: lookup ?? (async tokens => new Map(tokens.filter(t => keys.has(t)).map(t => [t, keys.get(t)]))),
  };
  const summary = await runNotify({ store, push: { config: k.apns, fetcher }, fcm: { config: k.fcm, fetcher }, now: () => Date.UTC(2026, 11, 18, 12),
    log: l => logs.push(l), ...(policy ? { policy } : {}) });
  const apnsTo = t => sent.find(o => o.url.endsWith(`/3/device/${t}`))?.json;
  const fcmTo = t => sent.find(o => o.json.message?.token === t)?.json.message;
  return { summary, sent, logs, apnsTo, fcmTo, importID };
}

test("inbox notifier: sealed for a device with a key (category inbox), today's content-free payload for one without", async () => {
  const { summary, apnsTo, fcmTo, importID } = await inboxRun();
  assert.equal(summary.delivered, 4);
  const plan = { kind: "urgent", count: 1, importID };
  const today = alertContent(plan);
  const a = apnsTo(iphoneKeyed.token);
  assert.deepEqual(a, { aps: { alert: { title: "ClearList", body: "New activity" }, sound: "default", "mutable-content": 1, "thread-id": "inbox", category: "inbox" }, e2e: a.e2e });
  assert.equal(a.e2e.cat, "inbox");
  const opened = { title: today.title, body: today.body, thread: "inbox", data: { inbox: "urgent", importID } };
  assert.deepEqual(await openAlert([keyOf(iphoneKeyed.token)], a.e2e), opened);
  const b = fcmTo(androidKeyed.token);
  assert.deepEqual(Object.keys(b).sort(), ["android", "data", "token"]);
  assert.deepEqual(await openAlert([keyOf(androidKeyed.token)], b.data), opened);
  assert.ok(!JSON.stringify(a).includes(importID) && !JSON.stringify(b).includes(importID), "the import id is sealed too");
  // Without a key: today's payloads.
  assert.deepEqual(apnsTo(iphoneOld.token), pushPayload(plan));
  assert.deepEqual(fcmTo(androidOld.token), { token: androidOld.token, notification: { title: "Smart Inbox", body: "1 item needs a look" },
    data: { inbox: "urgent", importID }, android: { priority: "HIGH", ttl: "86400s", notification: { channel_id: "smart_inbox", sound: "default" } } });
});

test("inbox notifier: a failed key lookup sends the generic text to every device and logs a fixed event; the switch reaches it too", async () => {
  const failed = await inboxRun({ lookup: async () => { throw new Error(DEVICE_KEYS.get(iphoneKeyed.token)); } });
  for (const t of [iphoneKeyed.token, iphoneOld.token]) assert.deepEqual(failed.apnsTo(t).aps.alert, { title: "ClearList", body: "New activity" });
  assert.deepEqual(failed.fcmTo(androidOld.token).notification, { title: "ClearList", body: "New activity" });
  assert.ok(failed.logs.some(l => l.event === "notify_keys_failed"));
  assert.ok(!JSON.stringify(failed.logs).includes(DEVICE_KEYS.get(iphoneKeyed.token)));
  const off = await inboxRun({ policy: { legacyPlaintext: false } });
  assert.deepEqual(off.apnsTo(iphoneOld.token).aps.alert, { title: "ClearList", body: "New activity" });
  assert.deepEqual(off.apnsTo(iphoneOld.token).inbox, "urgent", "routing ids stay for an old app");
  assert.ok(off.apnsTo(iphoneKeyed.token).e2e);
});
