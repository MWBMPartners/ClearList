// GDPR sweep, surface S-LOG (docs/gdpr/PLAN.md): what the Edge functions print. Every function is driven with canary-laden
// input on its happy path and its failure paths (malformed input, provider 4xx/5xx, timeouts, thrown exceptions, database
// errors), console is captured, and the output is scanned for persona canaries (gdpr/scan.mjs), credentials and raw bodies.
// The console inventory (docs/gdpr/BASELINE_3P_LOGS.md) is pinned too: a new console call fails until it is reviewed.
import "./inbox-test-ref-key.mjs";
import assert from "node:assert/strict";
import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative } from "node:path";
import test from "node:test";
import { AVA_ALL, AVA_EMAIL, AVA_NAME, captureConsole, everything, leaksIn, ratchet } from "./gdpr/capture.mjs";
import { allowedQuota, receiptHarness } from "./receipt-harness.mjs";
import { allowed, hang, makeStore, post, reply, testKey, testKeys } from "./apple-fixtures.mjs";
import { createFxHandler } from "../functions/fx/handler.ts";
import { createPlacesHandler } from "../functions/places/handler.ts";
import { resetMapsToken } from "../functions/places/maps.ts";
import { createWeatherHandler } from "../functions/weather/handler.ts";
import { resetWeatherToken } from "../functions/weather/weatherkit.ts";
import { createLinkPreviewHandler } from "../functions/link-preview/handler.ts";
import { createDeletionHandler } from "../functions/delete-account/handler.ts";
import { respond } from "../functions/trip-ai/errors.ts";
import { anthropicAdapter } from "../functions/_shared/ai/anthropic.ts";
import { cannedMessage, mockClient } from "../functions/_shared/ai/mock.ts";
import { createAssistantHandler } from "../functions/assistant/handler.ts";
import { createKick } from "../functions/_shared/inbox/kick.ts";
import { postHandler } from "../functions/_shared/http.ts";
import { runNotify } from "../functions/inbox-worker/notify.ts";
import { createWorkerHandler } from "../functions/inbox-worker/handler.ts";
import { android, iphone, notifyHarness } from "./notify-fixtures.mjs";
import { PUSH_TEST_KEYS } from "./gdpr/capture.mjs";
import { id } from "./scan-fixture.mjs";
import { ingestFixture, multipartBody } from "./inbox-ingest-harness.mjs";
import { envelope, textItem, urlItem } from "./inbox-fixture.mjs";
import { handlerFor, workerFixture, owner as inboxOwner } from "./inbox-worker-harness.mjs";
import { WorkerStore } from "../functions/inbox-worker/store.ts";

const FUNCTIONS = new URL("../functions/", import.meta.url).pathname;

/** A canary-laden reply body, as a hostile or careless provider might echo it. */
const ECHO = `${AVA_NAME} <${AVA_EMAIL}> ${AVA_ALL}`;
const boom = () => new Error(`broke handling ${ECHO}`);

// ── 1. The inventory: every console call, pinned ────────────────────────────────────────────────────────────────────

function sources(dir) {
  return readdirSync(dir).flatMap(name => {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) return name === "node_modules" ? [] : sources(p);
    return /\.(ts|js)$/.test(name) && !/\.test\./.test(name) ? [p] : [];
  });
}

