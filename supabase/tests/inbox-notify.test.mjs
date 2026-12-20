// Smart Inbox daily digest and urgent alerts (S2-13; docs/universal-inbox/BRIEF.md sections 1 and 4, CONTRACT.md 16.6 and 18;
// supabase/functions/inbox-worker/notify.ts and _shared/push.ts). The real notifier over the queue fixture's PGlite database,
// with APNs stubbed (nothing reaches a network). The list-notify tests are untouched and run in their own files.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { resetFcmAccessToken } from "../functions/_shared/fcm.ts";
import { resetProviderToken } from "../functions/_shared/push.ts";
import { createThrottledNotify, inQuietHours, localHour, NOTIFY_LIMITS, pushPayload, runNotify, supabaseNotifyStore } from "../functions/inbox-worker/notify.ts";
import { catalog, NOTIFY_SERVICE_RPCS, NOTIFY_VERSION, owner, queueFixture, tripAiFixture } from "./inbox-fixture.mjs";
import { patch } from "./schema-fixture.mjs";
import { fcmToken } from "./scan-fixture.mjs";
import { ecKey, rsaKey } from "./test-keys.mjs";

const ACTOR = "notify-test";
const ok = (r) => { assert.equal(r.ok, true, r.message); return r.data; };
const dayOf = (offset) => new Date(Date.now() + offset * 86400e3).toISOString().slice(0, 10);
const utc = (hour) => { const d = new Date(); d.setUTCHours(hour, 30, 0, 0); return d.getTime(); };
const tokenOf = (c) => c.repeat(64);

async function withWorld(fn, { flags = true, devices = [tokenOf("a")], androids = [] } = {}) {
  resetProviderToken(); resetFcmAccessToken();
  const f = await queueFixture();
  try {
    if (flags) for (const k of ["notify:digest", "notify:urgent"]) ok(await f.svc("inbox_set_flag", { p_key: k, p_state: "on", p_actor: ACTOR }));
    ok(await f.setSettings(owner, { digest: true }));
    ok(await f.call(owner, "inbox_set_notify_prefs", { p_prefs: JSON.stringify({ digest_time: "00:00", time_zone: "UTC" }) }));
    for (const t of devices) await f.service("INSERT INTO clearlist_push_devices(token, user_id, environment, platform) VALUES ($1, $2, 'sandbox', 'apns')", [t, owner]);
    for (const t of androids) await f.service("INSERT INTO clearlist_push_devices(token, user_id, environment, platform) VALUES ($1, $2, 'production', 'fcm')", [t, owner]);
    const fcmConfig = { projectID: "clearlist-test", clientEmail: "push@clearlist-test.iam.gserviceaccount.com", privateKey: (await rsaKey({ trailing: true })).pem };
    const config = { teamID: "TEAM123456", keyID: "KEY1234567", privateKey: (await ecKey({ trailing: true })).pem, bundleID: "com.mwbm.Clearlist" };
    const sent = [];
    let answer = () => ({ status: 200 });
    const fetcher = async (url, init) => {
      if (String(url).includes("oauth2")) return Response.json({ access_token: "fcm-token", expires_in: 3600 });
      sent.push({ url: String(url), headers: init.headers, body: init.body });
      const r = answer(String(url));
      return r.status === 200 ? new Response("{}", { status: 200 }) : new Response(JSON.stringify({ reason: r.reason }), { status: r.status });
    };
    const store = supabaseNotifyStore(f.client);
    const run = (now = utc(10), over = {}) => runNotify({ store, push: { config, fetcher }, fcm: { config: fcmConfig, fetcher }, now: () => now, ...over });
    const records = async (kind) => (await f.db.query("SELECT * FROM inbox_notifications WHERE kind = $1 ORDER BY id", [kind])).rows;
    await fn({ f, run, sent, fcmConfig, store, config, fetcher, records, respond: (fn2) => { answer = fn2; } });
  } finally { await f.db.close(); }
}

