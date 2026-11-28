import assert from "node:assert/strict";
import test from "node:test";
import { createWeatherHandler } from "../functions/weather/handler.ts";
import { resetWeatherToken } from "../functions/weather/weatherkit.ts";
import { cacheKeyer } from "../functions/_shared/apple.ts";
import { hang, makeStore, post, reply, testKey, testKeys, verifyJwt } from "./apple-fixtures.mjs";

// The real handler with a recording store and a URL-routed fetch stub: no network, no Apple.
// Recorded-shape fixtures are written from the design's documented WeatherKit shapes (M4 §3). SMOKE TEST items,
// which a real call must confirm before launch: (1) the daily `precipitationChance` scale (fixtures use 0-1, as
// hourly is documented); (2) how many hourly entries an undated forecastHourly request returns (fixtures give 240);
// (3) that dailyStart/dailyEnd in the past return recorded days at all (fixtures do); the daily
// `precipitationAmount` (mm) is the field the typical days' wet-day share reads.

const key = await testKey();
const config = { teamID: "TEAM123456", serviceID: "com.example.clearlist.weather", keyID: "WKKEY12345", privateKey: key.pem };
const NOW = Date.UTC(2026, 10, 7, 12, 0, 0); // Saturday 7 November 2026, noon UTC
const TZ = "Europe/Madrid"; // UTC+1 in winter: local midnight is 23:00Z the day before
const LOGOS = {
  serviceName: "Apple Weather",
  "logoLight@3x": "/assets/branding/en/Apple_Weather_blk_en_3X_090122.png",
  "logoDark@3x": "/assets/branding/en/Apple_Weather_wht_en_3X_090122.png",
};

const iso = ms => new Date(ms).toISOString().slice(0, 19) + "Z";
const midnight = (y, m, d) => Date.UTC(y, m - 1, d) - 3600_000;

/** 10 forecast days from 7 November (Madrid), the first with a 0.2 chance of rain, and 240 hours. */
function forecastBody() {
  const conditions = ["PartlyCloudy", "Rain", "Clear", "Cloudy", "Clear", "Clear", "Clear", "Clear", "Clear", "Clear"];
  const days = conditions.map((conditionCode, i) => ({
    forecastStart: iso(midnight(2026, 11, 7 + i)), conditionCode,
    temperatureMax: i === 0 ? 18.44 : 17, temperatureMin: i === 0 ? 11.04 : 9, precipitationChance: i === 0 ? 0.2 : 0.6666, precipitationAmount: 0.4,
  }));
  days.push({ forecastStart: iso(midnight(2026, 11, 17)), conditionCode: "Clear", temperatureMax: NaN, temperatureMin: 1, precipitationChance: 0 });
  days.push({ forecastStart: iso(midnight(2026, 11, 18)), conditionCode: "Not A Code!", temperatureMax: 12.25, temperatureMin: 4, precipitationChance: 1.7, precipitationAmount: 0 });
  const hours = Array.from({ length: 240 }, (_, i) => {
    const start = Date.UTC(2026, 10, 7, 12) + i * 3600_000;
    const hourUtc = new Date(start).getUTCHours();
    return { forecastStart: iso(start), conditionCode: i === 0 ? "Rain" : "Clear", temperature: 12.34 + i / 100, precipitationChance: i === 0 ? 0.6 : 0, daylight: hourUtc >= 7 && hourUtc < 16 };
  });
  return { forecastDaily: { days }, forecastHourly: { hours } };
}

/** History: one day per local day between dailyStart and dailyEnd; the year sets the weather. */
function historyBody(url) {
  const start = Date.parse(url.searchParams.get("dailyStart"));
  const end = Date.parse(url.searchParams.get("dailyEnd"));
  const days = [];
  for (let t = start; t < end; t += 86400_000) {
    const year = new Date(t + 3600_000).getUTCFullYear();
    days.push(year === 2025
      ? { forecastStart: iso(t), conditionCode: "Clear", temperatureMax: 15, temperatureMin: 8, precipitationAmount: 0 }
      : year === 2024
        ? { forecastStart: iso(t), conditionCode: "Rain", temperatureMax: 16, temperatureMin: 9, precipitationAmount: 2.5 }
        : { forecastStart: iso(t), conditionCode: "Rain", temperatureMax: 16.7, temperatureMin: 7.4, precipitationAmount: 0.5 });
  }
  return { forecastDaily: { days } };
}

