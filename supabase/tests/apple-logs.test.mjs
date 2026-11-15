import assert from "node:assert/strict";
import test from "node:test";
import { inspect } from "node:util";
import { createPlacesHandler } from "../functions/places/handler.ts";
import { resetMapsToken } from "../functions/places/maps.ts";
import { createWeatherHandler } from "../functions/weather/handler.ts";
import { resetWeatherToken } from "../functions/weather/weatherkit.ts";
import { createFxHandler } from "../functions/fx/handler.ts";
import { createLinkPreviewHandler } from "../functions/link-preview/handler.ts";
import { createNotifyHandler } from "../functions/list-notify/handler.ts";
import { createReceiptHandler } from "../functions/parse-receipt/handler.ts";
import { createDeletionHandler } from "../functions/delete-account/handler.ts";
import { hang, makeStore, post, reply, testKey, testKeys } from "./apple-fixtures.mjs";

// The places and weather functions log codes only: whatever fails (a fetch that throws an error naming its URL and
// Authorization header, Apple's error bodies, the cache or the reservation failing with the keys in the message,
// a crash), no query, coordinate, zone, key, token, URL or user reaches a log line. Every console method is spied.

const key = await testKey();
const NOW = Date.UTC(2026, 10, 7, 12);
const QUERY = "zqxmarker street";
const LAT = 12.345678, LNG = 98.765432;
const TOKEN = "tok-SECRET-123";
const FORBIDDEN = ["zqxmarker", "12.34", "12.35", "98.76", "98.77", "Bangkok", "Bearer", "eyJ", TOKEN, "apple.com", "http",
  "/v1/", "/api/", "user-1", "places:v1:", "weather:v1:", "searchAutocomplete", "dailyStart"];

async function logsOf(run) {
  const lines = [];
  const methods = ["error", "warn", "log", "info", "debug", "trace"];
  const saved = methods.map(m => console[m]);
  for (const m of methods) console[m] = (...args) => lines.push(args.map(a => typeof a === "string" ? a : inspect(a, { depth: 5 })).join(" "));
  try { await run(); } finally { methods.forEach((m, i) => { console[m] = saved[i]; }); }
  return lines;
}

/** Throws an error naming everything a careless log line could leak. */
const leaky = (url, init) => {
  throw new TypeError(`fetch failed: ${url} ${init?.headers?.Authorization ?? ""} ${QUERY} ${LAT},${LNG}`);
};

function clean(lines, what) {
  for (const line of lines) for (const text of FORBIDDEN) assert.ok(!line.includes(text), `${what}: "${text}" in log line ${JSON.stringify(line)}`);
}

