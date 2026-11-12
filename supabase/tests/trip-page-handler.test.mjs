import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import test from "node:test";
import { tripFixture, owner, R, S1, S2, p1, pT, T1 } from "./trips-fixture.mjs";
import { createTripPageHandler } from "../functions/trip-page/handler.ts";

// The real trip-page handler over a recording store; no network, no database (the last test serves the real RPC).

const TOKEN = "A".repeat(20) + "b".repeat(20) + "-_9";
const ORIGIN = "https://clearl1st.mwbm.io";
const sha = token => createHash("sha256").update(token, "utf8").digest("hex");

function setup({ enabled = true, reply = okReply(), origins = [ORIGIN] } = {}) {
  const calls = [];
  const state = { reply, enabled };
  const store = {
    async page(hash) {
      calls.push(hash);
      if (typeof state.reply === "function") return state.reply(hash);
      return state.reply;
    },
  };
  const handler = createTripPageHandler(store, { enabled: () => state.enabled, origins: () => origins });
  const post = (body, init = {}) => handler(new Request("https://example.test/functions/v1/trip-page", {
    method: "POST", headers: { "Content-Type": "application/json", ...(init.headers ?? {}) },
    body: typeof body === "string" ? body : JSON.stringify(body),
  }));
  return { calls, state, handler, post };
}

const node = (over = {}) => ({ depth: 1, name: "Italy", emoji: "🧭", place: "Italy", tz: "Europe/Rome", start: null, end: null, plans: [], ...over });
function okReply(nodes = [node()], extra = {}) { return { status: "ok", nodes, truncated: false, ...extra }; }

const FORBIDDEN = {
  id: "11111111-1111-4111-8111-111111111111", list_id: "22222222-2222-4222-8222-222222222222", user_id: "u1",
  notes: "door code 4821", booking_ref: "ABC123", cost_minor: 5000, currency: "EUR", address: "1 Via Roma",
  place_address: "1 Via Roma", lat: 41.9, lng: 12.5, added_by: "u2", url: "https://book.example/?t=secret",
  crossed_out_at: "2026-06-01T00:00:00Z", participants: ["Ann"], owner_name: "Olive",
};

// 1
test("the switch off answers not found without reading the body or the store", async () => {
  const t = setup({ enabled: false });
  const req = new Request("https://example.test/x", { method: "POST", body: JSON.stringify({ token: TOKEN }) });
  const res = await t.handler(req);
  assert.equal(res.status, 404);
  assert.deepEqual(await res.json(), { code: "not_found" });
  assert.equal(req.bodyUsed, false);
  assert.deepEqual(t.calls, []);
  for (const method of ["GET", "OPTIONS"]) {
    assert.equal((await t.handler(new Request("https://example.test/x", { method }))).status, 404, method);
  }
});

// 2
test("only a 43-character token reaches the store, as its SHA-256", async () => {
  const t = setup();
  const bad = [
    "{}", "", "not json", "[]", "null", '"x"', JSON.stringify({ token: 5 }), JSON.stringify({ token: "" }),
    JSON.stringify({ token: TOKEN.slice(1) }), JSON.stringify({ token: TOKEN + "a" }),
    JSON.stringify({ token: "+".repeat(43) }), JSON.stringify({ token: "=".repeat(43) }), JSON.stringify({ token: "/".repeat(43) }),
    JSON.stringify({ token: "<script>" + "a".repeat(35) }), JSON.stringify({ token: TOKEN + "\n" }),
    JSON.stringify({ token: [TOKEN] }), JSON.stringify({ token: TOKEN, pad: "x".repeat(513) }),
  ];
  for (const body of bad) {
    const res = await t.post(body);
    assert.equal(res.status, 404, body.slice(0, 40));
    assert.deepEqual(await res.json(), { code: "not_found" });
  }
  assert.deepEqual(t.calls, []);
  const ok = await t.post({ token: TOKEN });
  assert.equal(ok.status, 200);
  assert.deepEqual(t.calls, [sha(TOKEN)]);
  assert.match(t.calls[0], /^[0-9a-f]{64}$/);
  assert.ok(!t.calls.includes(TOKEN));
});