function harness({ options = {}, cfg = config } = {}) {
  const { state, store } = makeStore();
  const h = {
    state, store, calls: [], clock: NOW,
    forecast: () => reply(200, forecastBody()),
    history: url => reply(200, historyBody(url)),
    attribution: () => reply(200, LOGOS),
  };
  h.fetch = async (url, init) => {
    const u = new URL(url);
    h.calls.push({ url: u, auth: init?.headers?.Authorization });
    if (u.origin !== "https://weatherkit.apple.com") assert.fail(`unexpected host ${u.origin}`);
    if (u.pathname.startsWith("/attribution/")) return h.attribution(u);
    assert.match(u.pathname, /^\/api\/v1\/weather\/en\/-?[\d.]+\/-?[\d.]+$/);
    return u.searchParams.has("dailyStart") ? h.history(u) : h.forecast(u);
  };
  // The store honours TTLs on the harness's clock.
  state.now = () => h.clock;
  const base = { deadlineMs: 10000, callTimeoutMs: 6000, historyConcurrency: 3, typical: true, now: () => h.clock, cacheKey: testKeys };
  h.handler = createWeatherHandler(store, h.fetch, cfg, { ...base, ...options });
  h.send = (body, opts) => h.handler(post(body, opts));
  h.forecasts = () => h.calls.filter(c => c.url.pathname.startsWith("/api") && !c.url.searchParams.has("dailyStart"));
  h.histories = () => h.calls.filter(c => c.url.searchParams.has("dailyStart"));
  h.api = () => h.calls.filter(c => c.url.pathname.startsWith("/api"));
  /** Another isolate (no L1) on the same table. */
  h.fresh = (opts = {}) => createWeatherHandler(store, h.fetch, config, { ...base, ...opts });
  return h;
}
test.beforeEach(() => resetWeatherToken());

const DAYS = { lat: 41.3874, lng: 2.1686, from: "2026-11-07", to: "2026-11-09", tz: TZ, lang: "en-GB" };

test("unconfigured weather answers 503 without reading the body or calling out", async () => {
  const h = harness({ cfg: null });
  const req = post(DAYS);
  const res = await h.handler(req);
  assert.equal(res.status, 503);
  const body = await res.json();
  assert.equal(body.code, "weather_unconfigured");
  assert.equal(body.retryAfter, 21600);
  assert.equal(res.headers.get("Retry-After"), "21600");
  assert.equal(req.bodyUsed, false);
  assert.equal(h.state.reservations.length, 0);
  assert.equal(h.calls.length, 0);
  assert.equal((await h.send(DAYS, { jwt: null })).status, 401);
});

test("bad requests cost nothing", async () => {
  const h = harness();
  const cases = [
    { op: "alerts", ...DAYS }, { ...DAYS, lat: undefined }, { ...DAYS, lat: 91 }, { ...DAYS, lng: -181 }, { ...DAYS, lat: "41" },
    { ...DAYS, from: "2026-11-09", to: "2026-11-08" }, { ...DAYS, from: "2026-11-07", to: "2026-12-08" }, // 31 days after
    { ...DAYS, from: "2026-02-30" }, { ...DAYS, from: "7 Nov" }, { ...DAYS, to: undefined },
    { op: "hours", lat: 41, lng: 2 }, { op: "hours", lat: 41, lng: 2, date: "2026-13-01" },
  ];
  for (const body of cases) {
    const res = await h.send(body);
    assert.equal(res.status, 422, JSON.stringify(body));
    assert.equal((await res.json()).code, "invalid_request");
  }
  const far = await h.send({ ...DAYS, from: "2027-12-13", to: "2027-12-14" });
  assert.equal(far.status, 422);
  assert.equal((await far.json()).code, "out_of_range");
  assert.equal((await h.send({ op: "hours", lat: 41, lng: 2, date: "2028-01-01" })).status, 422);
  assert.equal((await h.send(null, { raw: "{" })).status, 400);
  assert.equal((await h.send(null, { raw: JSON.stringify({ pad: "x".repeat(3000) }) })).status, 413);
  assert.equal(h.state.reservations.length, 0);
  assert.equal(h.calls.length, 0);

  // 30 days after `from` (31 days in all) is the longest range; the last allowed start is today + 400.
  assert.equal((await h.send({ ...DAYS, from: "2026-11-07", to: "2026-12-07" })).status, 200);
  assert.equal((await h.send({ ...DAYS, from: "2027-12-12", to: "2027-12-12" }).then(r => r.status)), 200);
});

test("rate limits and unavailable accounts answer before Apple", async () => {
  const h = harness();
  h.state.reserve = { allowed: false, reason: "rate_limited", retry_after: 30 };
  let res = await h.send(DAYS);
  assert.equal(res.status, 429);
  assert.equal(res.headers.get("Retry-After"), "30");
  h.state.reserve = { allowed: false, reason: "account_unavailable", retry_after: null };
  assert.equal((await h.send(DAYS)).status, 403);
  h.state.reserve = new Error("rpc down");
  assert.equal((await h.send(DAYS)).status, 500);
  assert.equal(h.calls.length, 0);
  h.state.reserve = { allowed: true, reason: null, retry_after: null };
  await h.send(DAYS);
  await h.send({ op: "hours", lat: 41.39, lng: 2.17, date: "2026-11-08" });
  assert.deepEqual(h.state.reservations.map(r => r.service).slice(-2), ["weather", "weather"]);
});

