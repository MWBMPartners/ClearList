/** A generation, run in the background after `generate` answered 202 (design §3.5, plan §2.2.6): the stages model →
 *  places → schedule → publish, each behind a checkpoint that rechecks the requester's account, admin rights, consent
 *  and cancellation (SQL ends the run itself when one fails), under one deadline. Any failure ends the run with its
 *  error code and refunds it; earlier drafts are never touched. Nothing from the trip, the model or Apple is logged.
 *
 *  The model stage is a Generator (anthropicGenerator in anthropic.ts, batch B4); places, routes and the schedule are a
 *  Planner (applePlanner in planner.ts, batch B5b: Apple and the scheduler; ideasOnlyPlanner here is the frame's test
 *  fixture). */

import { TripAIError } from "./errors.ts";
import { MAX_CANDIDATES, RUN_DEADLINE_MS } from "./limits.ts";
import { StoreRefusal, type TripAIStore } from "./store.ts";
import type { DraftRow, Interest, Preferences, RunErrorCode, Scope, Snapshot, Stage, Transport, TravelMode, Usage } from "./types.ts";

/** What a run works from. [snapshot] and [hash] are prepare's, taken just before begin charged the run; [local] is a
 *  local trip's validated upload (null on a shared trip), for preparing again. */
export interface RunInput {
  runId: string;
  actor: string;
  tripId: string;
  mode: "shared" | "local";
  snapshot: Snapshot;
  hash: string;
  scope: Scope;
  preferences: Preferences;
  replaceIds: string[];
  local: Snapshot | null;
}

/** One activity the model stage proposes, validated and cleaned: [listId] is a scope stop the Edge function resolved
 *  from the model's node index (never an id the model wrote); [query] is what to search Apple for near that stop. */
export interface Candidate {
  listId: string;
  name: string;
  query: string;
  category: Interest;
  durationMinutes: number;
  reason: string;
}

/** The model stage (B4). Throws a GenerationError with the run error code when it can't give candidates
 *  (provider_unavailable, provider_timeout, provider_refused, provider_truncated, invalid_provider_response). Must stop
 *  when [signal] aborts (the run's deadline). Its usage never holds content. */
export interface Generator {
  candidates(input: RunInput, signal: AbortSignal): Promise<{ candidates: Candidate[]; usage: Usage }>;
}

/** Places, routes and the schedule (B5b). resolve does the network work once (Apple calls, counted); schedule is
 *  pure, so a trip that changed during the run is rescheduled with the same resolved places and routes. */
export interface Planner<R = unknown> {
  resolve(input: RunInput, candidates: Candidate[], signal: AbortSignal): Promise<{ resolved: R; appleCalls: number }>;
  schedule(input: RunInput, resolved: R): DraftRow[];
}

/** Ends a run with [code]: thrown by a stage. [usage] is what the stage spent before it failed (a paid reply that was
 *  refused, cut short or unusable), recorded with the run; counts only. */
export class GenerationError extends Error {
  code: RunErrorCode;
  usage: Usage | null;
  constructor(code: RunErrorCode, usage: Usage | null = null) {
    super(code);
    this.name = "GenerationError";
    this.code = code;
    this.usage = usage;
  }
}

/** Every leg's way to travel from the chosen transport: a car is kept for the whole trip; else walking, then transit,
 *  then a taxi. */
export function legTransport(p: Preferences): { transport: Transport; travelMode: TravelMode } {
  const t: Transport = p.transport.includes("car") ? "car" : p.transport.includes("walk") ? "walk"
    : p.transport.includes("transit") ? "transit" : "taxi";
  return { transport: t, travelMode: t === "car" || t === "taxi" ? "drive" : t };
}

/** No Apple and no schedule: each candidate (at most MAX_CANDIDATES) becomes an Idea on its stop, in its stop's zone,
 *  needing checking. What the frame publishes until B5b's planner. */
