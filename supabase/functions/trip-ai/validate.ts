/** Strict validation of every trip-ai request (API_CONTRACT §3.30), before anything is read or charged: unknown keys
 *  anywhere are refused, ids are lowercase, times whole-second UTC `Z`, days real `YYYY-MM-DD`. Each refusal is a
 *  TripAIError with its code (invalid_request, invalid_snapshot, snapshot_not_allowed, invalid_preferences,
 *  scope_invalid). Nothing here reads the database. */

import { epochDay, isObject } from "../_shared/json.ts";
import { TripAIError } from "./errors.ts";
import { incoming } from "./sanitize.ts";
import {
  ACCEPT_BATCH_MAX, AVOID, BUDGETS, INTERESTS, MAX_DEPTH, MAX_RUN_DAYS, MAX_RUN_NODES, MAX_SNAPSHOT_NODES, MAX_SNAPSHOT_PLANS, PACES,
  REPLACE_MAX, TRANSPORT,
} from "./limits.ts";
import type {
  AcceptItem, Changes, Preferences, Scope, Snapshot, SnapshotNode, SnapshotPlace, SnapshotPlan, TravelMode,
} from "./types.ts";

export type TripAIRequest =
  | { op: "consent"; tripId: string; mode: "once" | "always" }
  | { op: "questions"; tripId: string; runId: string; scope: Scope; localSnapshot: Snapshot | null }
  | { op: "generate"; tripId: string; runId: string; preferences: Preferences; replaceIds: string[]; localSnapshot: Snapshot | null }
  | { op: "cancel"; tripId: string; runId: string }
  | { op: "accept"; tripId: string; items: AcceptItem[]; acknowledgeChecks: boolean; localSnapshot: Snapshot | null }
  | { op: "edit"; tripId: string; suggestionId: string; revision: number; changes: Changes; acknowledgeChecks: boolean;
    localSnapshot: Snapshot | null };

export type Op = TripAIRequest["op"];

/** Each op's fields besides op and tripId, and whether it may carry a local trip's snapshot. */
const SHAPES: Record<Op, { required: string[]; optional: string[]; snapshot: boolean }> = {
  consent: { required: ["mode"], optional: [], snapshot: false },
  questions: { required: ["runId", "scope"], optional: [], snapshot: true },
  generate: { required: ["runId", "preferences"], optional: ["replaceIds"], snapshot: true },
  cancel: { required: ["runId"], optional: [], snapshot: false },
  accept: { required: ["items"], optional: ["acknowledgeChecks"], snapshot: true },
  edit: { required: ["suggestionId", "revision", "changes"], optional: ["acknowledgeChecks"], snapshot: true },
};

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const INSTANT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/;
const ZONE = /^[A-Za-z][A-Za-z0-9_+-]*(\/[A-Za-z0-9_+-]+){0,2}$/;
const CONTROL = /[\u0000-\u001f\u007f-\u009f]/;
const MODES: readonly TravelMode[] = ["walk", "drive", "transit"];
const HOUR_MS = 3_600_000;

const invalid = () => new TripAIError("invalid_request");
const badSnapshot = () => new TripAIError("invalid_snapshot");

/** A lowercase UUID. */
export const uuid = (v: unknown): v is string => typeof v === "string" && UUID.test(v);
/** A real calendar day, YYYY-MM-DD. */
export const day = (v: unknown): v is string => epochDay(v) !== null;
/** A whole-second UTC instant, YYYY-MM-DDTHH:MM:SSZ, that exists. */
export const instantZ = (v: unknown): v is string =>
  typeof v === "string" && INSTANT.test(v) && Number.isFinite(Date.parse(v)) && new Date(Date.parse(v)).toISOString().slice(0, 19) + "Z" === v;
/** A time zone name (never an offset) this runtime knows. */
export function zoneName(v: unknown): v is string {
  if (typeof v !== "string" || v.length > 64 || !ZONE.test(v)) return false;
  try {
    new Intl.DateTimeFormat("en", { timeZone: v });
    return true;
  } catch {
    return false;
  }
}
const scalars = (s: string) => Array.from(s).length;
/** A string of [min]-[max] Unicode scalars. */
const text = (v: unknown, min: number, max: number): v is string => typeof v === "string" && scalars(v) >= min && scalars(v) <= max;
const int = (v: unknown, min: number, max: number): v is number => typeof v === "number" && Number.isInteger(v) && v >= min && v <= max;
const real = (v: unknown, min: number, max: number): v is number => typeof v === "number" && Number.isFinite(v) && v >= min && v <= max;
const has = (o: Record<string, unknown>, k: string) => Object.hasOwn(o, k);
/** [o] has every one of [required] and nothing outside [required] and [optional]. */
const exactly = (o: Record<string, unknown>, required: string[], optional: string[] = []) =>
  required.every(k => has(o, k)) && Object.keys(o).every(k => required.includes(k) || optional.includes(k));