// 3
test("unknown links and every other refusal look the same", async () => {
  const off = setup({ enabled: false });
  const unknown = setup({ reply: { status: "not_found" } });
  const refusals = [
    await off.post({ token: TOKEN }), await unknown.post({ token: TOKEN }), await unknown.post({ token: "short" }),
    await unknown.post("garbage"),
  ];
  const first = refusals[0];
  const firstBody = await first.clone().text();
  const headerSet = r => [...r.headers].sort(([a], [b]) => a.localeCompare(b));
  for (const r of refusals) {
    assert.equal(r.status, 404);
    assert.equal(await r.clone().text(), firstBody);
    assert.deepEqual(headerSet(r), headerSet(first));
  }
  assert.equal(firstBody, '{"code":"not_found"}');
  // Whatever else the RPC returns for a dead link (it is told to say only not_found), a status the page doesn't know is a 503, not an answer.
  const odd = setup({ reply: { status: "expired" } });
  assert.equal((await odd.post({ token: TOKEN })).status, 503);
});

// 4
test("busy carries Retry-After", async () => {
  const t = setup({ reply: { status: "busy", retry_after: 1234 } });
  const res = await t.post({ token: TOKEN });
  assert.equal(res.status, 429);
  assert.equal(res.headers.get("Retry-After"), "1234");
  assert.deepEqual(await res.json(), { code: "busy", retryAfter: 1234 });
  for (const retry_after of [0, -1, 3601, 1.5, "5", null]) {
    t.state.reply = { status: "busy", retry_after };
    assert.equal((await t.post({ token: TOKEN })).status, 503, String(retry_after));
  }
});

// 5
test("a store failure is a 503 and logs nothing about the request", async () => {
  const logged = [];
  const original = console.error;
  console.error = (...args) => logged.push(args.map(String).join(" "));
  try {
    const t = setup({ reply: () => { throw new Error(`boom ${TOKEN} ${sha(TOKEN)}`); } });
    const res = await t.post({ token: TOKEN }, { headers: { Origin: ORIGIN, "X-Forwarded-For": "203.0.113.9" } });
    assert.equal(res.status, 503);
    assert.equal(res.headers.get("Retry-After"), "30");
    assert.deepEqual(await res.json(), { code: "unavailable" });
    const bad = setup({ reply: { status: "ok", nodes: "nope" } });
    assert.equal((await bad.post({ token: TOKEN }, { headers: { Origin: ORIGIN } })).status, 503);
  } finally { console.error = original; }
  assert.equal(logged.length, 2);
  for (const line of logged) {
    for (const secret of [TOKEN, sha(TOKEN), ORIGIN, "203.0.113.9", "boom"]) assert.ok(!line.includes(secret), line);
  }
  assert.deepEqual(logged.map(l => l.split(" ").slice(0, 3).join(" ")), ["trip-page: store failed", "trip-page: bad reply"]);
});

// 6
test("replies are never cached, sniffed, indexed or referred", async () => {
  const cases = [
    setup().post({ token: TOKEN }),
    setup({ reply: { status: "not_found" } }).post({ token: TOKEN }),
    setup({ reply: { status: "busy", retry_after: 5 } }).post({ token: TOKEN }),
    setup({ reply: () => { throw new Error("x"); } }).post({ token: TOKEN }),
    setup({ enabled: false }).post({ token: TOKEN }),
    setup().post("junk"),
    setup().handler(new Request("https://example.test/x", { method: "GET" })),
    setup().handler(new Request("https://example.test/x", { method: "OPTIONS" })),
  ];
  const quiet = console.error; console.error = () => {};
  try {
    for (const res of await Promise.all(cases)) {
      assert.equal(res.headers.get("Cache-Control"), "no-store", String(res.status));
      assert.equal(res.headers.get("X-Content-Type-Options"), "nosniff");
      assert.equal(res.headers.get("Referrer-Policy"), "no-referrer");
      assert.equal(res.headers.get("X-Robots-Tag"), "noindex, nofollow");
      assert.equal(res.headers.get("Vary"), "Origin");
    }
  } finally { console.error = quiet; }
  const ok = await setup().post({ token: TOKEN });
  assert.equal(ok.headers.get("Content-Type"), "application/json; charset=utf-8");
});

