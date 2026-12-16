/** The trip-ai handler: authenticate, read and validate the whole request, then one op against the service functions
 *  (API_CONTRACT §3.30). SDK-free: index.ts passes the store, the clock, fetch, the background runner and the Apple
 *  pieces, so tests run it against PGlite with every network call forbidden. */

import { authenticate } from "../_shared/auth.ts";
import { json, postHandler, readObject } from "../_shared/http.ts";
import type { AppleStore, CacheKeyer } from "../_shared/apple.ts";
import type { MapsConfig } from "../places/maps.ts";
import { respond, TripAIError } from "./errors.ts";
import { type Generator, type Planner, runGeneration } from "./generate.ts";
import { AVOID, INTERESTS, MAX_BODY_BYTES, UNAVAILABLE_RETRY_S, UNCONFIGURED_RETRY_S } from "./limits.ts";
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
  /** The `trip-ai` Apple service's reservations and the shared Apple cache (B5b). */
  apple: AppleStore;
  cacheKey: CacheKeyer;
  /** The model stage (anthropic.ts); null without ANTHROPIC_API_KEY, and then generate answers 503
   *  generation_unavailable without charging. */
  generator: Generator | null;
  planner: Planner;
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

export function createTripAIHandler(store: TripAIStore, config: TripAIConfig, deps: TripAIDeps) {
  const configured = config.anthropicKey !== "" && config.maps !== null;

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
        const pipeline = { store, generator: deps.generator, planner: deps.planner, now: deps.now };
        const input = { runId: r.runId, actor, tripId: r.tripId, mode: prepared.mode, snapshot: prepared.snapshot, hash: prepared.hash,
          scope: begun.run.scope, preferences: r.preferences, replaceIds: r.replaceIds, local: r.localSnapshot };
        await deps.background(() => runGeneration(pipeline, input));
        return json(await store.state(actor, r.tripId), 202);
      }
      case "cancel":
        return json(await store.cancel(actor, r.tripId, r.runId));
      case "accept":
      case "edit":
        // The caller's rights and the snapshot (required on a local trip, refused on a shared one) are checked now.
        // B5b: the travel checks around each draft against this snapshot, then store.accept / store.edit with its
        // hash (clearlist_trip_ai_accept / _edit), preparing and checking again once on trip_changed.
        await store.prepare(actor, r.tripId, r.localSnapshot);
        throw new TripAIError("generation_unavailable", { retryAfter: UNAVAILABLE_RETRY_S });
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
