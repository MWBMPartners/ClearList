import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import test from "node:test";
import { createNotifyHandler, livePrepared, supabaseNotifyStore } from "../functions/list-notify/handler.ts";
import { resetProviderToken } from "../functions/list-notify/apns.ts";
import { resetFcmAccessToken } from "../functions/list-notify/fcm.ts";
import { isDeadActivityToken, LIVE_ACTIVITY_EXPIRY_SECONDS, LIVE_ACTIVITY_STALE_SECONDS } from "../functions/_shared/push.ts";
import { openAlert } from "../functions/_shared/push-e2e.ts";
import { pushKeys } from "./notify-fixtures.mjs";
import { alice, bob, carol, fcmToken, id, list, sharedList, token } from "./scan-fixture.mjs";
import { describe, findLeaks } from "./gdpr/scan.mjs";
import { persona } from "./gdpr/personas.mjs";
import { captureConsole } from "./gdpr/capture.mjs";

// list-notify's kind "progress" (docs/widgets/DESIGN.md §7.2, §7.3, P3-S2; API_CONTRACT §3.12): the request rules, the
// replies, the APNs Live Activity update (exact headers and body: counts only), its priority, the sealed FCM "live"
// message (only to a device with a key), dead tokens, and a scan of everything that goes out for names and ids. A
// stubbed store first, then the real store against the migrated schema in PGlite. Nothing reaches a network.

const ACT = c => c.repeat(64);
const b64 = u8 => Buffer.from(u8).toString("base64");
const bytes = s => new Uint8Array(Buffer.from(s, "base64"));
const KEY = b64(randomBytes(32));
const iphone = (c, extra = {}) => ({ platform: "apns", environment: "production", token: ACT(c), device: token(c), checked: 3, total: 7, ...extra });
const android = (c, extra = {}) => ({ platform: "fcm", environment: "production", token: null, device: fcmToken(c), lists: [id(10), id(11)], checked: 3, total: 7, ...extra });

/** list-notify over a stubbed store and stubbed APNs/FCM. [reply] answers each provider request (default 200). */
async function harness(prepared, { keys = new Map(), lookup, config, reply } = {}) {
  resetProviderToken(); resetFcmAccessToken();
  const h = { out: [], forgotten: [], forgottenLive: [], prepared: [] };
  const store = {
    async user(jwt) { return jwt === "bob-session" ? { id: bob } : null; },
    async prepare() { throw new Error("not this kind"); },
    async prepareBill() { throw new Error("not this kind"); },
    async prepareSettlement() { throw new Error("not this kind"); },
    async prepareLive(...args) { h.prepared.push(args); if (prepared instanceof Error) throw prepared; return prepared; },
    async forget(tokens) { h.forgotten.push(...tokens); },
    async forgetLive(tokens) { h.forgottenLive.push(...tokens); },
    keys: lookup ?? (async tokens => new Map(tokens.filter(t => keys.has(t)).map(t => [t, keys.get(t)]))),
  };
  h.handler = createNotifyHandler(store, config ?? await pushKeys(), async (url, init) => {
    url = String(url);
    if (url.includes("oauth2")) return Response.json({ access_token: "fcm-access", expires_in: 3600 });
    const sent = { url, headers: init.headers, body: init.body, json: JSON.parse(init.body) };
    h.out.push(sent);
    return reply ? reply(sent) : new Response(null, { status: 200 });
  });
  h.post = (body, auth = "Bearer bob-session") => h.handler(new Request("https://example.test/list-notify", {
    method: "POST", headers: auth ? { Authorization: auth } : {}, body: typeof body === "string" ? body : JSON.stringify(body) }));
  return h;
}