/** An import of [uid] waiting for review with one proposal of [kind]. */
const proposal = async (f, uid, kind = "receipt.create", row = {}, imp = {}) => {
  const i = await f.seedImport(uid, { status: "needs_review", ...imp });
  await f.seedExtraction(i);
  return { imp: i, action: await f.seedAction(i, { kind, payload: { new_ids: {} }, ...row }) };
};
const quietHeld = (s) => s.held >= 1 && s.pushes === 0;
const bodyOf = (s) => JSON.parse(s.body);
const cancel = (f) => proposal(f, owner, "trip.cancel_plans", { payload: { new_ids: {}, target: { action: randomUUID() }, plans: [{ id: randomUUID() }] } });

test("the migration only adds, and its reads are for the service role alone", async () => {
  const before = await tripAiFixture({ skip: [NOTIFY_VERSION] });
  const f = await queueFixture();
  try {
    const [was, now] = [await catalog(before.db), await catalog(f.db)];
    assert.deepEqual([...was].filter((k) => !now.has(k)), []);
    assert.doesNotMatch(patch(NOTIFY_VERSION), /CREATE EXTENSION|\bDROP\b|CREATE OR REPLACE|\bTRUNCATE\b|\bALTER TABLE\b/i);
    for (const sig of NOTIFY_SERVICE_RPCS) {
      const name = sig.slice(0, sig.indexOf("("));
      assert.equal([...now].some((k) => String(k).includes(name)), true, name);
    }
    await assert.rejects(f.as(owner, "SELECT public.inbox_notify_context($1)", [owner]), (e) => e.code === "42501");
    await assert.rejects(f.as(owner, "SELECT public.inbox_notify_owners(5)"), (e) => e.code === "42501");
    const ctx = ok(await f.svc("inbox_notify_context", { p_owner: owner }));
    assert.deepEqual(Object.keys(ctx).sort(), ["actions", "devices", "shared_trips", "time_zone", "today"]);
    assert.equal((await f.svc("inbox_notify_owners", { p_limit: 0 })).ok, false);
  } finally { await before.db.close(); await f.db.close(); }
});

test("the payload is generic: a count, a kind and at most an opaque import id", () => {
  assert.deepEqual(pushPayload({ kind: "digest", count: 3 }), {
    aps: { alert: { title: "Smart Inbox", body: "3 items need a look" }, sound: "default", "thread-id": "inbox", category: "inbox" }, inbox: "digest" });
  const id = randomUUID();
  assert.deepEqual(pushPayload({ kind: "urgent", count: 1, importID: id }).importID, id);
  assert.equal(pushPayload({ kind: "urgent", count: 1 }).aps.alert.body, "1 item needs a look");
  assert.equal(pushPayload({ kind: "urgent", count: 0 }).aps.alert.body, "1 item needs a look", "never zero");
});

test("a digest: grouped, low-value items suppressed, once a day, and the settings and flags are respected", () => withWorld(async ({ f, run, sent, records }) => {
  await proposal(f, owner, "receipt.create");
  await proposal(f, owner, "trip.add_plans", { question: { kind: "which_trip", prompt: "Which trip?", options: [] } });
  await proposal(f, owner, "list.add_link");
  await f.seedImport(owner, { status: "failed", last_error: "hold_expired" });
  const s = await run();
  assert.deepEqual([s.digests, s.pushes, s.delivered], [1, 1, 1]);
  assert.equal(sent.length, 1);
  assert.match(sent[0].url, /^https:\/\/api\.sandbox\.push\.apple\.com\/3\/device\/a{64}$/);
  assert.equal(sent[0].headers["apns-topic"], "com.mwbm.Clearlist");
  // Three items need the person; the link and the expired hold are low-value and not counted.
  assert.deepEqual(bodyOf(sent[0]), pushPayload({ kind: "digest", count: 2 }));
  assert.equal((await records("digest")).length, 1);
  // At most once a day, however often it runs.
  assert.equal((await run()).pushes, 0);
  assert.equal(sent.length, 1);
}));

