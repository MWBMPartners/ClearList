import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import test, { after } from "node:test";
import { cacheKeyer } from "../functions/_shared/apple.ts";
import { createPlacesHandler } from "../functions/places/handler.ts";
import { resetMapsToken } from "../functions/places/maps.ts";
import { hang, makeStore, post, reply, testKey, testKeys, verifyJwt } from "./apple-fixtures.mjs";

// AbortSignal.timeout's timer is unref'd, so a deliberately hung fetch would leave Node an empty
// event loop and cancel the file ("Promise resolution is still pending"). Hold the loop open.
const keepAlive = setInterval(() => {}, 1000);
after(() => clearInterval(keepAlive));

// The real handler with a recording store and a URL-routed fetch stub: no network, no Apple.
// Recorded-shape fixtures are written from the design's documented response shapes (M4 §2). SMOKE TEST fields,
// which a real Apple call must confirm before launch: the autocomplete `location` keys (both spellings are
// accepted), the /v1/etas coordinate echo (`destination`) and transit ETAs, and Apple's `Retry-After` on 429.

const key = await testKey();
const config = { teamID: "TEAM123456", keyID: "MAPSKEY123", privateKey: key.pem };
const CLOCK = Date.UTC(2026, 10, 7, 12, 0, 0);

const SAGRADA = {
  completionUrl: "/v1/search?q=Sagrada%20Fam%C3%ADlia&metadata=abc123&enablePagination=true&pageToken=zzz",
  displayLines: ["Sagrada Família", "Carrer de Mallorca, 401, Barcelona, Spain"],
  location: { latitude: 41.40362899, longitude: 2.17435599 },
};
const NO_LOCATION = { completionUrl: "/v1/search?q=Barcelona&metadata=def", displayLines: ["Barcelona", "Catalonia, Spain"] };
const BAD_PATH = { completionUrl: "/v1/etas?x=1", displayLines: ["Evil"], location: { latitude: 1, longitude: 1 } };
const OTHER_HOST = { completionUrl: "https://evil.test/v1/search?q=x", displayLines: ["Evil 2"] };
const LAT_LNG_KEYS = { completionUrl: "/v1/search?q=Park", displayLines: ["Park"], location: { lat: 51.5, lng: -0.12 } };

const AIRPORT = {
  name: "Barcelona–El Prat Airport", id: "I63B1E6A1CBD7FBB1",
  coordinate: { latitude: 41.2974, longitude: 2.0833 },
  formattedAddressLines: ["Barcelona–El Prat Airport", "08820 El Prat de Llobregat", "Spain"],
};

function harness({ routes = {}, options = {}, cfg = config } = {}) {
  const { state, store } = makeStore();
  const h = {
    state, store, calls: [], exchanges: 0, clock: CLOCK, expires: 1800,
    routes: {
      "/v1/token": () => { h.exchanges++; return reply(200, { accessToken: `access-${h.exchanges}`, expiresInSeconds: h.expires }); },
      "/v1/searchAutocomplete": () => reply(200, { results: [SAGRADA, NO_LOCATION, BAD_PATH, OTHER_HOST] }),
      "/v1/search": () => reply(200, { results: [AIRPORT] }),
      "/v1/etas": () => reply(200, { etas: [] }),
      ...routes,
    },
  };
  const fetcher = async (url, init) => {
    const u = new URL(url);
    h.calls.push({ url: u, auth: init?.headers?.Authorization });
    assert.equal(u.origin, "https://maps-api.apple.com");
    const route = h.routes[u.pathname];
    assert.ok(route, `unexpected Apple path ${u.pathname}`);
    return route(u, init);
  };
  h.fetch = fetcher;
  // The store honours TTLs on the harness's clock.
  state.now = () => h.clock;
  h.handler = createPlacesHandler(store, fetcher, cfg, { deadlineMs: 8000, now: () => h.clock, cacheKey: testKeys, ...options });
  /** Another isolate (no L1, no token) on the same table. */
  h.fresh = (opts = {}) => createPlacesHandler(store, fetcher, cfg, { deadlineMs: 8000, now: () => h.clock, cacheKey: testKeys, ...opts });
  h.send = (body, opts) => h.handler(post(body, opts));
  h.api = () => h.calls.filter(c => c.url.pathname !== "/v1/token");
  return h;
}
test.beforeEach(() => resetMapsToken());

const AC = { op: "autocomplete", q: "sagrada fam", near: { lat: 41.4, lng: 2.17 }, lang: "en-GB" };

