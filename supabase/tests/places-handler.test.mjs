import assert from "node:assert/strict";
import test from "node:test";
import { createPlacesHandler } from "../functions/places/handler.ts";
import { resetMapsToken } from "../functions/places/maps.ts";
import { hang, makeStore, post, reply, testKey, verifyJwt } from "./apple-fixtures.mjs";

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
  h.handler = createPlacesHandler(store, fetcher, cfg, { deadlineMs: 8000, now: () => h.clock, ...options });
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
  assert.deepEqual(h.state.reservations.slice(-3).map(r => r.service), ["places", "places", "eta"]);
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

  resetMapsToken();
  h.routes["/v1/token"] = () => reply(401, { error: "bad key" });
  const down = await h.send({ ...AC, q: "key is wrong" });
  assert.equal(down.status, 503);
  const body = await down.json();
  assert.equal(body.code, "maps_unconfigured");
  assert.equal(body.retryAfter, 3600);
  assert.equal(down.headers.get("Retry-After"), "3600");

  // An API 401 that survives the retry is the same answer.
  resetMapsToken();
  h.routes["/v1/token"] = () => { h.exchanges++; return reply(200, { accessToken: `a${h.exchanges}`, expiresInSeconds: 1800 }); };
  await h.send({ op: "geocode", q: "warm up" });
  h.routes["/v1/search"] = () => reply(401, {});
  const again = await h.send({ op: "geocode", q: "still refused" });
  assert.equal(again.status, 503);
  assert.equal((await again.json()).code, "maps_unconfigured");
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
  assert.equal(put.ttl, 86400);
  assert.ok(!put.key.includes("sagrada"), "no query text in the key");

  // Another user, a fresh isolate (no L1) reading the shared table: no Apple fetch, but still a reservation.
  const other = createPlacesHandler(h.store, h.fetch, config, { deadlineMs: 8000, now: () => h.clock });
  const hit = await (await other(post({ ...AC, q: "  SAGRADA   fam " }, { jwt: "other" }))).json();
  assert.deepEqual(hit, first);
  assert.equal(h.api().length, 1);
  assert.deepEqual(h.state.reservations.map(r => r.id), ["user-1", "user-2"]);
  // Same isolate: L1.
  await h.send(AC);
  assert.equal(h.api().length, 1);
  assert.equal(h.state.reservations.length, 3);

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
  assert.ok(quota);
  assert.equal(quota.ttl, 120);
  const fetches = h.calls.length;
  res = await h.send({ op: "geocode", q: "other thing" });
  assert.equal(res.status, 503);
  assert.equal(h.calls.length, fetches, "the breaker stops every Apple call");
  // The quota entry is shared through the table too.
  const fresh = createPlacesHandler(h.store, h.fetch, config, { deadlineMs: 8000, now: () => h.clock });
  assert.equal((await fresh(post(AC))).status, 503);
  assert.equal(h.calls.length, fetches);

  const noHeader = harness({ routes: { "/v1/search": () => reply(429, {}) } });
  body = await (await noHeader.send({ op: "geocode", q: "x y" })).json();
  assert.equal(body.retryAfter, 3600);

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