/** Every console call in the Edge functions: [file, argument text]. */
function consoleCalls() {
  const out = [];
  for (const file of sources(FUNCTIONS)) {
    const text = readFileSync(file, "utf8");
    const re = /console\.(log|error|warn|info|debug)\(/g;
    let m;
    while ((m = re.exec(text))) {
      let depth = 1, i = re.lastIndex;
      for (; i < text.length && depth > 0; i++) { if (text[i] === "(") depth++; else if (text[i] === ")") depth--; }
      out.push([relative(FUNCTIONS, file), text.slice(re.lastIndex, i - 1).replace(/\s+/g, " ")]);
    }
  }
  return out;
}

/** Interpolations a log line may carry: codes, counts, status numbers and class names, never content. */
const SAFE_INTERPOLATIONS = new Set([
  "signal.aborted ? \"timeout\" : \"network\"", "res.status", "spec.name", "spec.name.charAt(0).toUpperCase()", "spec.name.slice(1)",
  "this.label", "code", "error.code", "platform === \"apns\" ? \"APNs\" : \"FCM\"", "r.status", "logCode(r.reason)",
]);
/** Interpolations that print a value a provider chose. Each is a finding in BASELINE_3P_LOGS.md; empty when all are fixed. */
const KNOWN_RAW_INTERPOLATIONS = new Set([]);

test("console inventory: the calls are the reviewed ones, and none interpolates anything but codes", () => {
  const calls = consoleCalls();
  assert.equal(calls.length, 65, "a console call was added or removed: review it, then update this count and BASELINE_3P_LOGS.md");
  const raw = new Set();
  for (const [file, args] of calls) {
    for (const m of args.matchAll(/\$\{([^}]*)\}/g)) if (!SAFE_INTERPOLATIONS.has(m[1].trim())) raw.add(`${file}: ${m[1].trim()}`);
    // Anything passed after the message must be a class name, a status or a code.
    const rest = args.replace(/^(`[^`]*`|"[^"]*")/, "").replace(/^,\s*/, "");
    if (rest) assert.match(rest, /^(log|REFUSED_LOG|err instanceof Error \? err\.name : "unknown"|e instanceof Error \? e\.name : "unknown"|logCode\(\(error as \{ code\?: unknown \}\)\.code\)|JSON\.stringify\(.*\))$/, `${file}: unreviewed argument ${rest}`);
  }
  ratchet(raw, KNOWN_RAW_INTERPOLATIONS, "raw interpolations");
  // The functions with no console call at all.
  const files = new Set(calls.map(([f]) => f.split("/")[0]));
  for (const quiet of ["join", "parse-natural-language", "collab-notify"]) assert.ok(!files.has(quiet), `${quiet} logs nothing`);
});

// ── 2. The drivers ──────────────────────────────────────────────────────────────────────────────────────────────────

/** Each driver runs one function through happy and failing paths and returns nothing; its console output is scanned. */
const DRIVERS = {
  async "parse-receipt"() {
    const h = receiptHarness();
    const ocr = `${ECHO} Milk 2L 1.65 TOTAL 14.82`;
    h.providerBody = { stop_reason: "end_turn", content: [{ type: "text", text: "{}" }], usage: { input_tokens: 5, output_tokens: 5 } };
    for (const request of [{ ocrText: ocr }, { mode: "bill", ocrText: ocr }, { mode: "booking", today: "2026-11-12", text: ocr }]) {
      for (const provider of [
        () => { throw boom(); },
        () => new Response(ECHO, { status: 503 }),
        () => new Response(JSON.stringify({ error: { message: ECHO } }), { status: 400 }),
        () => new Response(JSON.stringify({ content: [{ type: "text", text: ECHO }], stop_reason: "end_turn" }), { status: 200 }),
        () => new Response(ECHO, { status: 200 }),
        () => new Promise((_, reject) => reject(Object.assign(new Error(ECHO), { name: "TimeoutError" }))),
      ]) {
        h.provider = provider;
        await h.handler(h.request(request));
      }
    }
    h.provider = null;
    h.failReserve = true; await h.handler(h.request({ ocrText: ocr }));
    h.failReserve = false; h.failFinish = true; h.provider = () => { throw boom(); }; await h.handler(h.request({ ocrText: ocr }));
    await h.handler(h.request(ECHO)); await h.handler(new Request("https://example.test", { method: "POST", headers: { Authorization: `Bearer ${ECHO}` }, body: ocr }));
  },

  async fx() {
    for (const upstream of [
      () => { throw boom(); }, () => reply(500, ECHO), () => reply(429, ECHO, { "Retry-After": "30" }), () => reply(200, ECHO), () => reply(200, { rates: { USD: ECHO } }),
    ]) {
      const { state, store } = makeStore();
      const handler = createFxHandler({ user: store.user, cacheGet: store.cacheGet, cachePut: store.cachePut, reserve: async () => allowed }, async () => upstream(), { upstreamTimeoutMs: 100, now: () => Date.UTC(2026, 10, 12, 17) });
      await handler(post({ note: ECHO }));
      void state;
    }
    const { store } = makeStore();
    await createFxHandler({ ...store, reserve: async () => { throw boom(); } }, async () => reply(200, {}), { now: () => 0 })(post({}));
    await createFxHandler(store, hang, { upstreamTimeoutMs: 20, now: () => 0 })(post({})).catch(() => {});
  },

  async places() {
    const key = await testKey();
    const cfg = { teamID: "TEAM123456", keyID: "MAPSKEY123", privateKey: key.pem };
    const routes = [
      { token: () => reply(200, { accessToken: "acc", expiresInSeconds: 1800 }), call: () => reply(500, ECHO) },
      { token: () => reply(200, { accessToken: "acc", expiresInSeconds: 1800 }), call: () => { throw boom(); } },
      { token: () => reply(401, ECHO), call: () => reply(200, {}) },
      { token: () => reply(200, { accessToken: "acc", expiresInSeconds: 1800 }), call: () => reply(401, ECHO) },
      { token: () => reply(200, { accessToken: "acc", expiresInSeconds: 1800 }), call: () => reply(403, ECHO) },
      { token: () => reply(200, { accessToken: "acc", expiresInSeconds: 1800 }), call: () => reply(200, ECHO) },
    ];
    for (const r of routes) {
      resetMapsToken();
      const { store } = makeStore();
      const handler = createPlacesHandler(store, async url => new URL(url).pathname === "/v1/token" ? r.token() : r.call(), cfg, { deadlineMs: 500, now: () => 1, cacheKey: testKeys });
      for (const body of [{ op: "autocomplete", q: AVA_NAME, near: { lat: 51.5392, lng: -0.1426 } }, { op: "geocode", q: "14 Quillfeather Lane NW1 6XE" },
        { op: "eta", from: { lat: 51.539201, lng: -0.142601 }, to: [{ lat: 51.5, lng: -0.1 }], mode: "walk" }]) await handler(post(body));
    }
    resetMapsToken();
    const { state, store } = makeStore();
    state.reserve = () => { throw boom(); };
    await createPlacesHandler(store, async () => reply(200, {}), cfg, { now: () => 1, cacheKey: testKeys })(post({ op: "geocode", q: AVA_NAME }));
    resetMapsToken();
    await createPlacesHandler(makeStore().store, hang, cfg, { deadlineMs: 20, now: () => 1, cacheKey: testKeys })(post({ op: "geocode", q: AVA_NAME }));
  },

  async weather() {
    const key = await testKey();
    const cfg = { teamID: "TEAM123456", serviceID: "com.example.clearlist.weather", keyID: "WKKEY12345", privateKey: key.pem };
    const body = { lat: 51.5392, lng: -0.1426, from: "2026-11-07", to: "2026-11-09", tz: "Europe/London", lang: "en-GB" };
    for (const call of [() => reply(500, ECHO), () => { throw boom(); }, () => reply(401, ECHO), () => reply(403, ECHO), () => reply(429, ECHO), () => reply(200, ECHO)]) {
      resetWeatherToken();
      const handler = createWeatherHandler(makeStore().store, async () => call(), cfg, { deadlineMs: 500, callTimeoutMs: 200, historyConcurrency: 2, typical: true, now: () => Date.UTC(2026, 10, 7, 12), cacheKey: testKeys });
      await handler(post(body)); await handler(post({ ...body, from: "2025-01-01", to: "2025-01-03" })); await handler(post({ op: "hours", lat: 51.5, lng: -0.1, date: "2026-11-07", tz: "Europe/London" }));
    }
    resetWeatherToken();
    const { state, store } = makeStore();
    state.reserve = () => { throw boom(); };
    await createWeatherHandler(store, async () => reply(200, {}), cfg, { now: () => 1, cacheKey: testKeys })(post(body));
    resetWeatherToken();
    await createWeatherHandler(makeStore().store, hang, cfg, { deadlineMs: 30, callTimeoutMs: 10, now: () => Date.UTC(2026, 10, 7, 12), cacheKey: testKeys })(post(body));
  },

  async "link-preview"() {
    const store = (reserve = async () => allowed) => ({ user: async jwt => jwt === "test" ? { id: "user-1" } : null, reserve });
    const url = `https://example.test/booking?email=${encodeURIComponent(AVA_EMAIL)}&name=${encodeURIComponent(AVA_NAME)}`;
    const nets = [
      { resolve: async () => { throw boom(); }, connect: async () => { throw boom(); } },
      { resolve: async () => ["10.0.0.1"], connect: async () => { throw boom(); } },
      { resolve: async () => ["93.184.216.34"], connect: async () => { throw boom(); } },
      { resolve: () => new Promise(() => {}), connect: async () => { throw boom(); } },
    ];
    for (const net of nets) await createLinkPreviewHandler(store(), net, { deadlineMs: 80, iconBudgetMs: 10, maxRedirects: 3, maxPageBytes: 1000, maxIconBytes: 1000 })(post({ url }));
    await createLinkPreviewHandler(store(async () => { throw boom(); }), nets[0])(post({ url }));
    await createLinkPreviewHandler(store(), nets[0])(post({ url: ECHO }));
    await createLinkPreviewHandler(store(), nets[0])(post({ url: 42, note: ECHO }));
  },

  async "list-notify"() {
    const bob = "bob-session";
    // Provider failures that echo the canary (APNs reason, FCM body, token endpoint), and a store that throws.
    for (const [apns, fcm, oauth] of [
      [() => Response.json({ reason: ECHO }, { status: 400 }), () => Response.json({ error: { status: ECHO, details: [{ errorCode: ECHO }] } }, { status: 400 }), () => Response.json({ access_token: "fcm-token", expires_in: 3600 })],
      [() => new Response(ECHO, { status: 500 }), () => new Response(ECHO, { status: 503 }), () => new Response(ECHO, { status: 500 })],
      [() => { throw boom(); }, () => { throw boom(); }, () => { throw boom(); }],
    ]) {
      const result = { status: "send", actor: AVA_NAME, list: { name: `${AVA_NAME}'s flat`, emoji: "🏠", type: "todo" },
        batches: [{ count: 1, names: [AVA_ALL], all_done: false, devices: [iphone, android] }] };
      const h = await notifyHarness(result, hh => ({ async prepare(...a) { hh.calls.push(a); return hh.result; } }));
      h.handler = (await import("../functions/list-notify/handler.ts")).createNotifyHandler({
        async user(jwt) { return jwt === bob ? { id: id(2) } : null; }, async prepare() { return result; }, async forget() { throw boom(); },
      }, await (await import("./notify-fixtures.mjs")).pushKeys(), async url => url.includes("oauth2") ? oauth() : url.includes("fcm.googleapis") ? fcm() : apns());
      await h.post({ listId: id(5), kind: "collected", itemIds: [id(21)] });
    }
    const { createNotifyHandler } = await import("../functions/list-notify/handler.ts");
    const keys = await (await import("./notify-fixtures.mjs")).pushKeys();
    const throwing = createNotifyHandler({ async user() { return { id: id(2) }; }, async prepare() { throw boom(); }, async forget() {} }, keys, async () => new Response(null, { status: 200 }));
    await throwing(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer bob-session" }, body: JSON.stringify({ listId: id(5), kind: "collected", itemIds: [id(21)] }) }));
    await throwing(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer bob-session" }, body: `{"note":"${ECHO}` }));
  },

  // Kind "progress" (docs/widgets/DESIGN.md §7.2): Live Activity tokens and device tokens must never be printed, nor a
  // count. Every provider fails with an echo, the forgets and the key lookup throw with tokens and canaries in their
  // messages, and the preparation itself throws.
  async "list-notify (progress)"() {
    const { createNotifyHandler } = await import("../functions/list-notify/handler.ts");
    const pk = await (await import("./notify-fixtures.mjs")).pushKeys();
    const activity = "e".repeat(64);
    const targets = [{ platform: "apns", environment: "production", token: activity, device: iphone.token, checked: 3, total: 7 },
      { platform: "apns", environment: "sandbox", token: "d".repeat(64), device: iphone.token, checked: 7, total: 7 },
      { platform: "fcm", environment: "production", token: null, device: android.token, lists: [id(5)], checked: 3, total: 7 }];
    const leaky = () => { throw new Error(`gone ${activity} ${android.token} ${ECHO}`); };
    const lookups = [async () => new Map([[android.token, PUSH_TEST_KEYS[1]]]), async () => { throw new Error(`keys ${PUSH_TEST_KEYS.join(" ")} ${ECHO}`); }];
    for (const keys of lookups) {
      for (const provider of [() => Response.json({ reason: ECHO }, { status: 400 }), () => new Response(null, { status: 410 }), () => { throw boom(); },
        () => new Response(ECHO, { status: 500 }), () => Response.json({ error: { status: ECHO, details: [{ errorCode: "UNREGISTERED" }] } }, { status: 404 })]) {
        (await import("../functions/list-notify/apns.ts")).resetProviderToken(); (await import("../functions/list-notify/fcm.ts")).resetFcmAccessToken();
        const handler = createNotifyHandler({ async user() { return { id: id(2) }; }, async prepareLive() { return { status: "send", targets }; },
          async forget() { leaky(); }, async forgetLive() { leaky(); }, keys }, pk,
          async url => url.includes("oauth2") ? Response.json({ access_token: "fcm-token", expires_in: 3600 }) : provider());
        await handler(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer bob-session" }, body: JSON.stringify({ listId: id(5), kind: "progress" }) }));
      }
    }
    const broken = createNotifyHandler({ async user() { return { id: id(2) }; }, async prepareLive() { throw boom(); } }, pk, async () => new Response(null, { status: 200 }));
    await broken(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer bob-session" }, body: JSON.stringify({ listId: id(5), kind: "progress" }) }));
    const noGoogle = createNotifyHandler({ async user() { return { id: id(2) }; }, async prepareLive() { return { status: "send", targets }; },
      async forget() {}, async forgetLive() {}, keys: lookups[0] }, pk, async url => url.includes("oauth2") ? new Response(ECHO, { status: 500 }) : new Response(null, { status: 200 }));
    (await import("../functions/list-notify/fcm.ts")).resetFcmAccessToken();
    await noGoogle(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer bob-session" }, body: JSON.stringify({ listId: id(5), kind: "progress" }) }));
  },

  // End-to-end push (docs/gdpr/PUSH_E2E.md): devices with keys, every provider failing with an echo, a key lookup that
  // throws with the key in its message, one that answers garbage, and the inbox notifier the same way. The keys
  // (PUSH_TEST_KEYS, in KNOWN_SECRETS) must never be printed, nor any alert text.
  async "push (end-to-end keys)"() {
    const { createNotifyHandler } = await import("../functions/list-notify/handler.ts");
    const pk = await (await import("./notify-fixtures.mjs")).pushKeys();
    const keyMap = new Map([[iphone.token, PUSH_TEST_KEYS[0]], [android.token, PUSH_TEST_KEYS[1]]]);
    const result = { status: "send", actor: AVA_NAME, list: { name: `${AVA_NAME}'s flat`, emoji: "🏠", type: "todo" },
      batches: [{ count: 1, names: [AVA_ALL], all_done: false, devices: [iphone, android] }] };
    const lookups = [
      async () => keyMap,
      async () => { throw new Error(`keys ${PUSH_TEST_KEYS.join(" ")} ${ECHO}`); },
      async () => new Map([[iphone.token, `${PUSH_TEST_KEYS[0]}garbage`], [android.token, ECHO]]),
    ];
    for (const keys of lookups) {
      for (const provider of [() => Response.json({ reason: ECHO }, { status: 400 }), () => { throw boom(); }, () => new Response(ECHO, { status: 500 })]) {
        (await import("../functions/list-notify/apns.ts")).resetProviderToken(); (await import("../functions/list-notify/fcm.ts")).resetFcmAccessToken();
        const handler = createNotifyHandler({ async user() { return { id: id(2) }; }, async prepare() { return result; }, async forget() { throw boom(); }, keys }, pk,
          async url => url.includes("oauth2") ? Response.json({ access_token: "fcm-token", expires_in: 3600 }) : provider());
        await handler(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer bob-session" }, body: JSON.stringify({ listId: id(5), kind: "collected" }) }));
      }
    }
    const log = line => console.log(JSON.stringify(line));
    for (const keys of lookups) {
      const store = {
        async candidates() { return { digest: [], urgent: [{ owner_id: inboxOwner, import_id: id(3), action_id: id(4), kind: ECHO, reason: "time_conflict", version: 1, updated_at: "2026-12-18T10:00:00Z" }] }; },
        async owners() { return [{ owner_id: inboxOwner, digest: false, urgent: true }]; },
        async context() { return { time_zone: "Europe/London", today: "2026-12-18", actions: [], shared_trips: [], devices: [iphone, android] }; },
        async record() { return true; }, async forget() { throw boom(); }, keys,
      };
      await runNotify({ store, push: { config: pk.apns, fetcher: async () => Response.json({ reason: ECHO }, { status: 400 }) },
        fcm: { config: pk.fcm, fetcher: async url => url.includes("oauth2") ? Response.json({ access_token: "fcm-token", expires_in: 3600 }) : new Response(ECHO, { status: 500 }) },
        now: () => Date.UTC(2026, 11, 18, 12), log });
    }
  },

  async "delete-account"() {
    const nonce = "fresh-test-nonce-with-entropy";
    const store = { async find() { throw boom(); }, async user() { throw boom(); } };
    const handler = createDeletionHandler(store, { clientID: "com.example.test", teamID: "T", keyID: "K", privateKey: "x" }, async () => { throw boom(); });
    const req = (body, bearer = "original-session") => new Request("https://x.test", { method: "POST", headers: { Authorization: `Bearer ${bearer}` }, body: typeof body === "string" ? body : JSON.stringify(body) });
    await handler(req({ authorizationCode: ECHO, identityToken: ECHO, nonce }));
    await handler(req({ authorizationCode: ECHO, identityToken: ECHO, nonce }, ECHO));
    await handler(req(`{"authorizationCode":"${ECHO}`));
    await handler(req({ provider: "google", identityToken: ECHO, nonce }));
  },

  async "trip-ai (errors)"() {
    respond(boom());
    respond(ECHO);
  },

  async assistant() {
    const item = "00000000-0000-4000-8000-00000000a001";
    const context = [{ ref: "L1", type: "list", id: "phone-1", revision: "1", shared: false, title: `List of ${AVA_NAME}`, lines: ECHO.match(/.{1,250}/gs).filter(l => l.trim()) }];
    const answers = {
      clearlist_ai_feature_status: { available: true, consent: true, consent_version: 1, rate_limited: false }, clearlist_assistant_names: [AVA_NAME],
      clearlist_ai_reserve: { reserved: true, existing: false, task_id: item, state: "reserved", reason: null }, clearlist_ai_call_begin: { allowed: true, spend_id: 1, reason: null },
    };
    const payload = { kind: "answer", text: `About ${AVA_NAME}`, fields: [], proposals: [], missing: [], contradictions: [] };
    const statuses = new Set();
    for (const simulator of [async body => cannedMessage(body, payload), async body => cannedMessage(body, { ...payload, kind: ECHO }), async () => ({ status: 400, message: ECHO }), async () => { throw boom(); }]) {
      for (const broken of [null, "clearlist_ai_feature_status", "clearlist_assistant_names", "clearlist_ai_reserve", "clearlist_ai_settle"]) {
        const rpc = async fn => fn === broken ? { data: null, error: { code: "XX000", message: ECHO, hint: ECHO } } : { data: answers[fn] ?? null, error: null };
        const handler = createAssistantHandler({
          client: { getUser: async () => ({ data: { user: { id: item, email: AVA_EMAIL, user_metadata: { full_name: AVA_NAME } } }, error: null }), rpc },
          person: () => ({ rpc }), providers: { anthropic: anthropicAdapter(purposeOf => mockClient({ simulator }, purposeOf)) },
          approvalKey: "a-made-up-approval-key-for-the-tests-only", now: Date.now, sleep: async () => {},
        });
        const request = { schemaVersion: 1, requestId: crypto.randomUUID(), commandId: crypto.randomUUID(), purpose: "assistant.command", command: `What did ${AVA_NAME} say?`, context, evidence: [],
          day: "2026-12-22", timeZone: "Europe/London", locale: "en-GB" };
        const res = await handler(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer bob-session" }, body: JSON.stringify({ op: "ask", request, picked: [] }) }));
        statuses.add(res.status);
      }
    }
    assert.ok([200, 500, 502, 503].every(s => statuses.has(s)), `answered, broken, unreadable and failed were all reached: ${[...statuses]}`);
  },

  async "_shared (http, kick)"() {
    await postHandler(async () => { throw boom(); })(new Request("https://x.test", { method: "POST", body: ECHO }));
    await createKick(() => ({ url: `https://example.test/${ECHO}`, secret: "s3cret", fetch: async () => { throw boom(); } }), o => console.log(o))();
    await createKick(() => ({ url: "https://example.test", secret: "s3cret", fetch: async () => new Response(null, { status: 500 }) }), o => console.log(o))();
  },

  async "inbox-worker (notify)"() {
    const log = line => console.log(JSON.stringify(line));
    const store = (over = {}) => ({
      async candidates() { return { digest: [{ owner_id: inboxOwner, local_day: "2026-12-18", time_zone: "Europe/London", unresolved: 1, total: 1, new: 1, groups: [{ group: ECHO, count: 1, new: 1, low_value: false, import_ids: [id(1)] }] }], urgent: [] }; },
      async owners() { return [{ owner_id: inboxOwner, digest: true, urgent: true }]; },
      async context() { return { time_zone: "Europe/London", today: "2026-12-18", actions: [], shared_trips: [], devices: [{ token: id(3).repeat(2), environment: "production", platform: "apns" }, { token: `${AVA_EMAIL}xxxx`, environment: "production", platform: "fcm" }] }; },
      async record() { return true; }, async forget() { throw boom(); }, ...over,
    });
    const keys = await (await import("./notify-fixtures.mjs")).pushKeys();
    for (const f of [async () => Response.json({ reason: "BadDeviceToken" }, { status: 400 }), async () => { throw boom(); }, async () => new Response(ECHO, { status: 500 })]) {
      await runNotify({ store: store(), push: { config: keys.apns, fetcher: f }, fcm: { config: keys.fcm, fetcher: f }, now: () => Date.UTC(2026, 11, 18, 12), log });
    }
    await runNotify({ store: store({ candidates: async () => { throw boom(); } }), push: { config: keys.apns, fetcher: async () => new Response(null, { status: 200 }) }, now: () => 0, log });
    await runNotify({ store: store({ context: async () => { throw boom(); } }), push: { config: keys.apns, fetcher: async () => new Response(null, { status: 200 }) }, now: () => 0, log });
    await runNotify({ store: store(), push: null, now: () => 0, log });
  },

  async "inbox-worker (handler)"() {
    const noop = { rpc: async () => ({ data: null, error: { hint: ECHO, code: ECHO, message: ECHO, details: ECHO } }) };
    const h = createWorkerHandler({ secret: "s3cret", cronSecret: "s3cret", worker: () => { throw boom(); }, background: s => { s(); } });
    const call = (body, auth = "Bearer s3cret") => h(new Request("https://x.test", { method: "POST", headers: { Authorization: auth }, body: typeof body === "string" ? body : JSON.stringify(body) }));
    await call({ mode: "instant" }); await call({ mode: "instant" }, `Bearer ${ECHO}`); await call(`{"mode":"${ECHO}`); await call({ mode: ECHO });
    const w = await workerFixture();
    try {
      await w.submitText(inboxOwner, `Dear ${AVA_NAME}, booking X7K9QZ ${AVA_ALL}`);
      await w.run({ store: new WorkerStore(noop) });
      const throwingModel = { ...w.model, call: async () => { throw boom(); } };
      await w.run({ client: throwingModel });
      await w.run({ log: line => console.log(JSON.stringify(line)) });
      await w.submitText(inboxOwner, `Hotel ${AVA_ALL}`);
      await w.run({ log: line => console.log(JSON.stringify(line)), client: { ...w.model, request: async () => { throw boom(); } } });
      const hh = handlerFor(w); await (await hh.call({ mode: "instant" })).text(); await hh.settled();
      for (const l of w.logs) console.log(JSON.stringify(l));
    } finally { await w.db.close(); }
  },

  async "inbox-ingest and inbox-api"() {
    const f = await ingestFixture();
    try {
      const key = await f.keyFor(inboxOwner);
      const env = envelope([textItem(`${AVA_ALL}`), urlItem(`https://example.test/?email=${encodeURIComponent(AVA_EMAIL)}`)], { source: { title: AVA_NAME, url: `https://source.test/${AVA_NAME}` } });
      await f.post({ key: key.token }, env);
      await f.post({ key: key.token }, env);
      await f.post(inboxOwner, { ...env, owner_id: AVA_EMAIL });
      await f.post(inboxOwner, `{"items":"${ECHO}`);
      await f.post(inboxOwner, null, {}, { raw: multipartBody({ env, envelopePart: false }) });
      await f.post({ key: ECHO }, env);
      f.rpcFaults.set("inbox_submit_core", { code: "XX000", message: ECHO, hint: ECHO, details: ECHO });
      await f.post(inboxOwner, envelope([textItem(ECHO)]));
      f.rpcFaults.delete("inbox_submit_core");
      for (const body of [{ op: "list" }, { op: ECHO }, `{"op":"${ECHO}`, { op: "submit_text", text: ECHO }]) await f.apiCall(inboxOwner, body);
      await f.apiCall(ECHO, { op: "list" });
      f.rpcFaults.set("inbox_list", { code: "XX000", message: ECHO, hint: ECHO, details: ECHO });
      await f.apiCall(inboxOwner, { op: "list" });
      for (const l of f.logs) console.log(l); // the harness keeps its own copy of what the handlers printed
    } finally { await f.db.close(); }
  },
};

/**
 * Locations where a canary or secret is printed today and should not be: "driver: persona/kind". Every entry names a
 * finding in docs/gdpr/BASELINE_3P_LOGS.md. Empty means the logs are clean on this corpus.
 */
const KNOWN_LEAKS = new Set([]);

test("logs: no canary, credential or raw body in anything the Edge functions print, on any driven path", async () => {
  const found = new Set();
  const printed = {};
  for (const [name, driver] of Object.entries(DRIVERS)) {
    const { lines } = await captureConsole(driver);
    printed[name] = lines.length;
    for (const hit of leaksIn(lines.join("\n"))) found.add(`${name}: ${hit.startsWith("secret:") ? hit : `${hit.split("/")[0]}/*`}`);
    // A raw provider or request body is never echoed: no line is longer than a log line has any reason to be.
    if (lines.some(line => line.length >= 400)) found.add(`${name}: long-line`);
  }
  // The drivers must reach the code that logs, or this test proves nothing.
  for (const name of ["parse-receipt", "fx", "places", "weather", "link-preview", "list-notify", "list-notify (progress)", "push (end-to-end keys)", "delete-account", "trip-ai (errors)", "assistant", "_shared (http, kick)", "inbox-worker (notify)", "inbox-worker (handler)", "inbox-ingest and inbox-api"]) {
    assert.ok(printed[name] > 0, `${name} printed nothing: the driver no longer reaches its logging`);
  }
  ratchet(found, KNOWN_LEAKS, "logs");
});