test("unconfigured places answer 503 without reading the body or calling out", async () => {
  const h = harness({ cfg: null });
  const req = post({ op: "autocomplete", q: "paris" });
  const res = await h.handler(req);
  assert.equal(res.status, 503);
  const body = await res.json();
  assert.equal(body.code, "maps_unconfigured");
  assert.equal(body.retryAfter, 21600);
  assert.equal(res.headers.get("Retry-After"), "21600");
  assert.equal(req.bodyUsed, false);
  assert.equal(h.state.reservations.length, 0);
  assert.equal(h.calls.length, 0);
  // Authentication still comes first.
  assert.equal((await h.send(AC, { jwt: null })).status, 401);
  assert.equal((await h.send(AC, { jwt: "nope" })).status, 401);
});

test("bad requests cost nothing", async () => {
  const h = harness();
  const long = "x".repeat(101);
  const cases = [
    { op: "fly" }, {}, { op: "autocomplete", q: "a" }, { op: "autocomplete", q: long }, { op: "autocomplete", q: "  a  " },
    { op: "autocomplete", q: 7 },
    { op: "autocomplete", q: "paris", near: { lat: 91, lng: 0 } }, { op: "autocomplete", q: "paris", near: { lat: 0, lng: 181 } },
    { op: "autocomplete", q: "paris", near: { lat: "1", lng: 0 } }, { op: "autocomplete", q: "paris", near: [1, 2] },
    { op: "geocode", q: "paris", completion: "/v1/search?q=a" }, { op: "geocode" },
    { op: "geocode", completion: "/v1/etas?q=a" },
    { op: "geocode", completion: "https://evil.test/v1/search?q=a" },
    { op: "geocode", completion: "//evil.test/v1/search?q=a" },
    { op: "geocode", completion: "/v1/search?q=a#frag" },
    { op: "geocode", completion: "/v1/search/extra?q=a" },
    { op: "geocode", completion: "https://user@maps-api.apple.com/v1/search?q=a" },
    { op: "geocode", completion: `/v1/search?q=${"a".repeat(2000)}` },
    { op: "eta", from: { lat: 1, lng: 1 }, to: [], mode: "walk" },
    { op: "eta", from: { lat: 1, lng: 1 }, to: Array.from({ length: 11 }, () => ({ lat: 1, lng: 1 })), mode: "walk" },
    { op: "eta", from: { lat: 1, lng: 1 }, to: [{ lat: 1, lng: 1 }], mode: "fly" },
    { op: "eta", from: { lat: 1, lng: 1 }, to: [{ lat: 1, lng: 200 }], mode: "walk" },
    { op: "eta", from: { lat: 1, lng: 1 }, to: [{ lat: 1, lng: 1 }], mode: "walk", departAt: "2026-11-21T09:30:00+01:00" },
    { op: "eta", from: { lat: 1, lng: 1 }, to: [{ lat: 1, lng: 1 }], mode: "walk", departAt: "2026-11-21T09:30:00.000Z" },
    { op: "eta", from: { lat: 1, lng: 1 }, to: [{ lat: 1, lng: 1 }], mode: "walk", departAt: "2028-11-21T09:30:00Z" },
    { op: "eta", from: { lat: 1, lng: 1 }, to: [{ lat: 1, lng: 1 }], mode: "walk", departAt: "2026-11-05T09:30:00Z" },
  ];
  for (const body of cases) {
    const res = await h.send(body);
    assert.equal(res.status, 422, JSON.stringify(body).slice(0, 120));
    assert.equal((await res.json()).code, "invalid_request");
  }
  assert.equal((await h.send(null, { raw: "{nope" })).status, 400);
  assert.equal((await h.send(null, { raw: "[1]" })).status, 400);
  assert.equal((await h.send(null, { raw: JSON.stringify({ op: "autocomplete", q: "a".repeat(5000) }) })).status, 413);
  assert.equal(h.state.reservations.length, 0);
  assert.equal(h.calls.length, 0);
});

