// GDPR sweep, surface S-3P (docs/gdpr/PLAN.md): what leaves for third parties other than the AI provider. Outgoing fetches
// (and, for link fetches, the raw request bytes) are captured and scanned for persona canaries. `KNOWN_LEAKS` lists, per
// transport, what is sent today that a canary shows is more than needed or unavoidable; each entry names a finding in
// docs/gdpr/BASELINE_3P_LOGS.md. A new leak fails; a fixed one must be taken out of the list.
import assert from "node:assert/strict";
import test from "node:test";
import { PERSONAS } from "./gdpr/personas.mjs";
import { ratchet } from "./gdpr/capture.mjs";
import { findLeaks } from "./gdpr/scan.mjs";
import { allowed, makeStore, post, reply, testKey, testKeys } from "./apple-fixtures.mjs";
import { createPlacesHandler } from "../functions/places/handler.ts";
import { resetMapsToken } from "../functions/places/maps.ts";
import { createWeatherHandler } from "../functions/weather/handler.ts";
import { resetWeatherToken } from "../functions/weather/weatherkit.ts";
import { createLinkPreviewHandler } from "../functions/link-preview/handler.ts";
import { createNotifyHandler } from "../functions/list-notify/handler.ts";
import { resetProviderToken } from "../functions/list-notify/apns.ts";
import { resetFcmAccessToken } from "../functions/list-notify/fcm.ts";
import { runNotify } from "../functions/inbox-worker/notify.ts";
import { openAlert } from "../functions/_shared/push-e2e.ts";
import { fcmToken, id, token } from "./scan-fixture.mjs";
import { pushKeys } from "./notify-fixtures.mjs";
import { randomBytes } from "node:crypto";

const P = Object.fromEntries(PERSONAS.map(p => [p.id, p]));
const val = (pid, kind) => P[pid].canaries.find(c => c.kind === kind).value;
const leaksOf = (value) => [...new Set(findLeaks(value).leaks.map(l => `${l.persona}/${l.kind}`))].sort();
/** Decimal places of every number in [text]'s coordinate-shaped parts. */
const decimals = (n) => (String(n).split(".")[1] ?? "").length;

// ── Apple Maps and WeatherKit ───────────────────────────────────────────────────────────────────────────────────────

const mapsKey = await testKey();
const mapsCfg = { teamID: "TEAM123456", keyID: "MAPSKEY123", privateKey: mapsKey.pem };
const weatherCfg = { teamID: "TEAM123456", serviceID: "com.example.clearlist.weather", keyID: "WKKEY12345", privateKey: mapsKey.pem };
const NOTE = `${val("ava", "name")} ${val("ava", "email")} ${val("ava", "phone")} ${val("ava", "address")} ${val("ava", "special")}`;

/** Every outgoing request: url, method, header names and values, and body. */
function recorder(respond) {
  const calls = [];
  const fetcher = async (url, init = {}) => {
    const headers = Object.fromEntries(Object.entries(init.headers ?? {}).map(([k, v]) => [k.toLowerCase(), String(v)]));
    calls.push({ url: new URL(url), method: init.method ?? "GET", headers, body: init.body ?? null });
    return respond(new URL(url));
  };
  return { calls, fetcher };
}
const asText = c => `${c.method} ${c.url} ${JSON.stringify(c.headers)} ${c.body ?? ""}`;
/** Outgoing calls minus the token exchange (whose only secret is the signed JWT). */
const api = calls => calls.filter(c => !c.url.pathname.endsWith("/token"));
const stripAuth = c => ({ ...c, headers: Object.fromEntries(Object.entries(c.headers).filter(([k]) => k !== "authorization")) });