test("the weatherkit token has exactly Apple's claims, is reused, and a refusal is retried once", async () => {
  const h = harness();
  assert.equal((await h.send(DAYS)).status, 200);
  const first = h.forecasts()[0];
  const { header, claims } = await verifyJwt(first.auth.slice("Bearer ".length), key.publicKey);
  assert.deepEqual(header, { alg: "ES256", kid: "WKKEY12345", id: "TEAM123456.com.example.clearlist.weather" });
  assert.deepEqual(claims, { iss: "TEAM123456", iat: NOW / 1000, exp: NOW / 1000 + 3600, sub: "com.example.clearlist.weather" });

  await h.send({ ...DAYS, lat: 48.85, lng: 2.35, tz: "Europe/Paris" });
  assert.equal(h.forecasts()[1].auth, first.auth, "the same token within 50 minutes");
  h.clock = NOW + 51 * 60_000;
  await h.send({ ...DAYS, lat: 52.52, lng: 13.4, tz: "Europe/Berlin", from: "2026-11-07" });
  assert.notEqual(h.forecasts()[2].auth, first.auth, "a new token after 50 minutes");

  // 401 once: re-signed and retried.
  h.clock = NOW;
  resetWeatherToken();
  let refusals = 1;
  h.forecast = () => refusals-- > 0 ? reply(401, {}) : reply(200, forecastBody());
  const ok = await h.send({ ...DAYS, lat: 40.4, lng: -3.7, tz: "Europe/Madrid" });
  assert.equal(ok.status, 200);
  const madrid = h.forecasts().filter(c => c.url.pathname.endsWith("/40.4/-3.7"));
  assert.equal(madrid.length, 2);
  // A second refusal is "unconfigured", and pauses every account's calls for 10 minutes (the refused entry).
  h.forecast = () => reply(403, {});
  const bad = await h.send({ ...DAYS, lat: 37.4, lng: -6, tz: "Europe/Madrid" });
  assert.equal(bad.status, 503);
  const body = await bad.json();
  assert.equal(body.code, "weather_unconfigured");
  assert.equal(body.retryAfter, 600);
  assert.deepEqual(h.state.puts.find(p => p.key === "weather:v1:refused"), { key: "weather:v1:refused", value: { until: NOW + 600_000 }, ttl: 600 });
});

test("days read the forecast, with rounded coordinates, local dates and Apple's attribution", async () => {
  const h = harness();
  const res = await h.send({ ...DAYS, to: "2026-11-09" });
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("Cache-Control"), "no-store");
  const url = h.forecasts()[0].url;
  assert.equal(url.pathname, "/api/v1/weather/en/41.39/2.17");
  assert.equal(url.searchParams.get("dataSets"), "forecastDaily,forecastHourly");
  assert.equal(url.searchParams.get("timezone"), TZ);
  assert.equal(url.searchParams.has("dailyStart"), false);
  const body = await res.json();
  assert.deepEqual(body.days, [
    { date: "2026-11-07", kind: "forecast", condition: "PartlyCloudy", highC: 18.4, lowC: 11, precipChance: 20, hours: true },
    { date: "2026-11-08", kind: "forecast", condition: "Rain", highC: 17, lowC: 9, precipChance: 67, hours: true },
    { date: "2026-11-09", kind: "forecast", condition: "Clear", highC: 17, lowC: 9, precipChance: 67, hours: true },
  ]);
  assert.equal(body.tz, TZ);
  assert.equal(body.expiresIn, 10800);
  assert.deepEqual(body.attribution, {
    serviceName: "Apple Weather",
    logoLight: "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_blk_en_3X_090122.png",
    logoDark: "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_wht_en_3X_090122.png",
    legalURL: "https://weatherkit.apple.com/legal-attribution.html",
  });
  assert.equal(h.calls.filter(c => c.url.pathname === "/attribution/en-GB").length, 1);

  // Dropped and clamped days (day 11 has a NaN high; day 12 has a chance above 1 and a junk condition code).
  const edge = await (await h.send({ ...DAYS, from: "2026-11-17", to: "2026-11-18", tz: TZ, lat: 41.39, lng: 2.17 })).json();
  assert.ok(!edge.days.some(d => d.date === "2026-11-17" && d.kind === "forecast"));
  const odd = edge.days.find(d => d.date === "2026-11-18" && d.kind === "forecast");
  assert.equal(odd.condition, "Unknown");
  assert.equal(odd.precipChance, 100);
  assert.equal(odd.highC, 12.3, "1 decimal, half away from zero");
  assert.equal(odd.hours, false, "no hourly rows on that date");
});