test("rate limits and unavailable accounts answer before Apple", async () => {
  const h = harness();
  h.state.reserve = { allowed: false, reason: "rate_limited", retry_after: 90 };
  let res = await h.send(AC);
  assert.equal(res.status, 429);
  assert.equal(res.headers.get("Retry-After"), "90");
  assert.deepEqual(await res.json(), { error: "Too many requests. Please try again later.", code: "rate_limited", retryAfter: 90 });
  h.state.reserve = { allowed: false, reason: "account_unavailable", retry_after: null };
  res = await h.send(AC);
  assert.equal(res.status, 403);
  h.state.reserve = new Error("rpc down");
  res = await h.send(AC);
  assert.equal(res.status, 500);
  assert.equal(h.calls.length, 0);

  h.state.reserve = { allowed: true, reason: null, retry_after: null };
  await h.send(AC);
  await h.send({ op: "geocode", q: "airport" });
  await h.send({ op: "eta", from: { lat: 1, lng: 1 }, to: [{ lat: 2, lng: 2 }], mode: "drive" });
  assert.deepEqual(h.state.reservations.slice(-3).map(r => [r.service, r.cost]), [["places", 1], ["places", 1], ["eta", 1]]);

  // Apple's quota is spent for every account (the global budget): the service is busy until it resets.
  h.state.reserve = { allowed: false, reason: "budget_exhausted", retry_after: 4000 };
  const fetches = h.calls.length;
  res = await h.send({ op: "geocode", q: "budget spent" });
  assert.equal(res.status, 503);
  assert.equal(res.headers.get("Retry-After"), "4000");
  assert.deepEqual(await res.json(), { error: "Place search is busy. Try again later.", code: "maps_unavailable", retryAfter: 4000 });
  assert.equal(h.calls.length, fetches);
  // A cache hit is still served then: it costs Apple nothing, so the budget allows it (the stub refuses only cost 1).
  h.state.reserve = (_id, _service, cost) => cost > 0 ? { allowed: false, reason: "budget_exhausted", retry_after: 4000 } : { allowed: true, reason: null, retry_after: null };
  res = await h.send(AC);
  assert.equal(res.status, 200);
  assert.deepEqual(h.state.reservations.at(-1), { id: "user-1", service: "places", cost: 0 });
  assert.equal(h.calls.length, fetches);
});

test("the maps token is exchanged once and reused until shortly before it expires", async () => {
  const h = harness();
  assert.equal((await h.send(AC)).status, 200);
  const [exchange] = h.calls;
  assert.equal(exchange.url.pathname, "/v1/token");
  const { header, claims } = await verifyJwt(exchange.auth.slice("Bearer ".length), key.publicKey);
  assert.deepEqual(header, { alg: "ES256", kid: "MAPSKEY123", typ: "JWT" });
  assert.deepEqual(claims, { iss: "TEAM123456", iat: CLOCK / 1000, exp: CLOCK / 1000 + 300, scope: "server_api" });
  assert.equal(h.api()[0].auth, "Bearer access-1");

  await h.send({ ...AC, q: "second query" });
  assert.equal(h.exchanges, 1);
  assert.equal(h.api()[1].auth, "Bearer access-1");

  h.clock = CLOCK + (1800 - 121) * 1000;
  await h.send({ ...AC, q: "third query" });
  assert.equal(h.exchanges, 1, "still valid 121 s before expiry");
  h.clock = CLOCK + (1800 - 119) * 1000;
  await h.send({ ...AC, q: "fourth query" });
  assert.equal(h.exchanges, 2, "re-exchanged 119 s before expiry");
  assert.equal(h.api().at(-1).auth, "Bearer access-2");
});

test("concurrent requests share one token exchange", async () => {
  const h = harness();
  const bodies = ["alpha", "bravo", "charlie"].map(q => ({ op: "geocode", q }));
  const results = await Promise.all(bodies.map(b => h.send(b)));
  assert.deepEqual(results.map(r => r.status), [200, 200, 200]);
  assert.equal(h.exchanges, 1);
});

test("a refused token is retried once, then reported as unconfigured", async () => {
  const h = harness();
  await h.send(AC);
  let refused = true;
  h.routes["/v1/searchAutocomplete"] = () => refused
    ? (refused = false, reply(401, { error: "expired" }))
    : reply(200, { results: [SAGRADA] });
  const res = await h.send({ ...AC, q: "retry me" });
  assert.equal(res.status, 200);
  assert.equal(h.exchanges, 2, "one re-exchange");
  assert.equal(h.api().filter(c => c.url.searchParams.get("q") === "retry me").length, 2, "one retry");

  // A refused exchange: 503 unconfigured, and a shared refused entry pauses every account's calls for 10 minutes.
  resetMapsToken();
  h.routes["/v1/token"] = () => reply(401, { error: "bad key" });
  const down = await h.send({ ...AC, q: "key is wrong" });
  assert.equal(down.status, 503);
  const body = await down.json();
  assert.equal(body.code, "maps_unconfigured");
  assert.equal(body.retryAfter, 600);
  assert.equal(down.headers.get("Retry-After"), "600");
  const entry = h.state.puts.find(p => p.key === "places:v1:refused");
  assert.deepEqual(entry, { key: "places:v1:refused", value: { until: CLOCK + 600_000 }, ttl: 600 });
  const calls = h.calls.length, reservations = h.state.reservations.length;
  h.clock = CLOCK + 599_000;
  for (const handler of [h.handler, h.fresh()]) {
    const paused = await handler(post({ op: "geocode", q: "while refused" }, { jwt: "other" }));
    assert.equal(paused.status, 503);
    assert.deepEqual(await paused.json(), { error: "Place search isn't available yet.", code: "maps_unconfigured", retryAfter: 1 });
  }
  assert.equal(h.calls.length, calls, "no Apple call while refused");
  assert.equal(h.state.reservations.length, reservations, "and nobody is charged");
  // ...but answers already cached are still served.
  assert.equal((await h.fresh()(post(AC))).status, 200);

  // After the pause Apple is asked again. An API 401 that survives the retry is the same answer.
  h.clock = CLOCK + 600_000;
  resetMapsToken();
  h.routes["/v1/token"] = () => { h.exchanges++; return reply(200, { accessToken: `a${h.exchanges}`, expiresInSeconds: 1800 }); };
  assert.equal((await h.send({ op: "geocode", q: "warm up" })).status, 200);
  h.routes["/v1/search"] = () => reply(401, {});
  const again = await h.send({ op: "geocode", q: "still refused" });
  assert.equal(again.status, 503);
  assert.equal((await again.json()).code, "maps_unconfigured");
  // An API 403 is a refusal too.
  h.clock += 600_000;
  h.routes["/v1/search"] = () => reply(403, {});
  assert.equal((await (await h.send({ op: "geocode", q: "forbidden" })).json()).code, "maps_unconfigured");
});

