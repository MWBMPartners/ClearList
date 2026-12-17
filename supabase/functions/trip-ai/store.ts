/** The trip-ai function's database: one method per service function of 20261216150000_trip_ai (API_CONTRACT §2.16),
 *  through the service client index.ts adapts. No SDK imports, so tests run it against PGlite. Every SQL refusal
 *  carries the Edge function's error code in `hint` and its extras as JSON in `details`: storeError turns them into
 *  TripAIErrors, and anything else into a plain error (a 500). */

import { jwtUser, type ServiceClient } from "../_shared/auth.ts";
import { isObject } from "../_shared/json.ts";
import type { DecisionDraft } from "./decide.ts";
import { isRefusal, TripAIError } from "./errors.ts";
import type {
  AcceptItem, Changes, DraftRow, PlacementChecks, Preferences, RunErrorCode, RunJson, Scope, Snapshot, Stage, State, Usage,
} from "./types.ts";

/** prepare's answer: the trip's mode, the snapshot a stage works from, its hash, the nodes without days, and whether
 *  the actor's consent holds now (a decision asks Apple about the trip's places only then). */
export interface Prepared {
  mode: "shared" | "local";
  snapshot: Snapshot;
  hash: string;
  incomplete: string[];
  consent: boolean;
}

/** begin's answer: charged and generating, or why not. */
export interface BeginResult {
  allowed: boolean;
  reason: "running" | "ready" | "run_active" | "consent_required" | "generation_unavailable" | "rate_limited" | "budget_exhausted" | null;
  retryAfter: number | null;
  run: RunJson | null;
}

export interface PublishResult {
  ok: boolean;
  /** Why not: trip_changed (the run goes on), or the code the run was ended with. */
  code: string | null;
  suggestionIds: string[];
}

export interface AcceptResult {
  state: State;
  acceptedItemIds: Record<string, string>;
}

/** The service functions the handler and the pipeline call; [actor] is the account the request authenticated as. */
export interface TripAIStore {
  user(jwt: string): Promise<{ id: string } | null>;
  state(actor: string, trip: string): Promise<State>;
  prepare(actor: string, trip: string, local: Snapshot | null): Promise<Prepared>;
  openRun(actor: string, trip: string, consent: "once" | "always"): Promise<State>;
  setScope(actor: string, trip: string, run: string, scope: Scope, local: Snapshot | null): Promise<State>;
  begin(actor: string, trip: string, run: string, preferences: Preferences, replace: string[], hash: string): Promise<BeginResult>;
  checkpoint(run: string, stage: Stage): Promise<{ ok: boolean; code: string | null }>;
  publish(run: string, hash: string, rows: DraftRow[], usage: Usage): Promise<PublishResult>;
  fail(run: string, code: RunErrorCode, usage: Usage | null): Promise<boolean>;
  cancel(actor: string, trip: string, run: string): Promise<State>;
  /** The drafts [ids] as the actor may decide them (clearlist_trip_ai_drafts), by id. */
  drafts(actor: string, trip: string, ids: string[]): Promise<Map<string, DecisionDraft>>;
  accept(actor: string, trip: string, items: AcceptItem[], hash: string, local: Snapshot | null): Promise<AcceptResult>;
  edit(actor: string, trip: string, suggestion: string, revision: number, changes: Changes, checks: PlacementChecks | null,
    hash: string, local: Snapshot | null): Promise<State>;
}

/** A refusal SQL raised that isn't one of the Edge function's codes (publish's invalid_rows and too_many): the
 *  pipeline turns it into a run error. */
export class StoreRefusal extends Error {
  hint: string;
  constructor(hint: string) {
    super("Trip AI store refusal");
    this.name = "StoreRefusal";
    this.hint = hint;
  }
}

const REASONS = new Set(["shape", "unknown_stop", "day_outside"]);
const CONFLICTS = new Set(["overlap", "travel", "outside_stop", "stop_gone", "revision_changed", "not_suggested"]);
const seconds = (v: unknown): number | null => typeof v === "number" && Number.isSafeInteger(v) && v > 0 ? v : null;
const strings = (v: unknown): string[] | null => Array.isArray(v) && v.every(x => typeof x === "string") ? v as string[] : null;

/** A failed RPC's error (PostgREST's {code, message, details, hint}) as what the handler answers or the pipeline
 *  records. Only the hint and the extras in details are read: never the message. */
export function storeError(e: unknown): Error {
  const hint = isObject(e) && typeof e.hint === "string" ? e.hint : null;
  if (!hint) return new Error("Trip AI store call failed");
  let details: Record<string, unknown> = {};
  if (isObject(e) && typeof e.details === "string") {
    try {
      const parsed: unknown = JSON.parse(e.details);
      if (isObject(parsed)) details = parsed;
    } catch { /* no extras */ }
  }
  if (!isRefusal(hint)) return new StoreRefusal(hint);
  switch (hint) {
    case "scope_invalid":
      return new TripAIError(hint, { reason: typeof details.reason === "string" && REASONS.has(details.reason) ? details.reason : "shape" });
    case "trip_incomplete":
      return new TripAIError(hint, { listIds: strings(details.listIds) ?? [] });
    case "rate_limited":
    case "budget_exhausted":
    case "generation_unavailable":
      return new TripAIError(hint, { retryAfter: seconds(details.retryAfter) ?? 3600 });
    case "conflict": {
      const conflicts: { suggestionId: string; reason: string }[] = [];
      for (const c of Array.isArray(details.conflicts) ? details.conflicts : []) {
        if (isObject(c) && typeof c.suggestionId === "string" && typeof c.reason === "string" && CONFLICTS.has(c.reason)) {
          conflicts.push({ suggestionId: c.suggestionId, reason: c.reason });
        }
      }
      return new TripAIError(hint, { conflicts });
    }
    default:
      return new TripAIError(hint);
  }
}