/** Distinct members of [allowed], [min]-[max] of them, returned in [allowed]'s order; null otherwise. */
function choices<T extends string>(v: unknown, allowed: readonly T[], min: number, max: number): T[] | null {
  if (!Array.isArray(v) || v.length < min || v.length > max || new Set(v).size !== v.length) return null;
  if (!v.every(x => typeof x === "string" && (allowed as readonly string[]).includes(x))) return null;
  return allowed.filter(a => v.includes(a));
}

/** The request, or the refusal (a TripAIError) it earns. Checks, in order: op, the snapshot on ops that refuse it,
 *  the keys, tripId, the op's fields, then the snapshot. */
export function parseRequest(body: Record<string, unknown>): TripAIRequest {
  const op = body.op;
  if (typeof op !== "string" || !has(SHAPES, op)) throw invalid();
  const shape = SHAPES[op as Op];
  if (!shape.snapshot && has(body, "localSnapshot")) throw new TripAIError("snapshot_not_allowed");
  if (!exactly(body, ["op", "tripId", ...shape.required], [...shape.optional, ...(shape.snapshot ? ["localSnapshot"] : [])])) throw invalid();
  const tripId = body.tripId;
  if (!uuid(tripId)) throw invalid();
  const snapshot = () => body.localSnapshot === undefined || body.localSnapshot === null ? null : localSnapshot(body.localSnapshot, tripId);
  const runId = () => {
    if (!uuid(body.runId)) throw invalid();
    return body.runId;
  };
  const acknowledge = () => {
    const v = body.acknowledgeChecks ?? false;
    if (typeof v !== "boolean") throw invalid();
    return v;
  };
  switch (op as Op) {
    case "consent":
      if (body.mode !== "once" && body.mode !== "always") throw invalid();
      return { op: "consent", tripId, mode: body.mode };
    case "questions": {
      const run = runId();
      return { op: "questions", tripId, runId: run, scope: scopeOf(body.scope), localSnapshot: snapshot() };
    }
    case "generate": {
      const run = runId();
      const preferences = preferencesOf(body.preferences);
      const replace = body.replaceIds ?? [];
      if (!Array.isArray(replace) || replace.length > REPLACE_MAX || !replace.every(uuid) || new Set(replace).size !== replace.length) {
        throw invalid();
      }
      return { op: "generate", tripId, runId: run, preferences, replaceIds: [...replace].sort(), localSnapshot: snapshot() };
    }
    case "cancel":
      return { op: "cancel", tripId, runId: runId() };
    case "accept": {
      const items = itemsOf(body.items);
      return { op: "accept", tripId, items, acknowledgeChecks: acknowledge(), localSnapshot: snapshot() };
    }
    case "edit": {
      if (!uuid(body.suggestionId) || !int(body.revision, 1, 1000)) throw invalid();
      const changes = changesOf(body.changes);
      return { op: "edit", tripId, suggestionId: body.suggestionId, revision: body.revision, changes, acknowledgeChecks: acknowledge(),
        localSnapshot: snapshot() };
    }
  }
}

/** questions' scope: exactly {listIds: 1-10 distinct ids, days: 1-7 distinct days}, sorted; else scope_invalid
 *  with reason shape (SQL checks the stops and days against the trip). */
export function scopeOf(v: unknown): Scope {
  const bad = () => new TripAIError("scope_invalid", { reason: "shape" });
  if (!isObject(v) || !exactly(v, ["listIds", "days"])) throw bad();
  const { listIds, days } = v;
  if (!Array.isArray(listIds) || listIds.length < 1 || listIds.length > MAX_RUN_NODES || !listIds.every(uuid)
    || new Set(listIds).size !== listIds.length) throw bad();
  if (!Array.isArray(days) || days.length < 1 || days.length > MAX_RUN_DAYS || !days.every(day) || new Set(days).size !== days.length) {
    throw bad();
  }
  return { listIds: [...listIds].sort(), days: [...days].sort() };
}