test("progress: the request names a list and nothing else; replies are the other kinds'", async () => {
  const h = await harness({ status: "nothing" });
  for (const body of [{ listId: list, kind: "progress", itemIds: [id(21)] }, { listId: list, kind: "progress", itemIds: "x" },
    { listId: "nope", kind: "progress" }, { kind: "progress" }, "{"]) {
    assert.equal((await h.post(body)).status, 400, JSON.stringify(body));
  }
  assert.deepEqual(h.prepared, [], "a bad request is refused before the database is asked");
  assert.equal((await h.post({ listId: list, kind: "progress" }, null)).status, 401);
  // Absent, null and empty itemIds are the same request; the list id is lowercased.
  for (const extra of [{}, { itemIds: null }, { itemIds: [] }]) {
    const res = await h.post({ listId: list.toUpperCase(), kind: "progress", ...extra });
    assert.deepEqual([res.status, await res.json()], [200, { sent: 0 }]);
  }
  assert.deepEqual(h.prepared, [[list, bob], [list, bob], [list, bob]]);
  assert.deepEqual(h.out, []);
  const forbidden = await (await harness({ status: "forbidden" })).post({ listId: list, kind: "progress" });
  assert.deepEqual([forbidden.status, await forbidden.json()], [403, { error: "Not a member who can edit this list" }]);
  const wait = await (await harness({ status: "wait", retry_after: 4 })).post({ listId: list, kind: "progress" });
  assert.deepEqual([wait.status, await wait.json()], [429, { error: "Too soon", retryAfter: 4 }]);
  // A database without the function (or any failure) is a 500, with nothing printed but a fixed line.
  const broken = await harness(new Error(`no function ${persona("ava").displayName}`));
  const { result, lines } = await captureConsole(() => broken.post({ listId: list, kind: "progress" }));
  assert.equal(result.status, 500);
  assert.deepEqual(lines, ["Live update failed"]);
  // Unconfigured: 503 before the body is read or the database asked.
  const off = await harness({ status: "send", targets: [iphone("a")] }, { config: { apns: null, fcm: null } });
  const res = await off.post({ listId: list, kind: "progress" });
  assert.deepEqual([res.status, (await res.json()).code], [503, "push_unconfigured"]);
  assert.deepEqual(off.prepared, []);
});

test("progress: an iPhone's Live Activity update, exactly: headers, counts only, priority 10 at done and 5 otherwise", async () => {
  const before = Math.floor(Date.now() / 1000);
  const h = await harness({ status: "send", targets: [iphone("a"), iphone("b", { environment: "sandbox", checked: 7, total: 7 })] });
  const res = await h.post({ listId: list, kind: "progress" });
  assert.deepEqual(await res.json(), { sent: 2 });
  const after = Math.floor(Date.now() / 1000);
  const to = c => h.out.find(o => o.url.endsWith(`/3/device/${ACT(c)}`));
  assert.equal(to("a").url, `https://api.push.apple.com/3/device/${ACT("a")}`);
  assert.equal(to("b").url, `https://api.sandbox.push.apple.com/3/device/${ACT("b")}`);
  for (const [c, priority, counts] of [["a", "5", { checkedCount: 3, totalItems: 7 }], ["b", "10", { checkedCount: 7, totalItems: 7 }]]) {
    const { headers, json } = to(c);
    assert.deepEqual(Object.keys(headers).sort(), ["apns-expiration", "apns-priority", "apns-push-type", "apns-topic", "authorization", "content-type"]);
    assert.equal(headers["apns-push-type"], "liveactivity");
    assert.equal(headers["apns-topic"], "com.mwbm.Clearlist.push-type.liveactivity");
    assert.equal(headers["apns-priority"], priority);
    assert.equal(headers["content-type"], "application/json");
    assert.match(headers.authorization, /^bearer [\w-]+\.[\w-]+\.[\w-]+$/);
    // The body's keys are exactly aps; aps holds the four update keys; content-state exactly the two counts.
    assert.deepEqual(Object.keys(json), ["aps"]);
    assert.deepEqual(Object.keys(json.aps).sort(), ["content-state", "event", "stale-date", "timestamp"]);
    assert.deepEqual(json.aps["content-state"], counts);
    assert.deepEqual(Object.keys(json.aps["content-state"]).sort(), ["checkedCount", "totalItems"]);
    assert.equal(json.aps.event, "update");
    assert.ok(json.aps.timestamp >= before && json.aps.timestamp <= after);
    assert.equal(json.aps["stale-date"], json.aps.timestamp + LIVE_ACTIVITY_STALE_SECONDS);
    assert.equal(Number(headers["apns-expiration"]), json.aps.timestamp + LIVE_ACTIVITY_EXPIRY_SECONDS);
    assert.equal(LIVE_ACTIVITY_EXPIRY_SECONDS, 900);
    assert.equal(LIVE_ACTIVITY_STALE_SECONDS, 14400);
  }
  // No FCM token was asked for: no Android target.
  assert.equal(h.out.some(o => o.url.includes("fcm")), false);
});