test("days before today are dropped and a finished trip is empty", async () => {
  const h = harness();
  const body = await (await h.send({ ...DAYS, from: "2026-11-05", to: "2026-11-08" })).json();
  assert.deepEqual(body.days.map(d => d.date), ["2026-11-07", "2026-11-08"]);
  const past = await h.send({ ...DAYS, from: "2026-10-10", to: "2026-11-06" });
  assert.equal(past.status, 200);
  assert.deepEqual((await past.json()).days, []);
  assert.equal(h.forecasts().length, 1, "only the first request needed Apple");
  // The zone decides "today": at 23:30Z on 7 November it is already the 8th in Tokyo.
  h.clock = Date.UTC(2026, 10, 7, 23, 30);
  const tokyo = await (await h.send({ lat: 35.68, lng: 139.69, from: "2026-11-07", to: "2026-11-08", tz: "Asia/Tokyo" })).json();
  assert.ok(!tokyo.days.some(d => d.date === "2026-11-07"));
  // A missing or unknown zone comes from the coordinates.
  const guessed = await (await h.send({ lat: 51.5, lng: -0.12, from: "2026-11-08", to: "2026-11-08", tz: "Nowhere/Land" })).json();
  assert.equal(guessed.tz, "Europe/London");
});

const forecastKey = await testKeys("weather:v1:forecast:", [41.39, 2.17, TZ]);
const dayKey = date => testKeys("weather:v1:day:", [41.39, 2.17, TZ, date]);

test("typical days average earlier years beyond the forecast", async () => {
  const h = harness();
  const res = await h.send({ ...DAYS, from: "2026-11-15", to: "2026-11-17" });
  const body = await res.json();
  assert.deepEqual(body.days.map(d => `${d.date}:${d.kind}`), [
    "2026-11-15:forecast", "2026-11-16:forecast", "2026-11-17:typical",
  ], "the forecast covers today + 9; its NaN day 17 was dropped, so the 17th is a typical candidate");
  const typical = body.days[2];
  assert.deepEqual(typical, { date: "2026-11-17", kind: "typical", condition: "Rain", highC: 15.9, lowC: 8.1, precipChance: 33, samples: 3 });

  // One sample date per year, so one window per year.
  assert.equal(h.histories().length, 3);
  const w = h.histories().map(c => [c.url.searchParams.get("dailyStart"), c.url.searchParams.get("dailyEnd")]).sort();
  assert.deepEqual(w, [
    ["2023-11-16T23:00:00Z", "2023-11-17T23:00:00Z"],
    ["2024-11-16T23:00:00Z", "2024-11-17T23:00:00Z"],
    ["2025-11-16T23:00:00Z", "2025-11-17T23:00:00Z"],
  ]);
  for (const c of h.histories()) {
    assert.equal(c.url.searchParams.get("dataSets"), "forecastDaily");
    assert.equal(c.url.searchParams.get("timezone"), TZ);
  }

  // Cached: 30 days, per place, zone and date (an HMAC of them); a negative entry for none.
  const key2025 = await dayKey("2025-11-17");
  assert.deepEqual(h.state.puts.find(p => p.key === key2025), { key: key2025, value: { hi: 15, lo: 8, mm: 0, c: "Clear" }, ttl: 30 * 86400 });
  assert.equal(h.state.puts.find(p => p.key === forecastKey).ttl, 10800);
  // The request reserved its forecast call and, on the small history limit, its 3 windows.
  assert.deepEqual(h.state.reservations.map(r => [r.service, r.cost]), [["weather", 1], ["weather-history", 3]]);
  assert.equal(h.state.puts.find(p => p.key === "weather:v1:attribution:en-GB").ttl, 7 * 86400);
});

test("a far-future range makes no forecast call and caps history calls", async () => {
  const h = harness();
  const body = await (await h.send({ ...DAYS, from: "2027-03-01", to: "2027-03-31" })).json();
  assert.equal(h.forecasts().length, 0);
  assert.equal(body.days.length, 31);
  assert.ok(body.days.every(d => d.kind === "typical" && d.samples === 3));
  // 31 consecutive days in each of 3 years: 4 windows of at most 10 days per year.
  assert.equal(h.histories().length, 12);
  assert.equal(body.expiresIn, 10800);
  assert.ok(h.state.puts.length <= 12 + 31 * 3 + 1);
  // No forecast call, 12 history calls: reserved as such before any of them was made.
  assert.deepEqual(h.state.reservations.map(r => [r.service, r.cost]), [["weather", 0], ["weather-history", 12]]);
  // A second request is served from the day entries: no more history calls, and no history cost.
  const again = await (await h.fresh()(post({ ...DAYS, from: "2027-03-05", to: "2027-03-06" }))).json();
  assert.equal(again.days.length, 2);
  assert.equal(h.histories().length, 12);
  assert.deepEqual(h.state.reservations.slice(2).map(r => [r.service, r.cost]), [["weather", 0]]);
});