/** generate's preferences, every key required; else invalid_preferences. Lists come back in taxonomy order. */
export function preferencesOf(v: unknown): Preferences {
  const bad = () => new TripAIError("invalid_preferences");
  if (!isObject(v) || !exactly(v, ["interests", "transport", "pace", "budget", "startHour", "endHour", "maxWalkMinutes", "avoid", "needs"])) {
    throw bad();
  }
  const interests = choices(v.interests, INTERESTS, 1, INTERESTS.length);
  const transport = choices(v.transport, TRANSPORT, 1, TRANSPORT.length);
  const avoid = choices(v.avoid, AVOID, 0, AVOID.length);
  const pace = PACES.find(p => p === v.pace);
  const budget = BUDGETS.find(b => b === v.budget);
  if (!interests || !transport || !avoid || !pace || !budget) throw bad();
  if (!int(v.startHour, 6, 20) || !int(v.endHour, v.startHour + 2, 23)) throw bad();
  if (!int(v.maxWalkMinutes, 0, 240) || v.maxWalkMinutes % 15 !== 0) throw bad();
  const needs = v.needs;
  if (!isObject(needs) || !exactly(needs, ["children", "stepFree", "meals"])
    || typeof needs.children !== "boolean" || typeof needs.stepFree !== "boolean" || typeof needs.meals !== "boolean") throw bad();
  return { interests, transport, pace, budget, startHour: v.startHour, endHour: v.endHour, maxWalkMinutes: v.maxWalkMinutes, avoid,
    needs: { children: needs.children, stepFree: needs.stepFree, meals: needs.meals } };
}

/** accept's items: 1-24 exactly {suggestionId, revision}, no repeated id, in the request's order. */
export function itemsOf(v: unknown): AcceptItem[] {
  if (!Array.isArray(v) || v.length < 1 || v.length > ACCEPT_BATCH_MAX) throw invalid();
  const items = v.map(i => {
    if (!isObject(i) || !exactly(i, ["suggestionId", "revision"]) || !uuid(i.suggestionId) || !int(i.revision, 1, 1000)) throw invalid();
    return { suggestionId: i.suggestionId, revision: i.revision };
  });
  if (new Set(items.map(i => i.suggestionId)).size !== items.length) throw invalid();
  return items;
}

/** edit's changes: a non-empty object of name (plain text, cleaned as the model's names are), listId, travelMode and
 *  the time group (dayDate, startAt, endAt: all three or none; times both or neither, end after start, at most 8
 *  hours, a timed draft has a day). */
export function changesOf(v: unknown): Changes {
  if (!isObject(v) || Object.keys(v).length === 0 || !exactly(v, [], ["name", "listId", "travelMode", "dayDate", "startAt", "endAt"])) {
    throw invalid();
  }
  const out: Changes = {};
  if (has(v, "name")) {
    // No control character, as before; then the model text's rules (F1 review L8; sanitize.ts `incoming`): plain
    // text, so no link, e-mail address, phone or card number, id or markup; bidi and zero-width characters removed;
    // 1-200 code points after that.
    const name = text(v.name, 1, 200) && !CONTROL.test(v.name) ? incoming(v.name, 1, 200) : null;
    if (name === null) throw invalid();
    out.name = name;
  }
  if (has(v, "listId")) {
    if (!uuid(v.listId)) throw invalid();
    out.listId = v.listId;
  }
  if (has(v, "travelMode")) {
    const mode = MODES.find(m => m === v.travelMode);
    if (!mode) throw invalid();
    out.travelMode = mode;
  }
  const group = ["dayDate", "startAt", "endAt"].filter(k => has(v, k)).length;
  if (group === 3) {
    const { dayDate, startAt, endAt } = v;
    if ((dayDate !== null && !day(dayDate)) || (startAt !== null && !instantZ(startAt)) || (endAt !== null && !instantZ(endAt))) throw invalid();
    if ((startAt === null) !== (endAt === null)) throw invalid();
    if (startAt !== null && endAt !== null) {
      const span = Date.parse(endAt) - Date.parse(startAt);
      if (dayDate === null || span <= 0 || span > 8 * HOUR_MS) throw invalid();
    }
    out.dayDate = dayDate;
    out.startAt = startAt;
    out.endAt = endAt;
  } else if (group !== 0) {
    throw invalid();
  }
  return out;
}

function placeOf(v: unknown): SnapshotPlace {
  if (!isObject(v) || !exactly(v, ["name", "address", "lat", "lng", "tz"])) throw badSnapshot();
  if (!text(v.name, 1, 200) || (v.address !== null && !text(v.address, 1, 500)) || !real(v.lat, -90, 90) || !real(v.lng, -180, 180)
    || (v.tz !== null && !zoneName(v.tz))) throw badSnapshot();
  return { name: v.name, address: v.address, lat: v.lat, lng: v.lng, tz: v.tz };
}

