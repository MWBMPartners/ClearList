/** The deterministic scheduler (design §6, plan B5a): fits the model's candidates into the scope's days, in each stop's
 *  local time, around the plans that are already there. Pure: no clock, no network, no randomness; the same input
 *  gives the same rows, in the candidates' (rank) order. Route times come in `Resolved.routes` (B5b fills them from
 *  Apple); a missing one is never zero minutes: a walking or driving leg falls back to a conservative estimate and marks
 *  the row `needs_checking`, a transit leg without a route can't be placed at all.
 *
 *  Rules, in one place:
 *  - Fixed: every timed plan of the trip on any stop (a plan blocks from its start to its end, else its duration, else
 *    one hour, as SQL's `clearlist_trip_ai_conflict` does); a plan of STAY_MIN_HOURS or more is a stay: it blocks
 *    nothing and gives the day's base (a hotel). An untimed plan blocks nothing. Plans are never moved.
 *  - A draft starts on a 15-minute step, inside the preferred hours on its stop's local day, ends inside the same
 *    local day (so never across midnight), and is at most 8 hours (candidates are at most 4).
 *  - Between a draft and its neighbour (a plan, another draft, or the day's base at the start and the end) there is
 *    the leg's travel time plus the leg's extra (parking for a car, pickup for a taxi) plus the neighbour's buffer
 *    (15 minutes after a plan, 45 after a booked one, 30 rest between drafts).
 *  - Each stop-day holds at most the pace's drafts, counting the timed plans already on it; walking legs of one
 *    stop-day total at most `maxWalkMinutes`; with `needs.meals`, only food may sit in the lunch and dinner windows.
 *  - A candidate that can't be placed stays an Idea (no day, no times) that needs checking, with a short note in its
 *    reason; nothing is forced into a slot. Duplicates of a plan or an earlier draft produce no row. */

import type { Candidate, Planner, RunInput } from "./generate.ts";
import { legTransport } from "./generate.ts";
import { BUFFERS, MAX_CANDIDATES, PACE_PER_DAY, ROUTE_PAIRS_MAX, ROUTE_PLANS_PER_CANDIDATE, STAY_MIN_HOURS } from "./limits.ts";
import type { DraftPlace, DraftRow, SnapshotNode, SnapshotPlan, Transport, TravelMode } from "./types.ts";

const MIN = 60_000;
const DAY = 86_400_000;
/** The estimate of a leg whose route is missing is at least this many minutes (walking, driving); transit has none. */
export const FALLBACK_MINUTES = { walk: 30, drive: 30 } as const;
/** ...and at least the straight-line distance (times 1.3) at these speeds in km/h. */
const FALLBACK_KMH = { walk: 4, drive: 25 } as const;
/** No leg is shorter than this, so a route can never be zero minutes. */
export const MIN_LEG_MINUTES = 5;
/** A walk of at most this long is walked when walking is chosen; a longer one takes the next chosen transport. */
export const WALK_LEG_MAX_MINUTES = 20;
/** Two places this close are the same place (metres). */
export const SAME_PLACE_METRES = 50;
/** Unknown plan length, in minutes. */
export const UNKNOWN_PLAN_MINUTES = 60;
/** How far outside a local day an item can still matter to a slot in it: more than the widest buffer and the shortest
 *  leg (45 + 5 minutes). */
const DAY_MARGIN = 2 * 3_600_000;
/** Meal windows (minutes after local midnight) kept free of non-food drafts when `needs.meals`. */
export const MEAL_WINDOWS = [[12 * 60, 13 * 60 + 30], [18 * 60 + 30, 20 * 60]] as const;

/** A coordinate pair. */
export interface LatLng { lat: number; lng: number }
/** Minutes by `routeKey`; null (or absent) is "no route". B5b fills it from Apple's ETA matrices. */
export type RouteTable = Record<string, number | null>;

/** What `resolve` hands `schedule`: the candidates (in the model's order), the place found for each (same index; null
 *  when none), the routes known, and when they were checked (an ISO instant with whole seconds and `Z`; null when no
 *  route came from Apple). */