test("typical days can be switched off, and a failed or empty window just leaves its days out", async () => {
  const off = harness({ options: { typical: false } });
  const body = await (await off.send({ ...DAYS, from: "2026-11-15", to: "2026-11-17" })).json();
  assert.deepEqual(body.days.map(d => d.date), ["2026-11-15", "2026-11-16"]);
  assert.equal(off.histories().length, 0);

  const h = harness();
  const negativeKey = await dayKey("2023-12-01");
  h.history = url => url.searchParams.get("dailyStart").startsWith("2024")
    ? reply(500, {})
    : url.searchParams.get("dailyStart").startsWith("2023") ? reply(200, { forecastDaily: { days: [] } }) : reply(200, historyBody(url));
  const res = await h.send({ ...DAYS, from: "2026-12-01", to: "2026-12-01" });
  assert.equal(res.status, 200);
  // Only one usable sample: not enough for an average.
  assert.deepEqual((await res.json()).days, []);
  const keys = h.state.puts.map(p => p.key);
  assert.ok(keys.includes(await dayKey("2025-12-01")));
  assert.ok(!keys.includes(await dayKey("2024-12-01")), "a failed window isn't cached");
  const negative = h.state.puts.find(p => p.key === negativeKey);
  assert.equal(negative.value, null, "a window answering without the date caches a negative entry");
  assert.equal(negative.ttl, 30 * 86400);

  // A slow window is cut at callTimeoutMs and leaves its days out.
  const slow = harness();
  const slowFetch = async (url, init) => url.includes("dailyStart") ? hang(url, init) : slow.fetch(url, init);
  const slowHandler = createWeatherHandler(slow.store, slowFetch, config, { deadlineMs: 10000, callTimeoutMs: 30, historyConcurrency: 3, typical: true, now: () => NOW, cacheKey: testKeys });
  const slowRes = await slowHandler(post({ ...DAYS, from: "2026-12-01", to: "2026-12-01" }));
  assert.equal(slowRes.status, 200);
  assert.deepEqual((await slowRes.json()).days, []);
});

test("forecasts, days and attribution are cached and shared", async () => {
  const h = harness();
  await h.send({ ...DAYS, from: "2026-11-15", to: "2026-11-18" });
  const forecasts = h.forecasts().length, histories = h.histories().length, attributions = h.calls.length - forecasts - histories;
  assert.equal(forecasts, 1);
  assert.equal(attributions, 1);

  // Another user on a fresh isolate: the shared table serves forecast, days and attribution.
  const res = await h.fresh()(post({ ...DAYS, from: "2026-11-15", to: "2026-11-18", tz: TZ, lat: 41.39, lng: 2.17 }, { jwt: "other" }));
  assert.equal(res.status, 200);
  assert.equal((await res.json()).days.length, 4);
  assert.equal(h.calls.length, forecasts + histories + attributions, "no Apple call");
  assert.deepEqual(h.state.reservations.map(r => [r.id, r.service, r.cost]),
    [["user-1", "weather", 1], ["user-1", "weather-history", 3], ["user-2", "weather", 0]], "cache hits still count, at no Apple cost");

  // Keys hold no coordinate or zone at all: an HMAC of the rounded values.
  for (const p of h.state.puts.filter(p => !p.key.startsWith("weather:v1:attribution:"))) {
    assert.match(p.key, /^weather:v1:(forecast|day):[0-9a-f]{64}$/);
    for (const text of ["41.3874", "41.39", "2.17", "Madrid"]) assert.ok(!p.key.includes(text), `${p.key}: ${text}`);
  }

  // The forecast's age shortens expiresIn: an hour old, 2 hours left; never under a minute.
  h.clock = NOW + 3600_000;
  const aged = await (await h.fresh()(post({ ...DAYS, from: "2026-11-08", to: "2026-11-08" }))).json();
  assert.equal(aged.expiresIn, 7200);
  h.clock = NOW + 3 * 3600_000 - 30_000;
  const old = await (await h.fresh()(post({ ...DAYS, from: "2026-11-08", to: "2026-11-08" }))).json();
  assert.equal(old.expiresIn, 60);

  // A broken cache never fails the request.
  const broken = harness();
  broken.state.getThrows = true;
  broken.state.putThrows = true;
  assert.equal((await broken.send(DAYS)).status, 200);
});

test("hours come from the cached forecast", async () => {
  const h = harness();
  await h.send(DAYS);
  const before = h.calls.length;
  const res = await h.fresh()(post({ op: "hours", lat: 41.3874, lng: 2.1686, date: "2026-11-08", tz: TZ }));
  assert.equal(res.status, 200);
  assert.equal(h.calls.length, before, "no extra Apple call");
  const body = await res.json();
  assert.equal(body.tz, TZ);
  assert.equal(body.date, "2026-11-08");
  assert.equal(body.hours.length, 24);
  assert.equal(body.hours[0].time, "2026-11-07T23:00:00Z", "local midnight in Madrid");
  assert.deepEqual(Object.keys(body.hours[0]).sort(), ["condition", "night", "precipChance", "tempC", "time"]);
  assert.equal(body.hours[0].night, true);
  assert.equal(body.hours[10].night, false);
  assert.ok(body.attribution.logoLight.startsWith("https://weatherkit.apple.com/assets/branding/"));

  // The first hour of the forecast: rain, 60%, 1 decimal.
  const today = await (await h.send({ op: "hours", lat: 41.39, lng: 2.17, date: "2026-11-07", tz: TZ })).json();
  assert.deepEqual(today.hours[0], { time: "2026-11-07T12:00:00Z", condition: "Rain", tempC: 12.3, precipChance: 60, night: false });
  // A date beyond the forecast has no hours; an hours request fetches the forecast when none is cached.
  const empty = harness();
  const none = await (await empty.send({ op: "hours", lat: 10, lng: 10, date: "2026-12-30" })).json();
  assert.deepEqual(none.hours, []);
  assert.equal(empty.forecasts().length, 1);
});