test("progress: an Android device with a key gets a sealed 'live' message; one without, or after a failed lookup, gets nothing", async () => {
  const keys = new Map([[fcmToken("k"), KEY]]);
  const h = await harness({ status: "send", targets: [android("k"), android("n"), iphone("a")] }, { keys });
  assert.deepEqual(await (await h.post({ listId: list, kind: "progress" })).json(), { sent: 2 });
  const fcm = h.out.filter(o => new URL(String(o.url)).hostname === "fcm.googleapis.com");
  assert.equal(fcm.length, 1, "only the keyed device");
  const message = fcm[0].json.message;
  assert.equal(message.token, fcmToken("k"));
  assert.equal(message.notification, undefined, "data only: never a notification");
  assert.deepEqual(Object.keys(message.data).sort(), ["c", "cat", "id", "kid", "n", "v"]);
  assert.equal(message.data.cat, "live");
  assert.deepEqual(message.android, { priority: "HIGH", ttl: "86400s" });
  // The device opens it with the reference opener.
  assert.deepEqual(await openAlert([bytes(KEY)], message.data), { title: "", body: "", thread: "live",
    data: { live: "shopping", listIDs: `${id(10)},${id(11)}`, checked: "3", total: "7" } });
  // A key that won't decode, or a failed lookup: nothing for any Android device (never plaintext, never a generic alert).
  for (const lookup of [async () => new Map([[fcmToken("k"), "not a key"]]), async () => { throw new Error("down"); }]) {
    const g = await harness({ status: "send", targets: [android("k"), android("n")] }, { lookup });
    const { result } = await captureConsole(() => g.post({ listId: list, kind: "progress" }));
    assert.deepEqual(await result.json(), { sent: 0 });
    assert.deepEqual(g.out, [], "no FCM token is even fetched");
  }
  // Without FCM secrets, Android targets are skipped and iPhones still go.
  const noFcm = await harness({ status: "send", targets: [android("k"), iphone("a")] }, { keys, config: { ...(await pushKeys()), fcm: null } });
  assert.deepEqual(await (await noFcm.post({ listId: list, kind: "progress" })).json(), { sent: 1 });
});

test("progress: dead activity tokens and dead Android devices are forgotten; other failures are logged by status and code only", async () => {
  assert.deepEqual([[410], [400, "BadDeviceToken"], [400, "ExpiredToken"], [400, "BadTopic"], [403, "ExpiredProviderToken"], [200]]
    .map(([status, reason]) => isDeadActivityToken({ token: "t", status, reason })), [true, true, true, false, false, false]);
  const keys = new Map([[fcmToken("k"), KEY], [fcmToken("m"), KEY]]);
  const replies = {
    [ACT("a")]: () => new Response(null, { status: 410 }),
    [ACT("b")]: () => Response.json({ reason: "ExpiredToken" }, { status: 400 }),
    [ACT("c")]: () => Response.json({ reason: "BadDeviceToken" }, { status: 400 }),
    [ACT("d")]: () => Response.json({ reason: `BadTopic ${persona("ava").displayName}` }, { status: 400 }),
    [ACT("e")]: () => Response.json({ reason: "TooManyRequests" }, { status: 429 }),
  };
  const reply = sent => {
    const apns = Object.keys(replies).find(t => sent.url.endsWith(t));
    if (apns) return replies[apns]();
    return sent.json.message.token === fcmToken("k")
      ? Response.json({ error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] } }, { status: 404 })
      : new Response(null, { status: 200 });
  };
  const h = await harness({ status: "send", targets: ["a", "b", "c", "d", "e"].map(c => iphone(c)).concat([android("k"), android("m")]) }, { keys, reply });
  const { result, lines } = await captureConsole(() => h.post({ listId: list, kind: "progress" }));
  assert.deepEqual(await result.json(), { sent: 1 });
  assert.deepEqual(h.forgottenLive.sort(), [ACT("a"), ACT("b"), ACT("c")]);
  assert.deepEqual(h.forgotten, [fcmToken("k")]);
  assert.deepEqual(lines.sort(), ["APNs 400 unknown", "APNs 429 TooManyRequests"]);
});

test("progress: the database's answer is checked; a malformed target is left out", () => {
  assert.throws(() => livePrepared({ status: "send" }), /Invalid live update/);
  assert.throws(() => livePrepared(null), /Invalid live update/);
  assert.deepEqual(livePrepared({ status: "wait", retry_after: 3 }), { status: "wait", retry_after: 3 });
  const good = [iphone("a"), android("b")];
  const bad = [
    iphone("c", { token: "nothex" }), iphone("d", { device: "x" }), iphone("e", { environment: "staging" }), iphone("f", { checked: 8 }),
    iphone("9", { checked: -1 }), iphone("8", { total: 1.5 }), android("g", { lists: [] }), android("h", { lists: ["x"] }),
    android("i", { device: "short" }), { ...android("j"), platform: "webpush" }, null, "x",
  ];
  const parsed = livePrepared({ status: "send", targets: [...good, ...bad] });
  assert.deepEqual(parsed.targets, [{ ...iphone("a"), lists: [] }, android("b")]);
});

