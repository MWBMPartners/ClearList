/** The Edge side of accept and edit (design §6-§7, AI trips plan B5b). Before SQL commits a decision under the trip
 *  lock (clearlist_trip_ai_accept / _edit, which check the hard rules and the snapshot's hash again), each draft is
 *  checked here against the trip as it is now (prepare's snapshot), with the busy time, buffers and legs the
 *  scheduler uses (schedule.ts), so a draft that was fine when it was generated is checked again with its neighbours
 *  of today: after a plan was added or moved, a middle draft discarded, or only some of a day's drafts accepted.
 *
 *  - Hard rules, as SQL's clearlist_trip_ai_conflict (API_CONTRACT §2.16): `stop_gone`, `outside_stop`, `overlap`
 *    with a plan of the trip or with an earlier draft of the same request that passed; and `revision_changed`, then
 *    `not_suggested`. A draft already accepted at the revision seen is skipped: SQL answers its item id again.
 *  - Travel, for a timed draft: the leg from the plan or draft just before it on its stop's local day, and the leg to
 *    the one just after, at the draft's travel mode (plus parking for a car, pickup for a taxi), with the neighbour's
 *    buffer (15 minutes, 45 for a booked plan; an accepted draft counts as a plan), must fit the gaps, and every
 *    earlier and later item keeps at least its buffer and the shortest leg (5 minutes). A route Apple gave that doesn't
 *    fit is a `travel` conflict. A leg Apple couldn't give (a place missing at either end, no route, the budget or a
 *    breaker), a neighbour whose end is a guess (no end, no duration) and a timed draft without a place are
 *    unverified: the request answers `checks_required` unless the admin acknowledges it, and then only the shortest
 *    leg has to fit. The day's base (a hotel, the stop's place) has no time, so legs to and from it constrain nothing,
 *    and an Idea has no legs at all.
 *  Existing plans are never moved: a draft that doesn't fit is a conflict. Pure: Apple's routes come in [routes], and
 *  the legs they lack come back in `missing` for the caller to ask Apple for. */

import type { LegAsk } from "./apple.ts";
import { BUFFERS } from "./limits.ts";
import { addDays, busyOf, type LatLng, localDay, localInstant, MIN_LEG_MINUTES, offsetMinutes, type RouteTable, routeKey, validZone } from "./schedule.ts";
import type { Changes, Conflict, DraftPlace, PlacementChecks, Snapshot, SnapshotNode, Transport, TravelMode } from "./types.ts";

const MIN = 60_000;

/** A draft as the Edge function reads it before a decision (clearlist_trip_ai_drafts). */
export interface DecisionDraft {
  id: string;
  revision: number;
  status: string;
  listId: string;
  dayDate: string | null;
  startAt: string | null;
  endAt: string | null;
  place: DraftPlace | null;
  travelMode: TravelMode;
  transport: Transport;
}

/** A decision's checks: its conflicts (the request's order, one per draft), the drafts whose travel couldn't be
 *  verified, and the legs Apple wasn't asked for yet. */
export interface Verdict {
  conflicts: Conflict[];
  unverified: string[];
  missing: LegAsk[];
}

/** A stretch of the day that is taken: a plan, or a draft of the request that passed. */
interface Taken {
  s: number;
  e: number;
  place: LatLng | null;
  buffer: number;
  guess: boolean;
}

/** Where a draft goes: its stop, day, times (both or neither), place and way of travel. */
interface Placement {
  listId: string;
  dayDate: string | null;
  startAt: string | null;
  endAt: string | null;
  place: DraftPlace | null;
  travelMode: TravelMode;
  transport: Transport;
}

const point = (p: { lat: number; lng: number } | null | undefined): LatLng | null =>
  p && Number.isFinite(p.lat) && Number.isFinite(p.lng) ? { lat: p.lat, lng: p.lng } : null;

/** The hard rule a placement breaks, as clearlist_trip_ai_conflict reads it, or null. [taken]: the request's earlier
 *  timed drafts that passed. */
export function hardConflict(snapshot: Snapshot, p: Pick<Placement, "listId" | "dayDate" | "startAt" | "endAt">,
  taken: { s: number; e: number }[]): "stop_gone" | "outside_stop" | "overlap" | null {
  const node = snapshot.nodes.find(n => n.id === p.listId);
  if (!node) return "stop_gone";
  if (p.dayDate === null) return null;
  if (!validZone(node.zone) || node.startDate === null || node.endDate === null || p.dayDate < node.startDate || p.dayDate > node.endDate) {
    return "outside_stop";
  }
  if (p.startAt === null || p.endAt === null) return null;
  const s = Date.parse(p.startAt);
  const e = Date.parse(p.endAt);
  // Starts on its day and ends by the next local midnight (wall clock, as SQL's `AT TIME ZONE`).
  if (localDay(s, node.zone) !== p.dayDate || e + offsetMinutes(node.zone, e) * MIN > Date.parse(`${addDays(p.dayDate, 1)}T00:00:00Z`)) {
    return "outside_stop";
  }
  if (taken.some(t => t.s < e && t.e > s)) return "overlap";
  if (snapshot.plans.some(plan => {
    const b = busyOf(plan);
    return b !== null && !b.stay && b.e > b.s && b.s < e && b.e > s;
  })) return "overlap";
  return null;
}