test("attribution falls back to English, then to the built-in marks", async () => {
  const h = harness();
  h.attribution = url => url.pathname === "/attribution/fr-FR" ? reply(404, {}) : reply(200, LOGOS);
  const french = await (await h.send({ ...DAYS, lang: "fr-FR" })).json();
  assert.deepEqual(h.calls.filter(c => c.url.pathname.startsWith("/attribution")).map(c => c.url.pathname), ["/attribution/fr-FR", "/attribution/en"]);
  assert.equal(french.attribution.logoDark, "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_wht_en_3X_090122.png");

  const refused = harness();
  refused.attribution = () => reply(200, { ...LOGOS, "logoLight@3x": "https://evil.test/x.png" });
  const body = await (await refused.send(DAYS)).json();
  assert.equal(body.attribution.logoLight, "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_blk_en_3X_090122.png");
  assert.equal(body.attribution.legalURL, "https://weatherkit.apple.com/legal-attribution.html");
  assert.ok(!refused.state.puts.some(p => p.key.startsWith("weather:v1:attribution")), "fallbacks aren't cached");

  const down = harness();
  down.attribution = () => { throw new Error("offline"); };
  const still = await down.send(DAYS);
  assert.equal(still.status, 200, "a forecast is never withheld, nor served without attribution");
  assert.equal((await still.json()).attribution.serviceName, "Apple Weather");
});

test("apple's quota and failures", async () => {
  const h = harness();
  h.forecast = () => reply(429, {}, { "Retry-After": "300" });
  let res = await h.send(DAYS);
  assert.equal(res.status, 503);
  const body = await res.json();
  assert.equal(body.code, "weather_unavailable");
  assert.equal(body.retryAfter, 300);
  assert.equal(res.headers.get("Retry-After"), "300");
  const quota = h.state.puts.find(p => p.key === "weather:v1:quota");
  assert.deepEqual(quota, { key: "weather:v1:quota", value: { until: NOW + 300_000 }, ttl: 300 });
  const calls = h.calls.length, reservations = h.state.reservations.length;
  assert.equal((await h.send({ ...DAYS, lat: 10, lng: 10 })).status, 503);
  assert.equal((await h.fresh()(post(DAYS))).status, 503);
  assert.equal(h.calls.length, calls, "the breaker stops every Apple call");
  assert.equal(h.state.reservations.length, reservations, "a paused miss charges nobody");
  // Without Retry-After, 2 minutes.
  const plain = harness();
  plain.forecast = () => reply(429, {});
  assert.equal((await (await plain.send(DAYS)).json()).retryAfter, 120);

  const broken = harness();
  broken.forecast = () => reply(500, {});
  res = await broken.send(DAYS);
  assert.equal(res.status, 502);
  assert.equal((await res.json()).code, "upstream_failed");
  const garbled = harness();
  garbled.forecast = () => reply(200, "<html>");
  assert.equal((await garbled.send(DAYS)).status, 502);

  const slow = harness({ options: { deadlineMs: 50 } });
  const slowFetch = async (url, init) => new URL(url).pathname.startsWith("/api") ? hang(url, init) : slow.fetch(url, init);
  const handler = createWeatherHandler(slow.store, slowFetch, config, { deadlineMs: 50, callTimeoutMs: 6000, historyConcurrency: 3, typical: true, now: () => NOW, cacheKey: testKeys });
  res = await handler(post(DAYS));
  assert.equal(res.status, 504);
  assert.equal((await res.json()).code, "timeout");
});

const FAR = { ...DAYS, from: "2027-03-01", to: "2027-03-31" };