// ── Against the database ────────────────────────────────────────────────────────────────────────────────────────────

test("progress end to end: the real store, the migrated schema; counts reach the other members, and no name or id goes out in clear", async () => {
  const ava = persona("ava");
  const canaryNames = ava.canaries.slice(0, 4).map(c => c.value);
  const f = await sharedList();
  try {
    // Distinctive names on every item and the list, so a leak would show.
    await f.db.query("UPDATE grocery_lists SET name=$1 WHERE id=$2", [`${ava.displayName}'s party at ${ava.canaries.find(c => c.kind === "address").value}`, list]);
    for (const [i, n] of canaryNames.entries()) await f.db.query("UPDATE list_items SET name=$1 WHERE id=$2", [n, id(21 + i)]);
    await f.register(alice, token("a"));
    await f.register(carol, fcmToken("c"), "production", "fcm");
    await f.as(carol, "SELECT clearlist_register_push_device($1,'production','fcm',$2)", [fcmToken("c"), KEY]);
    await f.as(alice, "SELECT clearlist_register_live_activity($1,'shopping',$2,$3)", [token("a"), [list], ACT("1")]);
    await f.as(carol, "SELECT clearlist_register_live_activity($1,'shopping',$2)", [fcmToken("c"), [list]]);
    await f.as(bob, "UPDATE list_items SET is_checked=true WHERE id = ANY($1)", [[id(21), id(22)]]);

    resetProviderToken(); resetFcmAccessToken();
    const out = [];
    let gone = false;
    const handler = createNotifyHandler(supabaseNotifyStore(f.client), await pushKeys(), async (url, init) => {
      url = String(url);
      if (url.includes("oauth2")) return Response.json({ access_token: "fcm-access", expires_in: 3600 });
      out.push({ url, body: init.body, json: JSON.parse(init.body) });
      return gone && url.includes(ACT("1")) ? new Response(null, { status: 410 }) : new Response(null, { status: 200 });
    });
    const post = () => handler(new Request("https://example.test/list-notify", { method: "POST", headers: { Authorization: "Bearer bob-session" },
      body: JSON.stringify({ listId: list, kind: "progress" }) }));
    assert.deepEqual(await (await post()).json(), { sent: 2 });
    const apns = out.find(o => /(^|\.)push\.apple\.com$/.test(new URL(String(o.url)).hostname));
    assert.deepEqual(apns.json.aps["content-state"], { checkedCount: 2, totalItems: 4 });
    const fcm = out.find(o => new URL(String(o.url)).hostname === "fcm.googleapis.com");
    assert.deepEqual((await openAlert([bytes(KEY)], fcm.json.message.data)).data, { live: "shopping", listIDs: list, checked: "2", total: "4" });
    // Everything that went out: no canary, no item or list name, no list id, no person's name.
    const everything = out.map(o => `${o.url}\n${o.body}`).join("\n");
    assert.deepEqual(findLeaks(everything).leaks, [], describe(findLeaks(everything).leaks));
    // (Names of five letters or more: a three-letter one could turn up in a base64 ciphertext by chance.)
    for (const s of [...canaryNames, "Party", list, list.replace(/-/g, ""), "Alice", "Carol", "Test person"]) assert.equal(everything.includes(s), false, s);
    // Within 5 s: 429. Then Alice's activity has ended on the phone: APNs answers 410 and the row goes.
    const again = await post();
    assert.equal(again.status, 429);
    assert.ok((await again.json()).retryAfter <= 5);
    await f.db.exec("UPDATE clearlist_list_notifications SET sent_at = sent_at - interval '1 minute'");
    gone = true;
    assert.deepEqual(await (await post()).json(), { sent: 1 });
    assert.deepEqual((await f.db.query("SELECT user_id FROM clearlist_live_activities")).rows, [{ user_id: carol }]);
    // A viewer can't report progress.
    const carolPost = await createNotifyHandler(supabaseNotifyStore({ ...f.client, getUser: async () => ({ data: { user: { id: carol } }, error: null }) }),
      await pushKeys(), async () => new Response(null, { status: 200 }))(new Request("https://example.test/list-notify",
      { method: "POST", headers: { Authorization: "Bearer carol" }, body: JSON.stringify({ listId: list, kind: "progress" }) }));
    assert.equal(carolPost.status, 403);
  } finally { await f.db.close(); }
});