test("autocomplete maps Apple's suggestions", async () => {
  const h = harness();
  h.routes["/v1/searchAutocomplete"] = () => reply(200, {
    results: [SAGRADA, NO_LOCATION, BAD_PATH, OTHER_HOST, LAT_LNG_KEYS, ...Array.from({ length: 12 }, (_, i) => ({
      completionUrl: `/v1/search?q=${i}`, displayLines: [`Place ${i}`],
    }))],
  });
  const res = await h.send({ op: "autocomplete", q: "  sagrada   fam ", near: { lat: 41.4449, lng: 2.1751 }, lang: "en-GB" });
  assert.equal(res.status, 200);
  const url = h.api()[0].url;
  assert.equal(url.searchParams.get("q"), "sagrada fam");
  assert.equal(url.searchParams.get("lang"), "en-GB");
  assert.equal(url.searchParams.get("resultTypeFilter"), "address,poi,physicalFeature");
  assert.equal(url.searchParams.get("searchLocation"), "41.4,2.2");
  const { results } = await res.json();
  assert.equal(results.length, 8);
  assert.deepEqual(results[0], {
    title: "Sagrada Família", subtitle: "Carrer de Mallorca, 401, Barcelona, Spain", completion: SAGRADA.completionUrl,
    place: { name: "Sagrada Família", address: "Carrer de Mallorca, 401, Barcelona, Spain", lat: 41.403629, lng: 2.174356, tz: "Europe/Madrid" },
  });
  assert.deepEqual(results[1], { title: "Barcelona", subtitle: "Catalonia, Spain", completion: NO_LOCATION.completionUrl });
  assert.ok(!("place" in results[1]), "no place without a location");
  assert.ok(!results.some(r => r.title.startsWith("Evil")), "non /v1/search completions are dropped");
  assert.deepEqual(results[2].place, { name: "Park", lat: 51.5, lng: -0.12, tz: "Europe/London" });

  // Without near: no searchLocation; a bad language falls back to en-GB.
  await h.send({ op: "autocomplete", q: "plain", lang: "not a language!" });
  const plain = h.api().at(-1).url;
  assert.equal(plain.searchParams.has("searchLocation"), false);
  assert.equal(plain.searchParams.get("lang"), "en-GB");
  h.routes["/v1/searchAutocomplete"] = () => reply(200, { results: [] });
  assert.deepEqual(await (await h.send({ op: "autocomplete", q: "nothing" })).json(), { results: [] });
});

test("geocode by text or by completion maps Apple's places", async () => {
  const h = harness();
  h.routes["/v1/search"] = () => reply(200, {
    results: [
      AIRPORT,
      { name: "Odd Id", id: "has space", coordinate: { latitude: 41.5, longitude: 2.1 }, formattedAddressLines: ["Odd Id", "Somewhere"] },
      { formattedAddressLines: ["1 High Street", "London"], coordinate: { latitude: 51.5, longitude: -0.1 } },
      { name: "No coordinate" },
      ...Array.from({ length: 8 }, (_, i) => ({ name: `Spot ${i}`, coordinate: { latitude: 40 + i, longitude: 3 } })),
    ],
  });
  let res = await h.send({ op: "geocode", q: "BCN Airport, Terminal 1", lang: "en-GB" });
  assert.equal(res.status, 200);
  let url = h.api()[0].url;
  assert.equal(url.searchParams.get("q"), "BCN Airport, Terminal 1");
  assert.equal(url.searchParams.get("lang"), "en-GB");
  const { results } = await res.json();
  assert.equal(results.length, 5);
  assert.deepEqual(results[0], {
    name: "Barcelona–El Prat Airport", address: "08820 El Prat de Llobregat, Spain", lat: 41.2974, lng: 2.0833,
    mapsID: "I63B1E6A1CBD7FBB1", tz: "Europe/Madrid",
  });
  assert.ok(!("mapsID" in results[1]), "an id with a space is dropped");
  assert.equal(results[2].name, "1 High Street", "the first address line names a place without a name");
  assert.equal(results[2].address, "London");
  assert.equal(results[2].tz, "Europe/London");

  res = await h.send({ op: "geocode", completion: SAGRADA.completionUrl, lang: "fr-FR" });
  assert.equal(res.status, 200);
  url = h.api().at(-1).url;
  assert.equal(url.pathname, "/v1/search");
  assert.equal(url.searchParams.get("lang"), "fr-FR");
  assert.equal(url.searchParams.get("metadata"), "abc123");
  assert.equal(url.searchParams.has("pageToken"), false);
  assert.equal(url.searchParams.has("enablePagination"), false);
  assert.equal(url.searchParams.has("q"), true);
});