test("Apple Maps: query text and coordinates go out as typed, other fields never do; coordinates are as coarse as the feature allows", async () => {
  resetMapsToken();
  const { calls, fetcher } = recorder(u => u.pathname === "/v1/token" ? reply(200, { accessToken: "acc", expiresInSeconds: 1800 })
    : u.pathname === "/v1/etas" ? reply(200, { etas: [] }) : reply(200, { results: [] }));
  const { store } = makeStore();
  const handler = createPlacesHandler(store, fetcher, mapsCfg, { deadlineMs: 500, now: () => Date.UTC(2026, 10, 7, 12), cacheKey: testKeys });
  const extra = { userId: P.ava.userId, deviceId: P.ava.deviceId, email: val("ava", "email"), notes: NOTE, tripNotes: val("ava", "special") };
  await handler(post({ op: "autocomplete", q: "coffee shop", near: { lat: 51.539214, lng: -0.142633 }, lang: "en-GB", ...extra }, { jwt: "test" }));
  await handler(post({ op: "geocode", q: "coffee shop", ...extra }));
  await handler(post({ op: "eta", from: { lat: 51.539214, lng: -0.142633 }, to: [{ lat: 51.501364, lng: -0.14189 }], mode: "walk", ...extra }));
  const out = api(calls);
  assert.equal(out.length, 3);
  // What goes out: path, the query text, our language, a coordinate. No identifier, no trip note, no device or user id.
  const [ac, geo, eta] = out;
  assert.deepEqual([...ac.url.searchParams.keys()].sort(), ["lang", "q", "resultTypeFilter", "searchLocation"]);
  assert.deepEqual([...geo.url.searchParams.keys()].sort(), ["lang", "q"]);
  assert.deepEqual([...eta.url.searchParams.keys()].sort(), ["destinations", "origin", "transportType"]);
  for (const c of out) assert.deepEqual(Object.keys(c.headers), ["authorization"], "only the Maps token is sent as a header");
  const found = new Set();
  for (const c of out) for (const l of leaksOf(asText(stripAuth(c)))) found.add(`maps: ${l}`);
  // Precision: autocomplete's bias point is rounded to 1 place (~11 km), ETA's origin and destinations are rounded to 4 (~11 m).
  assert.deepEqual(ac.url.searchParams.get("searchLocation").split(",").map(x => decimals(x)), [1, 1]);
  const etaPlaces = Math.max(...[eta.url.searchParams.get("origin"), ...eta.url.searchParams.get("destinations").split("|")].flatMap(s => s.split(",")).map(decimals));
  if (etaPlaces > 4) found.add("maps: eta coordinates finer than 4 places");
  ratchet(found, new Set(), "maps");
});

test("WeatherKit: coordinates to 2 places (about 1 km), a time zone and a language, no identifier", async () => {
  resetWeatherToken();
  const { calls, fetcher } = recorder(() => reply(200, { forecastDaily: { days: [] }, forecastHourly: { hours: [] } }));
  const { store } = makeStore();
  const handler = createWeatherHandler(store, fetcher, weatherCfg, { deadlineMs: 500, callTimeoutMs: 200, historyConcurrency: 2, typical: true, now: () => Date.UTC(2026, 10, 7, 12), cacheKey: testKeys });
  const res = await handler(post({ lat: 51.539214, lng: -0.142633, from: "2026-11-07", to: "2026-11-09", tz: "Europe/London", lang: "en-GB", userId: P.ava.userId, notes: NOTE, email: val("ava", "email") }));
  assert.equal(res.status, 200);
  const out = calls.filter(c => c.url.pathname.startsWith("/api/"));
  assert.ok(out.length >= 1);
  const found = new Set();
  for (const c of out) {
    const [, , , , lat, lng] = c.url.pathname.split("/");
    assert.ok(decimals(lat) <= 2 && decimals(lng) <= 2, `coordinates ${lat},${lng} are rounded to 2 places`);
    assert.deepEqual([...c.url.searchParams.keys()].sort(), ["dataSets", "timezone"].concat(c.url.searchParams.has("dailyStart") ? ["dailyEnd", "dailyStart"] : []).sort());
    assert.deepEqual(Object.keys(c.headers), ["authorization"]);
    for (const l of leaksOf(asText(stripAuth(c)))) found.add(`weather: ${l}`);
    assert.ok(!asText(stripAuth(c)).includes(P.ava.userId));
  }
  ratchet(found, new Set(), "weather");
});

// ── Link fetches ────────────────────────────────────────────────────────────────────────────────────────────────────