export interface Resolved {
  candidates: Candidate[];
  places: (DraftPlace | null)[];
  routes: RouteTable;
  checkedAt: string | null;
}

/** The key of a route: the mode and both ends to four decimals (about 11 m). */
export function routeKey(mode: TravelMode, from: LatLng, to: LatLng): string {
  const f = (p: LatLng) => `${p.lat.toFixed(4)},${p.lng.toFixed(4)}`;
  return `${mode}:${f(from)}>${f(to)}`;
}

// ---------- time zones ----------

const formatters = new Map<string, Intl.DateTimeFormat>();
function formatter(zone: string): Intl.DateTimeFormat {
  let f = formatters.get(zone);
  if (!f) {
    f = new Intl.DateTimeFormat("en-US", { timeZone: zone, hourCycle: "h23", year: "numeric", month: "numeric", day: "numeric",
      hour: "numeric", minute: "numeric", second: "numeric" });
    formatters.set(zone, f);
  }
  return f;
}

/** The zone's offset from UTC in minutes at instant [ms]. Throws RangeError for an unknown zone. */
export function offsetMinutes(zone: string, ms: number): number {
  const p: Record<string, number> = {};
  for (const part of formatter(zone).formatToParts(new Date(ms))) if (part.type !== "literal") p[part.type] = Number(part.value);
  const asUtc = Date.UTC(p.year, p.month - 1, p.day, p.hour, p.minute, p.second);
  return Math.round((asUtc - Math.floor(ms / 1000) * 1000) / MIN);
}

/** The day [n] days after [day] (YYYY-MM-DD). */
export function addDays(day: string, n: number): string {
  return new Date(Date.parse(`${day}T00:00:00Z`) + n * DAY).toISOString().slice(0, 10);
}

/** The local day (YYYY-MM-DD) of instant [ms] in [zone]. */
export function localDay(ms: number, zone: string): string {
  return new Date(ms + offsetMinutes(zone, ms) * MIN).toISOString().slice(0, 10);
}

/** The instant of [minute] minutes after local midnight of [day] in [zone]. A wall time that happens twice (clocks go
 *  back) is its first time; one that doesn't exist (clocks go forward) is the first valid moment after the gap. */
export function localInstant(day: string, minute: number, zone: string): number {
  const wall = Date.parse(`${day}T00:00:00Z`) + minute * MIN;
  const before = offsetMinutes(zone, wall - DAY);
  const after = offsetMinutes(zone, wall + DAY);
  const valid = [...new Set([before, after])].map(o => wall - o * MIN).filter(t => offsetMinutes(zone, t) === (wall - t) / MIN).sort((a, b) => a - b);
  if (valid.length > 0) return valid[0];
  // In the gap: the wall time as the old offset reads it is already after the change; find the change to the minute.
  let lo = wall - after * MIN; // still the old offset
  let hi = wall - before * MIN; // already the new one
  if (lo > hi) [lo, hi] = [hi, lo];
  while (hi - lo > MIN) {
    const mid = lo + Math.floor((hi - lo) / MIN / 2) * MIN;
    if (offsetMinutes(zone, mid) === before) lo = mid; else hi = mid;
  }
  return hi;
}

const iso = (ms: number) => new Date(ms).toISOString().replace(/\.\d{3}Z$/, "Z");
/** Whether [zone] is a time zone this runtime knows by name. */
export const validZone = (zone: string | null): zone is string => {
  if (!zone) return false;
  try { offsetMinutes(zone, 0); return true; } catch { return false; }
};

// ---------- places ----------

/** Straight-line distance in metres. */
export function metres(a: LatLng, b: LatLng): number {
  const r = Math.PI / 180;
  const h = Math.sin((b.lat - a.lat) * r / 2) ** 2 + Math.cos(a.lat * r) * Math.cos(b.lat * r) * Math.sin((b.lng - a.lng) * r / 2) ** 2;
  return 2 * 6_371_000 * Math.asin(Math.min(1, Math.sqrt(h)));
}
const near = (a: LatLng | null, b: LatLng | null) => a !== null && b !== null && metres(a, b) <= SAME_PLACE_METRES;
const point = (p: { lat: number; lng: number } | null | undefined): LatLng | null =>
  p && Number.isFinite(p.lat) && Number.isFinite(p.lng) ? { lat: p.lat, lng: p.lng } : null;