test("eta keeps the order of the destinations", async () => {
  const h = harness();
  h.routes["/v1/etas"] = () => reply(200, {
    etas: [
      { destination: { latitude: 51.501364, longitude: -0.14189 }, expectedTravelTimeSeconds: 700, staticTravelTimeSeconds: 650, distanceMeters: 900, transportType: "Walking" },
      { destination: { latitude: 51.508112, longitude: -0.075949 }, staticTravelTimeSeconds: 840, distanceMeters: 1100, transportType: "Walking" },
    ],
  });
  const body = {
    op: "eta", from: { lat: 51.5194131, lng: -0.126957 },
    to: [{ lat: 51.508112, lng: -0.075949 }, { lat: 51.501364, lng: -0.14189 }, { lat: 51.4, lng: -0.2 }],
    mode: "walk", departAt: "2026-11-21T09:30:00Z",
  };
  const res = await h.send(body);
  assert.equal(res.status, 200);
  const url = h.api()[0].url;
  assert.equal(url.searchParams.get("origin"), "51.519413,-0.126957");
  assert.equal(url.searchParams.get("destinations"), "51.508112,-0.075949|51.501364,-0.14189|51.4,-0.2");
  assert.equal(url.searchParams.get("transportType"), "Walking");
  assert.equal(url.searchParams.get("departureDate"), "2026-11-21T09:30:00Z");
  assert.deepEqual(await res.json(), { etas: [{ seconds: 840, meters: 1100 }, { seconds: 700, meters: 900 }, null] });

  for (const [mode, apple] of [["drive", "Automobile"], ["transit", "Transit"]]) {
    await h.send({ ...body, mode, departAt: undefined, to: [body.to[0]] });
    assert.equal(h.api().at(-1).url.searchParams.get("transportType"), apple);
    assert.equal(h.api().at(-1).url.searchParams.has("departureDate"), false);
  }

  // No echoed coordinate and equal counts: matched by index.
  h.routes["/v1/etas"] = () => reply(200, { etas: [{ expectedTravelTimeSeconds: 60, distanceMeters: 70 }, {}] });
  const byIndex = await h.send({ ...body, to: body.to.slice(0, 2), mode: "walk", departAt: "2026-11-21T10:30:00Z" });
  assert.deepEqual(await byIndex.json(), { etas: [{ seconds: 60, meters: 70 }, null] });
});

test("answers are cached for a day and shared", async () => {
  const h = harness();
  const first = await (await h.send(AC)).json();
  assert.equal(h.api().length, 1);
  assert.equal(h.state.puts.length, 1);
  const [put] = h.state.puts;
  assert.match(put.key, /^places:v1:ac:[0-9a-f]{64}$/);
  assert.equal(put.key, await testKeys("places:v1:ac:", ["en-GB", "sagrada fam", [41.4, 2.2]]));
  assert.equal(put.ttl, 86400);
  assert.ok(!put.key.includes("sagrada"), "no query text in the key");

  // Another user, a fresh isolate (no L1) reading the shared table: no Apple fetch, but still a reservation, of
  // no Apple call.
  const other = h.fresh();
  const hit = await (await other(post({ ...AC, q: "  SAGRADA   fam " }, { jwt: "other" }))).json();
  assert.deepEqual(hit, first);
  assert.equal(h.api().length, 1);
  assert.deepEqual(h.state.reservations.map(r => [r.id, r.cost]), [["user-1", 1], ["user-2", 0]]);
  // Same isolate: L1, without a table read.
  const gets = h.state.gets.length;
  await h.send(AC);
  assert.equal(h.api().length, 1);
  assert.equal(h.state.reservations.length, 3);
  assert.equal(h.state.gets.length, gets);

  // A different language or location is a different key.
  await h.send({ ...AC, lang: "fr-FR" });
  assert.equal(h.api().length, 2);

  // The cache failing never fails the request.
  const broken = harness();
  broken.state.getThrows = true;
  broken.state.putThrows = true;
  const res = await broken.send(AC);
  assert.equal(res.status, 200);
  assert.equal((await res.json()).results.length, 2);
});