test("link fetches: a browser-like request with no cookie, credential or identifier; the shared URL's query string goes out whole", async () => {
  const requests = [];
  const html = `<!doctype html><html><head><title>Casserole</title><meta property="og:title" content="Casserole"><link rel="icon" href="/i.png"></head><body></body></html>`;
  const bytes = Buffer.from(`HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${Buffer.byteLength(html)}\r\n\r\n${html}`, "latin1");
  const net = {
    async resolve() { return ["93.184.216.34"]; },
    async connect() {
      let sent = false;
      const conn = {
        close() {},
        writable: new WritableStream({ write(chunk) { requests.push(new TextDecoder().decode(chunk)); } }),
        readable: new ReadableStream({ pull(c) { if (!sent) { sent = true; c.enqueue(new Uint8Array(bytes)); } else c.close(); } }),
      };
      return conn;
    },
  };
  const store = { async user(jwt) { return jwt === "test" ? { id: P.ava.userId } : null; }, async reserve() { return allowed; } };
  const handler = createLinkPreviewHandler(store, net);
  const shared = `https://shop.example.com/p/1?email=${encodeURIComponent(val("ava", "email"))}&mc_eid=abc123&utm_source=newsletter&utm_campaign=${encodeURIComponent(val("ava", "name"))}&token=${"t".repeat(24)}`;
  const res = await handler(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer test", Cookie: "session=secret", "X-Forwarded-For": val("ava", "ip") },
    body: JSON.stringify({ url: shared, language: "en-GB", notes: NOTE }) }));
  assert.equal(res.status, 200);
  assert.ok(requests.length >= 1);
  const found = new Set();
  const raw = requests.join("\n");
  const headerNames = [...new Set(requests.flatMap(r => [...r.matchAll(/\r\n([A-Za-z-]+):/g)].map(m => m[1])))].sort();
  assert.deepEqual(headerNames, ["Accept", "Accept-Encoding", "Accept-Language", "Connection", "Host", "User-Agent"], "no Cookie, Authorization, Referer, X-Forwarded-For or user header");
  assert.match(raw, /User-Agent: Mozilla\/5\.0 \(compatible; ClearListLinkPreview\/1\.0\)/);
  assert.ok(!raw.includes(P.ava.userId) && !raw.includes("session=secret") && !raw.includes(val("ava", "ip")) && !raw.includes("Bearer"));
  for (const l of leaksOf(raw)) found.add(`link: ${l}`);
  for (const q of ["email=", "mc_eid=", "utm_source=", "token="]) if (raw.includes(q)) found.add(`link: ${q} forwarded`);
  ratchet(found, new Set(), "link");
});

// ── Push: APNs and FCM ──────────────────────────────────────────────────────────────────────────────────────────────

const ACTOR = val("ava", "name");
const LIST_NAME = val("jose", "name");
const ITEM = `${val("siobhan", "phone")}`;
const NOTE_TEXT = val("minh", "email");
const MERCHANT = val("hamish", "name");
const PAYER = val("kai", "name");
const iphone = { token: token("a"), environment: "production", platform: "apns" };
const android = { token: fcmToken("b"), environment: "production", platform: "fcm" };
const sendResult = (extra = {}, batch = {}) => ({ status: "send", actor: ACTOR, list: { name: LIST_NAME, emoji: "🛒", type: "shopping" },
  batches: [{ count: 1, names: [ITEM], all_done: false, note: NOTE_TEXT, devices: [iphone, android], ...batch }], ...extra });
/** End-to-end keys (docs/gdpr/PUSH_E2E.md) for the two devices, as their apps would register them. */
const DEVICE_KEYS = new Map([[iphone.token, randomBytes(32).toString("base64")], [android.token, randomBytes(32).toString("base64")]]);
const keyBytes = t => new Uint8Array(Buffer.from(DEVICE_KEYS.get(t), "base64"));