test("places logs carry no query, coordinate, token, URL or user, whatever fails", async () => {
  const config = { teamID: "TEAM123456", keyID: "MAPSKEY123", privateKey: key.pem };
  const bodies = [
    { op: "autocomplete", q: QUERY, near: { lat: LAT, lng: LNG } },
    { op: "geocode", q: QUERY },
    { op: "geocode", completion: `/v1/search?q=${encodeURIComponent(QUERY)}` },
    { op: "eta", from: { lat: LAT, lng: LNG }, to: [{ lat: LNG / 2, lng: LAT }], mode: "drive" },
  ];
  const leak = `${QUERY} ${LAT} ${LNG} ${TOKEN} https://maps-api.apple.com/v1/search?q=${QUERY}`;
  let logged = 0;
  const scenarios = {
    "the API fetch throws": u => u.pathname === "/v1/token" ? reply(200, { accessToken: TOKEN, expiresInSeconds: 1800 }) : "throw",
    "the token fetch throws": () => "throw",
    "Apple answers 500 with the query": u => u.pathname === "/v1/token" ? reply(200, { accessToken: TOKEN }) : reply(500, { error: leak }),
    "Apple answers 429": u => u.pathname === "/v1/token" ? reply(200, { accessToken: TOKEN }) : reply(429, { error: leak }),
    "Apple refuses the key": () => reply(401, { error: leak }),
    "Apple answers 403": u => u.pathname === "/v1/token" ? reply(200, { accessToken: TOKEN }) : reply(403, { error: leak }),
    "Apple answers garbage": u => u.pathname === "/v1/token" ? reply(200, { accessToken: TOKEN }) : reply(200, `<html>${leak}`),
    "Apple hangs": u => u.pathname === "/v1/token" ? reply(200, { accessToken: TOKEN }) : "hang",
  };
  for (const [what, route] of Object.entries(scenarios)) {
    for (const storeFails of [false, true]) {
      resetMapsToken();
      const { state, store } = makeStore();
      if (storeFails) {
        state.getThrows = new Error(`read ${leak}`);
        state.putThrows = new Error(`write ${leak}`);
        state.reserve = (id, service) => (bodies.length && service === "eta") ? new Error(`reserve ${id} ${leak}`) : { allowed: true, reason: null, retry_after: null };
      }
      const fetcher = async (url, init) => {
        const r = route(new URL(url));
        if (r === "throw") return leaky(url, init);
        if (r === "hang") return hang(url, init);
        return r;
      };
      const handler = createPlacesHandler(store, fetcher, config, { deadlineMs: 30, now: () => NOW, cacheKey: testKeys });
      const lines = await logsOf(async () => { for (const body of bodies) await handler(post(body)); });
      clean(lines, `${what}${storeFails ? ", store failing" : ""}`);
      logged += lines.length;
    }
  }
  assert.ok(logged >= 20, `the failures were logged (${logged} lines)`);
  // A crash (here the cache key itself) logs the error's name only.
  const { store } = makeStore();
  const crash = createPlacesHandler(store, async () => reply(200, {}), config, {
    now: () => NOW, cacheKey: async () => { throw new Error(`key ${leak}`); },
  });
  const lines = await logsOf(() => crash(post(bodies[0])));
  clean(lines, "a crash");
  assert.deepEqual(lines, ["Unhandled error: Error"]);
});

test("weather logs carry no coordinate, zone, token, URL or user, whatever fails", async () => {
  const config = { teamID: "TEAM123456", serviceID: "com.example.weather", keyID: "WKKEY12345", privateKey: key.pem };
  const bodies = [
    { lat: LAT, lng: LNG, from: "2026-11-08", to: "2026-11-10", tz: "Asia/Bangkok" },
    { lat: LAT, lng: LNG, from: "2027-03-01", to: "2027-03-31", tz: "Asia/Bangkok" },
    { op: "hours", lat: LAT, lng: LNG, date: "2026-11-08", tz: "Asia/Bangkok" },
  ];
  const leak = `${LAT} ${LNG} Asia/Bangkok https://weatherkit.apple.com/api/v1/weather/en/${LAT}/${LNG}?dailyStart=x`;
  let logged = 0;
  const scenarios = {
    "every fetch throws": () => "throw",
    "Apple answers 500": () => reply(500, { reason: leak }),
    "Apple answers 429": () => reply(429, { reason: leak }),
    "Apple refuses the key": () => reply(401, { reason: leak }),
    "Apple answers garbage": () => reply(200, `<html>${leak}`),
    "history throws": u => u.searchParams.has("dailyStart") ? "throw" : reply(200, { forecastDaily: { days: [] }, forecastHourly: { hours: [] } }),
    "Apple hangs": u => u.pathname.startsWith("/attribution") ? "throw" : "hang",
  };
  for (const [what, route] of Object.entries(scenarios)) {
    for (const storeFails of [false, true]) {
      resetWeatherToken();
      const { state, store } = makeStore();
      if (storeFails) {
        state.getThrows = new Error(`read ${leak}`);
        state.putThrows = new Error(`write ${leak}`);
        state.reserve = (id, service) => service === "weather-history" ? new Error(`reserve ${id} ${leak}`) : { allowed: true, reason: null, retry_after: null };
      }
      const fetcher = async (url, init) => {
        const r = route(new URL(url));
        if (r === "throw") return leaky(url, init);
        if (r === "hang") return hang(url, init);
        return r;
      };
      const handler = createWeatherHandler(store, fetcher, config,
        { deadlineMs: 40, callTimeoutMs: 20, historyConcurrency: 3, typical: true, now: () => NOW, cacheKey: testKeys });
      const lines = await logsOf(async () => { for (const body of bodies) await handler(post(body)); });
      clean(lines, `${what}${storeFails ? ", store failing" : ""}`);
      logged += lines.length;
    }
  }
  assert.ok(logged >= 20, `the failures were logged (${logged} lines)`);
});