test("low-value items alone never send a digest; the digest switch and the operator's flag stop it", async () => {
  await withWorld(async ({ f, run, sent }) => {
    await proposal(f, owner, "list.add_link");
    await f.seedImport(owner, { status: "quota_held", last_error: "quota_exhausted" });
    assert.equal((await run()).pushes, 0);
    assert.equal(sent.length, 0);
  });
  await withWorld(async ({ f, run, sent }) => {
    await proposal(f, owner, "receipt.create");
    ok(await f.setSettings(owner, { digest: false }));
    assert.equal((await run()).pushes, 0);
    assert.equal(sent.length, 0, "digest off");
  });
  await withWorld(async ({ f, run, sent }) => {
    await proposal(f, owner, "receipt.create");
    assert.equal((await run()).pushes, 0);
    assert.equal(sent.length, 0, "the operator's flag is off");
  }, { flags: false });
});

test("an urgent alert: sent once, with the import id for the deep link, and nothing else", () => withWorld(async ({ f, run, sent, records }) => {
  const c = await cancel(f);
  const s = await run();
  assert.deepEqual([s.urgent, s.pushes], [1, 1]);
  assert.deepEqual(bodyOf(sent[0]), pushPayload({ kind: "urgent", count: 1, importID: c.imp.id }));
  assert.deepEqual((await records("urgent")).map((r) => [r.action_id, r.reason]), [[c.action.id, "cancellation"]]);
  assert.equal((await run()).pushes, 0, "at most once");
  assert.equal(sent.length, 1);
  // With urgent alerts off a new proposal waits for the digest: a generic push with no deep link.
  ok(await f.setSettings(owner, { urgent_alerts: false }));
  await cancel(f);
  const s2 = await run();
  assert.deepEqual([s2.urgent, s2.digests, s2.pushes], [0, 1, 1]);
  assert.deepEqual(bodyOf(sent[1]), pushPayload({ kind: "digest", count: 1 }));
}));

test("urgent alerts and the digest are grouped into one push per account", () => withWorld(async ({ f, run, sent, records }) => {
  await cancel(f);
  await cancel(f);
  await proposal(f, owner, "receipt.create");
  const s = await run();
  assert.deepEqual([s.urgent, s.digests, s.pushes], [2, 1, 1]);
  assert.equal(sent.length, 1);
  const body = bodyOf(sent[0]);
  assert.equal(body.importID, undefined, "more than one: no single deep link");
  assert.equal(body.inbox, "urgent");
  assert.equal(body.aps.alert.body, "3 items need a look");
  assert.equal((await records("urgent")).length, 2);
  assert.equal((await records("digest")).length, 1);
}));

test("quiet hours hold an urgent alert without recording it; the morning sends it", () => withWorld(async ({ f, run, sent, records }) => {
  ok(await f.setSettings(owner, { digest: false }));
  await cancel(f);
  const night = await run(utc(3));
  assert.deepEqual([night.pushes, night.urgent, night.held], [0, 0, 1]);
  assert.equal((await run(utc(23))).pushes, 0, "22:00 to 07:00");
  assert.deepEqual([(await records("urgent")).length, sent.length], [0, 0]);
  const morning = await run(utc(8));
  assert.deepEqual([morning.pushes, morning.urgent], [1, 1]);
  assert.deepEqual([localHour(Date.UTC(2027, 0, 5, 23, 0), "America/New_York"), localHour(Date.UTC(2027, 0, 5, 12, 0), "Not/AZone")], [18, 12]);
  assert.deepEqual([6, 7, 21, 22, 0].map(inQuietHours), [true, false, false, true, true]);
}));

test("a digest is not sent from 22:00 local; it goes the next time, once", () => withWorld(async ({ f, run, sent, records }) => {
  await proposal(f, owner, "receipt.create");
  assert.equal((await run(utc(23))).pushes, 0);
  assert.equal((await records("digest")).length, 0);
  assert.equal((await run(utc(9))).digests, 1);
  assert.equal(sent.length, 1);
}));

test("a quiet account zone follows the account, not the server", () => withWorld(async ({ f, run, sent }) => {
  ok(await f.call(owner, "inbox_set_notify_prefs", { p_prefs: JSON.stringify({ time_zone: "Asia/Tokyo" }) }));
  await cancel(f);
  // 14:30 UTC is 23:30 in Tokyo: quiet there.
  assert.equal((await run(utc(14))).pushes, 0);
  assert.equal((await run(utc(23))).pushes, 1, "08:30 in Tokyo");
  assert.equal(sent.length, 1);
}));