/** A name compared for duplicates: no case, accents, punctuation or repeated spaces. */
export function normalizeName(s: string): string {
  return s.normalize("NFKD").replace(/\p{M}/gu, "").toLowerCase().replace(/[^\p{L}\p{N}]+/gu, " ").trim();
}

// ---------- legs ----------

/** One journey between two places as the traveller makes it. */
interface Leg {
  mode: TravelMode;
  transport: Transport;
  minutes: number;
  /** Parking (car) or pickup (taxi), on top of the travel. */
  extra: number;
  /** Minutes walked. */
  walk: number;
  /** True when this is Apple's number, false when it is the fallback. */
  routed: boolean;
}

/** A route's minutes: the table's, else the conservative fallback (never for transit). */
function estimate(routes: RouteTable, mode: TravelMode, a: LatLng | null, b: LatLng | null): { minutes: number; routed: boolean } | null {
  const v = a && b ? routes[routeKey(mode, a, b)] : undefined;
  if (typeof v === "number" && Number.isFinite(v) && v >= 0) return { minutes: Math.max(MIN_LEG_MINUTES, Math.ceil(v)), routed: true };
  if (mode === "transit") return null;
  const km = a && b ? metres(a, b) * 1.3 / 1000 : 0;
  return { minutes: Math.max(FALLBACK_MINUTES[mode], Math.ceil(km / FALLBACK_KMH[mode] * 60)), routed: false };
}

/** The leg from [a] to [b] with the chosen transports (design §6): a car drives every leg; else a short route walks when
 *  walking is chosen, then transit, then a taxi, then a long walk. Null when no chosen way can make it (a walking cap
 *  spent, or transit without a route). */
export function leg(routes: RouteTable, transports: readonly Transport[], a: LatLng | null, b: LatLng | null, walkLeft: number): Leg | null {
  const has = (t: Transport) => transports.includes(t);
  const drive = (transport: Transport, extra: number): Leg | null => {
    const e = estimate(routes, "drive", a, b);
    return e && { mode: "drive", transport, minutes: e.minutes, extra, walk: 0, routed: e.routed };
  };
  const walk = (e: { minutes: number; routed: boolean } | null): Leg | null =>
    e && e.minutes <= walkLeft ? { mode: "walk", transport: "walk", minutes: e.minutes, extra: 0, walk: e.minutes, routed: e.routed } : null;
  if (has("car")) return drive("car", BUFFERS.parking);
  const known = estimate(routes, "walk", a, b);
  if (has("walk") && known?.routed && known.minutes <= WALK_LEG_MAX_MINUTES) {
    const w = walk(known);
    if (w) return w;
  }
  if (has("transit")) {
    const t = estimate(routes, "transit", a, b);
    if (t) return { mode: "transit", transport: "transit", minutes: t.minutes, extra: 0, walk: 0, routed: true };
  }
  if (has("taxi")) return drive("taxi", BUFFERS.pickup);
  if (has("walk")) return walk(known);
  return null;
}

// ---------- the day ----------

/** A stretch of a day that is taken: a plan (fixed) or a draft placed earlier. */
export interface Item {
  s: number;
  e: number;
  place: LatLng | null;
  /** Minutes kept between this and a neighbour. */
  buffer: number;
  /** The end was a guess (no end and no duration). */
  guess: boolean;
}

/** The pair of legs the routes of a run may need, most useful first (B5b asks Apple for these, within its budget): each
 *  candidate's place with its stop's base, then with the timed plans of its stop on the scope's days (in the stop's
 *  zone; the [perCandidate] nearest distinct places), then candidate with candidate. Deduplicated, in a stable order,
 *  at most [max] pairs. Linear in the trip's plans (F1 review M2): they are read once, and a candidate only looks at
 *  its own stop's plans of those days. */