test("history windows: apple's 429 trips the breaker and stops the remaining windows", async () => {
  const h = harness();
  h.history = () => reply(429, {}, { "Retry-After": "200" });
  const res = await h.send(FAR);
  // Nothing to show: the breaker's answer (the request was charged its planned calls, which Apple saw).
  assert.equal(res.status, 503);
  assert.deepEqual(await res.json(), { error: "Weather is busy. Try again later.", code: "weather_unavailable", retryAfter: 200 });
  assert.ok(h.histories().length <= 3, `only the windows already in flight: ${h.histories().length}`);
  assert.deepEqual(h.state.puts, [{ key: "weather:v1:quota", value: { until: NOW + 200_000 }, ttl: 200 }]);
  assert.equal(h.calls.filter(c => c.url.pathname.startsWith("/attribution")).length, 0, "nothing else is asked of Apple");
  // Every isolate then stops before calling, and charges nobody.
  const calls = h.calls.length, reservations = h.state.reservations.length;
  assert.equal((await h.fresh()(post(FAR, { jwt: "other" }))).status, 503);
  assert.equal((await h.send(DAYS)).status, 503);
  assert.equal(h.calls.length, calls);
  assert.equal(h.state.reservations.length, reservations);

  // With forecast days to show, they are shown, and expiresIn ends with the breaker.
  const mixed = harness();
  mixed.history = () => reply(429, {});
  const body = await (await mixed.send({ ...DAYS, from: "2026-11-14", to: "2026-11-20" })).json();
  // 17 November (the forecast's NaN day), 19 and 20 would be typical.
  assert.deepEqual(body.days.map(d => `${d.date.slice(8)}:${d.kind}`), ["14:forecast", "15:forecast", "16:forecast", "18:forecast"]);
  assert.equal(body.expiresIn, 120);
  assert.ok(mixed.state.puts.some(p => p.key === "weather:v1:quota"));
});

test("history windows: a refused key stops every window and pauses weather for 10 minutes", async () => {
  const h = harness();
  h.history = () => reply(401, {});
  const res = await h.send(FAR);
  assert.equal(res.status, 503);
  assert.deepEqual(await res.json(), { error: "Weather isn't available yet.", code: "weather_unconfigured", retryAfter: 600 });
  // At most one retry for each window already in flight, then nothing (the probe saw 24 calls).
  assert.ok(h.histories().length <= 6, `${h.histories().length} calls`);
  assert.deepEqual(h.state.puts, [{ key: "weather:v1:refused", value: { until: NOW + 600_000 }, ttl: 600 }]);
  const calls = h.calls.length;
  // Both ops, in any isolate, answer unconfigured without calling Apple until the entry passes.
  h.clock = NOW + 599_000;
  for (const body of [DAYS, { op: "hours", lat: 41.39, lng: 2.17, date: "2026-11-08", tz: TZ }, FAR]) {
    const paused = await h.fresh()(post(body));
    assert.equal(paused.status, 503);
    assert.deepEqual(await paused.json(), { error: "Weather isn't available yet.", code: "weather_unconfigured", retryAfter: 1 });
  }
  assert.equal(h.calls.length, calls);
  h.clock = NOW + 600_000;
  h.history = url => reply(200, historyBody(url));
  assert.equal((await h.fresh()(post(DAYS))).status, 200);
  assert.ok(h.calls.length > calls, "asked again after the pause");
});

test("cache hits are served while the breaker is up, and the breaker expires and re-arms", async () => {
  const h = harness();
  assert.equal((await h.send(DAYS)).status, 200);
  h.forecast = () => reply(429, {}, { "Retry-After": "60" });
  assert.equal((await h.send({ ...DAYS, lat: 10, lng: 10 })).status, 503);
  const calls = h.calls.length;

  // The cached forecast keeps being served, by any isolate, at no Apple cost; hours too.
  h.clock = NOW + 59_000;
  const hit = await h.fresh()(post(DAYS, { jwt: "other" }));
  assert.equal(hit.status, 200);
  assert.equal((await hit.json()).days.length, 3);
  assert.equal((await h.fresh()(post({ op: "hours", lat: 41.39, lng: 2.17, date: "2026-11-08", tz: TZ }))).status, 200);
  assert.deepEqual(h.state.reservations.slice(-2).map(r => [r.service, r.cost]), [["weather", 0], ["weather", 0]]);
  // Typical days from cached samples too, while history that isn't cached is skipped.
  assert.equal(h.calls.length, calls);

  // It passes, Apple is asked, a new 429 re-arms it; then the place answers.
  h.clock = NOW + 60_000;
  assert.equal((await h.send({ ...DAYS, lat: 10, lng: 10 })).status, 503);
  assert.equal(h.calls.length, calls + 1);
  assert.deepEqual(h.state.puts.filter(p => p.key === "weather:v1:quota").at(-1).value, { until: NOW + 120_000 });
  h.clock = NOW + 120_000;
  h.forecast = () => reply(200, forecastBody());
  assert.equal((await h.fresh()(post({ ...DAYS, lat: 10, lng: 10 }))).status, 200);
});

