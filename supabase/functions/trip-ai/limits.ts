/** The trip-ai function's constants (AI trips plan §2.6; every one flagged for the owner). The quotas, consent
 *  windows and retention live in SQL (20261216150000_trip_ai); these are the Edge function's own. */

import { SMALL_MODEL } from "../_shared/inbox/cost.ts";

/** The largest request body (a local trip's snapshot is the big part). */
export const MAX_BODY_BYTES = 262_144;

/** A generation's whole budget, from the 202 to its publication; past it the run fails with `deadline`. */
export const RUN_DEADLINE_MS = 140_000;

/** The model stage (B4): its deadline (every attempt and the wait between them), the model, effort, output budget,
 *  and retries (429, 529 and 5xx only) with the wait before each. */
export const ANTHROPIC_TIMEOUT_MS = 90_000;
export const MODEL: string = SMALL_MODEL;
export const EFFORT = "medium";
export const MAX_TOKENS = 16_000;
export const PROVIDER_RETRIES = 1;
export const PROVIDER_BACKOFF_MS = 2_000;

/** One run's reach: stops and days of the scope (SQL checks them too), and drafts published at once. */
export const MAX_RUN_NODES = 10;
export const MAX_RUN_DAYS = 7;
export const MAX_CANDIDATES = 16;

/** Drafts a day at each pace. */
export const PACE_PER_DAY = { relaxed: 2, balanced: 3, busy: 4 } as const;

/** Apple calls (the `trip-ai` service): per generation, and per accept or edit request. A cache hit is no call. */
export const APPLE_CALLS_PER_RUN = 48;
export const APPLE_CALLS_PER_DECISION = 12;
/** Apple's share of the run deadline: the places stage stops asking after this long (the rest of the routes fall back
 *  and their rows need checking), leaving the schedule and publish time before RUN_DEADLINE_MS. A decision's Apple
 *  calls get [APPLE_DECISION_MS]; each call [APPLE_CALL_TIMEOUT_MS] (as places); at most [APPLE_PARALLEL] at once. */
export const APPLE_STAGE_MS = 30_000;
export const APPLE_DECISION_MS = 10_000;
export const APPLE_CALL_TIMEOUT_MS = 8_000;
export const APPLE_PARALLEL = 4;
/** The routes a generation may ask about (F1 review M2): each candidate with at most [ROUTE_PLANS_PER_CANDIDATE] of
 *  its stop's plans on the scope's days (the nearest), and at most [ROUTE_PAIRS_MAX] pairs in all (the run's 48 calls of
 *  ten destinations), so a trip's size never costs the places stage more work than its Apple calls can use. */
export const ROUTE_PLANS_PER_CANDIDATE = 6;
export const ROUTE_PAIRS_MAX = 480;
/** Place search: the results kept (Apple's order), their language, and how far apart two equally good matches must
 *  be for the search to count as ambiguous (metres). */
export const SEARCH_RESULTS = 5;
export const SEARCH_LANG = "en-GB";
export const AMBIGUOUS_METRES = 250;

/** Drafts one accept may decide, and one generation may replace. */
export const ACCEPT_BATCH_MAX = 24;
export const REPLACE_MAX = 50;

/** Scheduling buffers in minutes (B5a): around a fixed plan, around a booked one, parking a car, waiting for a taxi,
 *  the rest gap between drafts, and the slot step. A plan this long or longer is a stay (the day's base). */
export const BUFFERS = { fixed: 15, booked: 45, parking: 10, pickup: 10, rest: 30, step: 15 } as const;
export const STAY_MIN_HOURS = 12;
export const SEARCH_RADIUS_KM = 50;

/** A local trip's upload: nodes, plans and tree depth (root, stop, sub-stop). */
export const MAX_SNAPSHOT_NODES = 50;
export const MAX_SNAPSHOT_PLANS = 500;
export const MAX_DEPTH = 3;

/** The app-owned taxonomy, in the order the questionnaire lists it. The apps hold every label. */
export const INTERESTS = ["food", "culture", "history", "nature", "shopping", "nightlife", "relaxation"] as const;
export const AVOID = ["crowds", "nightlife", "strenuous", "expensive", "long_walks"] as const;
export const TRANSPORT = ["walk", "car", "taxi", "transit"] as const;
export const PACES = ["relaxed", "balanced", "busy"] as const;
export const BUDGETS = ["low", "medium", "high"] as const;

/** Retry-After for generation_unavailable: the function lacks its secrets (as places and weather), or the switch is
 *  off for the caller. */
export const UNCONFIGURED_RETRY_S = 21_600;
export const UNAVAILABLE_RETRY_S = 3_600;
