import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { INTERESTS, PACE_PER_DAY } from "../functions/trip-ai/limits.ts";
import { addDays, busyOf, leg, localDay, localInstant, metres, normalizeName, offsetMinutes, routeKey, routePairs, schedule, scheduledPlanner } from "../functions/trip-ai/schedule.ts";
import { edgeFixture, fakeGenerator } from "./trip-ai-harness.mjs";
import { owner, R, S1, tripAiFixture } from "./trip-ai-fixture.mjs";

// The deterministic scheduler (supabase/functions/trip-ai/schedule.ts; the AI trips plan's batch B5a; design §6). It is
// pure, so these tests run it directly on the named vectors (trip-ai-schedule-vectors.json, server-only: neither app
// schedules), then on generated scenarios whose rows must pass publish's checks and SQL's own hard rules
// (clearlist_trip_ai_conflict), and last through the real handler and publish.

const VECTORS = JSON.parse(await readFile(new URL("./trip-ai-schedule-vectors.json", import.meta.url), "utf8"));
const CHECKED = "2027-01-01T00:00:00Z";
const MIN = 60_000;
const uuidOf = (kind, n) => `${kind}0000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const DEFAULT_PREFS = { interests: ["culture"], transport: ["walk"], pace: "balanced", budget: "medium", startHour: 9, endHour: 19, maxWalkMinutes: 120,
  avoid: [], needs: { children: false, stepFree: false, meals: false } };

const deepFreeze = o => { if (o && typeof o === "object") { Object.values(o).forEach(deepFreeze); Object.freeze(o); } return o; };
const placeOf = (name, [lat, lng]) => ({ name, address: null, lat, lng, tz: null });

/** A vector case as a run's input and the resolved places and routes (routes between points within 6 km, [all] for each mode, [set] overriding). */
function build(c, points = VECTORS.points) {
  const stopId = Object.fromEntries(c.stops.map((s, i) => [s.id, uuidOf("a", i + 1)]));
  const nodes = c.stops.map(s => ({ id: stopId[s.id], parentId: null, name: s.id, zone: s.zone, startDate: s.start, endDate: s.end,
    place: s.at ? placeOf(s.id, points[s.at]) : null }));
  const plans = c.plans.map((p, i) => ({ id: uuidOf("b", i + 1), listId: stopId[p.stop], name: p.name, dayDate: p.day ?? null, startAt: p.start, endAt: p.end,
    durationMinutes: p.durationMinutes, place: p.at ? placeOf(p.name, points[p.at]) : null, travelMode: null, booked: p.booked }));
  const candidates = c.candidates.map(k => ({ listId: stopId[k.stop], name: k.name, query: k.name, category: k.category, durationMinutes: k.durationMinutes, reason: "Because." }));
  const places = c.candidates.map(k => ({ ...placeOf(k.name, points[k.at]), mapsId: k.mapsId }));
  const used = new Set([...c.stops.map(s => s.at), ...c.plans.map(p => p.at), ...c.candidates.map(k => k.at)].filter(Boolean));
  const routes = {};
  for (const a of used) for (const b of used) {
    if (a === b) continue;
    const [p, q] = [{ lat: points[a][0], lng: points[a][1] }, { lat: points[b][0], lng: points[b][1] }];
    if (metres(p, q) > 6000) continue;
    for (const [mode, minutes] of Object.entries(c.routes.all ?? {})) routes[routeKey(mode, p, q)] = minutes;
  }
  for (const r of c.routes.set ?? []) {
    const [p, q] = [r.from, r.to].map(n => ({ lat: points[n][0], lng: points[n][1] }));
    routes[routeKey(r.mode, p, q)] = r.minutes;
  }
  const input = { runId: uuidOf("c", 1), actor: uuidOf("d", 1), tripId: uuidOf("e", 1), mode: "shared", snapshot: { nodes, plans }, hash: "h",
    scope: { listIds: c.scope.stops.map(s => stopId[s]), days: c.scope.days }, preferences: { ...DEFAULT_PREFS, ...c.prefs }, replaceIds: [], local: null };
  return { input, resolved: { candidates, places, routes, checkedAt: CHECKED }, stopId };
}

/** The wall clock of [ms] in [zone], by Intl alone (not the scheduler's own conversion). */
function wall(ms, zone) {
  const p = Object.fromEntries(new Intl.DateTimeFormat("en-GB", { timeZone: zone, hourCycle: "h23", year: "numeric", month: "2-digit", day: "2-digit",
    hour: "2-digit", minute: "2-digit" }).formatToParts(new Date(ms)).map(x => [x.type, x.value]));
  return { day: `${p.year}-${p.month}-${p.day}`, time: `${p.hour}:${p.minute}` };
}

/** What publish refuses a row for (clearlist_trip_ai_publish, plus the table's own checks), [] when it takes it. */
function publishProblems(input, row) {
  const bad = [];
  const node = input.snapshot.nodes.find(n => n.id === row.listId);
  const keys = ["listId", "name", "category", "zone", "reason", "travelMode", "transport", "validation", "dayDate", "startAt", "endAt", "place", "travelMinutes", "routeSource", "routeCheckedAt"];
  if (Object.keys(row).some(k => !keys.includes(k)) || keys.some(k => !(k in row))) bad.push("keys");
  if (!input.scope.listIds.includes(row.listId)) bad.push("listId not in scope");
  if (!node || node.zone !== row.zone) bad.push("zone differs from the node's");
  if (!INTERESTS.includes(row.category)) bad.push("category");
  if (!["walk", "drive", "transit"].includes(row.travelMode) || !["walk", "car", "taxi", "transit"].includes(row.transport)) bad.push("mode");
  if (!["current", "needs_checking"].includes(row.validation)) bad.push("validation");
  if (row.dayDate !== null && !input.scope.days.includes(row.dayDate)) bad.push("dayDate not in scope");
  const stamp = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/;
  for (const k of ["startAt", "endAt", "routeCheckedAt"]) if (row[k] !== null && !stamp.test(row[k])) bad.push(`${k} format`);
  if ((row.startAt === null) !== (row.endAt === null)) bad.push("one of start and end");
  if (row.startAt !== null) {
    const [s, e] = [Date.parse(row.startAt), Date.parse(row.endAt)];
    if (!(e > s) || e - s > 8 * 3_600_000) bad.push("length");
    if (row.dayDate === null || wall(s, row.zone).day !== row.dayDate) bad.push("start not on dayDate");
    // SQL's outside_stop: the end is inside the same local day (exactly at local midnight is inside).
    if (wall(e - 1, row.zone).day !== row.dayDate) bad.push("end past the day");
  } else if (row.dayDate !== null) bad.push("day without times");
  if (typeof row.name !== "string" || [...row.name].length < 1 || [...row.name].length > 200 || /[\u0000-\u001f\u007f-\u009f]/.test(row.name)) bad.push("name");
  if (typeof row.reason !== "string" || [...row.reason].length > 500) bad.push("reason");
  if (row.travelMinutes !== null && !(Number.isInteger(row.travelMinutes) && row.travelMinutes >= 0 && row.travelMinutes <= 600)) bad.push("travelMinutes");
  if (row.startAt !== null && !(row.travelMinutes >= 5)) bad.push("a timed row's travel is never zero");
  if ((row.routeSource === "apple") !== (row.routeCheckedAt !== null)) bad.push("route source and time go together");
  if (row.place !== null && !["name", "address", "lat", "lng", "tz", "mapsId"].every(k => k in row.place || k === "mapsId")) bad.push("place");
  return bad;
}
const rowsProblems = (input, rows) => [...(rows.length > 16 ? ["more than 16 rows"] : []), ...rows.flatMap((r, i) => publishProblems(input, r).map(p => `row ${i}: ${p}`))];

// ---------- the vectors ----------

for (const c of VECTORS.cases) {
  test(c.name, () => {
    const { input, resolved } = build(c);
    deepFreeze(input); deepFreeze(resolved);
    const rows = schedule(input, resolved);
    assert.deepEqual(rowsProblems(input, rows), [], "publish would refuse a row");
    assert.deepEqual(schedule(input, resolved), rows, "the same input gives the same rows");
    assert.equal(rows.length, c.expect.length, JSON.stringify(rows.map(r => [r.name, r.dayDate, r.startAt])));
    c.expect.forEach((want, i) => {
      const row = rows[i];
      const label = `${i} ${row.name}: ${JSON.stringify(row)}`;
      if (want.idea) {
        assert.deepEqual([row.dayDate, row.startAt, row.endAt, row.travelMinutes, row.routeSource, row.validation], [null, null, null, null, null, "needs_checking"], label);
        assert.equal(row.place !== null, want.place, label);
        return;
      }
      assert.equal(row.dayDate, want.day, label);
      assert.equal(`${wall(Date.parse(row.startAt), row.zone).time}-${wall(Date.parse(row.endAt), row.zone).time}`, want.at, label);
      assert.equal(wall(Date.parse(row.startAt), row.zone).day, want.day, label);
      assert.deepEqual([row.validation, row.travelMode, row.transport, row.travelMinutes], [want.validation, want.mode, want.transport, want.travel], label);
      assert.deepEqual([row.routeSource, row.routeCheckedAt], want.routed ? ["apple", CHECKED] : [null, null], label);
      if (want.startAt) assert.equal(row.startAt, want.startAt, label);
      if (want.endAt) assert.equal(row.endAt, want.endAt, label);
    });
  });
}

test("every named case of the plan is a vector", () => {
  for (const name of ["dense day leaves an idea", "empty day fills to the pace", "unknown durations are 60 minutes and need checking", "duplicate name or place is skipped",
    "an existing idea is not duplicated", "a hotel stay is the base, not a blocker", "a booked flight keeps 45 minutes either side", "transition day respects both stops' plans",
    "spring forward in Paris", "fall back in Paris", "a plan across midnight blocks both days", "the daily walking cap", "car legs add parking and keep the car",
    "taxi legs add pickup", "transit without a route becomes an idea", "a missing route is never zero minutes", "no window at all gives no drafts",
    "preferred hours are local to the stop", "the rest gap between drafts", "meal windows stay free", "a candidate for one stop never lands on another stop's day"]) {
    assert.ok(VECTORS.cases.some(c => c.name === name), name);
  }
  for (const pace of ["relaxed", "balanced", "busy"]) assert.ok(VECTORS.cases.some(c => c.name === `relaxed, balanced, busy caps: ${pace}`), pace);
  assert.ok(VECTORS.cases.some(c => c.name.startsWith("drafts never cross")));
});

test("a vector's rows never move a plan: the plans of the input are untouched and no row repeats one", () => {
  for (const c of VECTORS.cases) {
    const { input, resolved } = build(c);
    const before = JSON.stringify(input.snapshot);
    const rows = schedule(input, resolved);
    assert.equal(JSON.stringify(input.snapshot), before, c.name);
    assert.ok(rows.every(r => !input.snapshot.plans.some(p => p.name === r.name && p.listId === r.listId && normalizeName(p.name) === normalizeName(r.name))), c.name);
  }
});

// ---------- the zone arithmetic ----------

test("localInstant is DST-safe: the first of a repeated time, the first valid minute after a gap, and offsets by instant", () => {
  const z = (day, min, zone) => new Date(localInstant(day, min, zone)).toISOString();
  // New York: clocks go forward 14 March 2027 (02:00 -> 03:00) and back 7 November (02:00 -> 01:00).
  assert.equal(z("2027-03-14", 90, "America/New_York"), "2027-03-14T06:30:00.000Z");
  assert.equal(z("2027-03-14", 150, "America/New_York"), "2027-03-14T07:00:00.000Z", "02:30 does not exist: 03:00");
  assert.equal(z("2027-03-14", 120, "America/New_York"), "2027-03-14T07:00:00.000Z");
  assert.equal(z("2027-03-14", 180, "America/New_York"), "2027-03-14T07:00:00.000Z");
  assert.equal(z("2027-03-14", 9 * 60, "America/New_York"), "2027-03-14T13:00:00.000Z");
  assert.equal(z("2027-11-07", 90, "America/New_York"), "2027-11-07T05:30:00.000Z", "01:30 happens twice: the first");
  assert.equal(z("2027-11-07", 9 * 60, "America/New_York"), "2027-11-07T14:00:00.000Z");
  // Paris: forward 28 March, back 31 October.
  assert.equal(z("2027-03-28", 9 * 60, "Europe/Paris"), "2027-03-28T07:00:00.000Z");
  assert.equal(z("2027-03-27", 9 * 60, "Europe/Paris"), "2027-03-27T08:00:00.000Z");
  assert.equal(z("2027-10-31", 9 * 60, "Europe/Paris"), "2027-10-31T08:00:00.000Z");
  assert.equal(z("2027-03-28", 150, "Europe/Paris"), "2027-03-28T01:00:00.000Z", "02:30 does not exist: 03:00 CEST");
  // A half-hour zone, a day-long gap (Samoa skipped 30 Dec 2011), and the next midnight across a change.
  assert.equal(z("2027-03-01", 9 * 60, "Asia/Kolkata"), "2027-03-01T03:30:00.000Z");
  assert.equal(z("2011-12-30", 12 * 60, "Pacific/Apia"), "2011-12-30T10:00:00.000Z");
  assert.equal(z("2027-03-15", 0, "America/New_York"), "2027-03-15T04:00:00.000Z");
  assert.equal(localInstant("2027-03-14", 1440, "America/New_York"), localInstant("2027-03-15", 0, "America/New_York"));
  assert.equal(localDay(Date.parse("2027-03-28T23:30:00Z"), "Europe/Paris"), "2027-03-29");
  assert.equal(localDay(Date.parse("2027-03-28T21:30:00Z"), "Europe/Paris"), "2027-03-28");
  assert.equal(offsetMinutes("Europe/Paris", Date.parse("2027-07-01T00:00:00Z")), 120);
  assert.equal(addDays("2027-02-28", 1), "2027-03-01");
  assert.equal(addDays("2027-01-01", -1), "2026-12-31");
});

test("a day of 23 hours or 25 hours keeps the preferred hours in local time", () => {
  for (const [zone, day, spring] of [["America/New_York", "2027-03-14", true], ["America/New_York", "2027-11-07", false]]) {
    const c = { name: "", stops: [{ id: "s1", zone, start: "2027-03-10", end: "2027-11-09", at: "H" }], plans: [], scope: { stops: ["s1"], days: [day] },
      prefs: { startHour: 6, endHour: 23 }, routes: { all: { walk: 10 } }, candidates: [{ stop: "s1", name: "One", category: "culture", durationMinutes: 60, at: "A", mapsId: null }] };
    const { input, resolved } = build(c);
    const [row] = schedule(input, resolved);
    assert.deepEqual([wall(Date.parse(row.startAt), zone), wall(Date.parse(row.endAt), zone)].map(w => w.time), ["06:15", "07:15"]);
    assert.equal(row.startAt, spring ? "2027-03-14T10:15:00Z" : "2027-11-07T11:15:00Z");
    assert.deepEqual(rowsProblems(input, [row]), []);
  }
});

// ---------- busy time, as SQL has it ----------

test("busyOf: end, else duration, else one hour; 12 hours or more is a stay; no start blocks nothing", () => {
  const plan = over => ({ id: "p", listId: "l", name: "x", dayDate: null, startAt: "2027-03-02T10:00:00Z", endAt: null, durationMinutes: null, place: null, travelMode: null, booked: false, ...over });
  const span = p => { const b = busyOf(p); return b && [new Date(b.s).toISOString().slice(11, 16), new Date(b.e).toISOString().slice(11, 16), b.stay, b.guess]; };
  assert.deepEqual(span(plan({ endAt: "2027-03-02T11:30:00Z" })), ["10:00", "11:30", false, false]);
  assert.deepEqual(span(plan({ durationMinutes: 45 })), ["10:00", "10:45", false, false]);
  assert.deepEqual(span(plan({})), ["10:00", "11:00", false, true]);
  assert.deepEqual(span(plan({ endAt: "2027-03-02T21:59:00Z" })), ["10:00", "21:59", false, false]);
  assert.deepEqual(span(plan({ endAt: "2027-03-02T22:00:00Z" })), ["10:00", "22:00", true, false]);
  assert.deepEqual(span(plan({ durationMinutes: 720 })), ["10:00", "22:00", true, false]);
  assert.equal(span(plan({ startAt: null })), null);
  assert.equal(busyOf(plan({ booked: true })).buffer, 45);
  assert.equal(busyOf(plan({})).buffer, 15);
});

test("the scheduler's busy time agrees with SQL's overlap rule on every probe, and every row passes SQL's hard rules", async () => {
  const f = await tripAiFixture();
  try {
    const conflict = async (snapshot, listId, day, start, end, taken = []) => (await f.db.query(
      `SELECT public.clearlist_trip_ai_conflict($1::jsonb, $2::uuid, $3::date, $4::timestamptz, $5::timestamptz, ${taken.length ? `ARRAY[${taken.map(([a, b]) => `tstzrange('${a}', '${b}')`).join(",")}]` : "'{}'"}::tstzrange[]) AS r`,
      [JSON.stringify(snapshot), listId, day, start, end])).rows[0].r;
    // 1. Busy time: the same verdict for the plan shapes of the rule, probed every 30 minutes of the day.
    const node = { id: uuidOf("a", 1), parentId: null, name: "s", zone: "UTC", startDate: "2027-03-01", endDate: "2027-03-05", place: null };
    const shapes = [{ endAt: "2027-03-02T11:30:00Z" }, { durationMinutes: 45 }, { }, { endAt: "2027-03-02T21:59:00Z" }, { endAt: "2027-03-02T22:00:00Z" }, { durationMinutes: 720 },
      { durationMinutes: 719 }, { endAt: "2027-03-02T10:00:00Z" }, { endAt: "2027-03-02T09:00:00Z" }, { startAt: null }, { startAt: null, durationMinutes: 60 }];
    let probes = 0;
    for (const shape of shapes) {
      const p = { id: uuidOf("b", 1), listId: node.id, name: "x", dayDate: null, startAt: "2027-03-02T10:00:00Z", endAt: null, durationMinutes: null, place: null, travelMode: null, booked: false, ...shape };
      const b = busyOf(p);
      for (let m = 0; m < 24 * 60; m += 15) {
        const s = Date.parse("2027-03-02T00:00:00Z") + m * MIN;
        const e = s + 30 * MIN;
        if (e > Date.parse("2027-03-03T00:00:00Z")) continue;
        const mine = b !== null && !b.stay && b.e > b.s && b.s < e && b.e > s;
        const sql = await conflict({ nodes: [node], plans: [p] }, node.id, "2027-03-02", new Date(s).toISOString(), new Date(e).toISOString());
        assert.equal(sql === "overlap", mine, `${JSON.stringify(shape)} at ${new Date(s).toISOString()}: SQL says ${sql}`);
        probes++;
      }
    }
    assert.ok(probes > 400);
    // Touching is fine in both: a slot ending where the plan starts and one starting where it ends.
    const touching = { id: uuidOf("b", 1), listId: node.id, name: "x", dayDate: null, startAt: "2027-03-02T10:00:00Z", endAt: "2027-03-02T11:00:00Z", durationMinutes: null, place: null, travelMode: null, booked: false };
    assert.equal(await conflict({ nodes: [node], plans: [touching] }, node.id, "2027-03-02", "2027-03-02T09:00:00Z", "2027-03-02T10:00:00Z"), null);
    assert.equal(await conflict({ nodes: [node], plans: [touching] }, node.id, "2027-03-02", "2027-03-02T11:00:00Z", "2027-03-02T12:00:00Z"), null);

    // 2. Generated scenarios: publish's checks in JS (above) and SQL's hard rules, drafts of the same batch taken one by one.
    const rng = seeded(20261216);
    let scheduled = 0;
    for (let n = 0; n < 60; n++) {
      const { input, resolved } = scenario(rng);
      const rows = schedule(input, resolved);
      assert.deepEqual(rowsProblems(input, rows), [], `scenario ${n}`);
      const taken = [];
      for (const r of rows) {
        const verdict = await conflict(input.snapshot, r.listId, r.dayDate, r.startAt, r.endAt, taken);
        assert.equal(verdict, null, `scenario ${n}: ${r.name} ${r.startAt} is ${verdict}`);
        if (r.startAt) { taken.push([r.startAt, r.endAt]); scheduled++; }
      }
    }
    assert.ok(scheduled > 50, `only ${scheduled} rows were scheduled`);
  } finally { await f.db.close(); }
});

// ---------- properties ----------

/** A small deterministic generator (mulberry32). */
function seeded(seed) {
  let a = seed >>> 0;
  return () => { a = (a + 0x6D2B79F5) >>> 0; let t = a; t = Math.imul(t ^ (t >>> 15), t | 1); t ^= t + Math.imul(t ^ (t >>> 7), t | 61); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
}
const pick = (rng, xs) => xs[Math.floor(rng() * xs.length)];
const between = (rng, lo, hi) => lo + Math.floor(rng() * (hi - lo + 1));

/** A random trip: 1-3 stops (zones around DST changes), plans of every shape, candidates with places, routes with holes. */
function scenario(rng) {
  const zones = ["Europe/Paris", "America/New_York", "Asia/Kolkata", "Australia/Lord_Howe", "UTC"];
  const first = pick(rng, ["2027-03-12", "2027-03-26", "2027-10-29", "2027-11-05"]);
  const stops = Array.from({ length: between(rng, 1, 3) }, (_, i) => ({ id: uuidOf("a", i + 1), parentId: null, name: `Stop ${i}`, zone: rng() < 0.1 ? null : pick(rng, zones),
    startDate: addDays(first, i * 2), endDate: addDays(first, i * 2 + between(rng, 1, 3)), place: { name: "base", address: null, lat: 40 + rng() * 0.08, lng: 2 + rng() * 0.08, tz: null } }));
  const days = Array.from({ length: between(rng, 1, 4) }, (_, i) => addDays(first, i + between(rng, 0, 1))).filter((d, i, a) => a.indexOf(d) === i).sort();
  const point = () => ({ lat: 40 + rng() * 0.08, lng: 2 + rng() * 0.08 });
  const plans = Array.from({ length: between(rng, 0, 9) }, (_, i) => {
    const day = pick(rng, days);
    const start = Date.parse(`${day}T00:00:00Z`) + between(rng, -2, 30) * 30 * MIN;
    const shape = rng();
    return { id: uuidOf("b", i + 1), listId: pick(rng, stops).id, name: `Plan ${i}`, dayDate: day, startAt: shape < 0.12 ? null : new Date(start).toISOString().replace(".000Z", "Z"),
      endAt: shape < 0.5 ? new Date(start + between(rng, 1, 30) * 30 * MIN).toISOString().replace(".000Z", "Z") : null,
      durationMinutes: shape >= 0.5 && shape < 0.7 ? between(rng, 1, 12) * 30 : null, place: rng() < 0.7 ? { name: "p", address: null, ...point(), tz: null } : null, travelMode: null, booked: rng() < 0.3 };
  });
  const prefs = { ...DEFAULT_PREFS, transport: pick(rng, [["walk"], ["car"], ["taxi"], ["transit"], ["walk", "taxi"], ["walk", "transit"], ["car", "walk", "taxi", "transit"]]),
    pace: pick(rng, ["relaxed", "balanced", "busy"]), startHour: between(rng, 6, 12), endHour: between(rng, 16, 23), maxWalkMinutes: pick(rng, [0, 30, 60, 120, 240]),
    needs: { children: false, stepFree: false, meals: rng() < 0.5 } };
  const scopeStops = stops.filter(() => rng() < 0.8);
  if (scopeStops.length === 0) scopeStops.push(stops[0]);
  const candidates = Array.from({ length: between(rng, 1, 16) }, (_, i) => ({ listId: pick(rng, scopeStops).id, name: `Candidate ${i}${rng() < 0.1 ? " (dup)" : ""}`, query: `c ${i}`,
    category: pick(rng, INTERESTS), durationMinutes: between(rng, 1, 16) * 15, reason: "r".repeat(between(rng, 0, 300)) }));
  const places = candidates.map(() => rng() < 0.9 ? { name: "c", address: null, ...point(), tz: null, mapsId: rng() < 0.2 ? "m" + between(rng, 1, 3) : null } : null);
  const routes = {};
  const spots = [...stops.map(s => s.place), ...plans.map(p => p.place), ...places].filter(Boolean);
  for (const a of spots) for (const b of spots) if (a !== b) for (const mode of ["walk", "drive", "transit"]) {
    const r = rng();
    if (r < 0.75) routes[routeKey(mode, a, b)] = r < 0.05 ? 0 : between(rng, 1, 45);
    else if (r < 0.8) routes[routeKey(mode, a, b)] = null;
  }
  const input = { runId: uuidOf("c", 1), actor: uuidOf("d", 1), tripId: uuidOf("e", 1), mode: "shared", snapshot: { nodes: stops, plans }, hash: "h",
    scope: { listIds: scopeStops.map(s => s.id).sort(), days }, preferences: prefs, replaceIds: [], local: null };
  return { input, resolved: { candidates, places, routes, checkedAt: CHECKED } };
}

test("property: over generated trips every row passes publish's checks, stays in the preferred hours, keeps its buffers, pace and walking cap, and is deterministic", () => {
  const rng = seeded(7);
  let timed = 0, ideas = 0, current = 0;
  for (let n = 0; n < 400; n++) {
    const { input, resolved } = scenario(rng);
    deepFreeze(input); deepFreeze(resolved);
    const rows = schedule(input, resolved);
    const label = `scenario ${n}`;
    assert.deepEqual(rowsProblems(input, rows), [], label);
    assert.deepEqual(schedule(input, structuredClone(resolved)), rows, `${label}: deterministic`);
    assert.ok(rows.length <= Math.min(16, resolved.candidates.length), label);
    const prefs = input.preferences;
    const plans = input.snapshot.plans.map(p => ({ p, b: busyOf(p) })).filter(x => x.b);
    const drafts = rows.filter(r => r.startAt !== null).map(r => ({ r, s: Date.parse(r.startAt), e: Date.parse(r.endAt) }));
    timed += drafts.length; ideas += rows.length - drafts.length;
    for (const { r, s, e } of drafts) {
      const w = (ms, f) => f(wall(ms, r.zone).time);
      const minutes = t => Number(t.slice(0, 2)) * 60 + Number(t.slice(3));
      assert.ok(w(s, minutes) >= prefs.startHour * 60 && w(e, minutes) <= prefs.endHour * 60, `${label}: ${r.name} is outside the preferred hours`);
      assert.equal((e - s) % (15 * MIN), 0);
      if (r.validation === "current") {
        current++;
        assert.equal(r.routeSource, "apple", `${label}: a current row has its route`);
      }
      for (const { p, b } of plans) {
        if (b.stay) continue;
        // The plan's buffer plus the shortest possible leg, on the side the draft is, unless another plan lies between them.
        const [from, to] = s >= b.e ? [b.e, s] : b.s >= e ? [e, b.s] : [0, -1];
        if (to < from || plans.some(o => o.p !== p && !o.b.stay && o.b.s < to && o.b.e > from)) continue;
        assert.ok(to - from >= (b.buffer + 5) * MIN, `${label}: ${r.name} is ${(to - from) / MIN} minutes from ${p.name}`);
      }
      for (const o of drafts) if (o.r !== r && o.s < s) assert.ok(s - o.e >= 35 * MIN, `${label}: ${r.name} follows ${o.r.name} after ${(s - o.e) / MIN} minutes`);
    }
    // Per stop-day: drafts plus the timed plans already there stay within the pace (unless the plans alone already do), and walking stays within the cap.
    const byDay = new Map();
    for (const { r } of drafts) byDay.set(`${r.listId}|${r.dayDate}`, [...(byDay.get(`${r.listId}|${r.dayDate}`) ?? []), r]);
    for (const [key, list] of byDay) {
      const [listId, day] = key.split("|");
      const there = plans.filter(x => x.p.listId === listId && !x.b.stay && wall(x.b.s, input.snapshot.nodes.find(nn => nn.id === listId).zone).day === day).length;
      assert.ok(list.length + there <= PACE_PER_DAY[prefs.pace], `${label}: ${key} holds ${list.length} drafts and ${there} plans`);
      assert.ok(list.filter(r => r.travelMode === "walk").reduce((a, r) => a + r.travelMinutes, 0) <= prefs.maxWalkMinutes, `${label}: ${key} walks too much`);
    }
    // Never two rows for one candidate, and none for a duplicate of a plan on its stop.
    const names = rows.map(r => `${r.listId}|${normalizeName(r.name)}`);
    assert.equal(new Set(names).size, names.length, label);
    for (const r of rows) assert.ok(!input.snapshot.plans.some(p => p.listId === r.listId && normalizeName(p.name) === normalizeName(r.name)), label);
  }
  assert.ok(timed > 300 && ideas > 300 && current > 30, `coverage: ${timed} timed, ${ideas} ideas, ${current} current`);
});

test("routes and places: a zero or missing route is never zero minutes, a transit-only trip with no routes schedules nothing, and unknown zones are skipped", () => {
  const rng = seeded(11);
  for (let n = 0; n < 100; n++) {
    const { input, resolved } = scenario(rng);
    for (const r of schedule(input, { ...resolved, routes: Object.fromEntries(Object.keys(resolved.routes).map(k => [k, 0])) })) if (r.startAt) assert.ok(r.travelMinutes >= 5);
    const transit = { ...input, preferences: { ...input.preferences, transport: ["transit"] } };
    const rows = schedule(transit, { ...resolved, routes: {} });
    assert.ok(rows.every(r => r.startAt === null && r.travelMinutes === null && r.validation === "needs_checking"));
    const unknown = { ...input, snapshot: { ...input.snapshot, nodes: input.snapshot.nodes.map(nn => ({ ...nn, zone: "Mars/Olympus" })) } };
    assert.deepEqual(schedule(unknown, resolved), []);
  }
});

test("leg: a car drives every leg, a short known walk walks, then transit, taxi, a long walk; a spent cap or a missing transit route gives none", () => {
  const a = { lat: 48.85, lng: 2.35 }, b = { lat: 48.86, lng: 2.36 };
  const routes = { [routeKey("walk", a, b)]: 12, [routeKey("drive", a, b)]: 7, [routeKey("transit", a, b)]: 15 };
  const brief = l => l && [l.mode, l.transport, l.minutes, l.extra, l.walk, l.routed];
  assert.deepEqual(brief(leg(routes, ["walk", "car"], a, b, 60)), ["drive", "car", 7, 10, 0, true]);
  assert.deepEqual(brief(leg(routes, ["walk", "transit", "taxi"], a, b, 60)), ["walk", "walk", 12, 0, 12, true]);
  assert.deepEqual(brief(leg(routes, ["walk", "transit", "taxi"], a, b, 5)), ["transit", "transit", 15, 0, 0, true]);
  assert.deepEqual(brief(leg(routes, ["walk", "taxi"], a, b, 5)), ["drive", "taxi", 7, 10, 0, true]);
  assert.equal(leg(routes, ["walk"], a, b, 5), null);
  assert.equal(leg({}, ["transit"], a, b, 60), null);
  assert.deepEqual(brief(leg({}, ["walk"], a, b, 60)).slice(0, 3), ["walk", "walk", 30]);
  assert.equal(leg({}, ["walk"], a, b, 60).routed, false);
  assert.equal(leg({ [routeKey("walk", a, b)]: 0 }, ["walk"], a, b, 60).minutes, 5, "a route of zero minutes is five");
  // Far apart with no route: the straight line decides, not a flat half hour.
  assert.ok(leg({}, ["taxi"], { lat: 48.85, lng: 2.35 }, { lat: 45.76, lng: 4.83 }, 0).minutes > 600);
  assert.equal(leg({}, ["walk"], null, b, 60).minutes, 30);
});

test("routePairs lists each candidate's legs with its stop's base and plans, then between candidates, without repeats", () => {
  const { input, resolved } = build(VECTORS.cases.find(c => c.name === "duplicate name or place is skipped"));
  const pairs = routePairs(input, resolved);
  const keys = pairs.map(p => routeKey("drive", p.from, p.to));
  assert.equal(new Set(keys).size, keys.length);
  assert.ok(pairs.length > 20);
  const base = input.snapshot.nodes[0].place;
  assert.deepEqual(pairs[0].from, { lat: base.lat, lng: base.lng });
});

// ---------- through the handler and publish ----------

test("through the handler: a planner that finds places and routes publishes timed rows that SQL takes, in the stop's zone", async () => {
  const resolving = {
    async resolve(input, candidates) {
      const places = candidates.map((c, i) => ({ name: c.name, address: null, lat: 41.9 + i * 0.004, lng: 12.49 + i * 0.002, tz: null, mapsId: `m${i}` }));
      const routes = {};
      const spots = [{ lat: 41.9028, lng: 12.4964 }, ...places];
      for (const a of spots) for (const b of spots) if (a !== b) routes[routeKey("walk", a, b)] = 10;
      return { resolved: { candidates, places, routes, checkedAt: "2027-02-01T00:00:00Z" }, appleCalls: 0 };
    },
    schedule,
  };
  const generator = fakeGenerator(input => Array.from({ length: 5 }, (_, i) => ({ listId: input.scope.listIds[0], name: `Place ${i}`, query: `place ${i}`, category: "culture", durationMinutes: 90, reason: "Nice" })));
  const h = await edgeFixture({ planner: resolving, generator });
  try {
    const send = async body => { const r = await h.send(owner, body); assert.ok(r.status < 300, JSON.stringify(r.body)); return r.body; };
    const run = (await send({ op: "consent", tripId: R, mode: "once" })).run.id;
    await send({ op: "questions", tripId: R, runId: run, scope: { listIds: [S1], days: ["2027-03-02", "2027-03-03"] } });
    await send({ op: "generate", tripId: R, runId: run, preferences: { interests: ["culture"], transport: ["walk"], pace: "balanced", budget: "medium", startHour: 9, endHour: 18,
      maxWalkMinutes: 120, avoid: [], needs: { children: false, stepFree: false, meals: true } } });
    await h.settle();
    const { rows: [state] } = await h.db.query("SELECT status, error_code FROM trip_ai_runs WHERE id = $1", [run]);
    assert.deepEqual(state, { status: "ready", error_code: null });
    const { rows } = await h.db.query(`SELECT name, day_date::text AS day, start_at, end_at, zone, validation, travel_minutes, route_source FROM trip_ai_suggestions WHERE run_id = $1 ORDER BY name`, [run]);
    assert.equal(rows.length, 5);
    const timed = rows.filter(r => r.start_at);
    assert.ok(timed.length >= 4, JSON.stringify(rows));
    for (const r of timed) {
      assert.equal(r.zone, "Europe/Rome");
      assert.ok(["2027-03-02", "2027-03-03"].includes(r.day));
      assert.equal(r.validation, "current");
      assert.equal(r.route_source, "apple");
      assert.ok(r.travel_minutes >= 5);
      assert.equal(wall(r.start_at.getTime?.() ?? Date.parse(r.start_at), "Europe/Rome").day, r.day);
    }
  } finally { await h.db.close(); }
});

test("the shipped planner resolves nothing yet: every candidate is an Idea that needs checking, as before", async () => {
  const h = await edgeFixture({ generator: fakeGenerator() });
  try {
    const run = (await h.send(owner, { op: "consent", tripId: R, mode: "once" })).body.run.id;
    await h.send(owner, { op: "questions", tripId: R, runId: run, scope: { listIds: [S1], days: ["2027-03-02"] } });
    await h.send(owner, { op: "generate", tripId: R, runId: run, preferences: { ...DEFAULT_PREFS, interests: ["culture"] } });
    await h.settle();
    const { rows } = await h.db.query("SELECT name, day_date, start_at, validation FROM trip_ai_suggestions WHERE run_id = $1", [run]);
    assert.ok(rows.length > 0 && rows.every(r => r.day_date === null && r.start_at === null && r.validation === "needs_checking"));
    const r = await scheduledPlanner.resolve({}, [{ listId: "x", name: "n" }], new AbortController().signal);
    assert.equal(r.appleCalls, 0);
    assert.deepEqual(r.resolved.routes, {});
  } finally { await h.db.close(); }
});