// 7
test("CORS only for the configured origins", async () => {
  const t = setup();
  const allowed = await t.post({ token: TOKEN }, { headers: { Origin: ORIGIN } });
  assert.equal(allowed.headers.get("Access-Control-Allow-Origin"), ORIGIN);
  assert.equal(allowed.headers.get("Access-Control-Allow-Methods"), "POST, OPTIONS");
  assert.equal(allowed.headers.get("Access-Control-Allow-Headers"), "content-type");
  assert.equal(allowed.headers.get("Access-Control-Max-Age"), "600");
  for (const origin of ["https://evil.test", "https://clearl1st.mwbm.io.evil.test", "http://clearl1st.mwbm.io", "*", "null", undefined]) {
    const res = await t.post({ token: TOKEN }, { headers: origin === undefined ? {} : { Origin: origin } });
    assert.equal(res.headers.get("Access-Control-Allow-Origin"), null, String(origin));
    assert.equal(res.headers.get("Access-Control-Allow-Methods"), null);
  }
  const pre = await t.handler(new Request("https://example.test/x", { method: "OPTIONS", headers: { Origin: ORIGIN } }));
  assert.equal(pre.status, 204);
  assert.equal(pre.headers.get("Access-Control-Allow-Origin"), ORIGIN);
  const evilPre = await t.handler(new Request("https://example.test/x", { method: "OPTIONS", headers: { Origin: "https://evil.test" } }));
  assert.equal(evilPre.status, 204);
  assert.equal(evilPre.headers.get("Access-Control-Allow-Origin"), null);
  for (const method of ["GET", "PUT", "DELETE"]) {
    const res = await t.handler(new Request("https://example.test/x", { method }));
    assert.equal(res.status, 405, method);
    assert.deepEqual(await res.json(), { code: "method" });
  }
  // A second configured origin is allowed too.
  const two = setup({ origins: [ORIGIN, "https://staging.example"] });
  assert.equal((await two.post({ token: TOKEN }, { headers: { Origin: "https://staging.example" } })).headers.get("Access-Control-Allow-Origin"), "https://staging.example");
});

// 8
test("the page is a whitelist", async () => {
  const stop = node({
    depth: 2, name: "Rome", start: "2026-06-01T10:00:00Z", end: "2026-06-02T10:00:00Z", ...FORBIDDEN,
    plans: [{ day: "2026-06-02", start: "2026-06-02T08:30:00Z", end: null, minutes: 90, name: "Colosseum", place: "Colosseum", ...FORBIDDEN }],
  });
  const t = setup({ reply: okReply([node({ ...FORBIDDEN }), stop], { ...FORBIDDEN }) });
  const res = await t.post({ token: TOKEN });
  const text = await res.text();
  const page = JSON.parse(text);
  assert.deepEqual(Object.keys(page).sort(), ["nodes", "truncated", "v"]);
  for (const n of page.nodes) {
    assert.deepEqual(Object.keys(n).sort(), ["days", "depth", "emoji", "name", "place", "plans", "tz"]);
    for (const p of n.plans) assert.deepEqual(Object.keys(p).sort(), ["day", "end", "minutes", "name", "place", "start"]);
  }
  for (const needle of ["door code", "ABC123", "5000", "EUR", "Via Roma", "41.9", "12.5", "u1", "u2", "Olive", "Ann", "book.example", "secret",
    FORBIDDEN.id, FORBIDDEN.list_id, "crossed_out"]) assert.ok(!text.includes(needle), needle);
  assert.deepEqual(page.nodes[1].plans, [{ day: "2026-06-02", start: "2026-06-02T08:30:00Z", end: null, minutes: 90, name: "Colosseum", place: "Colosseum" }]);
  assert.deepEqual(page.nodes[1].days, ["2026-06-01", "2026-06-02"]);
  // Not even the node's start/end instants leave: only days.
  assert.ok(!text.includes("T10:00:00Z"));
});