/** The day's base: a stay of the stop covering the day with a place, else the stop's place (schedule.ts's rule). */
function dayBase(snapshot: Snapshot, node: SnapshotNode, dayStart: number, dayEnd: number): LatLng | null {
  for (const plan of snapshot.plans) {
    if (plan.listId !== node.id) continue;
    const b = busyOf(plan);
    if (b?.stay && b.s < dayEnd && b.e > dayStart && b.place) return b.place;
  }
  return point(node.place);
}

interface Travel {
  conflict: boolean;
  unverified: boolean;
  missing: LegAsk[];
  /** The leg into the draft (from the item before it, else from the day's base): Apple's minutes, or null. */
  inMinutes: number | null;
}

/** The travel around a timed placement that passed the hard rules (see the file header). [withBase] also asks for
 *  the leg from the day's base when nothing comes before it (an edit shows its travel time). */
function travel(snapshot: Snapshot, p: Placement, taken: Taken[], routes: RouteTable, withBase = false): Travel {
  const node = snapshot.nodes.find(n => n.id === p.listId)!;
  const zone = node.zone!;
  const day = p.dayDate!;
  const s = Date.parse(p.startAt!);
  const e = Date.parse(p.endAt!);
  const dayStart = localInstant(day, 0, zone);
  const dayEnd = localInstant(addDays(day, 1), 0, zone);
  const items: Taken[] = [...snapshot.plans.flatMap(plan => {
    const b = busyOf(plan);
    return b && !b.stay ? [b] : [];
  }), ...taken];
  let prev: Taken | null = null;
  let next: Taken | null = null;
  for (const i of items) {
    if (i.e <= s && i.e >= dayStart && (prev === null || i.e > prev.e)) prev = i;
    if (i.s >= e && i.s < dayEnd && (next === null || i.s < next.s)) next = i;
  }
  const target = point(p.place);
  const extra = p.travelMode === "drive" ? (p.transport === "taxi" ? BUFFERS.pickup : BUFFERS.parking) : 0;
  const missing: LegAsk[] = [];
  /** Apple's minutes for a leg (at least the shortest leg), or null when unknown; a leg not asked yet is missing. */
  const minutes = (a: LatLng | null, b: LatLng | null): number | null => {
    if (!a || !b) return null;
    const v = routes[routeKey(p.travelMode, a, b)];
    if (v === undefined) { missing.push({ mode: p.travelMode, from: a, to: b }); return null; }
    return typeof v === "number" && Number.isFinite(v) && v >= 0 ? Math.max(MIN_LEG_MINUTES, Math.ceil(v)) : null;
  };
  // Even the shortest leg doesn't fit: a conflict whatever Apple says, so Apple isn't asked.
  if (items.some(i => (i.e <= s && s - i.e < (i.buffer + MIN_LEG_MINUTES) * MIN) || (i.s >= e && i.s - e < (i.buffer + MIN_LEG_MINUTES) * MIN))
    || (prev && s - prev.e < (prev.buffer + MIN_LEG_MINUTES + extra) * MIN) || (next && next.s - e < (MIN_LEG_MINUTES + extra + next.buffer) * MIN)) {
    return { conflict: true, unverified: false, missing: [], inMinutes: null };
  }
  let conflict = false;
  let unverified = target === null;
  let inMinutes: number | null = null;
  if (prev) {
    inMinutes = minutes(prev.place, target);
    if (inMinutes !== null && s - prev.e < (prev.buffer + inMinutes + extra) * MIN) conflict = true;
    if (inMinutes === null || prev.guess) unverified = true;
  } else if (withBase) {
    inMinutes = minutes(dayBase(snapshot, node, dayStart, dayEnd), target);
  }
  if (next) {
    const out = minutes(target, next.place);
    if (out !== null && next.s - e < (out + extra + next.buffer) * MIN) conflict = true;
    if (out === null || next.guess) unverified = true;
  }
  return { conflict, unverified, missing, inMinutes };
}