/** [keyed]: the devices registered a key. [policy]: `PUSH_LEGACY_PLAINTEXT` (left out: plaintext stays on). */
async function pushOf(kind, prepared, body = {}, { keyed = false, policy } = {}) {
  resetProviderToken(); resetFcmAccessToken();
  const { calls, fetcher } = recorder(u => u.hostname === "oauth2.googleapis.com" ? Response.json({ access_token: "fcm-access", expires_in: 3600 }) : new Response(null, { status: 200 }));
  const store = { async user() { return { id: P.ava.userId }; }, async forget() {}, async prepare() { return prepared; }, async prepareBill() { return prepared; }, async prepareSettlement() { return prepared; },
    async keys(tokens) { return keyed ? new Map(tokens.filter(t => DEVICE_KEYS.has(t)).map(t => [t, DEVICE_KEYS.get(t)])) : new Map(); } };
  const handler = createNotifyHandler(store, { ...(await pushKeys()), ...(policy ? { policy } : {}) }, fetcher);
  const res = await handler(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer jwt" }, body: JSON.stringify({ listId: id(5), kind, itemIds: [id(21)], ...body }) }));
  assert.equal(res.status, 200, kind);
  const sent = calls.filter(c => c.url.hostname !== "oauth2.googleapis.com");
  const apns = sent.find(c => /(^|\.)push\.apple\.com$/.test(c.url.hostname)), fcm = sent.find(c => c.url.hostname === "fcm.googleapis.com");
  return { apns, fcm, all: sent };
}

const NOTIFIERS = {
  collected: o => pushOf("collected", sendResult({ list: { name: LIST_NAME, emoji: "🛒", type: "todo" } }), {}, o),
  shopping: o => pushOf("shopping", sendResult(), {}, o),
  given: o => pushOf("given", sendResult(), {}, o),
  noted: o => pushOf("noted", sendResult(), {}, o),
  bill: o => pushOf("bill", sendResult({ bill: { id: id(60), merchant: MERCHANT, source: "scan" } }, { names: [], count: 0 }), { billId: id(60), itemIds: [] }, o),
  settlement: o => pushOf("settlement", sendResult({ settlement: { event: "pending", amount_minor: 2340, currency: "GBP", converted: false, payer: PAYER } }, { names: [], count: 0 }), { settlementId: id(61), itemIds: [] }, o),
};

/** Canaries in a request body, also inside every base64 field decoded (the scanner skips long base64 runs as opaque, so a
 *  merely encoded payload would otherwise pass). */
function leaksInPayload(body) {
  const found = new Set(leaksOf(body));
  for (const m of body.matchAll(/"([A-Za-z0-9+/]{16,}={0,2})"/g)) for (const l of leaksOf(Buffer.from(m[1], "base64").toString("utf8"))) found.add(l);
  return [...found];
}

test("push, list notifiers, devices with a key: Apple and Google carry ciphertext and a generic alert, and the device opens today's text", async () => {
  const found = new Set();
  for (const [kind, run] of Object.entries(NOTIFIERS)) {
    const { apns, fcm } = await run({ keyed: true });
    assert.ok(apns && fcm, `${kind} reached both services`);
    for (const l of leaksInPayload(apns.body)) found.add(`${kind} apns: ${l}`);
    for (const l of leaksInPayload(fcm.body)) found.add(`${kind} fcm: ${l}`);
    const payload = JSON.parse(apns.body), message = JSON.parse(fcm.body).message;
    assert.deepEqual(Object.keys(payload).sort(), ["aps", "e2e"], `${kind}: no routing id in clear`);
    assert.deepEqual(payload.aps.alert, { title: "ClearList", body: "New activity" });
    assert.deepEqual(Object.keys(message).sort(), ["android", "data", "token"], `${kind}: data-only, no notification text`);
    for (const raw of [apns.body, fcm.body]) for (const clear of [id(5), id(60), id(61), "2340", "23.40", "🛒"]) assert.ok(!raw.includes(clear), `${kind}: ${clear} in clear`);
    // Positive control: what the device opens is the full alert, canaries and all (so the scan above proves something).
    const opened = await openAlert([keyBytes(iphone.token)], payload.e2e);
    assert.ok(opened && leaksOf(`${opened.title} | ${opened.body}`).length > 0, `${kind}: the device sees the alert`);
    assert.deepEqual(await openAlert([keyBytes(android.token)], message.data), opened, `${kind}: both platforms show the same text`);
    // Device tokens: APNs carries none in its body; FCM only its own, as the message's token.
    assert.ok(!apns.body.includes(iphone.token) && !apns.body.includes(android.token), kind);
    assert.ok(!fcm.body.includes(iphone.token) && fcm.body.split(android.token).length === 2 && message.token === android.token, kind);
  }
  ratchet(found, new Set(), "list push (keyed)");
});

test("push, list notifiers, PUSH_LEGACY_PLAINTEXT=off: a device without a key gets the generic text, still routed", async () => {
  const found = new Set();
  for (const [kind, run] of Object.entries(NOTIFIERS)) {
    const { apns, fcm } = await run({ policy: { legacyPlaintext: false } });
    for (const l of leaksInPayload(apns.body)) found.add(`${kind} apns: ${l}`);
    for (const l of leaksInPayload(fcm.body)) found.add(`${kind} fcm: ${l}`);
    assert.deepEqual(JSON.parse(apns.body).aps.alert, { title: "ClearList", body: "New activity" });
    assert.equal(JSON.parse(apns.body).listID, id(5));
  }
  ratchet(found, new Set(), "list push (plaintext off)");
});

test("push, list notifiers, devices without a key (TRANSITION): today's alert, what it carries, and no token, user id or credential", async () => {
  const found = new Set();
  const table = {};
  for (const [kind, run] of Object.entries(NOTIFIERS)) {
    const { apns, fcm } = await run();
    assert.ok(apns && fcm, `${kind} reached both services`);
    const payload = JSON.parse(apns.body), message = JSON.parse(fcm.body).message;
    // Fields: APNs aps.alert {title, body}, listID/billID/settlementID (opaque ids); FCM notification + data of the same.
    assert.deepEqual(Object.keys(payload).sort(), Object.keys(payload).includes("billID") ? ["aps", "billID", "listID"] : Object.keys(payload).includes("settlementID") ? ["aps", "listID", "settlementID"] : ["aps", "listID"]);
    assert.deepEqual(message.notification, payload.aps.alert, `${kind}: both platforms show the same text`);
    assert.ok(!apns.body.includes(iphone.token) && !fcm.body.includes(iphone.token), "the other device's token is not in a payload");
    assert.ok(!apns.body.includes(P.ava.userId) && !JSON.stringify(message).includes(P.ava.userId), "no user id");
    assert.ok(!apns.body.includes("jwt") && !JSON.stringify(message).includes("jwt"), "no session token");
    assert.equal(apns.headers["apns-push-type"], "alert");
    const text = `${payload.aps.alert.title} | ${payload.aps.alert.body}`;
    table[kind] = text;
    for (const l of leaksOf(text)) found.add(`${kind}: ${l}`);
  }
  assert.ok(Object.keys(table).length === 6);
  // TRANSITION (docs/gdpr/PUSH_E2E.md section 8): these reach Apple and Google only for a device that registered no key,
  // an app from before end-to-end alerts, while PUSH_LEGACY_PLAINTEXT is not "off". A device with a key carries none of
  // them (the keyed test above), and nor does any device once the owner switches plaintext off (the test before this).
  // Remove this list when the transition ends and the legacy path is deleted.
  ratchet(found, new Set([
    // 3P-04: the actor's full display name is in every alert ("Ava Okonkwo-Hale ticked off ..."); a first name would do.
    "collected: ava/name", "shopping: ava/name", "given: ava/name", "noted: ava/name", "bill: ava/name", "settlement: ava/name",
    // 3P-05: the list's name is the alert title (people name lists after people or places); the notification needs a title.
    "collected: jose/name", "shopping: jose/name", "given: jose/name", "noted: jose/name", "bill: jose/name", "settlement: jose/name",
    // 3P-06: item text is on the lock screen ("collected 3 items: ..."), and so is a note's text (Article 9 risk).
    "collected: siobhan/phone", "given: siobhan/phone", "noted: siobhan/phone", "noted: minh/email",
    // 3P-07: the bill's merchant and the payer's name are in the alert.
    "bill: hamish/name", "settlement: kai/name",
  ]), "list push");
});

test("push, Smart Inbox digest and urgent: content-free by construction, whatever the documents held; sealed for a device with a key", async () => {
  for (const keyed of [false, true]) await inboxPush(keyed);
});

async function inboxPush(keyed) {
  const keys = await pushKeys();
  const sent = [];
  const fetcher = async (url, init) => { sent.push({ url: new URL(url), body: init?.body ?? "" }); return url.includes("oauth2") ? Response.json({ access_token: "fcm-access", expires_in: 3600 }) : new Response(null, { status: 200 }); };
  const bait = `${val("ava", "booking_ref")} ${val("ava", "name")} ${val("ava", "iban")}`;
  const store = {
    async candidates() { return { digest: [{ owner_id: P.ava.userId, local_day: "2026-12-18", time_zone: "Europe/London", unresolved: 2, total: 2, new: 2,
      groups: [{ group: bait, count: 2, new: 2, low_value: false, import_ids: [id(1), id(2)] }] }],
      urgent: [{ owner_id: P.siobhan.userId, import_id: id(3), action_id: id(4), kind: bait, reason: "time_conflict", version: 1, updated_at: "2026-12-18T10:00:00Z" }] }; },
    async owners() { return [{ owner_id: P.ava.userId, digest: true, urgent: false }, { owner_id: P.siobhan.userId, digest: false, urgent: true }]; },
    async context(owner) { return { time_zone: "Europe/London", today: "2026-12-18", actions: [], shared_trips: [], devices: [{ ...iphone, token: owner === P.ava.userId ? token("a") : token("c") }, { ...android, token: owner === P.ava.userId ? fcmToken("b") : fcmToken("d") }] }; },
    async record() { return true; }, async forget() {},
    // Each owner's two devices hold the same test keys as the list devices' (by position).
    async keys(tokens) { return keyed ? new Map(tokens.map((t, i) => [t, [...DEVICE_KEYS.values()][i % 2]])) : new Map(); },
  };
  resetProviderToken(); resetFcmAccessToken();
  const summary = await runNotify({ store, push: { config: keys.apns, fetcher }, fcm: { config: keys.fcm, fetcher }, now: () => Date.UTC(2026, 11, 18, 12) });
  assert.ok(summary.pushes >= 2, JSON.stringify(summary));
  const payloads = sent.filter(c => c.url.hostname !== "oauth2.googleapis.com");
  assert.ok(payloads.length >= 4);
  const found = new Set();
  for (const p of payloads) {
    const b = JSON.parse(p.body);
    const alert = b.aps?.alert ?? b.message.notification;
    if (keyed) {
      // Sealed: Apple and Google see the generic text and the category, not even "Smart Inbox" or a count.
      assert.ok(alert === undefined || (alert.title === "ClearList" && alert.body === "New activity"), JSON.stringify(alert));
      assert.ok(!p.body.includes("Smart Inbox") && !/needs? a look/.test(p.body) && !p.body.includes(id(3)));
      const envelope = b.e2e ?? b.message.data;
      assert.equal(envelope.cat, "inbox");
      const opened = await openAlert([...DEVICE_KEYS.values()].map(k => new Uint8Array(Buffer.from(k, "base64"))), envelope);
      assert.equal(opened.title, "Smart Inbox");
    } else {
      assert.equal(alert.title, "Smart Inbox");
      assert.match(alert.body, /^\d+ items? needs? a look$|^\d+ items need a look$/);
    }
    for (const l of leaksInPayload(p.body)) found.add(`inbox: ${l}`);
    // Only the import id of a single urgent alert and the kind: no user id, no device token, no document text.
    assert.ok(!p.body.includes(P.ava.userId) && !p.body.includes(P.siobhan.userId));
  }
  ratchet(found, new Set(), keyed ? "inbox push (keyed)" : "inbox push");
}

// List-notify kind "progress" (docs/widgets/DESIGN.md §7.2, §7.3; W27): a Live Activity update can't be sealed (the system
// decodes it), so Apple gets the counts and nothing else; Google gets a sealed "live" message, or nothing for a device
// without a key. The database prepares counts only (live-activities.test.mjs, list-notify-progress.test.mjs scan the
// real path with names in the database); here the payloads themselves are pinned and scanned.
test("push, Live Activity progress: Apple carries two counts and nothing else; Google ciphertext or nothing", async () => {
  const found = new Set();
  for (const keyed of [true, false]) {
    resetProviderToken(); resetFcmAccessToken();
    const { calls, fetcher } = recorder(u => u.hostname === "oauth2.googleapis.com" ? Response.json({ access_token: "fcm-access", expires_in: 3600 }) : new Response(null, { status: 200 }));
    const targets = [
      { platform: "apns", environment: "production", token: "f".repeat(64), device: iphone.token, checked: 4, total: 9 },
      { platform: "fcm", environment: "production", token: null, device: android.token, lists: [id(5), id(6)], checked: 4, total: 9 },
    ];
    const store = { async user() { return { id: P.ava.userId }; }, async forget() {}, async forgetLive() {}, async prepareLive() { return { status: "send", targets }; },
      async keys(tokens) { return keyed ? new Map(tokens.filter(t => DEVICE_KEYS.has(t)).map(t => [t, DEVICE_KEYS.get(t)])) : new Map(); } };
    const res = await createNotifyHandler(store, await pushKeys(), fetcher)(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer jwt" },
      body: JSON.stringify({ listId: id(5), kind: "progress" }) }));
    assert.deepEqual(await res.json(), { sent: keyed ? 2 : 1 });
    const sent = calls.filter(c => c.url.hostname !== "oauth2.googleapis.com");
    const apns = sent.find(c => /(^|\.)push\.apple\.com$/.test(c.url.hostname)), fcm = sent.find(c => c.url.hostname === "fcm.googleapis.com");
    // Apple: the activity's token in the URL, never the device's; the body is the counts.
    assert.ok(apns.url.pathname.endsWith(`/${"f".repeat(64)}`) && !asText(apns).includes(iphone.token));
    assert.deepEqual(JSON.parse(apns.body).aps["content-state"], { checkedCount: 4, totalItems: 9 });
    assert.deepEqual(Object.keys(JSON.parse(apns.body)), ["aps"]);
    for (const clear of [id(5), id(6), P.ava.userId]) assert.ok(!asText(apns).includes(clear), clear);
    for (const l of leaksInPayload(apns.body)) found.add(`progress apns: ${l}`);
    if (!keyed) { assert.equal(fcm, undefined, "no key: nothing to Google"); continue; }
    const message = JSON.parse(fcm.body).message;
    assert.deepEqual(Object.keys(message).sort(), ["android", "data", "token"]);
    assert.equal(message.data.cat, "live");
    for (const clear of [id(5), id(6), "shopping", P.ava.userId]) assert.ok(!fcm.body.includes(clear), clear);
    for (const l of leaksInPayload(fcm.body)) found.add(`progress fcm: ${l}`);
    // Positive control: the device opens the counts and the lists.
    const opened = await openAlert([keyBytes(android.token)], message.data);
    assert.deepEqual(opened.data, { live: "shopping", listIDs: `${id(5)},${id(6)}`, checked: "4", total: "9" });
  }
  ratchet(found, new Set(), "progress push");
});