// 9
test("names are cleaned and bounded", async () => {
  const long = "é".repeat(250);
  const stops = [
    node({ name: "‮Evil​ Trip\u0007\n ", emoji: "​", place: "  \u0085 " }),
    node({ depth: 2, name: long, emoji: "x".repeat(40), place: "p".repeat(300),
      start: "2026-06-01T10:00:00Z", end: null,
      plans: [
        { day: "2026-06-01", start: null, end: null, minutes: null, name: "​ ‮", place: null },
        { day: "2026-06-01", start: null, end: null, minutes: null, name: "Lunch‮\u0000 here", place: "​" },
        { day: "2026-06-01", start: null, end: null, minutes: null, name: "n".repeat(250), place: null },
      ] }),
    node({ depth: 2, name: "  ​ ", emoji: null, place: null }),
    node({ depth: 3, name: 5, emoji: 3, place: {} }),
  ];
  const t = setup({ reply: okReply(stops) });
  const page = await (await t.post({ token: TOKEN })).json();
  const [a, b, c, d] = page.nodes;
  assert.equal(a.name, "Evil Trip");
  assert.equal(a.emoji, null);
  assert.equal(a.place, null);
  assert.equal(Array.from(b.name).length, 200);
  assert.equal(Array.from(b.emoji).length, 16);
  assert.equal(Array.from(b.place).length, 200);
  assert.deepEqual(b.plans.map(p => p.name), ["Lunch here", "n".repeat(200)]);
  assert.equal(b.plans[0].place, null);
  assert.equal(c.name, "Untitled stop");
  assert.equal(d.name, "Untitled stop");
  assert.equal(d.emoji, null);
  assert.equal(d.place, null);
  const untitled = setup({ reply: okReply([node({ name: "​" })]) });
  assert.equal((await (await untitled.post({ token: TOKEN })).json()).nodes[0].name, "Untitled trip");
  // A cut never splits a grapheme: 199 letters then a family emoji (one grapheme of 5 code points) is cut before it.
  const family = "👨‍👩‍👧";
  const cut = setup({ reply: okReply([node({ name: "a".repeat(199) + family })]) });
  assert.equal((await (await cut.post({ token: TOKEN })).json()).nodes[0].name, "a".repeat(199));
});

const daysOf = async (start, end, tz) => {
  const t = setup({ reply: okReply([node({ tz, start, end })]) });
  const page = await (await t.post({ token: TOKEN })).json();
  return page.nodes[0];
};

// 10
test("days follow each stop's zone", async () => {
  assert.deepEqual((await daysOf("2026-06-01T11:00:00Z", "2026-06-04T11:00:00Z", "Europe/London")).days,
    ["2026-06-01", "2026-06-02", "2026-06-03", "2026-06-04"]);
  // DST changes: the day count is the calendar's, not 24-hour steps.
  assert.deepEqual((await daysOf("2026-03-28T12:00:00Z", "2026-03-30T11:00:00Z", "Europe/London")).days,
    ["2026-03-28", "2026-03-29", "2026-03-30"]);
  assert.deepEqual((await daysOf("2026-10-24T11:00:00Z", "2026-10-26T12:00:00Z", "Europe/London")).days,
    ["2026-10-24", "2026-10-25", "2026-10-26"]);
  assert.deepEqual((await daysOf("2026-03-07T17:00:00Z", "2026-03-09T16:00:00Z", "America/New_York")).days,
    ["2026-03-07", "2026-03-08", "2026-03-09"]);
  assert.equal((await daysOf("2026-05-31T23:30:00Z", null, "Europe/London")).days[0], "2026-06-01");
  assert.equal((await daysOf("2026-05-31T23:30:00Z", null, "America/New_York")).days[0], "2026-05-31");
  assert.deepEqual((await daysOf(null, null, "Europe/London")).days, []);
  assert.deepEqual((await daysOf("garbage", "2026-06-01T00:00:00Z", "Europe/London")).days, []);
  assert.equal((await daysOf("2026-01-01T12:00:00Z", "2026-04-11T12:00:00Z", "Europe/London")).days.length, 92);
  assert.deepEqual((await daysOf("2026-01-14T23:00:00Z", "2026-01-14T23:00:00Z", "Pacific/Auckland")).days, ["2026-01-15"]);
  // An end before the start is just the start's day.
  assert.deepEqual((await daysOf("2026-06-05T12:00:00Z", "2026-06-01T12:00:00Z", "Europe/London")).days, ["2026-06-05"]);
});