test("nothing is claimed without a device or without APNs: nothing is lost", async () => {
  await withWorld(async ({ f, run, sent, records }) => {
    await cancel(f);
    const s = await run();
    assert.deepEqual([s.pushes, s.held >= 1, sent.length, (await records("urgent")).length], [0, true, 0, 0]);
  }, { devices: [] });
  await withWorld(async ({ f, store, records }) => {
    await cancel(f);
    const s = await runNotify({ store, push: null, now: () => utc(10) });
    assert.equal(s.stopped, "unconfigured");
    assert.equal((await records("urgent")).length, 0);
  });
});

test("at most once: concurrent runs and a failed send never send twice; a dead token is forgotten", () => withWorld(async ({ f, run, sent, respond }) => {
  await cancel(f);
  respond(() => ({ status: 410, reason: "Unregistered" }));
  const [a, b] = await Promise.all([run(), run()]);
  assert.equal(a.urgent + b.urgent, 1, "one claim");
  assert.equal(sent.length, 1);
  assert.equal(a.failed + b.failed, 1);
  assert.equal((await f.service("SELECT count(*)::int AS n FROM clearlist_push_devices"))[0].n, 0, "the dead token is forgotten");
  // The failed send is not retried (CONTRACT 16.6): the item waits in the app and goes in the next digest.
  assert.equal((await run()).pushes, 0);
  assert.equal(sent.length, 1);
}, { devices: [tokenOf("d")] }));

test("an overlap on a trip is an urgent alert with the reason time_conflict, claimed once", () => withWorld(async ({ f, run, sent, records }) => {
  const day = dayOf(1);
  const plans = [
    { kind: "event", title: "Concert", starts_at: `${day}T18:00:00+00:00`, ends_at: `${day}T21:00:00+00:00` },
    { kind: "event", title: "Dinner", starts_at: `${day}T19:00:00+00:00`, ends_at: `${day}T22:00:00+00:00` }];
  const t = await proposal(f, owner, "trip.add_plans", { payload: { new_ids: { plans: [randomUUID(), randomUUID()] }, plans } });
  const s = await run();
  assert.deepEqual([s.urgent, s.pushes], [1, 1]);
  assert.deepEqual((await records("urgent")).map((r) => [r.action_id, r.reason]), [[t.action.id, "time_conflict"]]);
  assert.deepEqual(bodyOf(sent[0]), pushPayload({ kind: "urgent", count: 1, importID: t.imp.id }));
  assert.equal((await run()).pushes, 0);
}));

test("no content reaches a push body: not text, merchants, places or amounts", () => withWorld(async ({ f, run, sent }) => {
  const secret = ["Skylark Air", "Lisbon", "Hotel Avenida", "GBP 1,234.56", "QX7RTZ", "Da Enzo"];
  const day = dayOf(1);
  await proposal(f, owner, "trip.cancel_plans", { payload: { new_ids: {}, target: { action: randomUUID() }, plans: [{ id: randomUUID(), title: "Skylark Air to Lisbon" }] } },
    { text_body: "Hotel Avenida booking QX7RTZ, total GBP 1,234.56" });
  await proposal(f, owner, "receipt.create", { payload: { new_ids: { receipt: randomUUID() }, merchant: "Da Enzo", total_minor: 123456, currency: "GBP", purchased_on: day } });
  await run();
  assert.ok(sent.length >= 1);
  for (const s of sent) {
    const body = bodyOf(s);
    for (const word of secret) assert.equal(s.body.includes(word), false, word);
    assert.deepEqual(Object.keys(body).sort(), ["aps", "importID", "inbox"].filter((k) => k in body));
    assert.match(body.aps.alert.body, /^\d+ items? needs? a look$/);
    assert.equal(body.aps.alert.title, "Smart Inbox");
    assert.equal(body.importID === undefined || /^[0-9a-f-]{36}$/.test(body.importID), true);
  }
}));