function nodeOf(v: unknown): SnapshotNode {
  if (!isObject(v) || !exactly(v, ["id", "parentId", "name", "zone", "startDate", "endDate", "place"])) throw badSnapshot();
  const { id, parentId, name, zone, startDate, endDate } = v;
  if (!uuid(id) || (parentId !== null && !uuid(parentId)) || !text(name, 0, 200) || (zone !== null && !zoneName(zone))) throw badSnapshot();
  // Days come in pairs, only with a zone, in order.
  if ((startDate === null) !== (endDate === null)) throw badSnapshot();
  if (startDate !== null && (zone === null || !day(startDate) || !day(endDate) || endDate < startDate)) throw badSnapshot();
  return { id, parentId, name, zone, startDate, endDate: endDate as string | null, place: v.place === null ? null : placeOf(v.place) };
}

function planOf(v: unknown): SnapshotPlan {
  if (!isObject(v) || !exactly(v, ["id", "listId", "name", "dayDate", "startAt", "endAt", "durationMinutes", "place", "travelMode", "booked"])) {
    throw badSnapshot();
  }
  const { id, listId, name, dayDate, startAt, endAt, durationMinutes, travelMode, booked } = v;
  if (!uuid(id) || !uuid(listId) || !text(name, 0, 1000) || (dayDate !== null && !day(dayDate)) || typeof booked !== "boolean") {
    throw badSnapshot();
  }
  if ((startAt !== null && !instantZ(startAt)) || (endAt !== null && !instantZ(endAt))) throw badSnapshot();
  // As the server keeps plans: an end only after a start (at most 7 days later), and then no duration.
  if (endAt !== null && (startAt === null || endAt < startAt || Date.parse(endAt) - Date.parse(startAt) > 7 * 24 * HOUR_MS
    || durationMinutes !== null)) throw badSnapshot();
  if (durationMinutes !== null && !int(durationMinutes, 1, 10080)) throw badSnapshot();
  const mode = travelMode === null ? null : MODES.find(m => m === travelMode);
  if (mode === undefined) throw badSnapshot();
  return { id, listId, name, dayDate, startAt, endAt, durationMinutes, place: v.place === null ? null : placeOf(v.place), travelMode: mode,
    booked };
}

/** A local trip's upload (API_CONTRACT §3.30's localSnapshot), held to the server's own snapshot rules: exactly the
 *  allowlisted keys; 1-50 nodes forming one tree whose root is [tripId], at most 3 deep (root, stop, sub-stop),
 *  with no cycle; each node's zone its own place's zone, else its parent's, else null, and days only with a zone;
 *  0-500 plans, each on a node of the upload. Returned in id order (as the server orders its own), so equal trips
 *  hash equally. Anything else is invalid_snapshot. Never stored. */
export function localSnapshot(v: unknown, tripId: string): Snapshot {
  if (!isObject(v) || !exactly(v, ["nodes", "plans"])) throw badSnapshot();
  const { nodes, plans } = v;
  if (!Array.isArray(nodes) || nodes.length < 1 || nodes.length > MAX_SNAPSHOT_NODES) throw badSnapshot();
  if (!Array.isArray(plans) || plans.length > MAX_SNAPSHOT_PLANS) throw badSnapshot();
  const byId = new Map<string, SnapshotNode>();
  for (const raw of nodes) {
    const node = nodeOf(raw);
    if (byId.has(node.id)) throw badSnapshot();
    byId.set(node.id, node);
  }
  const roots = [...byId.values()].filter(n => n.parentId === null);
  if (roots.length !== 1 || roots[0].id !== tripId) throw badSnapshot();
  // Each node's chain of parents reaches the root within the depth: no dangling parent, no cycle.
  const depth = (node: SnapshotNode): number => {
    let d = 1;
    for (let n = node; n.parentId !== null; d++) {
      const parent = byId.get(n.parentId);
      if (!parent || d >= MAX_DEPTH) throw badSnapshot();
      n = parent;
    }
    return d;
  };
  const ordered = [...byId.values()].map(n => [depth(n), n] as const).sort((a, b) => a[0] - b[0]).map(([, n]) => n);
  for (const n of ordered) {
    const inherited = n.parentId === null ? null : byId.get(n.parentId)!.zone;
    if (n.zone !== (n.place?.tz ?? inherited)) throw badSnapshot();
  }
  const planIds = new Set<string>();
  const planList = plans.map(raw => {
    const plan = planOf(raw);
    if (!byId.has(plan.listId) || planIds.has(plan.id)) throw badSnapshot();
    planIds.add(plan.id);
    return plan;
  });
  const byKey = <T extends { id: string }>(a: T, b: T) => a.id < b.id ? -1 : a.id > b.id ? 1 : 0;
  return { nodes: [...byId.values()].sort(byKey), plans: planList.sort(byKey) };
}