const dedupe = (legs: LegAsk[]) => {
  const seen = new Set<string>();
  return legs.filter(l => {
    const k = routeKey(l.mode, l.from, l.to);
    return seen.has(k) ? false : (seen.add(k), true);
  });
};

/** Accept's checks of [items] (the request's order; [seen] the revision the admin saw) against [snapshot]. */
export function checkAccept(snapshot: Snapshot, items: { draft: DecisionDraft; seen: number }[], routes: RouteTable): Verdict {
  const conflicts: Conflict[] = [];
  const unverified: string[] = [];
  const missing: LegAsk[] = [];
  const taken: Taken[] = [];
  for (const { draft: d, seen } of items) {
    const refuse = (reason: Conflict["reason"]) => conflicts.push({ suggestionId: d.id, reason });
    if (d.revision !== seen) { refuse("revision_changed"); continue; }
    if (d.status === "accepted") continue;
    if (d.status !== "suggested") { refuse("not_suggested"); continue; }
    const hard = hardConflict(snapshot, d, taken);
    if (hard) { refuse(hard); continue; }
    if (d.startAt === null || d.endAt === null) continue;
    const t = travel(snapshot, d, taken, routes);
    missing.push(...t.missing);
    // A draft that doesn't fit blocks nothing after it (as SQL's batch).
    if (t.conflict) { refuse("travel"); continue; }
    if (t.unverified) unverified.push(d.id);
    taken.push({ s: Date.parse(d.startAt), e: Date.parse(d.endAt), place: point(d.place), buffer: BUFFERS.fixed, guess: false });
  }
  return { conflicts, unverified, missing: dedupe(missing) };
}

/** [d] with [changes] applied as clearlist_trip_ai_edit applies them: the transport follows the mode (walk, transit;
 *  drive keeps a car or a taxi, else a car). */
export function edited(d: DecisionDraft, changes: Changes): DecisionDraft {
  const out = { ...d };
  if (changes.listId !== undefined) out.listId = changes.listId;
  if (changes.travelMode !== undefined) {
    out.travelMode = changes.travelMode;
    out.transport = changes.travelMode === "drive" ? (d.transport === "car" || d.transport === "taxi" ? d.transport : "car") : changes.travelMode;
  }
  if (changes.dayDate !== undefined) {
    out.dayDate = changes.dayDate;
    out.startAt = changes.startAt ?? null;
    out.endAt = changes.endAt ?? null;
  }
  return out;
}

const instant = (v: string | null) => v === null ? null : Date.parse(v);

/** Whether an edit is material: its stop, day, times or mode actually change (a new revision); else name only. */
export function material(d: DecisionDraft, next: DecisionDraft): boolean {
  return d.listId !== next.listId || d.dayDate !== next.dayDate || instant(d.startAt) !== instant(next.startAt)
    || instant(d.endAt) !== instant(next.endAt) || d.travelMode !== next.travelMode;
}

/** Edit's checks of [d] seen at [seen] changed by [changes] against [snapshot], and what SQL stores about the new
 *  placement (`p_checks`): null for a name-only change or an untimed result (SQL then marks it needing checking with
 *  no route); for a timed one, `current` when nothing is unverified, else `needs_checking`, with the travel time into
 *  it (from the item before it, else from the day's base) when Apple gave it. [checkedAt]: now, whole-second `Z`. */
export function checkEdit(snapshot: Snapshot, d: DecisionDraft, seen: number, changes: Changes, routes: RouteTable, checkedAt: string):
  Verdict & { material: boolean; checks: PlacementChecks | null } {
  const next = edited(d, changes);
  const none = { conflicts: [], unverified: [], missing: [], checks: null };
  if (!material(d, next)) return { ...none, material: false };
  const refuse = (reason: Conflict["reason"]) => ({ ...none, material: true, conflicts: [{ suggestionId: d.id, reason }] });
  if (d.revision !== seen) return refuse("revision_changed");
  if (d.status !== "suggested") return refuse("not_suggested");
  const hard = hardConflict(snapshot, next, []);
  if (hard) return refuse(hard);
  if (next.startAt === null) return { ...none, material: true };
  const t = travel(snapshot, next, [], routes, true);
  if (t.conflict) return { ...refuse("travel"), missing: dedupe(t.missing) };
  return {
    conflicts: [], unverified: t.unverified ? [d.id] : [], missing: dedupe(t.missing), material: true,
    checks: { validation: t.unverified ? "needs_checking" : "current", travelMinutes: t.inMinutes === null ? null : Math.min(600, t.inMinutes),
      routeSource: t.inMinutes === null ? null : "apple", routeCheckedAt: t.inMinutes === null ? null : checkedAt },
  };
}