test("apple's quota and failures", async () => {
  const h = harness();
  h.routes["/v1/searchAutocomplete"] = () => reply(429, {}, { "Retry-After": "120" });
  let res = await h.send(AC);
  assert.equal(res.status, 503);
  let body = await res.json();
  assert.equal(body.code, "maps_unavailable");
  assert.equal(body.retryAfter, 120);
  assert.equal(res.headers.get("Retry-After"), "120");
  const quota = h.state.puts.find(p => p.key === "places:v1:quota");
  assert.deepEqual(quota, { key: "places:v1:quota", value: { until: CLOCK + 120_000 }, ttl: 120 });
  const fetches = h.calls.length, reservations = h.state.reservations.length;
  res = await h.send({ op: "geocode", q: "other thing" });
  assert.equal(res.status, 503);
  assert.equal(h.calls.length, fetches, "the breaker stops every Apple call");
  // The quota entry is shared through the table too.
  assert.equal((await h.fresh()(post(AC))).status, 503);
  assert.equal(h.calls.length, fetches);
  assert.equal(h.state.reservations.length, reservations, "a paused miss charges nobody");

  // Without Retry-After the breaker lasts 2 minutes; Apple's is clamped to 1-15 minutes.
  for (const [header, seconds] of [[undefined, 120], ["", 120], ["5", 60], ["60", 60], ["899.2", 900], ["100000", 900],
    ["Wed, 21 Oct 2026 07:28:00 GMT", 120], ["-3", 120]]) {
    const one = harness({ routes: { "/v1/search": () => reply(429, {}, header === undefined ? {} : { "Retry-After": header }) } });
    body = await (await one.send({ op: "geocode", q: "x y" })).json();
    assert.equal(body.retryAfter, seconds, String(header));
    assert.equal(one.state.puts.find(p => p.key === "places:v1:quota").ttl, seconds, String(header));
  }

  const broken = harness({ routes: { "/v1/search": () => reply(500, {}) } });
  res = await broken.send({ op: "geocode", q: "paris" });
  assert.equal(res.status, 502);
  assert.equal((await res.json()).code, "upstream_failed");
  const garbled = harness({ routes: { "/v1/search": () => reply(200, "not json") } });
  assert.equal((await garbled.send({ op: "geocode", q: "paris" })).status, 502);

  const slow = harness({ routes: { "/v1/search": hang }, options: { deadlineMs: 50 } });
  res = await slow.send({ op: "geocode", q: "paris" });
  assert.equal(res.status, 504);
  assert.equal((await res.json()).code, "timeout");
});

test("cache hits are served while apple is paused, and the breaker expires and re-arms", async () => {
  const h = harness();
  assert.equal((await h.send(AC)).status, 200);
  h.routes["/v1/search"] = () => reply(429, {}, { "Retry-After": "60" });
  assert.equal((await h.send({ op: "geocode", q: "trip it" })).status, 503);
  const calls = h.calls.length;

  // Cached answers keep coming, from L1 and from the table, charged as a request with no Apple call.
  h.clock = CLOCK + 59_000;
  assert.equal((await h.send(AC)).status, 200);
  assert.equal((await h.fresh()(post(AC, { jwt: "other" }))).status, 200);
  assert.deepEqual(h.state.reservations.slice(-2).map(r => [r.id, r.cost]), [["user-1", 0], ["user-2", 0]]);
  // A miss gets the breaker's remaining second, uncharged and without a fetch.
  const paused = await h.fresh()(post({ op: "geocode", q: "a miss" }));
  assert.deepEqual(await paused.json(), { error: "Place search is busy. Try again later.", code: "maps_unavailable", retryAfter: 1 });
  assert.equal(h.calls.length, calls);

  // Once it has passed Apple is asked again (the row itself expires with it here), and a new 429 re-arms it.
  h.clock = CLOCK + 60_000;
  assert.equal((await h.send({ op: "geocode", q: "after the pause" })).status, 503);
  assert.equal(h.calls.length, calls + 1);
  assert.deepEqual(h.state.puts.filter(p => p.key === "places:v1:quota").at(-1).value, { until: CLOCK + 120_000 });
  h.clock = CLOCK + 120_000;
  h.routes["/v1/search"] = () => reply(200, { results: [AIRPORT] });
  assert.equal((await h.fresh()(post({ op: "geocode", q: "after the pause" }))).status, 200);

  // A breaker row that outlives its `until` (the table rounds expiries up) no longer stops anything.
  h.state.cache.set("places:v1:quota", { until: CLOCK + 100_000 });
  h.state.expiry.set("places:v1:quota", CLOCK + 600_000);
  assert.equal((await h.fresh()(post({ op: "geocode", q: "stale breaker" }))).status, 200);
});