export function routePairs(input: RunInput, resolved: Pick<Resolved, "candidates" | "places">, max = ROUTE_PAIRS_MAX,
  perCandidate = ROUTE_PLANS_PER_CANDIDATE): { from: LatLng; to: LatLng }[] {
  const out: { from: LatLng; to: LatLng }[] = [];
  const seen = new Set<string>();
  const add = (a: LatLng | null, b: LatLng | null) => {
    if (!a || !b || out.length >= max) return;
    const k = routeKey("drive", a, b);
    if (!seen.has(k)) { seen.add(k); out.push({ from: a, to: b }); }
  };
  const nodes = new Map(input.snapshot.nodes.map(n => [n.id, n]));
  const cands = resolved.candidates.map((c, i) => ({ c, p: point(resolved.places[i]) }));
  for (const { c, p } of cands) {
    const base = point(nodes.get(c.listId)?.place);
    add(base, p); add(p, base);
  }
  // The places of the timed plans on the candidates' stops on the scope's days, by stop.
  const days = new Set(input.scope.days);
  const stops = new Set(cands.map(x => x.c.listId));
  const byStop = new Map<string, LatLng[]>();
  for (const plan of input.snapshot.plans) {
    if (plan.startAt === null || !stops.has(plan.listId)) continue;
    const q = point(plan.place);
    const zone = nodes.get(plan.listId)?.zone ?? null;
    const start = Date.parse(plan.startAt);
    if (!q || !Number.isFinite(start)) continue;
    const day = validZone(zone) ? localDay(start, zone) : plan.dayDate;
    if (day === null || !days.has(day)) continue;
    const list = byStop.get(plan.listId);
    if (list) list.push(q); else byStop.set(plan.listId, [q]);
  }
  for (const { c, p } of cands) {
    if (!p) continue;
    const near = (byStop.get(c.listId) ?? []).map(q => ({ q, d: metres(p, q) })).sort((a, b) => a.d - b.d);
    const taken = new Set<string>();
    for (const { q } of near) {
      if (taken.size >= perCandidate) break;
      const k = `${q.lat.toFixed(4)},${q.lng.toFixed(4)}`;
      if (taken.has(k)) continue;
      taken.add(k);
      add(q, p); add(p, q);
    }
  }
  for (const a of cands) for (const b of cands) if (a !== b) add(a.p, b.p);
  return out;
}

/** A plan's busy time, as SQL's clearlist_trip_ai_conflict reads it: from its start to its end, else its start plus its
 *  duration, else one hour; [stay] when that is STAY_MIN_HOURS or more (blocks nothing); [guess] when the end was
 *  neither given nor derived from a duration. Null for a plan without a start. */
export const busyOf = (p: SnapshotPlan): (Item & { stay: boolean }) | null => {
  if (p.startAt === null) return null;
  const s = Date.parse(p.startAt);
  if (!Number.isFinite(s)) return null;
  const end = p.endAt !== null ? Date.parse(p.endAt) : null;
  const guess = end === null && p.durationMinutes === null;
  const e = end !== null && Number.isFinite(end) ? end : s + (p.durationMinutes ?? UNKNOWN_PLAN_MINUTES) * MIN;
  const stay = e - s >= STAY_MIN_HOURS * 3_600_000;
  return { s, e: Math.max(s, e), place: point(p.place), buffer: p.booked ? BUFFERS.booked : BUFFERS.fixed, guess, stay };
};

const CONTROL = /[\u0000-\u001f\u007f-\u009f]/;
const cut = (s: string, max: number) => [...s].slice(0, max).join("");