test("the throttle: one run per interval in an isolate, and it never throws", async () => {
  let t = 0, runs = 0;
  const store = { candidates: async () => { runs++; throw new Error("down"); }, owners: async () => [] };
  const go = createThrottledNotify(() => ({ store, push: { config: {}, fetcher: fetch }, now: () => t }), NOTIFY_LIMITS.everyMs);
  // providerToken needs a real key, so the failing candidates stop the run first: a summary, not an exception.
  assert.equal((await go()).stopped, "candidates_failed");
  assert.equal(await go(), null);
  t += NOTIFY_LIMITS.everyMs;
  assert.equal((await go()).stopped, "candidates_failed");
  assert.equal(runs, 2);
});

test("an Android device gets one FCM data message with no content; claims and quiet hours are shared", () => withWorld(async ({ f, run, sent, records }) => {
  const phone = fcmToken("d");
  const c = await cancel(f);
  assert.equal(quietHeld(await run(utc(23))), true, "quiet hours hold it for Android too");
  const s = await run();
  assert.deepEqual([s.urgent, s.pushes, s.delivered], [1, 1, 2]);
  const fcmSends = sent.filter((x) => x.url.startsWith("https://fcm.googleapis.com/v1/projects/clearlist-test/messages:send"));
  assert.equal(fcmSends.length, 1);
  assert.equal(sent.length, 2, "one APNs and one FCM, no more");
  const m = bodyOf(fcmSends[0]).message;
  assert.equal(m.token, phone);
  assert.deepEqual(m.data, { inbox: "urgent", importID: c.imp.id });
  assert.deepEqual(m.notification, { title: "Smart Inbox", body: "1 item needs a look" });
  assert.equal(m.android.notification.channel_id, "smart_inbox");
  assert.equal(fcmSends[0].headers.authorization, "Bearer fcm-token");
  for (const word of ["Skylark", "Lisbon", "GBP"]) assert.equal(fcmSends[0].body.includes(word), false);
  assert.equal((await records("urgent")).length, 1, "one claim for both devices");
  assert.equal((await run()).pushes, 0, "at most once");
  assert.equal(sent.length, 2);
}, { androids: [fcmToken("d")] }));

test("an Android digest carries only the kind; a dead FCM token is forgotten", () => withWorld(async ({ f, run, sent, respond }) => {
  await proposal(f, owner, "receipt.create");
  respond((url) => new URL(String(url)).hostname === "fcm.googleapis.com" ? { status: 404, reason: "UNREGISTERED" } : { status: 200 });
  const s = await run();
  assert.deepEqual([s.digests, s.pushes, s.delivered, s.failed], [1, 1, 1, 1]);
  const m = bodyOf(sent.find((x) => new URL(String(x.url)).hostname === "fcm.googleapis.com")).message;
  assert.deepEqual(m.data, { inbox: "digest" });
  assert.equal(m.android.notification.channel_id, "smart_inbox");
  assert.equal((await f.db.query("SELECT 1 FROM clearlist_push_devices WHERE platform = 'fcm'")).rows.length, 0);
  assert.equal((await f.db.query("SELECT 1 FROM clearlist_push_devices WHERE platform = 'apns'")).rows.length, 1);
}, { androids: [fcmToken("e")] }));

test("without the FCM secrets an Android device is skipped and nothing is claimed for it; iPhones still go", async () => {
  await withWorld(async ({ f, run, sent, records }) => {
    await cancel(f);
    const s = await run(utc(10), { fcm: null });
    assert.deepEqual([s.pushes, s.delivered, sent.length], [1, 1, 1]);
    assert.match(sent[0].url, /push\.apple\.com/);
    assert.equal((await records("urgent")).length, 1);
  }, { androids: [fcmToken("f")] });
  await withWorld(async ({ f, run, sent, records }) => {
    await cancel(f);
    const s = await run(utc(10), { fcm: null });
    assert.deepEqual([s.pushes, sent.length, s.held >= 1, (await records("urgent")).length], [0, 0, true, 0]);
  }, { devices: [], androids: [fcmToken("g")] });
  await withWorld(async ({ f, run, sent, records }) => {
    await cancel(f);
    const s = await run(utc(10), { push: null });
    assert.deepEqual([s.pushes, s.delivered, sent.length, (await records("urgent")).length], [1, 1, 1, 1]);
    assert.match(sent[0].url, /fcm\.googleapis\.com/);
  }, { devices: [], androids: [fcmToken("h")] });
});