test("a token exchange answered 429 trips the breaker", async () => {
  const h = harness({ routes: { "/v1/token": () => reply(429, {}, { "Retry-After": "300" }) } });
  const res = await h.send({ op: "geocode", q: "paris" });
  assert.equal(res.status, 503);
  assert.equal((await res.json()).code, "maps_unavailable");
  assert.deepEqual(h.state.puts, [{ key: "places:v1:quota", value: { until: CLOCK + 300_000 }, ttl: 300 }]);
  assert.equal(h.api().length, 0);
  assert.equal((await h.send({ op: "geocode", q: "london" })).status, 503);
  assert.equal(h.calls.length, 1, "the exchange isn't retried while paused");
});

test("cache keys are HMACs of the request: keyed by the secret, with no plaintext", async () => {
  const keyOf = put => put.key;
  const run = async (body, cacheKey = testKeys) => {
    const h = harness({ options: { cacheKey } });
    assert.equal((await h.send(body)).status, 200);
    return h.state.puts.map(keyOf);
  };
  const [ac] = await run(AC);
  // The same request gives the same key, in any isolate; a different secret gives a different key.
  assert.deepEqual(await run({ ...AC, q: "SAGRADA FAM" }), [ac]);
  const [other] = await run(AC, cacheKeyer("another deployment's secret", ""));
  assert.notEqual(other, ac);
  assert.match(other, /^places:v1:ac:[0-9a-f]{64}$/);
  // Without CACHE_KEY_SECRET the key is derived from the service-role key (HKDF): stable for it, different per key.
  const derived = await run(AC, cacheKeyer("", "service-role-key-1"));
  assert.deepEqual(await run(AC, cacheKeyer("", "service-role-key-1")), derived);
  assert.notDeepEqual(await run(AC, cacheKeyer("", "service-role-key-2")), derived);
  assert.notDeepEqual(derived, [ac]);
  // Not the unkeyed SHA-256 of the parts, which anyone could compute from a guess.
  const sha = createHash("sha256").update(JSON.stringify(["en-GB", "sagrada fam", [41.4, 2.2]])).digest("hex");
  assert.notEqual(ac, `places:v1:ac:${sha}`);
  for (const text of ["sagrada", "41.4", "2.2", "en-GB", sha]) assert.ok(!ac.includes(text), text);

  // Geocode by text and by completion never share a key, even for the same string.
  const [byText] = await run({ op: "geocode", q: "/v1/search?q=eiffel" });
  const [byCompletion] = await run({ op: "geocode", completion: "/v1/search?q=eiffel" });
  assert.notEqual(byText, byCompletion);
  assert.equal(byText, await testKeys("places:v1:geo:", ["q", "en-GB", "/v1/search?q=eiffel"]));
  assert.equal(byCompletion, await testKeys("places:v1:geo:", ["c", "/v1/search?q=eiffel&lang=en-GB"]));
  // Completions that differ only in what the server strips share the answer.
  assert.deepEqual(await run({ op: "geocode", completion: "/v1/search?q=eiffel&pageToken=x&enablePagination=true&lang=fr" }), [byCompletion]);

  // With no secret at all nothing is keyed guessably: the request fails.
  const bare = harness({ options: { cacheKey: cacheKeyer("", "") } });
  assert.equal((await bare.send(AC)).status, 500);
  assert.equal(bare.calls.length, 0);
});

test("eta answers stay in the isolate's memory and never reach the shared table", async () => {
  const h = harness();
  h.routes["/v1/etas"] = () => reply(200, { etas: [{ expectedTravelTimeSeconds: 60, distanceMeters: 70 }] });
  const body = { op: "eta", from: { lat: 51.5194131, lng: -0.126957 }, to: [{ lat: 51.508112, lng: -0.075949 }], mode: "walk" };
  assert.deepEqual(await (await h.send(body)).json(), { etas: [{ seconds: 60, meters: 70 }] });
  assert.deepEqual(h.state.puts, [], "nothing written");
  assert.ok(h.state.gets.every(keys => keys.every(k => !k.startsWith("places:v1:eta:"))), "and never read from the table");
  // The same isolate answers again from memory, at no Apple cost; another isolate asks Apple.
  assert.equal((await h.send(body)).status, 200);
  assert.equal(h.api().length, 1);
  assert.deepEqual(h.state.reservations.map(r => r.cost), [1, 0]);
  assert.equal((await h.fresh()(post(body))).status, 200);
  assert.equal(h.api().length, 2);
  // Memory keeps it at most 10 minutes.
  h.clock = CLOCK + 600_000;
  assert.equal((await h.send(body)).status, 200);
  assert.equal(h.api().length, 3);
  assert.deepEqual(h.state.puts, []);
});

