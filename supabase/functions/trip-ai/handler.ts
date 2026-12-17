/** The trip-ai handler: authenticate, read and validate the whole request, then one op against the service functions
 *  (API_CONTRACT §3.30). SDK-free: index.ts passes the store, the clock, fetch, the background runner and the Apple
 *  pieces, so tests run it against PGlite with every network call forbidden. */

import { authenticate } from "../_shared/auth.ts";
import { json, postHandler, readObject } from "../_shared/http.ts";
import type { AppleStore, CacheKeyer } from "../_shared/apple.ts";
import type { MapsConfig } from "../places/maps.ts";
import { type AppleSession, tripAIMaps } from "./apple.ts";
import { checkAccept, checkEdit, type Verdict } from "./decide.ts";
import { respond, TripAIError } from "./errors.ts";
import { type Generator, type Planner, runGeneration } from "./generate.ts";
import {
  APPLE_CALLS_PER_DECISION, APPLE_DECISION_MS, AVOID, INTERESTS, MAX_BODY_BYTES, UNAVAILABLE_RETRY_S, UNCONFIGURED_RETRY_S,
} from "./limits.ts";
import { applePlanner } from "./planner.ts";
import type { RouteTable } from "./schedule.ts";
import type { BeginResult, TripAIStore } from "./store.ts";
import type { Questions, State } from "./types.ts";
import { parseRequest, type TripAIRequest } from "./validate.ts";

export interface TripAIConfig {
  /** ANTHROPIC_API_KEY. */
  anthropicKey: string;
  /** APPLE_TEAM_ID, MAPS_KEY_ID, MAPS_PRIVATE_KEY, when all are set. */
  maps: MapsConfig | null;
}

export interface TripAIDeps {
  fetcher: typeof fetch;
  now: () => number;
  /** Starts a generation and keeps it running after the 202: EdgeRuntime.waitUntil(start()) in production. */
  background: (start: () => Promise<void>) => void | Promise<void>;
  /** The `trip-ai` Apple service's reservations and the shared Apple cache. */
  apple: AppleStore;
  cacheKey: CacheKeyer;
  /** The model stage (anthropic.ts); null without ANTHROPIC_API_KEY, and then generate answers 503
   *  generation_unavailable without charging. */
  generator: Generator | null;
  /** Places, routes and the schedule; when absent, Apple's (planner.ts) on this handler's Apple. */
  planner?: Planner;
}

/** The ops that lead to a generation: refused while the function lacks its secrets. Cancel, accept and edit aren't. */
const GENERATION_OPS = new Set(["consent", "questions", "generate"]);

/** The questionnaire (API_CONTRACT §3.30): server-ordered ids of the app-owned taxonomy, with no model call (plan
 *  §2.3 D6); tailoring them later needs no app change. */
export function questionsFor(_state: State): Questions {
  return { interests: [...INTERESTS], avoid: [...AVOID] };
}

/** begin's refusals as the contract's errors. */
function beginRefusal(b: BeginResult): TripAIError {
  switch (b.reason) {
    case "run_active":
    case "consent_required":
      return new TripAIError(b.reason);
    case "rate_limited":
    case "budget_exhausted":
      return new TripAIError(b.reason, { retryAfter: b.retryAfter ?? UNAVAILABLE_RETRY_S });
    case "generation_unavailable":
      return new TripAIError(b.reason, { retryAfter: UNAVAILABLE_RETRY_S });
    default:
      throw new Error("Invalid trip AI begin");
  }
}

/** Checks a decision with [check] against the routes known, asking Apple (in [session]) for the legs it lacks, a few
 *  rounds at most: each round's answers can change which drafts pass and so which legs the next one needs. Without a
 *  session (the actor's consent doesn't hold: F1 review L2) nothing of the trip goes to Apple, and the legs it lacks
 *  stay unverified. */
async function withRoutes<T extends Verdict>(session: AppleSession | null, routes: RouteTable, check: (routes: RouteTable) => T): Promise<T> {
  let verdict = check(routes);
  if (!session) return verdict;
  for (let round = 0; round < 4; round++) {
    const ask = verdict.missing.filter(l => !session.asked(l));
    if (ask.length === 0 || session.stopped) break;
    Object.assign(routes, await session.routes(ask));
    verdict = check(routes);
  }
  return verdict;
}

/** A decision's refusal from its checks: conflicts first (409, nothing changes), then unverified travel unless the
 *  admin acknowledged it (422 checks_required). */
function refuseUnless(verdict: Verdict, acknowledged: boolean): void {
  if (verdict.conflicts.length) throw new TripAIError("conflict", { conflicts: verdict.conflicts });
  if (verdict.unverified.length && !acknowledged) throw new TripAIError("checks_required", { suggestionIds: verdict.unverified });
}

const stamp = (ms: number) => new Date(Math.floor(ms / 1000) * 1000).toISOString().replace(/\.\d{3}Z$/, "Z");