export const ideasOnlyPlanner: Planner<Candidate[]> = {
  resolve: async (_input, candidates) => ({ resolved: candidates, appleCalls: 0 }),
  schedule(input, candidates) {
    const zones = new Map(input.snapshot.nodes.map(n => [n.id, n.zone]));
    const leg = legTransport(input.preferences);
    return candidates.slice(0, MAX_CANDIDATES).flatMap(c => {
      const zone = zones.get(c.listId);
      return zone ? [{ listId: c.listId, name: c.name, category: c.category, zone, reason: c.reason, ...leg, validation: "needs_checking" as const,
        dayDate: null, startAt: null, endAt: null, place: null, travelMinutes: null, routeSource: null, routeCheckedAt: null }] : [];
    });
  },
};

export interface PipelineDeps {
  store: TripAIStore;
  generator: Generator;
  planner: Planner;
  now: () => number;
}

/** The run error code for what a stage threw. */
function runError(e: unknown, timedOut: boolean): RunErrorCode {
  if (e instanceof GenerationError) return e.code;
  if (timedOut) return "deadline";
  // publish refused the rows: they came from the model through the planner.
  if (e instanceof StoreRefusal) return e.hint === "invalid_rows" ? "invalid_provider_response" : e.hint === "too_many" ? "too_many" : "interrupted";
  // prepare, run again for a changed trip, refused the requester.
  if (e instanceof TripAIError) {
    if (e.code === "forbidden" || e.code === "account_unavailable") return "forbidden";
    if (e.code === "consent_required") return "consent_revoked";
  }
  return "interrupted";
}

/** Runs a charged generation to its end. Never throws: whatever happens, the run ends published, ended by SQL at a
 *  checkpoint, or failed (refunded) here; if even that fails, its heartbeat stops and it reads as interrupted. */
export async function runGeneration(deps: PipelineDeps, input: RunInput): Promise<void> {
  const { store, generator, planner, now } = deps;
  const deadline = now() + RUN_DEADLINE_MS;
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), RUN_DEADLINE_MS);
  const usage: Usage = {};
  const timedOut = () => controller.signal.aborted || now() > deadline;
  /** The stage's checkpoint: false when SQL ended the run (cancelled, consent, rights, heartbeat). */
  const stage = async (name: Stage) => {
    if (timedOut()) throw new GenerationError("deadline");
    return (await store.checkpoint(input.runId, name)).ok;
  };
  try {
    if (!await stage("model")) return;
    const model = await generator.candidates(input, controller.signal);
    Object.assign(usage, model.usage);
    if (model.candidates.length === 0) throw new GenerationError("no_candidates");

    if (!await stage("places")) return;
    const { resolved, appleCalls } = await planner.resolve(input, model.candidates, controller.signal);
    usage.appleCalls = appleCalls;

    if (!await stage("schedule")) return;
    const rows = planner.schedule(input, resolved);
    if (rows.length === 0) throw new GenerationError("no_candidates");

    // publish runs the last checkpoint itself; a trip that changed is rescheduled once with the same places.
    if (timedOut()) throw new GenerationError("deadline");
    let published = await store.publish(input.runId, input.hash, rows, usage);
    if (!published.ok && published.code === "trip_changed") {
      const again = await store.prepare(input.actor, input.tripId, input.local);
      const next = { ...input, snapshot: again.snapshot, hash: again.hash };
      const rescheduled = planner.schedule(next, resolved);
      if (rescheduled.length === 0) throw new GenerationError("no_candidates");
      if (timedOut()) throw new GenerationError("deadline");
      published = await store.publish(input.runId, again.hash, rescheduled, usage);
      if (!published.ok && published.code === "trip_changed") throw new GenerationError("trip_changed");
    }
    // Otherwise published, or ended at publish's checkpoint (SQL recorded why).
  } catch (e) {
    if (e instanceof GenerationError && e.usage) Object.assign(usage, e.usage);
    const code = runError(e, timedOut());
    try {
      await store.fail(input.runId, code, usage);
    } catch {
      console.error("Trip AI run could not be ended");
    }
  } finally {
    clearTimeout(timer);
  }
}