test("memory never keeps a table hit longer than its row, nor longer than 10 minutes", async () => {
  const h = harness();
  const key = await testKeys("places:v1:geo:", ["q", "en-GB", "short lived"]);
  h.state.cache.set(key, { results: [] });
  h.state.expiry.set(key, CLOCK + 30_000);
  assert.deepEqual(await (await h.send({ op: "geocode", q: "short lived" })).json(), { results: [] });
  assert.equal(h.api().length, 0);
  // 31 s later the row has expired, and so has the isolate's copy: Apple is asked.
  h.clock = CLOCK + 31_000;
  assert.equal((await (await h.send({ op: "geocode", q: "short lived" })).json()).results.length, 1);
  assert.equal(h.api().length, 1);

  // A row with a day left is re-read from the table after 10 minutes.
  const reads = () => h.state.gets.length;
  await h.send(AC);
  const before = reads();
  h.clock += 599_000;
  await h.send(AC);
  assert.equal(reads(), before, "served from memory");
  h.clock += 1_000;
  await h.send(AC);
  assert.equal(reads(), before + 1, "read from the table again");
  assert.equal(h.api().filter(c => c.url.pathname === "/v1/searchAutocomplete").length, 1);
});

test("callers sharing a token exchange keep their own deadlines", async () => {
  const h = harness();
  let release;
  h.routes["/v1/token"] = (_u, init) => new Promise((resolve, reject) => {
    release = () => { h.exchanges++; resolve(reply(200, { accessToken: "shared", expiresInSeconds: 1800 })); };
    init.signal.addEventListener("abort", () => reject(init.signal.reason));
  });
  const quick = h.fresh({ deadlineMs: 30 });
  const patient = h.fresh({ deadlineMs: 8000 });
  const first = quick(post({ op: "geocode", q: "quick" }));
  await new Promise(r => setTimeout(r, 5));
  const second = patient(post({ op: "geocode", q: "patient" }));
  // The first caller gives up at its own deadline (504, not a failed upstream); the exchange carries on for the second.
  const a = await first;
  assert.equal(a.status, 504);
  assert.equal((await a.json()).code, "timeout");
  release();
  const b = await second;
  assert.equal(b.status, 200);
  assert.equal(h.exchanges, 1);
  assert.equal(h.api().at(-1).auth, "Bearer shared");
});

test("a refused token is forgotten only while it is still the cached one", async () => {
  const h = harness();
  let revoked = false, holdExchange = false, releaseExchange, exchangeHeld, release401;
  h.routes["/v1/token"] = () => {
    h.exchanges++;
    const r = reply(200, { accessToken: `access-${h.exchanges}`, expiresInSeconds: 1800 });
    if (!holdExchange) return r;
    return new Promise(resolve => { releaseExchange = () => resolve(r); exchangeHeld = true; });
  };
  h.routes["/v1/search"] = (u, init) => {
    if (revoked && init.headers.Authorization === "Bearer access-1") {
      // Request a's refusal arrives late, after b has already replaced the token.
      return u.searchParams.get("q") === "aa" ? new Promise(resolve => { release401 = () => resolve(reply(401, {})); }) : reply(401, {});
    }
    return reply(200, { results: [AIRPORT] });
  };
  assert.equal((await h.send({ op: "geocode", q: "warm" })).status, 200);
  revoked = true;
  const a = h.send({ op: "geocode", q: "aa" });
  await new Promise(r => setTimeout(r, 5));
  // b: access-1 refused, re-exchanged as access-2, retried.
  assert.equal((await h.send({ op: "geocode", q: "bb" })).status, 200);
  assert.equal(h.exchanges, 2);
  // a's late refusal of access-1 must not wipe access-2; a re-exchanges for itself (held here).
  holdExchange = true;
  release401();
  for (let i = 0; i < 50 && !exchangeHeld; i++) await new Promise(r => setTimeout(r, 2));
  assert.ok(exchangeHeld, "a is re-exchanging");
  // c, meanwhile, still uses access-2 at once instead of waiting on a's exchange.
  const c = await Promise.race([h.send({ op: "geocode", q: "cc" }), new Promise(r => setTimeout(() => r("waited"), 300))]);
  assert.notEqual(c, "waited");
  assert.equal(c.status, 200);
  assert.equal(h.api().at(-1).auth, "Bearer access-2");
  releaseExchange();
  assert.equal((await a).status, 200);
  assert.equal(h.api().at(-1).auth, "Bearer access-3");
});