// BE-T18: the same rule for every other handler. A store that fails with a message naming a user, a token and a URL
// must reach the log as a fixed line (the crash path logs the error's class name only) and the reply as a fixed text.
const SECRET_TEXT = `user-1 ${TOKEN} https://example.test/x?q=${QUERY} ${LAT},${LNG}`;
const boom = () => { throw new RangeError(SECRET_TEXT); };
const leakyStore = (more = {}) => ({ user: async () => ({ id: "user-1" }), ...more });
const post_ = (body, auth = "Bearer session") => new Request("https://edge.test/fn", { method: "POST", headers: { Authorization: auth }, body: JSON.stringify(body) });
const notLeaked = async (res, lines, what) => {
  const text = JSON.stringify(await res.json());
  for (const line of [...lines, text]) for (const forbidden of ["user-1", TOKEN, "example.test", QUERY, "12.34", "RangeError: "]) assert.ok(!line.includes(forbidden), `${what}: "${forbidden}" in ${line}`);
};
const never = () => assert.fail("no network");
const link = { async resolve() { return never(); }, async connect() { return never(); } };
const crashes = {
  fx: () => createFxHandler({ user: boom, reserve: boom, cacheGet: boom, cachePut: boom }, never),
  "link-preview": () => createLinkPreviewHandler({ user: boom, reserve: boom }, link),
  "list-notify": () => createNotifyHandler({ user: boom, prepare: boom, prepareBill: boom, prepareSettlement: boom, forget: boom }, { apns: null, fcm: null }, never),
  "parse-receipt": () => createReceiptHandler({ user: boom, reserve: boom, finish: boom }, { anthropicKey: "k" }, never),
  "delete-account": () => createDeletionHandler({ user: boom, find: boom, remember: boom, finish: boom, signOut: boom, removeStorage: boom, handOverSharedItems: boom, releaseBills: boom, deleteUser: boom },
    { clientID: "c", teamID: "t", keyID: "k", privateKey: "p" }, never),
};
const deletion = { authorizationCode: "code", identityToken: "id-token", nonce: "n".repeat(20) };

for (const [name, build] of Object.entries(crashes)) {
  test(`${name}: a crash logs only the error's name and answers 500 without it`, async () => {
    const handler = build();
    const request = name === "delete-account" ? post_(deletion) : name === "link-preview" ? post_({ url: "https://example.com/a" }) : post_({});
    let res;
    const lines = await logsOf(async () => { res = await handler(request); });
    if (name === "delete-account") {
      // Its own catch: a fixed line and a fixed reply.
      assert.deepEqual(lines, ["Account deletion phase failed; retry with the same proof or reauthorize."]);
      assert.equal(res.status, 500);
    } else {
      assert.deepEqual(lines, ["Unhandled error: RangeError"]);
      assert.deepEqual([res.status, await res.clone().json()], [500, { error: "Internal server error" }]);
    }
    await notLeaked(res, lines, name);
  });
}

test("a failing reservation or batch logs a fixed line, never the store's message", async () => {
  const cases = {
    fx: [() => createFxHandler({ ...leakyStore(), reserve: boom, cacheGet: boom, cachePut: boom }, never), {}, ["FX reservation failed"]],
    "link-preview": [() => createLinkPreviewHandler(leakyStore({ reserve: boom }), link), { url: "https://example.com/a" }, ["Link preview reservation failed"]],
    "parse-receipt": [() => createReceiptHandler(leakyStore({ reserve: boom, finish: boom }), { anthropicKey: "k" }, never), { ocrText: "Milk 1.75" }, ["Scan reservation failed"]],
    "list-notify": [() => createNotifyHandler(leakyStore({ prepare: boom, forget: boom }), { apns: { teamID: "t" }, fcm: null }, never),
      { listId: "00000000-0000-4000-8000-000000000010", kind: "collected", itemIds: ["00000000-0000-4000-8000-000000000020"] }, ["Notification batch failed"]],
  };
  for (const [name, [build, body, expected]] of Object.entries(cases)) {
    let res;
    const lines = await logsOf(async () => { res = await build()(post_(body)); });
    assert.equal(res.status, 500, name);
    assert.deepEqual(lines, expected, name);
    await notLeaked(res, lines, name);
  }
});