/** The state object, checked for the keys the function relies on. */
function state(data: unknown): State {
  if (!isObject(data) || typeof data.tripId !== "string" || (data.mode !== "shared" && data.mode !== "local") || !("run" in data)) {
    throw new Error("Invalid trip AI state");
  }
  return data as State;
}

const MODES = new Set(["walk", "drive", "transit"]);
const TRANSPORTS = new Set(["walk", "car", "taxi", "transit"]);
const textOrNull = (v: unknown) => v === null || typeof v === "string";

/** clearlist_trip_ai_drafts' answer, checked for the fields the decision reads. */
function decisionDrafts(data: unknown): Map<string, DecisionDraft> {
  if (!Array.isArray(data)) throw new Error("Invalid trip AI drafts");
  const out = new Map<string, DecisionDraft>();
  for (const d of data) {
    if (!isObject(d) || typeof d.id !== "string" || typeof d.revision !== "number" || typeof d.status !== "string" || typeof d.listId !== "string"
      || !textOrNull(d.dayDate) || !textOrNull(d.startAt) || !textOrNull(d.endAt) || !(d.place === null || isObject(d.place))
      || !MODES.has(d.travelMode as string) || !TRANSPORTS.has(d.transport as string)) throw new Error("Invalid trip AI drafts");
    out.set(d.id, d as unknown as DecisionDraft);
  }
  return out;
}

const runJson = (v: unknown): RunJson | null => isObject(v) && typeof v.id === "string" && typeof v.status === "string" ? v as unknown as RunJson : null;

export function supabaseTripAIStore(client: ServiceClient): TripAIStore {
  const call = async (fn: string, args: Record<string, unknown>): Promise<unknown> => {
    const { data, error } = await client.rpc(fn, args);
    if (error) throw storeError(error);
    return data;
  };
  return {
    user: jwt => jwtUser(client, jwt),
    async state(actor, trip) {
      return state(await call("clearlist_trip_ai_state_for", { p_user: actor, p_trip: trip }));
    },
    async prepare(actor, trip, local) {
      const p = await call("clearlist_trip_ai_prepare", { p_actor: actor, p_trip: trip, p_local: local });
      if (!isObject(p) || (p.mode !== "shared" && p.mode !== "local") || !isObject(p.snapshot) || typeof p.hash !== "string") {
        throw new Error("Invalid trip AI snapshot");
      }
      return { mode: p.mode, snapshot: p.snapshot as unknown as Snapshot, hash: p.hash, incomplete: strings(p.incomplete) ?? [],
        consent: p.consent === true };
    },
    async openRun(actor, trip, consent) {
      return state(await call("clearlist_trip_ai_open_run", { p_actor: actor, p_trip: trip, p_consent: consent }));
    },
    async setScope(actor, trip, run, scope, local) {
      return state(await call("clearlist_trip_ai_set_scope", { p_actor: actor, p_trip: trip, p_run: run, p_scope: scope, p_local: local }));
    },
    async begin(actor, trip, run, preferences, replace, hash) {
      const b = await call("clearlist_trip_ai_begin", { p_actor: actor, p_trip: trip, p_run: run, p_preferences: preferences,
        p_replace: replace, p_snapshot_hash: hash });
      if (!isObject(b) || typeof b.allowed !== "boolean") throw new Error("Invalid trip AI begin");
      return { allowed: b.allowed, reason: (typeof b.reason === "string" ? b.reason : null) as BeginResult["reason"],
        retryAfter: seconds(b.retry_after), run: runJson(b.run) };
    },
    async checkpoint(run, stage) {
      const c = await call("clearlist_trip_ai_checkpoint", { p_run: run, p_stage: stage });
      if (!isObject(c) || typeof c.ok !== "boolean") throw new Error("Invalid trip AI checkpoint");
      return { ok: c.ok, code: typeof c.code === "string" ? c.code : null };
    },
    async publish(run, hash, rows, usage) {
      const p = await call("clearlist_trip_ai_publish", { p_run: run, p_snapshot_hash: hash, p_rows: rows, p_usage: usage });
      if (!isObject(p) || typeof p.ok !== "boolean") throw new Error("Invalid trip AI publication");
      return { ok: p.ok, code: typeof p.code === "string" ? p.code : null, suggestionIds: strings(p.suggestionIds) ?? [] };
    },
    async fail(run, code, usage) {
      return await call("clearlist_trip_ai_fail", { p_run: run, p_code: code, p_usage: usage }) === true;
    },
    async cancel(actor, trip, run) {
      return state(await call("clearlist_trip_ai_cancel", { p_actor: actor, p_trip: trip, p_run: run }));
    },
    async drafts(actor, trip, ids) {
      return decisionDrafts(await call("clearlist_trip_ai_drafts", { p_actor: actor, p_trip: trip, p_ids: ids }));
    },
    async accept(actor, trip, items, hash, local) {
      const a = await call("clearlist_trip_ai_accept", { p_actor: actor, p_trip: trip, p_items: items, p_snapshot_hash: hash, p_local: local });
      if (!isObject(a) || !isObject(a.acceptedItemIds)) throw new Error("Invalid trip AI accept");
      return { state: state(a.state), acceptedItemIds: a.acceptedItemIds as Record<string, string> };
    },
    async edit(actor, trip, suggestion, revision, changes, checks, hash, local) {
      return state(await call("clearlist_trip_ai_edit", { p_actor: actor, p_trip: trip, p_suggestion: suggestion, p_revision: revision,
        p_changes: changes, p_checks: checks, p_snapshot_hash: hash, p_local: local }));
    },
  };
}