// 11
test("zones are inherited and an invalid one is ignored", async () => {
  const nodes = [
    node({ tz: "Europe/Rome", start: "2026-06-01T10:00:00Z", end: "2026-06-03T10:00:00Z" }),
    node({ depth: 2, name: "Rome", tz: null, start: "2026-05-31T23:30:00Z" }),
    node({ depth: 3, name: "Cafe", tz: "Mars/Olympus", start: "2026-05-31T23:30:00Z" }),
    node({ depth: 2, name: "Lisbon", tz: "Europe/Lisbon", start: "2026-05-31T23:30:00Z" }),
    node({ depth: 3, name: "Bar", tz: "../../etc/passwd", start: "2026-05-31T23:30:00Z" }),
    node({ depth: 3, name: "Long", tz: "A".repeat(70), start: "2026-05-31T23:30:00Z" }),
  ];
  const page = await (await setup({ reply: okReply(nodes) }).post({ token: TOKEN })).json();
  assert.deepEqual(page.nodes.map(n => n.tz), ["Europe/Rome", "Europe/Rome", "Europe/Rome", "Europe/Lisbon", "Europe/Lisbon", "Europe/Lisbon"]);
  assert.equal(page.nodes[1].days[0], "2026-06-01"); // Rome is UTC+2 in June
  assert.equal(page.nodes[3].days[0], "2026-06-01"); // Lisbon is UTC+1
  const none = await (await setup({ reply: okReply([node({ tz: null, start: "2026-05-31T23:30:00Z" }), node({ depth: 2, tz: "Nowhere/Land", start: "2026-06-01T01:00:00Z" })]) }).post({ token: TOKEN })).json();
  assert.deepEqual(none.nodes.map(n => n.tz), [null, null]);
  assert.deepEqual(none.nodes.map(n => n.days), [["2026-05-31"], ["2026-06-01"]]);
});

// 12
test("plans on a day the stop doesn't have never leave", async () => {
  const plan = (day, name) => ({ day, start: null, end: null, minutes: null, name, place: null });
  const t = setup({ reply: okReply([node(), node({ depth: 2, name: "Rome", start: "2026-06-01T10:00:00Z", end: "2026-06-04T10:00:00Z",
    plans: [plan("2026-06-02", "In"), plan("2026-06-05", "Out"), plan("2026-05-31", "Before"), plan("nonsense", "Bad"), plan(null, "Ideas")] }),
    node({ depth: 2, name: "No dates", plans: [plan("2026-06-02", "Orphan")] })]) });
  const page = await (await t.post({ token: TOKEN })).json();
  assert.deepEqual(page.nodes[1].plans.map(p => p.name), ["In"]);
  assert.deepEqual(page.nodes[2].plans, []);
});

test("plan times and durations are checked", async () => {
  const p = over => ({ day: "2026-06-02", start: null, end: null, minutes: null, name: "P", place: null, ...over });
  const t = setup({ reply: okReply([node(), node({ depth: 2, start: "2026-06-01T10:00:00Z", end: "2026-06-03T10:00:00Z", plans: [
    p({ name: "a", start: "2026-06-02T08:00:00Z", end: "2026-06-02T09:00:00Z", minutes: 60 }),
    p({ name: "b", start: "2026-06-02T08:00:00.000Z", minutes: 30 }),
    p({ name: "c", start: null, end: "2026-06-02T09:00:00Z", minutes: 30 }),
    p({ name: "d", start: "2026-06-02T08:00:00Z", minutes: 0 }),
    p({ name: "e", start: "2026-06-02T08:00:00Z", minutes: 10081 }),
    p({ name: "f", start: "2026-06-02T08:00:00Z", minutes: 1.5 }),
    p({ name: "g", start: "2026-06-02T08:00:00Z", minutes: 10080 }),
    p({ name: "h", start: "2026-13-45T08:00:00Z" }),
  ] })]) });
  const plans = (await (await t.post({ token: TOKEN })).json()).nodes[1].plans;
  const by = name => plans.find(x => x.name === name);
  assert.deepEqual([by("a").end, by("a").minutes], ["2026-06-02T09:00:00Z", null]);
  assert.deepEqual([by("b").start, by("b").minutes], [null, null]);
  assert.deepEqual([by("c").start, by("c").end, by("c").minutes], [null, null, null]);
  assert.equal(by("d").minutes, null);
  assert.equal(by("e").minutes, null);
  assert.equal(by("f").minutes, null);
  assert.equal(by("g").minutes, 10080);
  assert.equal(by("h").start, null);
});