/** The scheduler. See the file header; rows are in the candidates' order, at most MAX_CANDIDATES. */
export function schedule(input: RunInput, resolved: Resolved): DraftRow[] {
  const { snapshot, scope, preferences: prefs } = input;
  const nodes = new Map<string, SnapshotNode>(snapshot.nodes.map(n => [n.id, n]));
  const fallbackLeg = legTransport(prefs);
  const planItems = snapshot.plans.map(p => ({ plan: p, item: busyOf(p) }));
  const fixed: Item[] = planItems.flatMap(x => x.item && !x.item.stay ? [x.item] : []);
  const stays = planItems.flatMap(x => x.item?.stay ? [{ plan: x.plan, item: x.item }] : []);
  const stayPlans = new Set(stays.map(x => x.plan));
  // Each plan's stop, normalised name and place, read once: every candidate's duplicate check scans them.
  const planKeys = snapshot.plans.map(x => ({ list: x.listId, name: normalizeName(x.name), place: point(x.place) }));
  const placed: Item[] = [];
  /** Drafts and timed plans on each stop-day, and walking minutes spent. */
  const used = new Map<string, number>();
  const walked = new Map<string, number>();
  const rows: DraftRow[] = [];
  const taken: { name: string; list: string; place: LatLng | null; mapsId: string | null }[] = [];
  const pace = PACE_PER_DAY[prefs.pace];

  /** The first slot for [c] on [day] of its stop, or null. */
  const place = (c: Candidate, p: DraftPlace, node: SnapshotNode, zone: string, day: string, duration: number) => {
    const key = `${c.listId}|${day}`;
    const target = point(p)!;
    const ws = localInstant(day, prefs.startHour * 60, zone);
    const we = localInstant(day, prefs.endHour * 60, zone);
    if (we <= ws) return null;
    const dayStart = localInstant(day, 0, zone);
    const dayEnd = localInstant(addDays(day, 1), 0, zone);
    const base = point(stays.find(x => x.plan.listId === c.listId && x.item.s < dayEnd && x.item.e > dayStart && x.item.place)?.item.place)
      ?? point(node.place);
    // Only what can touch this local day (F1 review M2: the slot scans below are bounded by the day's items, not the
    // trip's): an item that ends two hours before it or starts two hours after it can't overlap a slot inside it, keep
    // a buffer from one (at most 45 minutes and the shortest leg), or be its neighbour.
    const all = [...fixed, ...placed].filter(i => i.e > dayStart - DAY_MARGIN && i.s < dayEnd + DAY_MARGIN).sort((a, b) => a.s - b.s || a.e - b.e);
    const meals = prefs.needs.meals && c.category !== "food" ? MEAL_WINDOWS.map(([a, b]) => [localInstant(day, a, zone), localInstant(day, b, zone)]) : [];
    const walkLeft = prefs.maxWalkMinutes - (walked.get(key) ?? 0);
    const step = BUFFERS.step * MIN;
    for (let t = ws; t + duration * MIN <= we; t += step) {
      const end = t + duration * MIN;
      if (all.some(i => i.e > i.s && i.s < end && i.e > t)) continue; // a plan with no length blocks nothing, as in SQL
      if (meals.some(([a, b]) => a < end && b > t)) continue;
      // Every item keeps its buffer and the shortest leg from the draft, not only the nearest (plans that overlap each other).
      if (all.some(i => (i.e <= t && t - i.e < (i.buffer + MIN_LEG_MINUTES) * MIN) || (i.s >= end && i.s - end < (i.buffer + MIN_LEG_MINUTES) * MIN))) continue;
      // The neighbours: the latest-ending item before and the earliest-starting item after, within this local day; else the base.
      let prev: Item | null = null;
      let next: Item | null = null;
      for (const i of all) {
        if (i.e <= t && i.e >= dayStart && (prev === null || i.e > prev.e)) prev = i;
        if (i.s >= end && i.s < dayEnd && (next === null || i.s < next.s)) next = i;
      }
      const inLeg = leg(resolved.routes, prefs.transport, prev ? prev.place : base, target, walkLeft);
      if (!inLeg) continue;
      const outLeg = leg(resolved.routes, prefs.transport, target, next ? next.place : base, walkLeft - inLeg.walk);
      if (!outLeg) continue;
      const gapIn = inLeg.minutes + inLeg.extra + (prev ? prev.buffer : 0);
      const gapOut = outLeg.minutes + outLeg.extra + (next ? next.buffer : 0);
      if (t < (prev ? prev.e : ws) + gapIn * MIN) continue;
      if (end + gapOut * MIN > (next ? next.s : we)) continue;
      const guess = Boolean(prev?.guess || next?.guess);
      return { t, end, inLeg, walk: inLeg.walk + outLeg.walk, routed: inLeg.routed && outLeg.routed, guess,
        item: { s: t, e: end, place: target, buffer: BUFFERS.rest, guess: false } as Item };
    }
    return null;
  };

  for (let i = 0; i < resolved.candidates.length && rows.length < MAX_CANDIDATES; i++) {
    const c = resolved.candidates[i];
    const node = nodes.get(c.listId);
    if (!node || !scope.listIds.includes(c.listId) || !validZone(node.zone)) continue;
    const zone = node.zone;
    if (c.name.length === 0 || [...c.name].length > 200 || CONTROL.test(c.name)) continue;
    const p = resolved.places[i] ?? null;
    const target = point(p);
    const norm = normalizeName(c.name);

    // Duplicates: a plan or an earlier draft with the same name on the stop, the same place, or the same Apple place.
    const duplicate = planKeys.some(x => (x.list === c.listId && x.name === norm) || near(target, x.place))
      || taken.some(x => (x.list === c.listId && x.name === norm) || near(target, x.place) || (p?.mapsId != null && p.mapsId === x.mapsId));
    if (duplicate) continue;
    taken.push({ name: norm, list: c.listId, place: target, mapsId: p?.mapsId ?? null });

    const idea = (): DraftRow => ({ listId: c.listId, name: c.name, category: c.category, zone, reason: cut(c.reason, 500), ...fallbackLeg,
      validation: "needs_checking", dayDate: null, startAt: null, endAt: null, place: p, travelMinutes: null, routeSource: null, routeCheckedAt: null });

    if (!p || !target) { rows.push(idea()); continue; }
    const known = Number.isInteger(c.durationMinutes) && c.durationMinutes >= 1 && c.durationMinutes <= 480;
    const duration = known ? c.durationMinutes : UNKNOWN_PLAN_MINUTES;
    const days = scope.days.filter(d => node.startDate !== null && node.endDate !== null && d >= node.startDate && d <= node.endDate).sort();
    let row: DraftRow | null = null;
    for (const day of days) {
      const key = `${c.listId}|${day}`;
      if (!used.has(key)) {
        const dayStart = localInstant(day, 0, zone);
        const dayEnd = localInstant(addDays(day, 1), 0, zone);
        used.set(key, snapshot.plans.filter(x => x.listId === c.listId && x.startAt !== null && !stayPlans.has(x)
          && Date.parse(x.startAt) >= dayStart && Date.parse(x.startAt) < dayEnd).length);
      }
      if ((used.get(key) ?? 0) >= pace) continue;
      const slot = place(c, p, node, zone, day, duration);
      if (!slot) continue;
      used.set(key, (used.get(key) ?? 0) + 1);
      walked.set(key, (walked.get(key) ?? 0) + slot.walk);
      placed.push(slot.item);
      const uncertain = !known || !slot.routed || slot.guess;
      row = { listId: c.listId, name: c.name, category: c.category, zone, reason: cut(c.reason, 500), travelMode: slot.inLeg.mode, transport: slot.inLeg.transport,
      validation: uncertain ? "needs_checking" : "current", dayDate: day, startAt: iso(slot.t), endAt: iso(slot.end), place: p,
      travelMinutes: Math.min(600, slot.inLeg.minutes), routeSource: slot.inLeg.routed ? "apple" : null,
      routeCheckedAt: slot.inLeg.routed ? resolved.checkedAt : null };
      break;
    }
    rows.push(row ?? idea());
  }
  return rows;
}

/** B5a's planner: no Apple yet, so no place is found and every candidate is an Idea needing checking; B5b's `resolve`
 *  fills `places`, `routes` and `checkedAt` and the same `schedule` places them. */
export const scheduledPlanner: Planner<Resolved> = {
  resolve: async (_input, candidates) => ({
    resolved: { candidates, places: candidates.map(() => null), routes: {}, checkedAt: null }, appleCalls: 0,
  }),
  schedule,
};