test("typical days from cached samples are served while apple is paused; missing ones are skipped", async () => {
  const h = harness();
  await h.send({ ...DAYS, from: "2026-12-01", to: "2026-12-01" });
  const calls = h.calls.length;
  h.state.cache.set("weather:v1:quota", { until: NOW + 300_000 });
  // 1 December is cached; 2 December isn't, and can't be fetched now.
  const res = await h.fresh()(post({ ...DAYS, from: "2026-12-01", to: "2026-12-02" }));
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.deepEqual(body.days.map(d => `${d.date}:${d.kind}`), ["2026-12-01:typical"]);
  assert.equal(body.expiresIn, 300, "until the breaker ends");
  assert.equal(h.calls.length, calls);
  // Nothing at all to show: the breaker's 503, uncharged.
  const reservations = h.state.reservations.length;
  const none = await h.fresh()(post({ ...DAYS, from: "2026-12-20", to: "2026-12-21" }));
  assert.equal(none.status, 503);
  assert.equal(h.state.reservations.length, reservations);
});

test("history has its own small limit: a refusal leaves typical days out", async () => {
  const h = harness();
  h.state.reserve = (_id, service) => service === "weather-history"
    ? { allowed: false, reason: "rate_limited", retry_after: 900 } : { allowed: true, reason: null, retry_after: null };
  // Forecast days are still shown, with expiresIn shortened to the limit's retry.
  const body = await (await h.send({ ...DAYS, from: "2026-11-14", to: "2026-11-20" })).json();
  // 17 November (the forecast's NaN day), 19 and 20 would be typical.
  assert.deepEqual(body.days.map(d => `${d.date.slice(8)}:${d.kind}`), ["14:forecast", "15:forecast", "16:forecast", "18:forecast"]);
  assert.equal(body.expiresIn, 900);
  assert.equal(h.histories().length, 0);
  // With nothing else to show, the 429 itself.
  const res = await h.send(FAR);
  assert.equal(res.status, 429);
  assert.equal(res.headers.get("Retry-After"), "900");
  assert.equal((await res.json()).code, "rate_limited");
  assert.equal(h.histories().length, 0);
  // The global budget: busy for everyone until it resets.
  h.state.reserve = (_id, _service, cost) => cost > 0
    ? { allowed: false, reason: "budget_exhausted", retry_after: 5000 } : { allowed: true, reason: null, retry_after: null };
  const spent = await h.send({ ...DAYS, lat: 20, lng: 20 });
  assert.equal(spent.status, 503);
  assert.deepEqual(await spent.json(), { error: "Weather is busy. Try again later.", code: "weather_unavailable", retryAfter: 5000 });
  assert.equal(h.forecasts().length, 1, "only the first request's forecast");
  // A cached forecast is still served.
  assert.equal((await h.send({ ...DAYS, from: "2026-11-14", to: "2026-11-16" })).status, 200);
});

test("one request writes one put of at most 100 rows, and plans at most 12 history calls", async () => {
  const h = harness();
  let puts = 0;
  const put = h.store.cachePut;
  h.store.cachePut = entries => { puts++; assert.ok(entries.length <= 100, `${entries.length} rows`); return put(entries); };
  await h.send({ ...DAYS, from: "2026-11-07", to: "2026-12-07" });
  assert.equal(puts, 1);
  assert.ok(h.histories().length <= 12);
  // Sample dates cached on alternate days split the rest into many runs: still at most 12 calls (and cost 12).
  const gappy = harness();
  for (let i = 0; i < 31; i += 2) {
    for (const year of [2024, 2025, 2026]) {
      const date = `${year}-03-${String(i + 1).padStart(2, "0")}`;
      gappy.state.cache.set(await testKeys("weather:v1:day:", [41.39, 2.17, TZ, date]), null);
    }
  }
  await gappy.send({ ...DAYS, from: "2027-03-01", to: "2027-03-31" });
  assert.equal(gappy.histories().length, 12);
  assert.deepEqual(gappy.state.reservations.map(r => [r.service, r.cost]), [["weather", 0], ["weather-history", 12]]);
});

test("a forecast row older than 3 hours is a miss, whatever the row's expiry", async () => {
  const h = harness();
  h.state.cache.set(forecastKey, { fetchedAt: NOW - 3 * 3600_000 - 1000, days: [], hours: [] });
  const body = await (await h.send(DAYS)).json();
  assert.equal(h.forecasts().length, 1);
  assert.equal(body.days.length, 3);
});

test("weather keys are HMACs: keyed by the secret, with no coordinate or zone", async () => {
  const keys = async cacheKey => {
    const h = harness({ options: { cacheKey } });
    await h.send({ ...DAYS, from: "2026-11-15", to: "2026-11-17" });
    return h.state.puts.map(p => p.key).filter(k => !k.startsWith("weather:v1:attribution:")).sort();
  };
  const mine = await keys(testKeys);
  assert.equal(mine.length, 4);
  assert.deepEqual(mine, [forecastKey, await dayKey("2023-11-17"), await dayKey("2024-11-17"), await dayKey("2025-11-17")].sort());
  const theirs = await keys(cacheKeyer("another deployment's secret", ""));
  assert.equal(theirs.length, 4);
  assert.ok(theirs.every(k => !mine.includes(k)));
});