test("push transports: the device token is in the URL (APNs) or the message (FCM) and nowhere else; the credentials are standard", async () => {
  const { apns, fcm } = await pushOf("shopping", sendResult());
  assert.ok(apns.url.pathname.endsWith(`/${iphone.token}`));
  assert.deepEqual(Object.keys(apns.headers).sort(), ["apns-expiration", "apns-priority", "apns-push-type", "apns-topic", "authorization", "content-type"]);
  assert.ok(!apns.body.includes(iphone.token));
  assert.deepEqual(Object.keys(JSON.parse(fcm.body).message).sort(), ["android", "data", "notification", "token"]);
  assert.deepEqual(Object.keys(fcm.headers).sort(), ["authorization", "content-type"]);
  assert.deepEqual(Object.keys(JSON.parse(fcm.body).message.data), ["listID"]);
  // With a key: the same headers and token placement; the FCM message is data only.
  const keyed = await pushOf("shopping", sendResult(), {}, { keyed: true });
  assert.ok(keyed.apns.url.pathname.endsWith(`/${iphone.token}`));
  assert.deepEqual(Object.keys(keyed.apns.headers).sort(), ["apns-expiration", "apns-priority", "apns-push-type", "apns-topic", "authorization", "content-type"]);
  assert.ok(!keyed.apns.body.includes(iphone.token));
  assert.deepEqual(Object.keys(JSON.parse(keyed.fcm.body).message).sort(), ["android", "data", "token"]);
  assert.deepEqual(Object.keys(JSON.parse(keyed.fcm.body).message.data).sort(), ["c", "cat", "id", "kid", "n", "v"]);
});