test("size limits: 50 nodes, 1000 plans, a well-formed tree", async () => {
  const many = [node(), ...Array.from({ length: 70 }, (_, i) => node({ depth: 2, name: `S${i}` }))];
  const page = await (await setup({ reply: okReply(many) }).post({ token: TOKEN })).json();
  assert.equal(page.nodes.length, 50);
  assert.equal(page.truncated, true);
  const plans = Array.from({ length: 1200 }, (_, i) => ({ day: "2026-06-02", start: null, end: null, minutes: null, name: `P${i}`, place: null }));
  const big = await (await setup({ reply: okReply([node(), node({ depth: 2, start: "2026-06-01T10:00:00Z", end: "2026-06-03T10:00:00Z", plans })]) }).post({ token: TOKEN })).json();
  assert.equal(big.nodes[1].plans.length, 1000);
  assert.equal(big.truncated, true);
  const quiet = console.error; console.error = () => {};
  try {
    for (const nodes of [[], [node({ depth: 2 })], [node(), node({ depth: 1 })], [node(), node({ depth: 4 })], [node(), "x"], [node({ depth: 0 })]]) {
      assert.equal((await setup({ reply: okReply(nodes) }).post({ token: TOKEN })).status, 503, JSON.stringify(nodes).slice(0, 50));
    }
  } finally { console.error = quiet; }
});

// 13
test("the handler serves the real RPC's page", async () => {
  const f = await tripFixture();
  try {
    const created = (await f.as(owner, "SELECT public.clearlist_create_trip_link($1) AS r", [R]))[0].r;
    assert.match(created.token, /^[A-Za-z0-9_-]{43}$/);
    await f.db.exec(`UPDATE grocery_lists SET event_place='Italy', place_name='Italy', place_lat=42, place_lng=12, place_tz='Europe/Rome', emoji='🧭' WHERE id='${R}';
      UPDATE grocery_lists SET event_place='Rome', place_name='Rome', place_address='1 Via Roma', place_lat=41.9, place_lng=12.5,
        event_at='2036-05-31T23:30:00Z', event_end_at='2036-06-03T10:00:00Z' WHERE id='${S1}';
      UPDATE grocery_lists SET event_at='2036-06-04T10:00:00Z' WHERE id='${S2}';
      UPDATE list_items SET day_date='2036-06-01', start_at='2036-06-01T08:30:00Z', duration_minutes=90, notes='door code 4821',
        place_name='Colosseum', place_address='Piazza del Colosseo', place_lat=41.89, place_lng=12.49 WHERE id='${p1}';
      UPDATE list_items SET day_date='2036-06-09' WHERE id='${pT}';`);
    const t = createTripPageHandler(
      { page: async hash => { const [{ r }] = await f.service("SELECT public.clearlist_trip_page($1) AS r", [hash]); return r; } },
      { enabled: () => true, origins: () => [ORIGIN] });
    const post = token => t(new Request("https://example.test/x", { method: "POST", body: JSON.stringify({ token }) }));
    const res = await post(created.token);
    assert.equal(res.status, 200);
    const text = await res.text();
    const page = JSON.parse(text);
    assert.deepEqual(page.nodes.map(n => [n.depth, n.name]), [[1, "Italy"], [2, "Rome"], [3, "Trastevere"], [2, "Florence"]]);
    const rome = page.nodes[1];
    assert.equal(rome.tz, "Europe/Rome");
    assert.deepEqual(rome.days, ["2036-06-01", "2036-06-02", "2036-06-03"]);
    assert.deepEqual(rome.plans, [{ day: "2036-06-01", start: "2036-06-01T08:30:00Z", end: null, minutes: 90, name: "Colosseum", place: "Colosseum" }]);
    // The sub-stop's plan sits on a day it doesn't have, so it never leaves.
    assert.deepEqual(page.nodes[2].plans, []);
    for (const needle of ["door code", "Via Roma", "Piazza", "41.9", owner, R, S1, S2, T1, "Olive", "Passports", "Uffizi"]) {
      assert.ok(!text.includes(needle), needle);
    }
    // Revoked: the same refusal as a token that never existed.
    await f.as(owner, "SELECT public.clearlist_revoke_trip_link($1)", [R]);
    const dead = await post(created.token);
    const never = await post("z".repeat(43));
    assert.equal(dead.status, 404);
    assert.equal(await dead.text(), await never.text());
  } finally { await f.db.close(); }
});