export function createTripAIHandler(store: TripAIStore, config: TripAIConfig, deps: TripAIDeps) {
  const configured = config.anthropicKey !== "" && config.maps !== null;
  const maps = tripAIMaps({ fetcher: deps.fetcher, config: config.maps, store: deps.apple, cacheKey: deps.cacheKey, now: deps.now });
  const planner = deps.planner ?? applePlanner(maps);

  /** Runs a decision: [attempt] checks it against a fresh snapshot (Apple's routes kept across attempts, within one
   *  allowance of APPLE_CALLS_PER_DECISION) and commits it; a trip that changed between the check and the commit is
   *  checked once more, and a second change answers trip_changed. */
  async function decide<T>(actor: string, attempt: (session: AppleSession, routes: RouteTable) => Promise<T>): Promise<T> {
    const session = maps.session(actor, APPLE_CALLS_PER_DECISION, new AbortController().signal, APPLE_DECISION_MS);
    const routes: RouteTable = {};
    try {
      try {
        return await attempt(session, routes);
      } catch (e) {
        if (!(e instanceof TripAIError) || e.code !== "trip_changed") throw e;
        return await attempt(session, routes);
      }
    } finally {
      session.close();
    }
  }

  /** accept: every draft checked against the trip as it is (decide.ts), then committed all or nothing by SQL. Apple is
   *  asked about the trip's places only while the actor's consent holds; otherwise the travel is unverified and the
   *  admin confirms it (checks_required). */
  function accept(actor: string, r: Extract<TripAIRequest, { op: "accept" }>) {
    return decide(actor, async (session, routes) => {
      const prepared = await store.prepare(actor, r.tripId, r.localSnapshot);
      const drafts = await store.drafts(actor, r.tripId, r.items.map(i => i.suggestionId));
      const items = r.items.map(i => {
        const draft = drafts.get(i.suggestionId);
        if (!draft) throw new Error("Invalid trip AI drafts");
        return { draft, seen: i.revision };
      });
      refuseUnless(await withRoutes(prepared.consent ? session : null, routes, known => checkAccept(prepared.snapshot, items, known)),
        r.acknowledgeChecks);
      const a = await store.accept(actor, r.tripId, r.items, prepared.hash, r.localSnapshot);
      return { ...a.state, acceptedItemIds: a.acceptedItemIds };
    });
  }

  /** edit: a material change (stop, day, times, mode) checked like an accepted draft (Apple only with consent) and
   *  stored with its checks; a name-only change goes straight to SQL. */
  function edit(actor: string, r: Extract<TripAIRequest, { op: "edit" }>) {
    return decide(actor, async (session, routes) => {
      const prepared = await store.prepare(actor, r.tripId, r.localSnapshot);
      const draft = (await store.drafts(actor, r.tripId, [r.suggestionId])).get(r.suggestionId);
      if (!draft) throw new Error("Invalid trip AI drafts");
      const at = stamp(deps.now());
      const verdict = await withRoutes(prepared.consent ? session : null, routes,
        known => checkEdit(prepared.snapshot, draft, r.revision, r.changes, known, at));
      if (verdict.material) refuseUnless(verdict, r.acknowledgeChecks);
      return await store.edit(actor, r.tripId, r.suggestionId, r.revision, r.changes, verdict.checks, prepared.hash, r.localSnapshot);
    });
  }

  /** One validated request for [actor]: the reply body and status. */
  async function perform(actor: string, r: TripAIRequest): Promise<Response> {
    switch (r.op) {
      case "consent":
        return json(await store.openRun(actor, r.tripId, r.mode));
      case "questions": {
        const state = await store.setScope(actor, r.tripId, r.runId, r.scope, r.localSnapshot);
        return json({ ...state, questions: questionsFor(state) });
      }
      case "generate": {
        if (!deps.generator) throw new TripAIError("generation_unavailable", { retryAfter: UNAVAILABLE_RETRY_S });
        const prepared = await store.prepare(actor, r.tripId, r.localSnapshot);
        const begun = await store.begin(actor, r.tripId, r.runId, r.preferences, r.replaceIds, prepared.hash);
        if (begun.reason === "running") return json(await store.state(actor, r.tripId), 202);
        if (begun.reason === "ready") return json(await store.state(actor, r.tripId));
        if (!begun.allowed || !begun.run?.scope) throw beginRefusal(begun);
        // Started before the reply is read, so a failed read never leaves a charged run without its pipeline.
        const pipeline = { store, generator: deps.generator, planner, now: deps.now };
        const input = { runId: r.runId, actor, tripId: r.tripId, mode: prepared.mode, snapshot: prepared.snapshot, hash: prepared.hash,
          scope: begun.run.scope, preferences: r.preferences, replaceIds: r.replaceIds, local: r.localSnapshot };
        await deps.background(() => runGeneration(pipeline, input));
        return json(await store.state(actor, r.tripId), 202);
      }
      case "cancel":
        return json(await store.cancel(actor, r.tripId, r.runId));
      case "accept":
        return json(await accept(actor, r));
      case "edit":
        return json(await edit(actor, r));
    }
  }

  return postHandler(async req => {
    const user = await authenticate(req, jwt => store.user(jwt));
    if (user instanceof Response) return user;
    const body = await readObject(req, MAX_BODY_BYTES);
    if (body instanceof Response) return body;
    let request: TripAIRequest | null = null;
    try {
      request = parseRequest(body);
      // Without its secrets the function starts nothing that would need them; nothing else is read.
      if (!configured && GENERATION_OPS.has(request.op)) {
        throw new TripAIError("generation_unavailable", { retryAfter: UNCONFIGURED_RETRY_S });
      }
      return await perform(user.id, request);
    } catch (e) {
      // Another live run: the state shows it (whose, its stage), so the app can follow it instead.
      if (e instanceof TripAIError && e.code === "run_active" && request && !("state" in e.extra)) {
        try {
          e.extra.state = await store.state(user.id, request.tripId);
        } catch { /* the refusal stands without it */ }
      }
      return respond(e);
    }
  });
}
